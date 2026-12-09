package com.docuvault.service.slack

import java.net.URI
import java.net.URISyntaxException
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

/** What a link to this install points at, read from the URL the way the web app's router reads it. */
sealed interface LinkTarget {
    data class Document(val spacePath: List<String>, val filePath: String) : LinkTarget
    data class SpaceHome(val spacePath: List<String>) : LinkTarget
    data class Share(val token: String) : LinkTarget
}

object SlackLinks {
    /** Pages below a space (`/spaces/team/tasks`) that the router matches before a child slug. */
    private val SPACE_PAGES = setOf("settings", "chat", "inbox", "tasks")
    private val SHARE_TOKEN = Regex("[a-f0-9]+")

    fun parse(url: String, publicUrl: String): LinkTarget? = try {
        parseOrNull(url, publicUrl)
    } catch (_: IllegalArgumentException) {
        null // a malformed %-escape
    }

    private fun parseOrNull(url: String, publicUrl: String): LinkTarget? {
        val uri = uriOrNull(url) ?: return null
        val base = uriOrNull(publicUrl) ?: return null
        if (uri.host == null || !uri.host.equals(base.host, ignoreCase = true)) return null

        val basePath = base.rawPath.orEmpty().trimEnd('/')
        val rawPath = uri.rawPath.orEmpty()
        if (basePath.isNotEmpty() && !rawPath.startsWith("$basePath/")) return null
        val segments = rawPath.removePrefix(basePath).split('/').filter { it.isNotEmpty() }.map(::decodeSegment)

        return when (segments.firstOrNull()) {
            "share" -> segments.getOrNull(1)?.takeIf { SHARE_TOKEN.matches(it) }?.let { LinkTarget.Share(it) }
            "spaces" -> spaceTarget(segments.drop(1), uri.rawQuery)
            else -> null
        }
    }

    private fun spaceTarget(rest: List<String>, rawQuery: String?): LinkTarget? {
        if (rest.isEmpty()) return null
        if (rest.size >= 2 && rest.last() == "doc") {
            val path = queryParam(rawQuery, "path")?.trim('/')?.takeIf { it.isNotEmpty() } ?: return null
            return LinkTarget.Document(rest.dropLast(1), path)
        }
        if (rest.size >= 2 && rest.last() in SPACE_PAGES) return LinkTarget.SpaceHome(rest.dropLast(1))
        return LinkTarget.SpaceHome(rest)
    }

    private fun queryParam(rawQuery: String?, name: String): String? =
        rawQuery?.split('&')
            ?.map { it.split('=', limit = 2) }
            ?.firstOrNull { decode(it[0]) == name }
            ?.getOrNull(1)
            ?.let(::decode)

    private fun decode(value: String): String = URLDecoder.decode(value, StandardCharsets.UTF_8)

    /** In a path a `+` is a plus sign, not a space. */
    private fun decodeSegment(value: String): String = decode(value.replace("+", "%2B"))

    private fun uriOrNull(value: String): URI? = try {
        URI(value)
    } catch (_: URISyntaxException) {
        null
    }
}
