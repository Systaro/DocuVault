package com.docuvault.service.slack

import com.docuvault.domain.user.SlackIdentity
import com.docuvault.infrastructure.repository.SlackIdentityRepository
import com.docuvault.service.SettingsService
import com.fasterxml.jackson.databind.ObjectMapper
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails
import org.mockito.Mockito.`when`
import org.mockito.stubbing.Answer
import java.util.UUID

class SlackConnectServiceTest {
    private val json = ObjectMapper()
    private val settings = mock(SettingsService::class.java)
    private val identities = mock(SlackIdentityRepository::class.java)
    private val calls = mutableListOf<Triple<String?, String, Map<*, *>>>()
    private var tokenAnswer = """{"ok":true,"access_token":"xoxp-user"}"""

    private val slack = mock(SlackApi::class.java, Answer { inv ->
        val method = inv.arguments[1] as String
        calls += Triple(inv.arguments[0] as String?, method, inv.arguments[2] as Map<*, *>)
        json.readTree(
            when (method) {
                "openid.connect.token" -> tokenAnswer
                "openid.connect.userInfo" -> """{"ok":true,"https://slack.com/user_id":"U42","https://slack.com/team_id":"T1","name":"Alice Liddell"}"""
                else -> """{"ok":false}"""
            }
        )
    })

    private val service = SlackConnectService(settings, slack, identities, "https://docs.example.com")
    private val userId = UUID.randomUUID()

    @BeforeEach
    fun setUp() {
        `when`(settings.getSlackBotToken()).thenReturn("xoxb-test")
        `when`(settings.getSlackClientId()).thenReturn("123.456")
        `when`(settings.getSlackClientSecret()).thenReturn("client-secret")
    }

    private fun saved() = mockingDetails(identities).invocations.filter { it.method.name == "save" }.map { it.arguments[0] as SlackIdentity }

    @Test
    fun `Slack's confirmed user is linked to the signed-in account`() {
        assertTrue(service.complete(userId, "code-1"))

        val exchange = calls.first { it.second == "openid.connect.token" }
        assertEquals(null, exchange.first)
        assertEquals("code-1", exchange.third["code"])
        assertEquals("https://docs.example.com/api/integrations/slack/connect/callback", exchange.third["redirect_uri"])
        assertEquals("xoxp-user", calls.first { it.second == "openid.connect.userInfo" }.first)

        val identity = saved().single()
        assertEquals(userId, identity.userId)
        assertEquals("T1", identity.slackTeamId)
        assertEquals("U42", identity.slackUserId)
        assertEquals("Alice Liddell", identity.slackName)
    }

    @Test
    fun `nothing is linked when Slack refuses the code`() {
        tokenAnswer = """{"ok":false,"error":"invalid_code"}"""
        assertFalse(service.complete(userId, "stale"))
        assertTrue(saved().isEmpty())
    }

    @Test
    fun `the sign-in link asks for openid only and returns to this install`() {
        val url = service.authorizeUrl("st4te")
        assertTrue(url.startsWith("https://slack.com/openid/connect/authorize?"))
        assertTrue(url.contains("scope=openid%20profile"))
        assertTrue(url.contains("client_id=123.456"))
        assertTrue(url.contains("state=st4te"))
        assertTrue(url.contains("redirect_uri=https://docs.example.com/api/integrations/slack/connect/callback"))
    }
}
