package com.docuvault.service.preview

import com.docuvault.domain.space.Space
import com.docuvault.service.git.GitService
import org.springframework.stereotype.Service
import java.nio.charset.CharacterCodingException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path

/**
 * What a link to a document shows outside the app: title, description and preview
 * image. Share-link unfurls (`/shared/{token}/og`) and Slack unfurls both read it here,
 * so a document looks the same wherever its link is posted.
 */
@Service
class DocumentPreviewService(private val gitService: GitService) {

    data class Summary(val title: String?, val description: String?, val imageSource: String?) {
        companion object {
            val EMPTY = Summary(null, null, null)
        }
    }

    sealed interface Image {
        class Bytes(val mimeType: String, val bytes: ByteArray) : Image
        data class External(val url: String) : Image
    }

    /**
     * The text of a Markdown or HTML file, the only kinds a preview reads. Any other
     * file is left unread: decoding an image or a Word document as UTF-8 throws, and
     * that once turned every such share into an error page.
     */
    fun text(space: Space, filePath: String): String? {
        if (extensionOf(filePath) !in TEXT_EXTENSIONS) return null
        return try {
            gitService.readFile(space, filePath)
        } catch (_: CharacterCodingException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    fun summary(space: Space, filePath: String): Summary {
        val content = text(space, filePath) ?: return Summary.EMPTY
        val ext = extensionOf(filePath)
        return Summary(
            SharePreview.title(content, ext),
            SharePreview.description(content, ext),
            SharePreview.imageSource(content, ext)
        )
    }

    /** The preview image the document names, resolved to bytes or to an external URL. */
    fun image(space: Space, filePath: String, summary: Summary = summary(space, filePath)): Image? {
        val src = summary.imageSource ?: return null

        if (src.startsWith("data:", ignoreCase = true)) {
            return SharePreview.decodeDataImage(src)?.let { Image.Bytes(it.mimeType, it.bytes) }
        }
        if (SharePreview.isExternal(src)) return Image.External(src)

        // A path relative to the document, served from the repository
        val relative = src.substringBefore('?').substringBefore('#')
        val mimeType = SharePreview.imageType(relative) ?: return null
        val fileDir = filePath.substringBeforeLast('/', "")
        val file = resolve(space, if (fileDir.isNotEmpty()) "$fileDir/$relative" else relative) ?: return null
        return Image.Bytes(mimeType, Files.readAllBytes(file))
    }

    fun exists(space: Space, filePath: String): Boolean = resolve(space, filePath) != null

    /** A file inside the space's content, or null when it is missing or the path leads outside. */
    private fun resolve(space: Space, relativePath: String): Path? {
        val root = gitService.getContentRoot(space).normalize()
        val file = try {
            root.resolve(Path.of(relativePath).normalize().toString()).normalize()
        } catch (_: InvalidPathException) {
            return null
        }
        return file.takeIf { it.startsWith(root) && Files.isRegularFile(it) }
    }

    companion object {
        val TEXT_EXTENSIONS = setOf("md", "markdown", "html", "htm")

        fun extensionOf(filePath: String) = filePath.substringAfterLast('.', "").lowercase()
    }
}
