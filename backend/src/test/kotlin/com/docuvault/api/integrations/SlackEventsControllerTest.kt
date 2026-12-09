package com.docuvault.api.integrations

import com.docuvault.service.SettingsService
import com.docuvault.service.slack.SlackSignature
import com.docuvault.service.slack.SlackUnfurlService
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails
import org.mockito.Mockito.verifyNoInteractions
import org.mockito.Mockito.`when`
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import java.time.Instant

class SlackEventsControllerTest {
    private val secret = "test-signing-secret"
    private val settings = mock(SettingsService::class.java)
    private val unfurls = mock(SlackUnfurlService::class.java)
    private val mockMvc = MockMvcBuilders
        .standaloneSetup(SlackEventsController(settings, unfurls, ObjectMapper()))
        .build()

    private val linkShared = """{"type":"event_callback","event":{"type":"link_shared","user":"U1","links":[{"url":"https://docs.example.com/share/ab12"}]}}"""

    private fun send(body: String, timestamp: String = Instant.now().epochSecond.toString(), signature: String? = null) =
        mockMvc.perform(
            post("/integrations/slack/events")
                .contentType(MediaType.APPLICATION_JSON)
                .content(body)
                .header("X-Slack-Request-Timestamp", timestamp)
                .header("X-Slack-Signature", signature ?: SlackSignature.sign(secret, timestamp, body.toByteArray()))
        )

    @Test
    fun `the request URL check is answered before the signing secret is entered`() {
        `when`(settings.getSlackSigningSecret()).thenReturn("")
        send("""{"type":"url_verification","challenge":"abc123"}""", signature = "v0=whatever")
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.challenge").value("abc123"))
        send(linkShared, signature = "v0=whatever").andExpect(status().isNotFound)
        verifyNoInteractions(unfurls)
    }

    @Test
    fun `a signed link_shared event is handed on`() {
        `when`(settings.getSlackSigningSecret()).thenReturn(secret)
        send(linkShared).andExpect(status().isOk)

        val call = mockingDetails(unfurls).invocations.single { it.method.name == "handleLinkSharedAsync" }
        assertEquals("U1", (call.arguments[0] as JsonNode).path("event").path("user").asText())
    }

    @Test
    fun `a wrong or stale signature is refused`() {
        `when`(settings.getSlackSigningSecret()).thenReturn(secret)
        send(linkShared, signature = SlackSignature.sign("another-secret", Instant.now().epochSecond.toString(), linkShared.toByteArray()))
            .andExpect(status().isUnauthorized)
        val stale = (Instant.now().epochSecond - 600).toString()
        send(linkShared, timestamp = stale, signature = SlackSignature.sign(secret, stale, linkShared.toByteArray()))
            .andExpect(status().isUnauthorized)
        verifyNoInteractions(unfurls)
    }

    @Test
    fun `the signature covers the exact bytes`() {
        val now = Instant.now().epochSecond
        val signed = SlackSignature.sign(secret, now.toString(), "{\"a\":1}".toByteArray())
        assertTrue(SlackSignature.isValid(secret, now.toString(), "{\"a\":1}".toByteArray(), signed, now))
        assertFalse(SlackSignature.isValid(secret, now.toString(), "{\"a\":2}".toByteArray(), signed, now))
        assertFalse(SlackSignature.isValid(secret, null, "{\"a\":1}".toByteArray(), signed, now))
    }
}
