package com.docuvault.service.preview

/**
 * The reminder an agent gets when it writes an HTML document that names no preview
 * image of its own. The MCP server instructions ask for one once per session; this
 * line comes back with the write itself, when the agent can still add it.
 */
object PreviewImageHint {

    /** The reminder for a document at [path] with [content], or null when it needs none. */
    fun forDocument(path: String, content: String): String? = if (isHtml(path)) forHtml(content) else null

    /** The same for an uploaded file; only an HTML file is decoded. */
    fun forUpload(path: String, bytes: ByteArray): String? = if (isHtml(path)) forHtml(bytes.decodeToString()) else null

    private fun isHtml(path: String) = SharePreview.isHtml(DocumentPreviewService.extensionOf(path))

    private fun forHtml(content: String): String? {
        if (SharePreview.namesPreviewImage(content)) return null
        val shown = if (SharePreview.imageSource(content, "html") != null) "its first image, not the page" else "no picture of the page"
        return "Preview image missing: no <meta property=\"og:image\"> names a JPEG or PNG, so links to this document " +
            "show $shown in Slack and Teams. Screenshot the rendered page at 1200x630, save it as a JPEG under 150 KB, " +
            "upload it next to the document with upload_file and put its relative path in that tag."
    }
}
