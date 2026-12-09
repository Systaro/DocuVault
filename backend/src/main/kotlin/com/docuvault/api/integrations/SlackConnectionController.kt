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
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.util.UriComponentsBuilder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * A signed-in user connects their Slack account: [connect] sends the browser to Sign in
 * with Slack, [callback] receives it back and hands Slack's code to the account page, which
 * finishes with [complete]. The state that ties the steps together lives in the user's
 * session, so a code obtained by someone else is refused.
 *
 * The callback itself runs without a session: the session cookie is SameSite=Strict, and a
 * browser does not send it on the redirect coming from slack.com. The account page's own
 * request to [complete] is same-site and carries it.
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
        @RequestParam(required = false) state: String?
    ): ResponseEntity<Void> {
        if (code.isNullOrBlank() || state.isNullOrBlank()) return backToAccount("failed")
        val location = UriComponentsBuilder.fromPath("/account")
            .queryParam("slack", "finish")
            .queryParam("code", code)
            .queryParam("state", state)
            .fragment("slack")
            .encode()
            .build()
            .toUriString()
        return ResponseEntity.status(HttpStatus.FOUND).header(HttpHeaders.LOCATION, location).build()
    }

    @PostMapping("/connect/complete")
    fun complete(
        @RequestBody request: CompleteSlackConnectRequest,
        @AuthenticationPrincipal principal: UserDetails,
        session: HttpSession
    ): ResponseEntity<Map<String, Boolean>> {
        val expected = session.getAttribute(STATE_ATTRIBUTE) as String?
        session.removeAttribute(STATE_ATTRIBUTE)
        val user = userRepository.findByEmail(principal.username)
            ?: return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build()

        val stateMatches = expected != null && MessageDigest.isEqual(expected.toByteArray(), request.state.toByteArray())
        val connected = stateMatches && slackConnectService.complete(user.id!!, request.code)
        return ResponseEntity.ok(mapOf("connected" to connected))
    }

    private fun backToAccount(status: String): ResponseEntity<Void> =
        ResponseEntity.status(HttpStatus.FOUND)
            .header(HttpHeaders.LOCATION, "/account?slack=$status#slack")
            .build()

    companion object {
        const val STATE_ATTRIBUTE = "slackConnectState"
    }
}

data class CompleteSlackConnectRequest(val code: String, val state: String)
