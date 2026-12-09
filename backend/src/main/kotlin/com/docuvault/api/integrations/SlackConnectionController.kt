package com.docuvault.api.integrations

import com.docuvault.infrastructure.repository.UserRepository
import com.docuvault.service.slack.SlackConnectService
import jakarta.servlet.http.HttpSession
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.core.userdetails.UserDetails
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * A signed-in user connects their Slack account: [connect] sends the browser to Sign in
 * with Slack, [callback] receives it back. The state that ties the two together lives in
 * the user's session, so a callback started by someone else is refused.
 */
@RestController
@RequestMapping("/integrations/slack")
class SlackConnectionController(
    private val slackConnectService: SlackConnectService,
    private val userRepository: UserRepository
) {
    @GetMapping("/connection")
    fun connection(@AuthenticationPrincipal principal: UserDetails): ResponseEntity<SlackConnectService.Connection> {
        val user = userRepository.findByEmail(principal.username) ?: return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()
        return ResponseEntity.ok(slackConnectService.connection(user.id!!))
    }

    @DeleteMapping("/connection")
    fun disconnect(@AuthenticationPrincipal principal: UserDetails): ResponseEntity<Void> {
        val user = userRepository.findByEmail(principal.username) ?: return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()
        slackConnectService.disconnect(user.id!!)
        return ResponseEntity.noContent().build()
    }

    @GetMapping("/connect")
    fun connect(session: HttpSession): ResponseEntity<Void> {
        if (!slackConnectService.isAvailable()) return backToAccount("unavailable")
        val state = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also { SecureRandom().nextBytes(it) })
        session.setAttribute(STATE_ATTRIBUTE, state)
        return ResponseEntity.status(HttpStatus.FOUND)
            .header(HttpHeaders.LOCATION, slackConnectService.authorizeUrl(state))
            .build()
    }

    @GetMapping("/connect/callback")
    fun callback(
        @RequestParam(required = false) code: String?,
        @RequestParam(required = false) state: String?,
        @AuthenticationPrincipal principal: UserDetails,
        session: HttpSession
    ): ResponseEntity<Void> {
        val expected = session.getAttribute(STATE_ATTRIBUTE) as String?
        session.removeAttribute(STATE_ATTRIBUTE)
        val user = userRepository.findByEmail(principal.username)

        val stateMatches = expected != null && state != null &&
            MessageDigest.isEqual(expected.toByteArray(), state.toByteArray())
        val connected = user != null && code != null && stateMatches && slackConnectService.complete(user.id!!, code)
        return backToAccount(if (connected) "connected" else "failed")
    }

    private fun backToAccount(status: String): ResponseEntity<Void> =
        ResponseEntity.status(HttpStatus.FOUND)
            .header(HttpHeaders.LOCATION, "/account?slack=$status#slack")
            .build()

    companion object {
        const val STATE_ATTRIBUTE = "slackConnectState"
    }
}
