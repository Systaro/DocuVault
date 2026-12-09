package com.docuvault.api

import com.aallam.openai.api.chat.ChatCompletionRequest
import com.aallam.openai.api.chat.ChatMessage
import com.aallam.openai.api.chat.ChatRole
import com.aallam.openai.api.http.Timeout
import com.aallam.openai.api.model.ModelId
import com.aallam.openai.client.OpenAI
import com.docuvault.service.EmailService
import com.docuvault.service.SettingValue
import com.docuvault.service.SettingsService
import com.docuvault.service.branding.BrandingService
import com.docuvault.service.slack.SlackAppManifest
import com.docuvault.service.slack.SlackUnfurlService
import com.fasterxml.jackson.databind.ObjectMapper
import org.springframework.beans.factory.annotation.Value
import kotlinx.coroutines.runBlocking
import org.gitlab4j.api.GitLabApi
import org.springframework.http.ResponseEntity
import org.springframework.security.access.prepost.PreAuthorize
import org.springframework.web.bind.annotation.*
import kotlin.time.Duration.Companion.seconds

@RestController
@RequestMapping("/settings")
@PreAuthorize("hasRole('SUPER_ADMIN')")
class SettingsController(
    private val settingsService: SettingsService,
    private val emailService: EmailService,
    private val slackUnfurlService: SlackUnfurlService,
    private val brandingService: BrandingService,
    private val objectMapper: ObjectMapper,
    @Value("\${app.public-url}") private val publicUrl: String
) {

    @GetMapping
    fun getSettings(): Map<String, SettingValue> {
        return settingsService.getAllSettingsForDisplay()
    }

    @PutMapping
    fun updateSettings(@RequestBody request: UpdateSettingsRequest): ResponseEntity<Map<String, String>> {
        // Only update non-null values (allows partial updates)
        request.gitlabUrl?.let {
            settingsService.set(SettingsService.GITLAB_URL, it)
        }
        request.gitlabToken?.let {
            settingsService.set(SettingsService.GITLAB_TOKEN, it, encrypted = true)
        }
        request.openaiApiKey?.let {
            settingsService.set(SettingsService.OPENAI_API_KEY, it, encrypted = true)
        }
        request.openaiChatModel?.let {
            settingsService.set(SettingsService.OPENAI_CHAT_MODEL, it)
        }
        request.openaiEditModel?.let {
            settingsService.set(SettingsService.OPENAI_EDIT_MODEL, it)
        }
        request.openaiEmbeddingModel?.let {
            settingsService.set(SettingsService.OPENAI_EMBEDDING_MODEL, it)
        }
        request.mailHost?.let {
            settingsService.set(SettingsService.MAIL_HOST, it)
        }
        request.mailPort?.let {
            settingsService.set(SettingsService.MAIL_PORT, it.toString())
        }
        request.mailUsername?.let {
            settingsService.set(SettingsService.MAIL_USERNAME, it)
        }
        request.mailPassword?.let {
            settingsService.set(SettingsService.MAIL_PASSWORD, it, encrypted = true)
        }
        request.mailStartTls?.let {
            settingsService.set(SettingsService.MAIL_STARTTLS, it.toString())
        }
        request.mailFromAddress?.let {
            settingsService.set(SettingsService.MAIL_FROM_ADDRESS, it)
        }
        request.mailFromName?.let {
            settingsService.set(SettingsService.MAIL_FROM_NAME, it)
        }
        request.pdfRenderUrl?.let {
            settingsService.set(SettingsService.PDF_RENDER_URL, it)
        }
        request.pdfApiKey?.let {
            settingsService.set(SettingsService.PDF_API_KEY, it, encrypted = true)
        }
        request.slackBotToken?.let {
            settingsService.set(SettingsService.SLACK_BOT_TOKEN, it.trim(), encrypted = true)
        }
        request.slackSigningSecret?.let {
            settingsService.set(SettingsService.SLACK_SIGNING_SECRET, it.trim(), encrypted = true)
        }
        request.slackClientId?.let {
            settingsService.set(SettingsService.SLACK_CLIENT_ID, it.trim())
        }
        request.slackClientSecret?.let {
            settingsService.set(SettingsService.SLACK_CLIENT_SECRET, it.trim(), encrypted = true)
        }

        return ResponseEntity.ok(mapOf("message" to "Settings updated successfully"))
    }

    /** What the admin pastes into Slack to create the app, made for this install. */
    @GetMapping("/slack-manifest")
    fun slackManifest(): SlackManifestDto = SlackManifestDto(
        manifest = objectMapper.writerWithDefaultPrettyPrinter()
            .writeValueAsString(SlackAppManifest.build(publicUrl, brandingService.appName())),
        requestUrl = SlackAppManifest.requestUrl(publicUrl)
    )

    @PostMapping("/test-slack")
    fun testSlack(@RequestBody request: TestSlackRequest): ResponseEntity<TestResult> {
        val (success, message) = slackUnfurlService.testConnection(
            request.token?.trim()?.takeIf { it.isNotEmpty() } ?: settingsService.getSlackBotToken()
        )
        return ResponseEntity.ok(TestResult(success, message))
    }

    @PostMapping("/test-email")
    fun testEmail(@RequestBody request: TestEmailRequest): ResponseEntity<TestResult> {
        if (request.to.isBlank()) {
            return ResponseEntity.ok(TestResult(
                success = false,
                message = "Recipient address is required"
            ))
        }
        if (settingsService.getMailHost().isBlank()) {
            return ResponseEntity.ok(TestResult(
                success = false,
                message = "MAIL_HOST is not configured"
            ))
        }
        return try {
            emailService.sendTestSync(request.to)
            ResponseEntity.ok(TestResult(
                success = true,
                message = "Test email sent to ${request.to} from ${settingsService.getMailFromAddress()}"
            ))
        } catch (e: Exception) {
            ResponseEntity.ok(TestResult(
                success = false,
                message = "SMTP send failed: ${e.message?.take(300)}"
            ))
        }
    }

    @PostMapping("/test-gitlab")
    fun testGitlab(@RequestBody request: TestGitlabRequest): ResponseEntity<TestResult> {
        val url = request.url ?: settingsService.getGitlabUrl()
        val token = request.token ?: settingsService.getGitlabToken()

        if (url.isBlank() || token.isBlank()) {
            return ResponseEntity.ok(TestResult(
                success = false,
                message = "GitLab URL and token are required"
            ))
        }

        return try {
            val api = GitLabApi(url, token)
            val user = api.userApi.currentUser
            ResponseEntity.ok(TestResult(
                success = true,
                message = "Successfully connected to GitLab as ${user.username} (${user.email})"
            ))
        } catch (e: Exception) {
            ResponseEntity.ok(TestResult(
                success = false,
                message = "Failed to connect: ${e.message}"
            ))
        }
    }

    @PostMapping("/test-openai")
    fun testOpenai(@RequestBody request: TestOpenaiRequest): ResponseEntity<TestResult> {
        val apiKey = request.apiKey ?: settingsService.getOpenaiApiKey()
        val model = request.model ?: settingsService.getChatModel()

        if (apiKey.isBlank()) {
            return ResponseEntity.ok(TestResult(
                success = false,
                message = "OpenAI API key is required"
            ))
        }

        return try {
            val client = OpenAI(
                token = apiKey,
                timeout = Timeout(socket = 30.seconds)
            )

            val result = runBlocking {
                client.chatCompletion(
                    ChatCompletionRequest(
                        model = ModelId(model),
                        messages = listOf(
                            ChatMessage(
                                role = ChatRole.User,
                                content = "Say 'Hello' in one word."
                            )
                        ),
                        maxTokens = if (isGpt5Model(model)) null else 10
                    )
                )
            }

            val response = result.choices.firstOrNull()?.message?.content ?: "No response"
            ResponseEntity.ok(TestResult(
                success = true,
                message = "Successfully connected to OpenAI. Model: $model. Test response: $response"
            ))
        } catch (e: Exception) {
            val message = when {
                e.message?.contains("401") == true -> "Authentication failed. Please check your API key."
                e.message?.contains("429") == true -> "Rate limited. Please try again later."
                e.message?.contains("timeout") == true -> "Connection timed out. Please try again."
                else -> "Failed to connect: ${e.message?.take(200)}"
            }
            ResponseEntity.ok(TestResult(
                success = false,
                message = message
            ))
        }
    }
}

data class UpdateSettingsRequest(
    val gitlabUrl: String? = null,
    val gitlabToken: String? = null,
    val openaiApiKey: String? = null,
    val openaiChatModel: String? = null,
    val openaiEditModel: String? = null,
    val openaiEmbeddingModel: String? = null,
    val mailHost: String? = null,
    val mailPort: Int? = null,
    val mailUsername: String? = null,
    val mailPassword: String? = null,
    val mailStartTls: Boolean? = null,
    val mailFromAddress: String? = null,
    val mailFromName: String? = null,
    val pdfRenderUrl: String? = null,
    val pdfApiKey: String? = null,
    val slackBotToken: String? = null,
    val slackSigningSecret: String? = null,
    val slackClientId: String? = null,
    val slackClientSecret: String? = null
)

data class SlackManifestDto(
    val manifest: String,
    val requestUrl: String
)

data class TestSlackRequest(
    val token: String? = null
)

data class TestEmailRequest(
    val to: String
)

data class TestGitlabRequest(
    val url: String? = null,
    val token: String? = null
)

data class TestOpenaiRequest(
    val apiKey: String? = null,
    val model: String? = null
)

data class TestResult(
    val success: Boolean,
    val message: String
)

fun isGpt5Model(model: String): Boolean {
    return model.startsWith("gpt-5")
}
