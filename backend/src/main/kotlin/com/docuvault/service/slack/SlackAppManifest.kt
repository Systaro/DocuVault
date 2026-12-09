package com.docuvault.service.slack

import java.net.URI

/**
 * The manifest an admin pastes into "Create an app → From a manifest" on api.slack.com.
 * Each install creates its own Slack app, so the domain, the request URL and the name
 * come from this install.
 */
object SlackAppManifest {
    const val EVENTS_PATH = "/api/integrations/slack/events"
    const val CONNECT_CALLBACK_PATH = "/api/integrations/slack/connect/callback"

    val BOT_SCOPES = listOf("links:read", "links:write", "users:read", "users:read.email", "files:write")

    fun requestUrl(publicUrl: String) = publicUrl.trimEnd('/') + EVENTS_PATH

    fun connectCallbackUrl(publicUrl: String) = publicUrl.trimEnd('/') + CONNECT_CALLBACK_PATH

    fun build(publicUrl: String, appName: String): Map<String, Any> {
        val name = appName.take(35)
        return mapOf(
            "display_information" to mapOf(
                "name" to name,
                "description" to "Previews of $name links".take(140)
            ),
            "features" to mapOf(
                "bot_user" to mapOf("display_name" to name, "always_online" to false),
                "unfurl_domains" to listOf(URI(publicUrl).host)
            ),
            "oauth_config" to mapOf(
                // Sign in with Slack returns here; its openid scopes are asked for in that flow,
                // never together with the bot scopes of the install.
                "redirect_urls" to listOf(connectCallbackUrl(publicUrl)),
                "scopes" to mapOf("bot" to BOT_SCOPES)
            ),
            "settings" to mapOf(
                "event_subscriptions" to mapOf(
                    "request_url" to requestUrl(publicUrl),
                    "bot_events" to listOf("link_shared")
                ),
                "org_deploy_enabled" to false,
                "socket_mode_enabled" to false,
                "token_rotation_enabled" to false
            )
        )
    }
}
