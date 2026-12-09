package com.docuvault.service.slack

import com.docuvault.domain.space.ShareType
import com.docuvault.domain.space.Space
import com.docuvault.domain.user.User
import com.docuvault.infrastructure.repository.SlackIdentityRepository
import com.docuvault.infrastructure.repository.SpaceRepository
import com.docuvault.infrastructure.repository.UserRepository
import com.docuvault.infrastructure.repository.findByPath
import com.docuvault.service.PermissionService
import com.docuvault.service.SettingsService
import com.docuvault.service.SharedLinkService
import com.docuvault.service.branding.BrandingService
import com.docuvault.service.preview.DocumentPreviewService
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.scheduling.annotation.Async
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.security.MessageDigest
import java.util.HexFormat

/**
 * Answers Slack's `link_shared` event with a preview of each link to this install.
 *
 * Everyone in a channel sees an unfurl, so what it may show is decided by the person
 * who posted the link, the way GitHub and Notion do it:
 * - a document or space shows its title, description and preview image only when the
 *   poster can open it here. The poster is the account that connected their Slack
 *   account (Sign in with Slack), otherwise the one with their Slack email; a poster
 *   matched by neither is asked, privately, to connect. A document without an image
 *   Slack can show, and every space, gets the space's icon as a thumbnail instead
 *   (see [DocumentPreviewService.icon]);
 * - a channel shared with another organisation (Slack Connect) never gets that;
 * - while a link is still in the message box, Slack asks before the channel is known,
 *   so the preview shown there is built from the URL alone;
 * - a share link is public anyway and shows what any crawler gets (its name only when
 *   it has a password).
 */
@Service
class SlackUnfurlService(
    private val settingsService: SettingsService,
    private val slackApi: SlackApi,
    private val userRepository: UserRepository,
    private val spaceRepository: SpaceRepository,
    private val permissionService: PermissionService,
    private val sharedLinkService: SharedLinkService,
    private val documentPreviewService: DocumentPreviewService,
    private val brandingService: BrandingService,
    private val objectMapper: ObjectMapper,
    private val slackIdentities: SlackIdentityRepository,
    private val slackConnectService: SlackConnectService,
    transactionManager: PlatformTransactionManager,
    @Value("\${app.public-url}") private val publicUrl: String
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val readOnly = TransactionTemplate(transactionManager).apply { isReadOnly = true }

    /** How long to wait before asking Slack again with a freshly uploaded image. */
    internal var retryDelayMs = 2000L

    /** Slack file ids of preview images already uploaded, by content hash. */
    private val uploadedImages = object : LinkedHashMap<String, String>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 500
    }

    /** [image] is shown large below the text, [thumbnail] small beside it. */
    data class Preview(
        val title: String,
        val description: String?,
        val context: String,
        val image: Image?,
        val thumbnail: Image? = null
    )

    sealed interface Image {
        data class Url(val url: String) : Image
        class Upload(val mimeType: String, val bytes: ByteArray) : Image
    }

    /** Slack wants an answer within three seconds, so the work happens after the reply. */
    @Async
    fun handleLinkSharedAsync(envelope: JsonNode) {
        try {
            unfurl(envelope)
        } catch (e: Exception) {
            log.warn("Slack link preview failed", e)
        }
    }

    fun unfurl(envelope: JsonNode) {
        val token = settingsService.getSlackBotToken().ifBlank { return }
        val event = envelope.path("event")
        val urls = event.path("links").mapNotNull { it.path("url").textValue() }.distinct().take(MAX_LINKS)
        if (urls.isEmpty()) return

        val inComposer = event.path("source").asText() == "composer"
        val externalChannel = envelope.path("is_ext_shared_channel").asBoolean(false)
        val lookUpPoster = !inComposer && !externalChannel
        val poster = if (lookUpPoster) posterAccount(token, envelope.path("team_id").asText(), event.path("user").asText()) else null

        val previews = readOnly.execute {
            urls.mapNotNull { url -> previewFor(url, inComposer, poster)?.let { url to it } }
        }.orEmpty()
        // Someone we could not match gets a private invitation to connect their account.
        val askToConnect = lookUpPoster && poster == null && slackConnectService.isAvailable() &&
            urls.any { SlackLinks.parse(it, publicUrl).let { t -> t is LinkTarget.Document || t is LinkTarget.SpaceHome } }
        if (previews.isNotEmpty() || askToConnect) send(token, event, previews, askToConnect)
    }

    fun previewFor(url: String, inComposer: Boolean, poster: User?): Preview? =
        when (val target = SlackLinks.parse(url, publicUrl)) {
            null -> null
            is LinkTarget.Share -> sharePreview(target.token)
            is LinkTarget.Document -> when {
                inComposer -> Preview(baseName(target.filePath), null, contextLine(target.spacePath.joinToString("/")), null)
                poster == null -> null
                else -> documentPreview(target, poster)
            }
            is LinkTarget.SpaceHome -> when {
                inComposer -> Preview(target.spacePath.last(), null, appName(), null)
                poster == null -> null
                else -> spacePreview(target, poster)
            }
        }

    /**
     * The account behind a Slack user: the one that connected this Slack account, else
     * the one with the email Slack has verified for it.
     */
    private fun posterAccount(token: String, teamId: String, slackUserId: String): User? {
        if (slackUserId.isBlank()) return null
        slackIdentities.findBySlackTeamIdAndSlackUserId(teamId, slackUserId)?.let { linked ->
            return userRepository.findById(linked.userId).orElse(null)?.takeIf { it.enabled }
        }
        val info = slackApi.call(token, "users.info", mapOf("user" to slackUserId))
        if (!info.isOk()) {
            log.info("Slack users.info failed for a link preview: {}", info.slackError())
            return null
        }
        val member = info.path("user")
        if (member.path("is_bot").asBoolean(false) || member.path("deleted").asBoolean(false)) return null
        val email = member.path("profile").path("email").textValue()?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val account = userRepository.findByEmail(email) ?: userRepository.findByEmail(email.lowercase())
        return account?.takeIf { it.enabled }
    }

    private fun documentPreview(target: LinkTarget.Document, poster: User): Preview? {
        val space = spaceRepository.findByPath(target.spacePath) ?: return null
        if (!permissionService.hasAccess(poster.id!!, space.id!!, poster.role)) return null
        if (!documentPreviewService.exists(space, target.filePath)) return null

        val summary = documentPreviewService.summary(space, target.filePath)
        val image = when (val found = documentPreviewService.image(space, target.filePath, summary)) {
            is DocumentPreviewService.Image.Bytes -> Image.Upload(found.mimeType, found.bytes).takeIf(::uploadable)
            is DocumentPreviewService.Image.External -> Image.Url(found.url)
            null -> null
        }
        return Preview(
            title = summary.title ?: baseName(target.filePath),
            description = summary.description,
            context = contextLine(space.name, target.filePath),
            image = image,
            thumbnail = if (image == null) spaceIcon(space) else null
        )
    }

    private fun spacePreview(target: LinkTarget.SpaceHome, poster: User): Preview? {
        val space = spaceRepository.findByPath(target.spacePath) ?: return null
        if (!permissionService.hasAccess(poster.id!!, space.id!!, poster.role)) return null
        return Preview(space.name, space.description?.takeIf { it.isNotBlank() }, appName(), null, spaceIcon(space))
    }

    private fun spaceIcon(space: Space): Image =
        documentPreviewService.icon(space).let { Image.Upload(it.mimeType, it.bytes) }

    private fun sharePreview(token: String): Preview? {
        val link = sharedLinkService.findActiveByToken(token) ?: return null
        val name = baseName(link.filePath).ifBlank { link.space.name }
        val context = contextLine(link.space.name)
        if (link.isPasswordProtected() || link.shareType != ShareType.FILE) return Preview(name, null, context, null)

        val summary = documentPreviewService.summary(link.space, link.filePath)
        val image = summary.imageSource?.let { Image.Url("${publicUrl.trimEnd('/')}/api/shared/$token/og-image") }
        return Preview(summary.title ?: name, summary.description, context, image)
    }

    private fun send(token: String, event: JsonNode, previews: List<Pair<String, Preview>>, askToConnect: Boolean) {
        val target = if (event.hasNonNull("unfurl_id") && event.hasNonNull("source")) {
            mapOf("unfurl_id" to event.path("unfurl_id").asText(), "source" to event.path("source").asText())
        } else {
            mapOf("channel" to event.path("channel").asText(), "ts" to event.path("message_ts").asText())
        }
        val images = previews.associate { (url, preview) ->
            url to preview.image?.let { imageElement(token, it, "Preview of ${preview.title}") }
        }
        val thumbnails = previews.associate { (url, preview) ->
            url to preview.thumbnail?.let { imageElement(token, it, "Icon of ${preview.title}") }
        }
        val connectPrompt = if (!askToConnect) emptyMap() else {
            val url = slackConnectService.connectPageUrl()
            mapOf(
                "user_auth_url" to url,
                "user_auth_message" to "Connect your Slack account to ${appName()} to show previews of links you post: <$url|Connect Slack>"
            )
        }

        fun unfurl(withImages: Boolean) = slackApi.call(
            token, "chat.unfurl",
            target + connectPrompt + ("unfurls" to objectMapper.writeValueAsString(
                previews.associate { (url, preview) ->
                    url to mapOf("blocks" to blocks(url, preview, images[url].takeIf { withImages }, thumbnails[url].takeIf { withImages }))
                }
            ))
        )

        var response = unfurl(withImages = true)
        if (!response.isOk() && (images.values + thumbnails.values).any { it != null }) {
            // A freshly uploaded file can take a moment before Slack accepts it in a block.
            log.info("Slack refused a link preview with its image ({}), retrying", response.slackError())
            Thread.sleep(retryDelayMs)
            response = unfurl(withImages = true)
            if (!response.isOk()) {
                log.warn("Slack refused a link preview with its image ({}), sending it without", response.slackError())
                response = unfurl(withImages = false)
            }
        }
        if (!response.isOk()) log.warn("Slack chat.unfurl failed: {}", response.slackError())
    }

    /** Slack's image block and the image element of a section accessory have the same shape. */
    private fun imageElement(token: String, image: Image, altText: String): Map<String, Any>? {
        val alt = altText.take(MAX_ALT_TEXT)
        return when (image) {
            is Image.Url -> mapOf("type" to "image", "image_url" to image.url, "alt_text" to alt)
            is Image.Upload -> uploadedFileId(token, image)?.let {
                mapOf("type" to "image", "slack_file" to mapOf("id" to it), "alt_text" to alt)
            }
        }
    }

    private fun uploadedFileId(token: String, image: Image.Upload): String? {
        if (!uploadable(image)) return null
        val extension = SLACK_FILE_TYPES.getValue(image.mimeType)
        val hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(image.bytes))
        synchronized(uploadedImages) { uploadedImages[hash] }?.let { return it }

        val fileId = slackApi.uploadImage(token, "preview-${hash.take(12)}.$extension", image.bytes) ?: return null
        synchronized(uploadedImages) { uploadedImages[hash] = fileId }
        return fileId
    }

    /** Fetches the app's identity with a token, for the settings page's connection test. */
    fun testConnection(token: String): Pair<Boolean, String> {
        if (token.isBlank()) return false to "A bot token is required"
        val auth = slackApi.call(token, "auth.test")
        return if (auth.isOk()) {
            true to "Connected to the Slack workspace ${auth.path("team").asText()} as ${auth.path("user").asText()}"
        } else {
            false to "Slack refused the token: ${auth.slackError()}"
        }
    }

    private fun appName() = brandingService.appName()

    private fun contextLine(vararg parts: String) = (listOf(appName()) + parts).joinToString(" · ")

    companion object {
        private const val MAX_LINKS = 5
        private const val MAX_TITLE = 150
        private const val MAX_ALT_TEXT = 2000
        private const val MAX_IMAGE_BYTES = 5 * 1024 * 1024
        private val SLACK_FILE_TYPES = mapOf("image/png" to "png", "image/jpeg" to "jpg", "image/gif" to "gif")

        fun baseName(filePath: String) = filePath.substringAfterLast('/').substringBeforeLast('.')

        /** `slack_file` takes PNG, JPEG and GIF only. */
        private fun uploadable(image: Image.Upload) = image.mimeType in SLACK_FILE_TYPES && image.bytes.size <= MAX_IMAGE_BYTES

        /** Slack's mrkdwn treats these three as markup; everything else is literal. */
        fun escape(text: String) = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

        fun blocks(url: String, preview: Preview, image: Map<String, Any>?, thumbnail: Map<String, Any>? = null): List<Map<String, Any>> = buildList {
            val heading = "*<${escape(url)}|${escape(preview.title.take(MAX_TITLE))}>*"
            val section = section(listOfNotNull(heading, preview.description?.let(::escape)).joinToString("\n"))
            add(if (thumbnail != null) section + ("accessory" to thumbnail) else section)
            image?.let(::add)
            add(mapOf("type" to "context", "elements" to listOf(mrkdwn(escape(preview.context)))))
        }

        private fun section(text: String) = mapOf("type" to "section", "text" to mrkdwn(text))

        private fun mrkdwn(text: String) = mapOf("type" to "mrkdwn", "text" to text)
    }
}
