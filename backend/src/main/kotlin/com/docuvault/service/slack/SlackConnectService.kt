package com.docuvault.service.slack

import com.docuvault.domain.user.SlackIdentity
import com.docuvault.infrastructure.repository.SlackIdentityRepository
import com.docuvault.service.SettingsService
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.util.UriComponentsBuilder
import java.util.UUID

/**
 * Links a user's Slack account to their account here with Sign in with Slack (OpenID
 * Connect). Slack confirms who the person is in Slack; the session confirms who they
 * are here. Link previews then go by that link instead of by email.
 */
@Service
class SlackConnectService(
    private val settingsService: SettingsService,
    private val slackApi: SlackApi,
    private val identities: SlackIdentityRepository,
    @Value("\${app.public-url}") private val publicUrl: String
) {
    private val log = LoggerFactory.getLogger(javaClass)

    data class Connection(val available: Boolean, val connected: Boolean, val slackName: String?)

    /** Connecting needs the app's client credentials besides the bot token. */
    fun isAvailable(): Boolean =
        settingsService.getSlackBotToken().isNotBlank() &&
            settingsService.getSlackClientId().isNotBlank() &&
            settingsService.getSlackClientSecret().isNotBlank()

    fun connection(userId: UUID): Connection {
        val identity = identities.findByUserId(userId).firstOrNull()
        return Connection(isAvailable(), identity != null, identity?.slackName)
    }

    fun authorizeUrl(state: String): String =
        UriComponentsBuilder.fromUriString("https://slack.com/openid/connect/authorize")
            .queryParam("response_type", "code")
            .queryParam("scope", "openid profile")
            .queryParam("client_id", settingsService.getSlackClientId())
            .queryParam("state", state)
            .queryParam("redirect_uri", SlackAppManifest.connectCallbackUrl(publicUrl))
            .encode()
            .build()
            .toUriString()

    /** Exchanges Slack's code and stores the link; false when Slack does not confirm it. */
    @Transactional
    fun complete(userId: UUID, code: String): Boolean {
        val token = slackApi.call(
            null, "openid.connect.token",
            mapOf(
                "client_id" to settingsService.getSlackClientId(),
                "client_secret" to settingsService.getSlackClientSecret(),
                "code" to code,
                "redirect_uri" to SlackAppManifest.connectCallbackUrl(publicUrl)
            )
        )
        val accessToken = token.path("access_token").textValue()
        if (!token.isOk() || accessToken == null) {
            log.warn("Sign in with Slack: token exchange failed: {}", token.slackError())
            return false
        }

        val info = slackApi.call(accessToken, "openid.connect.userInfo")
        val slackUserId = info.path("https://slack.com/user_id").textValue()
        val slackTeamId = info.path("https://slack.com/team_id").textValue()
        if (!info.isOk() || slackUserId == null || slackTeamId == null) {
            log.warn("Sign in with Slack: userInfo failed: {}", info.slackError())
            return false
        }

        // One Slack account per user, and one user per Slack account: a new link replaces both.
        identities.deleteConflicting(userId, slackTeamId, slackUserId)
        identities.flush()
        identities.save(
            SlackIdentity(
                userId = userId,
                slackTeamId = slackTeamId,
                slackUserId = slackUserId,
                slackName = info.path("name").textValue()?.take(255)
            )
        )
        return true
    }

    @Transactional
    fun disconnect(userId: UUID) = identities.deleteByUser(userId)

    /** Where Slack sends a poster it could not match, to connect their account. */
    fun connectPageUrl(): String = "${publicUrl.trimEnd('/')}/account?slack=connect#slack"
}
