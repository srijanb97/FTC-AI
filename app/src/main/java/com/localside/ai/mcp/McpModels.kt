package com.localside.ai.mcp

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser

data class McpToolDefinition(
    val name: String,
    val description: String,
    val inputSchemaJson: String = """{"type":"object","properties":{}}"""
)

data class McpServerConfig(
    val id: String,
    val name: String,
    val url: String,
    val authToken: String = "",
    val isBuiltIn: Boolean = false,
    val enabled: Boolean = true,
    val tools: List<McpToolDefinition> = emptyList(),
    val lastError: String? = null,
    val isSyncing: Boolean = false
)

data class McpServerPreset(
    val name: String,
    val url: String,
    val subtitle: String
)

object McpPresets {
    val recommended: List<McpServerPreset> = listOf(
        McpServerPreset(
            name = "DeepWiki",
            url = "https://mcp.deepwiki.com/mcp",
            subtitle = "Free public GitHub repo docs & architecture Q&A"
        ),
        McpServerPreset(
            name = "Context7 Docs",
            url = "https://mcp.context7.com/mcp",
            subtitle = "Live up-to-date SDK & library documentation"
        )
    )
}

object McpSchemaAdapter {
    /**
     * Converts an MCP tool definition (`name`, `description`, `inputSchema`) into the exact
     * OpenAPI-style JSON schema expected by LiteRT-LM's `OpenApiTool`.
     */
    fun toLiteRtOpenApiDescription(
        tool: McpToolDefinition,
        qualifiedName: String = tool.name
    ): String {
        val root = JsonObject()
        root.addProperty("name", sanitizeToolName(qualifiedName))
        root.addProperty("description", tool.description.ifBlank { "MCP tool $qualifiedName" }.take(240))

        val parsedSchema = runCatching {
            JsonParser.parseString(tool.inputSchemaJson).asJsonObject
        }.getOrNull()

        val parameters = sanitizeParametersSchema(parsedSchema)
        root.add("parameters", parameters)
        return root.toString()
    }

    internal fun sanitizeToolName(raw: String): String {
        val cleaned = raw.trim().replace(Regex("[^a-zA-Z0-9_-]"), "_")
        return cleaned.ifBlank { "mcp_tool" }.take(64)
    }

    private fun sanitizeParametersSchema(raw: JsonObject?): JsonObject {
        val obj = JsonObject()
        obj.addProperty("type", "object")
        val propsOut = JsonObject()
        val rawProps = raw?.getAsJsonObject("properties")
        rawProps?.entrySet()?.forEach { (key, elem) ->
            if (elem.isJsonObject) {
                propsOut.add(key, sanitizePropertyNode(elem.asJsonObject))
            }
        }
        obj.add("properties", propsOut)

        val requiredArr = raw?.getAsJsonArray("required")
        if (requiredArr != null && requiredArr.size() > 0) {
            val reqOut = JsonArray()
            requiredArr.forEach { el ->
                if (el.isJsonPrimitive && el.asJsonPrimitive.isString) {
                    reqOut.add(el.asString)
                }
            }
            if (reqOut.size() > 0) {
                obj.add("required", reqOut)
            }
        }
        return obj
    }

    private fun sanitizePropertyNode(node: JsonObject): JsonObject {
        val out = JsonObject()
        val typeStr = when {
            node.has("type") && node.get("type").isJsonPrimitive -> node.get("type").asString
            node.has("type") && node.get("type").isJsonArray -> {
                node.getAsJsonArray("type")
                    .firstOrNull { it.isJsonPrimitive && it.asString != "null" }
                    ?.asString ?: "string"
            }
            else -> "string"
        }
        out.addProperty("type", typeStr)
        node.get("description")?.takeIf { it.isJsonPrimitive }?.let {
            out.addProperty("description", it.asString.take(180))
        }
        node.get("enum")?.takeIf { it.isJsonArray }?.let {
            out.add("enum", it.deepCopy())
        }
        if (typeStr == "array") {
            val items = node.get("items")?.takeIf { it.isJsonObject }?.asJsonObject
            out.add("items", if (items != null) sanitizePropertyNode(items) else JsonObject().apply { addProperty("type", "string") })
        }
        return out
    }

    /**
     * Parses either a direct JSON-RPC response body or a Streamable HTTP SSE (`text/event-stream`)
     * payload containing `data: { ... }` events, returning the JSON-RPC object with `result` or `error`.
     */
    fun parseSseOrJsonRpcPayload(contentType: String, body: String): JsonObject? {
        val trimmed = body.trim()
        if (trimmed.isEmpty()) return null

        val isSse = contentType.contains("text/event-stream", ignoreCase = true) ||
            trimmed.startsWith("event:") ||
            trimmed.startsWith("data:")

        if (!isSse) {
            return runCatching {
                val parsed: JsonElement = JsonParser.parseString(trimmed)
                when {
                    parsed.isJsonObject -> parsed.asJsonObject
                    parsed.isJsonArray && parsed.asJsonArray.size() > 0 -> parsed.asJsonArray[0].asJsonObject
                    else -> null
                }
            }.getOrNull()
        }

        var lastValid: JsonObject? = null
        val dataLines = mutableListOf<String>()

        fun flushEvent() {
            if (dataLines.isEmpty()) return
            val joined = dataLines.joinToString("\n").trim()
            dataLines.clear()
            if (joined.isEmpty() || joined == "[DONE]") return
            runCatching {
                val elem = JsonParser.parseString(joined)
                if (elem.isJsonObject) {
                    val obj = elem.asJsonObject
                    if (obj.has("result") || obj.has("error")) {
                        lastValid = obj
                    } else if (lastValid == null) {
                        lastValid = obj
                    }
                }
            }
        }

        for (line in trimmed.lines()) {
            when {
                line.startsWith("data:") -> dataLines += line.removePrefix("data:").trimStart()
                line.isBlank() -> flushEvent()
            }
        }
        flushEvent()
        return lastValid
    }

    /**
     * Extracts human/LLM-readable text from an MCP `tools/call` JSON-RPC `result` object.
     */
    fun extractToolCallResultText(resultObj: JsonObject, maxChars: Int = 1600): String {
        val parts = mutableListOf<String>()
        val contentArr = resultObj.getAsJsonArray("content")
        if (contentArr != null) {
            for (el in contentArr) {
                if (!el.isJsonObject) continue
                val item = el.asJsonObject
                val type = item.get("type")?.asString.orEmpty()
                when (type) {
                    "text" -> item.get("text")?.takeIf { it.isJsonPrimitive }?.asString?.let { parts += it }
                    "resource" -> {
                        val res = item.getAsJsonObject("resource")
                        res?.get("text")?.takeIf { it.isJsonPrimitive }?.asString?.let { parts += it }
                    }
                    else -> {
                        item.get("text")?.takeIf { it.isJsonPrimitive }?.asString?.let { parts += it }
                    }
                }
            }
        }
        if (parts.isEmpty() && resultObj.has("structuredContent")) {
            parts += resultObj.get("structuredContent").toString()
        }
        val combined = parts.joinToString("\n").trim()
        val fallback = if (combined.isNotEmpty()) combined else resultObj.toString()
        return fallback.take(maxChars)
    }
}
