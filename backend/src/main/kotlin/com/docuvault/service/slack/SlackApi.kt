package com.docuvault.service.slack

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import org.springframework.stereotype.Component
import java.net.URI
import java.net.URLEncoder
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.nio.charset.StandardCharsets
import java.time.Duration

/** The few Slack Web API calls the link previews need, each with the bot token. */
@Component
class SlackApi(private val objectMapper: ObjectMapper) {
    private val http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build()

    /**
     * Slack answers HTTP 200 with `{"ok": false, "error": "…"}` when a call fails.
     * [token] is null for the calls that authenticate with the app's client secret instead.
     */
    fun call(token: String?, method: String, params: Map<String, String> = emptyMap()): JsonNode {
        val form = params.entries.joinToString("&") { (key, value) -> "${encode(key)}=${encode(value)}" }
        val builder = HttpRequest.newBuilder(URI.create("$BASE_URL/$method"))
            .timeout(Duration.ofSeconds(20))
            .header("Content-Type", "application/x-www-form-urlencoded; charset=utf-8")
            .POST(HttpRequest.BodyPublishers.ofString(form))
        token?.let { builder.header("Authorization", "Bearer $it") }
        val request = builder.build()
        val response = http.send(request, HttpResponse.BodyHandlers.ofString())
        if (response.statusCode() != 200) {
            return objectMapper.createObjectNode().put("ok", false).put("error", "http_${response.statusCode()}")
        }
        return objectMapper.readTree(response.body())
    }

    /**
     * Uploads an image without sharing it to any channel, so it stays private to the app,
     * and returns its file id for a `slack_file` image block. Null when Slack refuses it.
     */
    fun uploadImage(token: String, filename: String, bytes: ByteArray): String? {
        val ticket = call(token, "files.getUploadURLExternal", mapOf("filename" to filename, "length" to bytes.size.toString()))
        if (!ticket.isOk()) return null
        val uploadUrl = ticket.path("upload_url").textValue() ?: return null
        val fileId = ticket.path("file_id").textValue() ?: return null

        val upload = HttpRequest.newBuilder(URI.create(uploadUrl))
            .timeout(Duration.ofSeconds(30))
            .header("Content-Type", "application/octet-stream")
            .POST(HttpRequest.BodyPublishers.ofByteArray(bytes))
            .build()
        if (http.send(upload, HttpResponse.BodyHandlers.discarding()).statusCode() != 200) return null

        val files = objectMapper.writeValueAsString(listOf(mapOf("id" to fileId, "title" to filename)))
        return fileId.takeIf { call(token, "files.completeUploadExternal", mapOf("files" to files)).isOk() }
    }

    private fun encode(value: String) = URLEncoder.encode(value, StandardCharsets.UTF_8)

    companion object {
        private const val BASE_URL = "https://slack.com/api"
    }
}

internal fun JsonNode.isOk(): Boolean = path("ok").asBoolean(false)

internal fun JsonNode.slackError(): String = path("error").asText("unknown_error")
