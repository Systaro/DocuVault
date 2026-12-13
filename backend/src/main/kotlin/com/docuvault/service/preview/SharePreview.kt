package com.docuvault.service.preview

import java.util.Base64

/**
 * What a link preview (Slack, Teams, LinkedIn, ...) shows for a shared Markdown or
 * HTML document: a title, a description and the image the crawler loads.
 */
internal object SharePreview {

    /**
     * The image types unfurlers render. SVG is left out on purpose: Slack shows a
     * gray box for it, which is worse than no image at all.
     */
    private val IMAGE_TYPES = mapOf(
        "png" to "image/png",
        "jpg" to "image/jpeg",
        "jpeg" to "image/jpeg",
        "gif" to "image/gif",
        "webp" to "image/webp",
    )

    class DataImage(val mimeType: String, val bytes: ByteArray)

    fun isMarkdown(ext: String) = ext in setOf("md", "markdown")
    fun isHtml(ext: String) = ext in setOf("html", "htm")

    fun title(content: String, ext: String): String? = when {
        isMarkdown(ext) -> Regex("^#\\s+(.+)$", RegexOption.MULTILINE).find(content)?.groupValues?.get(1)?.trim()
        isHtml(ext) -> Regex("<h1\\b[^>]*>(.*?)</h1>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .find(content)?.groupValues?.get(1)?.let(::htmlToText)?.takeIf { it.isNotEmpty() }
        else -> null
    }

    fun description(content: String, ext: String): String? = when {
        isMarkdown(ext) -> markdownDescription(content)
        isHtml(ext) -> (metaContent(content, "og:description") ?: metaContent(content, "description"))
            ?.let { htmlToText(it) }?.takeIf { it.isNotEmpty() }?.let(::truncate)
            ?: htmlDescription(content)
        else -> null
    }

    /**
     * The image a link preview shows: the document's own og:image when it names one
     * unfurlers can render, otherwise its first PNG, JPEG, GIF or WebP image. A data:
     * URI, a path relative to the document or an http(s) URL.
     */
    fun imageSource(content: String, ext: String): String? {
        val candidates = when {
            isHtml(ext) -> listOfNotNull(metaContent(content, "og:image")).asSequence() +
                Regex("<img\\b[^>]*?\\ssrc\\s*=\\s*[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE)
                    .findAll(content).map { it.groupValues[1].decodeHtmlEntities() }
            isMarkdown(ext) -> Regex("!\\[[^\\]]*]\\(([^)]+)\\)").findAll(content).map { markdownTarget(it.groupValues[1]) }
            else -> emptySequence()
        }
        return candidates.map { it.trim() }.firstOrNull { it.isNotEmpty() && isRenderable(it) }
    }

    /** Whether an HTML document names an og:image of a type link previews show. */
    fun namesPreviewImage(html: String): Boolean = metaContent(html, "og:image")?.let(::isRenderable) == true

    fun isExternal(src: String) =
        src.startsWith("http://", ignoreCase = true) || src.startsWith("https://", ignoreCase = true)

    /** The MIME type a document-relative image path is served as, or null when unfurlers can't render it. */
    fun imageType(path: String): String? = IMAGE_TYPES[extensionOf(path)]

    /** A base64 data: URI of a renderable image type, decoded; null for anything else. */
    fun decodeDataImage(src: String): DataImage? {
        val match = DATA_URI.matchEntire(src.trim()) ?: return null
        val mimeType = match.groupValues[1].lowercase()
        if (mimeType !in IMAGE_TYPES.values) return null
        val bytes = try {
            Base64.getDecoder().decode(match.groupValues[2].replace(Regex("\\s"), ""))
        } catch (_: IllegalArgumentException) {
            return null
        }
        return DataImage(mimeType, bytes)
    }

    private val DATA_URI = Regex(
        "data:([^;,]+)(?:;[^;,]*)*;base64,(.*)",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )

    private fun isRenderable(src: String): Boolean = when {
        src.startsWith("data:", ignoreCase = true) ->
            DATA_URI.matchEntire(src)?.groupValues?.get(1)?.lowercase() in IMAGE_TYPES.values
        // An external image may have no extension at all (a CDN URL); only SVG is known to fail.
        isExternal(src) -> extensionOf(src) != "svg"
        else -> imageType(src) != null
    }

    private fun extensionOf(src: String) =
        src.substringBefore('?').substringBefore('#').substringAfterLast('/').substringAfterLast('.', "").lowercase()

    /** `url`, `<url>` or `url "title"` from the parentheses of a Markdown image. */
    private fun markdownTarget(raw: String): String {
        val target = raw.trim()
        return if (target.startsWith("<")) target.substringAfter('<').substringBefore('>') else target.substringBefore(' ')
    }

    /** The content of `<meta property|name="key" content="...">`, in either attribute order. */
    private fun metaContent(html: String, key: String): String? {
        val keyAttr = Regex("\\b(?:property|name)\\s*=\\s*[\"']${Regex.escape(key)}[\"']", RegexOption.IGNORE_CASE)
        val contentAttr = Regex("\\bcontent\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')", RegexOption.IGNORE_CASE)
        return Regex("<meta\\b[^>]*>", RegexOption.IGNORE_CASE).findAll(html)
            .map { it.value }
            .filter { keyAttr.containsMatchIn(it) }
            .mapNotNull { tag -> contentAttr.find(tag)?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } } }
            .map { it.decodeHtmlEntities().trim() }
            .firstOrNull { it.isNotEmpty() }
    }

    /**
     * Visible text of an HTML fragment. Block boundaries and line breaks become spaces,
     * inline tags vanish: `The <em>new</em><br>Handbook` reads "The new Handbook".
     */
    private fun htmlToText(fragment: String): String = fragment
        .replace(BLOCK_BOUNDARY, " ")
        .replace(Regex("<[^>]+>"), "")
        .decodeHtmlEntities()
        .replace(Regex("\\s+"), " ")
        .trim()

    private val BLOCK_BOUNDARY = Regex(
        "<(?:br|hr|/?(?:p|div|section|article|header|footer|nav|aside|main|li|ul|ol|dl|dt|dd|h[1-6]|table|tr|td|th|blockquote|figure|figcaption|pre))\\b[^>]*>",
        RegexOption.IGNORE_CASE,
    )

    private fun markdownDescription(content: String): String? {
        // Skip headings, blank lines, images, and metadata — find first text paragraph
        val paragraph = StringBuilder()
        var inParagraph = false
        for (line in content.lines()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) {
                if (inParagraph) break
                continue
            }
            if (trimmed.startsWith("#") || trimmed.startsWith("![") || trimmed.startsWith("---") || trimmed.startsWith("```")) {
                if (inParagraph) break
                continue
            }
            paragraph.append(if (inParagraph) " " else "").append(trimmed)
            inParagraph = true
        }
        if (paragraph.isEmpty()) return null
        val text = paragraph.toString()
            .replace(Regex("\\*\\*(.+?)\\*\\*"), "$1")
            .replace(Regex("\\*(.+?)\\*"), "$1")
            .replace(Regex("\\[(.+?)]\\(.+?\\)"), "$1")
            .replace(Regex("`(.+?)`"), "$1")
        return truncate(text)
    }

    private fun htmlDescription(content: String): String? {
        // Neither the head nor scripts, styles or drawings are prose.
        val body = content.replace(
            Regex(
                "<(head|script|style|svg)\\b[^>]*>.*?</\\1>",
                setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
            ),
            " ",
        )
        // `<p\b` alone would also match <pre>, <path> or <pattern>.
        val text = Regex("<p(?:\\s[^>]*)?>(.*?)</p>", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
            .findAll(body)
            .map { htmlToText(it.groupValues[1]) }
            .firstOrNull { it.length > 20 }
            // Fall back: strip all tags and take the first meaningful chunk of text
            ?: htmlToText(body.replace(Regex("<[^>]+>"), " ")).takeIf { it.length > 20 }
            ?: return null
        return truncate(text)
    }

    private fun truncate(text: String) = if (text.length > 300) text.substring(0, 297) + "..." else text

    private fun String.decodeHtmlEntities(): String = this
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&#39;", "'")
        .replace("&mdash;", "—")
        .replace("&ndash;", "–")
        .replace("&nbsp;", " ")
        .replace("&amp;", "&")
}
