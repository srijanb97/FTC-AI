package com.localside.ai.mcp

import android.content.Context
import android.util.Log
import com.google.ai.edge.litertlm.OpenApiTool
import com.google.ai.edge.litertlm.ToolProvider
import com.google.ai.edge.litertlm.tool
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.localside.ai.data.SettingsStore
import com.localside.ai.engine.DeviceHardwareProfile
import com.localside.ai.scheduler.ScheduledTaskManager
import com.localside.ai.search.WebSearchClient
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Manages persisted MCP servers (built-in Neo Device Tools, v2 Neo Android Actions, and user-added
 * remote Streamable HTTP MCP servers) and adapts their discovered tools into LiteRT-LM [ToolProvider]s.
 */
class McpManager(
    context: Context,
    hardwareProfile: DeviceHardwareProfile,
    webSearchClient: WebSearchClient = WebSearchClient(context),
    settingsStore: SettingsStore? = null,
    scheduledTaskManager: ScheduledTaskManager = ScheduledTaskManager(context)
) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val client = McpClient()
    private val builtInTools = BuiltInDeviceMcpTools(context, hardwareProfile, webSearchClient, settingsStore)
    private val androidActionTools = AndroidAgentActionTools(context, scheduledTaskManager)

    private val _servers = MutableStateFlow(loadServers())
    val servers: StateFlow<List<McpServerConfig>> = _servers.asStateFlow()

    fun activeToolCount(): Int = _servers.value
        .filter { it.enabled }
        .sumOf { it.tools.size }

    suspend fun addServer(name: String, url: String, authToken: String): Result<McpServerConfig> {
        val cleanUrl = url.trim()
        if (!cleanUrl.startsWith("http://") && !cleanUrl.startsWith("https://")) {
            return Result.failure(IllegalArgumentException("MCP server URL must start with https:// or http://"))
        }
        val cleanName = name.trim().ifBlank {
            runCatching { java.net.URI(cleanUrl).host?.removePrefix("www.") ?: "MCP Server" }
                .getOrDefault("MCP Server")
        }
        val newConfig = McpServerConfig(
            id = "mcp_${UUID.randomUUID().toString().take(8)}",
            name = cleanName,
            url = cleanUrl,
            authToken = authToken.trim(),
            isBuiltIn = false,
            enabled = true,
            isSyncing = true
        )

        _servers.update { list -> list + newConfig }
        persistServers(_servers.value)

        return syncServer(newConfig.id)
    }

    suspend fun syncServer(serverId: String): Result<McpServerConfig> {
        val current = _servers.value.firstOrNull { it.id == serverId }
            ?: return Result.failure(IllegalArgumentException("MCP server not found"))
        if (current.isBuiltIn) {
            return Result.success(current)
        }

        _servers.update { list ->
            list.map { if (it.id == serverId) it.copy(isSyncing = true, lastError = null) else it }
        }

        val discovered = client.initializeAndListTools(current)
        return discovered.fold(
            onSuccess = { tools ->
                val updated = current.copy(
                    tools = tools,
                    isSyncing = false,
                    lastError = null
                )
                _servers.update { list ->
                    list.map { if (it.id == serverId) updated else it }
                }
                persistServers(_servers.value)
                Result.success(updated)
            },
            onFailure = { err ->
                val msg = err.message ?: "Failed to connect to MCP server"
                _servers.update { list ->
                    list.map {
                        if (it.id == serverId) {
                            it.copy(isSyncing = false, lastError = msg)
                        } else {
                            it
                        }
                    }
                }
                persistServers(_servers.value)
                Result.failure(err)
            }
        )
    }

    fun toggleServer(serverId: String, enabled: Boolean) {
        _servers.update { list ->
            list.map { if (it.id == serverId) it.copy(enabled = enabled) else it }
        }
        persistServers(_servers.value)
    }

    fun deleteServer(serverId: String) {
        _servers.update { list ->
            list.filterNot { it.id == serverId && !it.isBuiltIn }
        }
        persistServers(_servers.value)
    }

    /**
     * Builds LiteRT-LM [ToolProvider]s for all enabled MCP servers, along with a stable signature
     * string so the inference engine knows when to refresh the active Conversation's tool registry.
     */
    fun buildLiteRtToolProviders(
        onToolActivity: (String) -> Unit
    ): Pair<String, List<ToolProvider>> {
        val enabledServers = _servers.value.filter { it.enabled && it.tools.isNotEmpty() }
        if (enabledServers.isEmpty()) return "" to emptyList()

        val usedNames = mutableSetOf<String>()
        val providers = mutableListOf<ToolProvider>()
        val signatureParts = mutableListOf<String>()

        for (server in enabledServers) {
            for (toolDef in server.tools) {
                if (providers.size >= MAX_ACTIVE_TOOLS) break
                var exposedName = McpSchemaAdapter.sanitizeToolName(toolDef.name)
                if (!usedNames.add(exposedName)) {
                    val prefix = McpSchemaAdapter.sanitizeToolName(server.name).lowercase().take(12)
                    exposedName = "${prefix}_$exposedName".take(64)
                    if (!usedNames.add(exposedName)) continue
                }

                val openApiJson = McpSchemaAdapter.toLiteRtOpenApiDescription(toolDef, exposedName)
                signatureParts += "${server.id}:$exposedName"

                val capturedServer = server
                val capturedOriginalName = toolDef.name
                val capturedDisplayLabel = if (server.isBuiltIn) {
                    capturedOriginalName
                } else {
                    "$capturedOriginalName (${server.name})"
                }

                val openApiTool = object : OpenApiTool {
                    override fun getToolDescriptionJsonString(): String = openApiJson

                    override fun execute(paramsJsonString: String): String {
                        Log.i(TAG, "Executing MCP tool $capturedDisplayLabel")
                        onToolActivity("Running: $capturedDisplayLabel...")
                        val result = when (capturedServer.id) {
                            BuiltInDeviceMcpTools.SERVER_ID ->
                                runCatching { builtInTools.execute(capturedOriginalName, paramsJsonString) }
                            AndroidAgentActionTools.SERVER_ID ->
                                runCatching { androidActionTools.execute(capturedOriginalName, paramsJsonString) }
                            else ->
                                client.callToolBlocking(
                                    server = capturedServer,
                                    toolName = capturedOriginalName,
                                    argumentsJson = paramsJsonString
                                )
                        }
                        return result.getOrElse { err ->
                            "Tool error ($capturedDisplayLabel): ${err.message ?: "execution failed"}"
                        }
                    }
                }
                providers += tool(openApiTool)
            }
            if (providers.size >= MAX_ACTIVE_TOOLS) break
        }

        return signatureParts.joinToString("|") to providers
    }

    private fun loadServers(): List<McpServerConfig> {
        val builtInEnabled = prefs.getBoolean(KEY_BUILTIN_ENABLED, true)
        val builtIn = builtInTools.serverConfig(enabled = builtInEnabled)
        val androidActionsEnabled = prefs.getBoolean(KEY_ANDROID_ACTIONS_ENABLED, true)
        val androidActions = androidActionTools.serverConfig(enabled = androidActionsEnabled)

        val raw = prefs.getString(KEY_SERVERS_JSON, null)
        if (raw.isNullOrBlank()) return listOf(builtIn, androidActions)

        val customServers = runCatching {
            val arr = JsonParser.parseString(raw).asJsonArray
            buildList {
                for (el in arr) {
                    if (!el.isJsonObject) continue
                    val obj = el.asJsonObject
                    val id = obj.get("id")?.asString ?: continue
                    if (id == BuiltInDeviceMcpTools.SERVER_ID || id == AndroidAgentActionTools.SERVER_ID) continue
                    val tools = mutableListOf<McpToolDefinition>()
                    obj.getAsJsonArray("tools")?.forEach { tEl ->
                        if (tEl.isJsonObject) {
                            val tObj = tEl.asJsonObject
                            val tName = tObj.get("name")?.asString.orEmpty()
                            if (tName.isNotBlank()) {
                                tools += McpToolDefinition(
                                    name = tName,
                                    description = tObj.get("description")?.asString.orEmpty(),
                                    inputSchemaJson = tObj.get("inputSchemaJson")?.asString
                                        ?: """{"type":"object","properties":{}}"""
                                )
                            }
                        }
                    }
                    add(
                        McpServerConfig(
                            id = id,
                            name = obj.get("name")?.asString ?: "MCP Server",
                            url = obj.get("url")?.asString ?: "",
                            authToken = obj.get("authToken")?.asString.orEmpty(),
                            isBuiltIn = false,
                            enabled = obj.get("enabled")?.asBoolean ?: true,
                            tools = tools,
                            lastError = obj.get("lastError")?.takeIf { !it.isJsonNull }?.asString
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())

        return listOf(builtIn, androidActions) + customServers
    }

    private fun persistServers(servers: List<McpServerConfig>) {
        val builtIn = servers.firstOrNull { it.id == BuiltInDeviceMcpTools.SERVER_ID }
        val androidActions = servers.firstOrNull { it.id == AndroidAgentActionTools.SERVER_ID }
        val customArr = JsonArray()
        servers.filterNot { it.isBuiltIn }.forEach { s ->
            val obj = JsonObject().apply {
                addProperty("id", s.id)
                addProperty("name", s.name)
                addProperty("url", s.url)
                addProperty("authToken", s.authToken)
                addProperty("enabled", s.enabled)
                if (!s.lastError.isNullOrBlank()) {
                    addProperty("lastError", s.lastError)
                }
                val tArr = JsonArray()
                s.tools.forEach { t ->
                    tArr.add(
                        JsonObject().apply {
                            addProperty("name", t.name)
                            addProperty("description", t.description)
                            addProperty("inputSchemaJson", t.inputSchemaJson)
                        }
                    )
                }
                add("tools", tArr)
            }
            customArr.add(obj)
        }

        prefs.edit()
            .putBoolean(KEY_BUILTIN_ENABLED, builtIn?.enabled ?: true)
            .putBoolean(KEY_ANDROID_ACTIONS_ENABLED, androidActions?.enabled ?: true)
            .putString(KEY_SERVERS_JSON, customArr.toString())
            .apply()
    }

    companion object {
        private const val TAG = "McpManager"
        private const val PREFS_NAME = "localside_mcp_prefs"
        private const val KEY_BUILTIN_ENABLED = "builtin_device_tools_enabled"
        private const val KEY_ANDROID_ACTIONS_ENABLED = "builtin_android_actions_enabled"
        private const val KEY_SERVERS_JSON = "custom_mcp_servers_json"
        private const val MAX_ACTIVE_TOOLS = 16
    }
}
