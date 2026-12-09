package com.docuvault.service.mcp

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.NullNode
import com.fasterxml.jackson.databind.node.ObjectNode
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Service

/**
 * JSON-RPC dispatch for the MCP endpoint. Stateless Streamable HTTP: every
 * request is one POST with one JSON answer, no session id, no server-sent
 * events. A pure tool server needs nothing more, and the client SDKs treat such
 * a server as stateless.
 */
@Service
class McpService(
    private val toolService: McpToolService,
    private val objectMapper: ObjectMapper,
    @Value("\${app.public-url}") publicUrl: String
) {
    companion object {
        /** Newest first; the requested version is echoed when we support it. */
        val SUPPORTED_PROTOCOL_VERSIONS = listOf("2025-06-18", "2025-03-26", "2024-11-05")
        const val SERVER_NAME = "docuvault"
        const val SERVER_VERSION = "2.0.0"
    }

    private val baseUrl = publicUrl.trimEnd('/')

    /** Rules no schema can express; the model reads them once per session. */
    private val instructions = """
        DocuVault is a Git-backed documentation platform. Spaces are Git repositories, documents are files inside them (Markdown, HTML, CSS, JS, JSON, YAML, ...).
        - Space arguments accept the space ID, its full path (e.g. "team/handbook") or its name; list_spaces shows all three.
        - Results already contain the ready-made link to each document (the "URL:" line, or "url" in an upload result). Quote it exactly as given and never build or retype one. Its form is $baseUrl/spaces/<space full path>/doc?path=<document path>: the document path is a query parameter, never a URL segment, and its slashes are encoded as %2F, e.g. $baseUrl/spaces/team/handbook/doc?path=guides%2Fsetup.md.
        - create_document and update_document write to the space's working copy. Only auto_commit=true (with a commit_message) commits and pushes to Git; without it the change is visible in DocuVault but not in the repository.
        - Pushed to a space's repository from outside DocuVault? Call sync_space so it shows up now; otherwise the scheduled sync picks it up within the space's sync interval.
        - Call read_document before edit_document or insert_in_document and pass its contentHash; the edit is rejected if the document changed in between.
        - Document content moves inline for text. For binary files (images, PDF, Office) and for large files use upload_file / download_file: they return a one-time URL and a curl command you run in the shell, so the bytes never pass through the conversation.
        - Links to a document unfurl in Slack (share links also in Teams and the like) with the image an HTML document names in <meta property="og:image" content="...">. When you create or replace an HTML document, give it one: screenshot the rendered page in a headless browser (1200x630 for a screen layout, the first page for an A4 layout, after entrance animations finish), save it as a JPEG under 150 KB, upload it with upload_file next to the document (e.g. report.preview.jpg) and put that relative path in the tag. Prefer the file to a base64 data: URI, which every later read of the document would carry along. Without the tag the first PNG, JPEG, GIF or WebP image is used; SVG never shows.
        - Every call runs as the signed-in user with that user's permissions. Deleting documents is not offered here; use the web UI.
    """.trimIndent()

    /** The response for a single message or a batch; null when nothing needs an answer (notifications). */
    fun handle(payload: JsonNode, ctx: McpContext): JsonNode? {
        if (payload.isArray) {
            val responses = payload.mapNotNull { handleMessage(it, ctx) }
            return if (responses.isEmpty()) null else objectMapper.createArrayNode().apply { addAll(responses) }
        }
        return handleMessage(payload, ctx)
    }

    fun parseError(): String =
        objectMapper.writeValueAsString(errorResponse(NullNode.instance, -32700, "Parse error: the request body is not valid JSON"))

    private fun handleMessage(message: JsonNode, ctx: McpContext): ObjectNode? {
        if (!message.isObject) return errorResponse(NullNode.instance, -32600, "Invalid request")
        val id = message.get("id")
        val method = message.get("method")?.takeIf { it.isTextual }?.asText()
        // No id: a notification (notifications/initialized, ...) or a client response. Neither gets an answer.
        if (id == null || id.isNull) return null
        if (method == null) return errorResponse(id, -32600, "Invalid request: method is required")
        val params = message.get("params")?.takeIf { it.isObject } as ObjectNode? ?: objectMapper.createObjectNode()

        return try {
            when (method) {
                "initialize" -> resultResponse(id, initialize(params))
                "ping" -> resultResponse(id, objectMapper.createObjectNode())
                "tools/list" -> resultResponse(
                    id,
                    objectMapper.createObjectNode().set("tools", objectMapper.valueToTree<JsonNode>(toolService.listTools(ctx)))
                )
                "tools/call" -> {
                    val name = params.get("name")?.takeIf { it.isTextual }?.asText()
                        ?: throw McpInvalidParamsException("tools/call requires a tool name")
                    val arguments = params.get("arguments")?.takeIf { it.isObject } as ObjectNode? ?: objectMapper.createObjectNode()
                    resultResponse(id, objectMapper.valueToTree(toolService.callTool(ctx, name, arguments)))
                }
                else -> errorResponse(id, -32601, "Method not found: $method")
            }
        } catch (e: McpInvalidParamsException) {
            errorResponse(id, -32602, e.message ?: "Invalid params")
        }
    }

    private fun initialize(params: ObjectNode): ObjectNode {
        val requested = params.get("protocolVersion")?.takeIf { it.isTextual }?.asText()
        val version = if (requested != null && requested in SUPPORTED_PROTOCOL_VERSIONS) requested else SUPPORTED_PROTOCOL_VERSIONS.first()
        return objectMapper.createObjectNode().apply {
            put("protocolVersion", version)
            set<ObjectNode>("capabilities", objectMapper.createObjectNode().set("tools", objectMapper.createObjectNode()))
            set<ObjectNode>("serverInfo", objectMapper.createObjectNode().put("name", SERVER_NAME).put("version", SERVER_VERSION))
            put("instructions", instructions)
        }
    }

    private fun resultResponse(id: JsonNode, result: JsonNode): ObjectNode =
        objectMapper.createObjectNode().apply {
            put("jsonrpc", "2.0")
            set<JsonNode>("id", id)
            set<JsonNode>("result", result)
        }

    private fun errorResponse(id: JsonNode, code: Int, message: String): ObjectNode =
        objectMapper.createObjectNode().apply {
            put("jsonrpc", "2.0")
            set<JsonNode>("id", id)
            set<ObjectNode>("error", objectMapper.createObjectNode().put("code", code).put("message", message))
        }
}
