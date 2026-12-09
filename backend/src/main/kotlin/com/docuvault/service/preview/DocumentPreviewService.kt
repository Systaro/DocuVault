package com.docuvault.service.preview

import com.docuvault.domain.space.Space
import com.docuvault.service.SpaceLogoService
import com.docuvault.service.branding.BrandingAssetKind
import com.docuvault.service.branding.BrandingService
import com.docuvault.service.git.GitService
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import software.amazon.awssdk.core.exception.SdkException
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
class DocumentPreviewService(
    private val gitService: GitService,
    private val spaceLogoService: SpaceLogoService,
    private val brandingService: BrandingService
) {
    private val log = LoggerFactory.getLogger(javaClass)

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

    /**
     * The picture for a link to [space] or to a document in it that names no image of
     * its own: the space's logo, else the logo of the nearest space above it, else the
     * install's icon. Only PNG, JPEG and GIF count, the formats every link preview shows.
     * Walks up the parent spaces, so call it inside a transaction.
     */
    fun icon(space: Space): Image.Bytes =
        generateSequence(space) { it.parent }.firstNotNullOfOrNull(::spaceLogo) ?: installIcon() ?: APP_ICON

    private fun spaceLogo(space: Space): Image.Bytes? = tolerant("the logo of space ${space.id}") {
        spaceLogoService.load(space)?.takeIf { it.mimeType in RASTER_TYPES }?.let { Image.Bytes(it.mimeType, it.bytes) }
    }

    private fun installIcon(): Image.Bytes? = tolerant("the install's favicon") {
        brandingService.loadAsset(BrandingAssetKind.FAVICON)
            ?.takeIf { it.contentType in RASTER_TYPES }
            ?.let { Image.Bytes(it.contentType, it.bytes) }
    }

    /** A logo that cannot be read leaves the next one in line, never a preview without a picture. */
    private fun <T> tolerant(what: String, read: () -> T?): T? = try {
        read()
    } catch (e: SdkException) {
        log.warn("Could not read {} for a link preview: {}", what, e.message)
        null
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
        private val RASTER_TYPES = setOf("image/png", "image/jpeg", "image/gif")

        /** The product's own icon, the last fallback of [icon]. */
        val APP_ICON: Image.Bytes by lazy {
            val bytes = DocumentPreviewService::class.java.getResourceAsStream("/preview/app-icon.png")
                ?.use { it.readAllBytes() }
                ?: error("preview/app-icon.png is missing from the classpath")
            Image.Bytes("image/png", bytes)
        }

        fun extensionOf(filePath: String) = filePath.substringAfterLast('.', "").lowercase()
    }
}
