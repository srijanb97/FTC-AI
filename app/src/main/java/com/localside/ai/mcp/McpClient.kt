package com.localside.ai.mcp

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Streamable HTTP JSON-RPC 2.0 MCP Client (spec 2025-03-26).
 * Handles initialize handshake, Mcp-Session-Id tracking, tools/list discovery,
 * tools/call execution, and both JSON and SSE (text/event-stream) server responses.
 */
class McpClient {
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val requestId = AtomicInteger(1)
    private val sessionIds = ConcurrentHashMap<String, String>()

    suspend fun initializeAndListTools(server: McpServerConfig): Result<List<McpToolDefinition>> =
        withContext(Dispatchers.IO) {
            runCatching {
                ensureInitialized(server, forceReinit = true)
                val listRes = sendRpc(
                    server = server,
                    method = "tools/list",
                    params = JsonObject(),
                    expectResponse = true
                ) ?: throw IllegalStateException("MCP server returned an empty tools/list response.")

                listRes.getAsJsonObject("error")?.let { err ->
                    val msg = err.get("message")?.asString ?: err.toString()
                    throw IllegalStateException("MCP error: $msg")
                }

                val toolsArr = listRes.getAsJsonObject("result")?.getAsJsonArray("tools")
                    ?: throw IllegalStateException("Server did not return a tools list.")

                buildList {
                    for (elem in toolsArr) {
                        if (!elem.isJsonObject) continue
                        val obj = elem.asJsonObject
                        val name = obj.get("name")?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()
                        if (name.isEmpty()) continue
                        val desc = obj.get("description")?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()
                        val schemaObj = obj.get("inputSchema")?.takeIf { it.isJsonObject }?.asJsonObject
                        add(
                            McpToolDefinition(
                                name = name,
                                description = desc,
                                inputSchemaJson = schemaObj?.toString()
                                    ?: """{"type":"object","properties":{}}"""
                            )
                        )
                    }
                }
            }
        }

    fun callToolBlocking(
        server: McpServerConfig,
        toolName: String,
        argumentsJson: String
    ): Result<String> {
        return runCatching {
            if (!sessionIds.containsKey(server.id)) {
                ensureInitialized(server, forceReinit = false)
            }
            val parsedArgs = runCatching {
                val elem = JsonParser.parseString(argumentsJson.ifBlank { "{}" })
                if (elem.isJsonObject) elem.asJsonObject else JsonObject()
            }.getOrDefault(JsonObject())

            val params = JsonObject().apply {
                addProperty("name", toolName)
                add("arguments", parsedArgs)
            }

            val response = try {
                sendRpc(server, method = "tools/call", params = params, expectResponse = true)
            } catch (e: SessionExpiredException) {
                ensureInitialized(server, forceReinit = true)
                sendRpc(server, method = "tools/call", params = params, expectResponse = true)
            } ?: throw IllegalStateException("Empty response from MCP tool '$toolName'.")

            response.getAsJsonObject("error")?.let { err ->
                val msg = err.get("message")?.asString ?: err.toString()
                throw IllegalStateException("MCP tool error: $msg")
            }

            val resultObj = response.getAsJsonObject("result")
                ?: throw IllegalStateException("Missing result from MCP tool '$toolName'.")
            McpSchemaAdapter.extractToolCallResultText(resultObj, maxChars = MAX_TOOL_OUTPUT_CHARS)
        }
    }

    private fun ensureInitialized(server: McpServerConfig, forceReinit: Boolean) {
        if (forceReinit) {
            sessionIds.remove(server.id)
        }
        val initParams = JsonObject().apply {
            addProperty("protocolVersion", PROTOCOL_VERSION)
            add("capabilities", JsonObject())
            add(
                "clientInfo",
                JsonObject().apply {
                    addProperty("name", "LocalSide AI")
                    addProperty("version", "1.0.9")
                }
            )
        }
        val initResponse = sendRpc(
            server = server,
            method = "initialize",
            params = initParams,
            expectResponse = true
        ) ?: throw IllegalStateException("No response from MCP initialize handshake.")

        initResponse.getAsJsonObject("error")?.let { err ->
            val msg = err.get("message")?.asString ?: err.toString()
            throw IllegalStateException("MCP initialize failed: $msg")
        }

        // Send notifications/initialized (some servers return 202 Accepted with empty body)
        runCatching {
            sendRpc(
                server = server,
                method = "notifications/initialized",
                params = JsonObject(),
                expectResponse = false
            )
        }
    }

    private fun sendRpc(
        server: McpServerConfig,
        method: String,
        params: JsonObject,
        expectResponse: Boolean
    ): JsonObject? {
        val payload = JsonObject().apply {
            addProperty("jsonrpc", "2.0")
            if (expectResponse) {
                addProperty("id", requestId.getAndIncrement())
            }
            addProperty("method", method)
            add("params", params)
        }

        val reqBuilder = Request.Builder()
            .url(server.url.trim())
            .post(payload.toString().toRequestBody(JSON_MEDIA_TYPE))
            .header("Accept", "application/json, text/event-stream")
            .header("Content-Type", "application/json")
            .header("MCP-Protocol-Version", PROTOCOL_VERSION)
            .header("User-Agent", "LocalSideAI-Android/1.0.9")

        sessionIds[server.id]?.let { sid ->
            reqBuilder.header("Mcp-Session-Id", sid)
        }
        val token = server.authToken.trim()
        if (token.isNotEmpty()) {
            val authVal = if (token.startsWith("Bearer ", ignoreCase = true) ||
                token.startsWith("Basic ", ignoreCase = true)
            ) {
                token
            } else {
                "Bearer $token"
            }
            reqBuilder.header("Authorization", authVal)
        }

        httpClient.newCall(reqBuilder.build()).execute().use { res ->
            res.header("Mcp-Session-Id")?.takeIf { it.isNotBlank() }?.let { sid ->
                sessionIds[server.id] = sid
            }
            if (!expectResponse && res.code in 200..299) {
                return null
            }
            if (res.code == 404 && sessionIds.containsKey(server.id)) {
                sessionIds.remove(server.id)
                throw SessionExpiredException("MCP session expired")
            }
            if (res.code == 401 || res.code == 403) {
                throw IllegalStateException("HTTP ${res.code}: Authentication required (add Bearer token).")
            }
            if (!res.isSuccessful) {
                val errSnippet = res.body?.string().orEmpty().take(180)
                throw IllegalStateException("HTTP ${res.code} from MCP server${if (errSnippet.isNotBlank()) ": $errSnippet" else ""}")
            }

            val contentType = res.header("Content-Type").orEmpty()
            val body = res.body?.string().orEmpty()
            return McpSchemaAdapter.parseSseOrJsonRpcPayload(contentType, body)
        }
    }

    private class SessionExpiredException(message: String) : Exception(message)

    companion object {
        private const val PROTOCOL_VERSION = "2025-03-26"
        private const val MAX_TOOL_OUTPUT_CHARS = 1600
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
