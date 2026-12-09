package com.docuvault.api.integrations

import com.docuvault.service.SettingsService
import com.docuvault.service.slack.SlackSignature
import com.docuvault.service.slack.SlackUnfurlService
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

/**
 * Slack's Events API endpoint. It has no session: a request counts only when it carries
 * Slack's signature made with the app's signing secret (see [SlackSignature]).
 */
@RestController
@RequestMapping("/integrations/slack")
class SlackEventsController(
    private val settingsService: SettingsService,
    private val slackUnfurlService: SlackUnfurlService,
    private val objectMapper: ObjectMapper
) {
    @PostMapping("/events")
    fun events(
        @RequestBody body: ByteArray,
        @RequestHeader("X-Slack-Request-Timestamp", required = false) timestamp: String?,
        @RequestHeader("X-Slack-Signature", required = false) signature: String?
    ): ResponseEntity<Any> {
        val envelope = try {
            objectMapper.readTree(body)
        } catch (_: Exception) {
            null
        } ?: return ResponseEntity.badRequest().build()
        val type = envelope.path("type").asText()

        val secret = settingsService.getSlackSigningSecret()
        if (secret.isBlank()) {
            // Slack checks the request URL the moment the app is created, before anyone could
            // enter its signing secret here. Echoing the challenge reveals nothing.
            return if (type == "url_verification") challenge(envelope) else ResponseEntity.notFound().build()
        }
        if (!SlackSignature.isValid(secret, timestamp, body, signature)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()
        }

        if (type == "url_verification") return challenge(envelope)
        if (type == "event_callback" && envelope.path("event").path("type").asText() == "link_shared") {
            slackUnfurlService.handleLinkSharedAsync(envelope)
        }
        return ResponseEntity.ok().build()
    }

    private fun challenge(envelope: JsonNode): ResponseEntity<Any> =
        ResponseEntity.ok()
            .contentType(MediaType.APPLICATION_JSON)
            .body(mapOf("challenge" to envelope.path("challenge").asText()))
}
