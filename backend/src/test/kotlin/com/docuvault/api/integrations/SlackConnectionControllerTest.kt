package com.docuvault.api.integrations

import com.docuvault.domain.user.User
import com.docuvault.domain.user.UserRole
import com.docuvault.infrastructure.repository.UserRepository
import com.docuvault.service.slack.SlackConnectService
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.mock
import org.mockito.Mockito.mockingDetails
import org.mockito.Mockito.`when`
import org.springframework.mock.web.MockHttpSession
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.core.userdetails.User as SpringUser
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.header
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import java.util.UUID

class SlackConnectionControllerTest {
    private val alice = User(id = UUID.randomUUID(), email = "alice@example.com", passwordHash = "x", name = "Alice", role = UserRole.EDITOR)
    private val connect = mock(SlackConnectService::class.java)
    private val users = mock(UserRepository::class.java)
    private val mockMvc = MockMvcBuilders
        .standaloneSetup(SlackConnectionController(connect, users))
        .setCustomArgumentResolvers(AuthenticationPrincipalArgumentResolver())
        .build()

    @BeforeEach
    fun signIn() {
        val principal = SpringUser.withUsername(alice.email).password("x").roles("EDITOR").build()
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken(principal, null, principal.authorities)
        `when`(users.findByEmail(alice.email)).thenReturn(alice)
    }

    @AfterEach
    fun signOut() = SecurityContextHolder.clearContext()

    private fun completeCalls() = mockingDetails(connect).invocations.filter { it.method.name == "complete" }

    @Test
    fun `connecting sends the browser to Slack with a state kept in the session`() {
        `when`(connect.isAvailable()).thenReturn(true)
        `when`(connect.authorizeUrl(org.mockito.ArgumentMatchers.anyString())).thenReturn("https://slack.com/openid/connect/authorize?x")
        val session = MockHttpSession()

        mockMvc.perform(get("/integrations/slack/connect").session(session))
            .andExpect(status().isFound)
            .andExpect(header().string("Location", "https://slack.com/openid/connect/authorize?x"))

        val state = session.getAttribute(SlackConnectionController.STATE_ATTRIBUTE) as String
        assertTrue(state.length >= 40)
    }

    @Test
    fun `the callback needs no session and hands Slack's code to the account page`() {
        SecurityContextHolder.clearContext()
        mockMvc.perform(get("/integrations/slack/connect/callback").param("code", "123.456.abc").param("state", "st-1"))
            .andExpect(status().isFound)
            .andExpect(header().string("Location", "/account?slack=finish&code=123.456.abc&state=st-1#slack"))
        mockMvc.perform(get("/integrations/slack/connect/callback").param("error", "access_denied"))
            .andExpect(header().string("Location", "/account?slack=failed#slack"))
        assertTrue(completeCalls().isEmpty())
    }

    @Test
    fun `completing links the account only with the state of this session`() {
        val session = MockHttpSession().apply { setAttribute(SlackConnectionController.STATE_ATTRIBUTE, "state-1") }
        mockMvc.perform(
            post("/integrations/slack/connect/complete").session(session)
                .contentType(MediaType.APPLICATION_JSON).content("""{"code":"c","state":"forged"}""")
        ).andExpect(status().isOk).andExpect(jsonPath("$.connected").value(false))
        assertTrue(completeCalls().isEmpty())
        assertNull(session.getAttribute(SlackConnectionController.STATE_ATTRIBUTE))

        `when`(connect.complete(alice.id!!, "c")).thenReturn(true)
        session.setAttribute(SlackConnectionController.STATE_ATTRIBUTE, "state-2")
        mockMvc.perform(
            post("/integrations/slack/connect/complete").session(session)
                .contentType(MediaType.APPLICATION_JSON).content("""{"code":"c","state":"state-2"}""")
        ).andExpect(jsonPath("$.connected").value(true))
        assertEquals(1, completeCalls().size)
    }

    @Test
    fun `without the app's client credentials the account page says so`() {
        mockMvc.perform(get("/integrations/slack/connect").session(MockHttpSession()))
            .andExpect(header().string("Location", "/account?slack=unavailable#slack"))
    }
}
