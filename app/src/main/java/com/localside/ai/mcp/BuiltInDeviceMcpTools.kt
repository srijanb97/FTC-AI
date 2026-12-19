package com.localside.ai.mcp

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.localside.ai.data.SettingsStore
import com.localside.ai.engine.DeviceHardwareProfile
import com.localside.ai.search.WebSearchClient
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

/**
 * Built-in local Android MCP server ("FTC-AI Device Tools") that works out-of-the-box
 * with zero external setup: live device clock, accurate math calculator, phone status,
 * FTC-Search multi-engine web search, and focused webpage reader.
 */
class BuiltInDeviceMcpTools(
    context: Context,
    private val hardwareProfile: DeviceHardwareProfile,
    private val webSearchClient: WebSearchClient = WebSearchClient(context),
    private val settingsStore: SettingsStore? = null
) {
    private val appContext = context.applicationContext

    fun serverConfig(enabled: Boolean = true): McpServerConfig = McpServerConfig(
        id = SERVER_ID,
        name = "FTC-AI Device Tools",
        url = "local://device",
        isBuiltIn = true,
        enabled = enabled,
        tools = definitions
    )

    fun execute(toolName: String, argumentsJson: String): String {
        val args = runCatching {
            JsonParser.parseString(argumentsJson.ifBlank { "{}" }).asJsonObject
        }.getOrDefault(JsonObject())

        return when (toolName) {
            "get_current_datetime" -> executeDateTime()
            "calculate_math" -> executeMath(args.get("expression")?.asString.orEmpty())
            "get_device_status" -> executeDeviceStatus()
            "web_search" -> executeWebSearch(
                query = args.get("query")?.asString.orEmpty(),
                maxResults = args.get("max_results")?.asInt ?: 4
            )
            "fetch_webpage" -> executeFetchWebpage(
                url = args.get("url")?.asString.orEmpty(),
                focus = args.get("focus")?.asString.orEmpty()
            )
            else -> "Unknown local tool: $toolName"
        }
    }

    private fun executeDateTime(): String {
        val now = Date()
        val tz = TimeZone.getDefault()
        val formatted = SimpleDateFormat("EEEE, MMMM d, yyyy · h:mm:ss a", Locale.US).apply {
            timeZone = tz
        }.format(now)
        val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).apply {
            timeZone = tz
        }.format(now)
        return "Local Date & Time: $formatted\nTimezone: ${tz.id}\nISO-8601: $iso"
    }

    private fun executeMath(expression: String): String {
        val cleaned = expression.trim()
        if (cleaned.isEmpty()) return "Error: empty math expression."
        return runCatching {
            val result = evaluateMathExpression(cleaned)
            val display = if (result % 1.0 == 0.0 && abs(result) < 1e15) {
                result.toLong().toString()
            } else {
                String.format(Locale.US, "%.8f", result).trimEnd('0').trimEnd('.')
            }
            "Expression: $cleaned\nResult: $display"
        }.getOrElse { err ->
            "Math error for '$cleaned': ${err.message}"
        }
    }

    private fun executeDeviceStatus(): String {
        val batteryIntent = appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
        val pct = if (level >= 0 && scale > 0) (level * 100) / scale else -1
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL

        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
        val networkLabel = when {
            caps == null -> "Offline"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi (Online)"
            caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Cellular (Online)"
            else -> "Online"
        }

        return buildString {
            appendLine("Device: ${hardwareProfile.manufacturer} ${hardwareProfile.model}")
            appendLine("Hardware: ${hardwareProfile.shortHardwareSummary}")
            if (pct >= 0) {
                appendLine("Battery: $pct% (${if (charging) "Charging" else "On battery"})")
            }
            append("Network: $networkLabel")
        }
    }

    private fun executeWebSearch(query: String, maxResults: Int): String {
        val cleaned = query.trim()
        if (cleaned.isEmpty()) return "Error: empty search query."
        val currentSettings = settingsStore?.settings?.value
        val result = runBlocking(Dispatchers.IO) {
            webSearchClient.search(
                query = cleaned,
                customSearxngBaseUrl = currentSettings?.customSearchUrl.orEmpty(),
                maxResults = maxResults.coerceIn(3, 6),
                tavilyApiKey = currentSettings?.tavilyApiKey.orEmpty(),
                braveApiKey = currentSettings?.braveSearchApiKey.orEmpty()
            )
        }
        return result.fold(
            onSuccess = { res ->
                if (res.sources.isEmpty()) {
                    "No web results found for \"$cleaned\"."
                } else {
                    buildString {
                        appendLine("FTC-Search (${res.providerName}) results for \"$cleaned\":")
                        res.sources.forEachIndexed { idx, src ->
                            appendLine("[${idx + 1}] ${src.title} (${src.domain}) - ${src.url}")
                            val body = src.pageExcerpt.ifBlank { src.snippet }.take(520)
                            if (body.isNotBlank()) {
                                appendLine("    $body")
                            }
                        }
                    }.trim()
                }
            },
            onFailure = { err ->
                "Web search failed: ${err.message ?: "network error"}"
            }
        )
    }

    private fun executeFetchWebpage(url: String, focus: String): String {
        val cleaned = url.trim()
        if (!cleaned.startsWith("http://") && !cleaned.startsWith("https://")) {
            return "Error: URL must start with http:// or https://"
        }
        val result = runBlocking(Dispatchers.IO) {
            webSearchClient.readUrlFocused(url = cleaned, focusQuery = focus, maxChars = 1800)
        }
        return result.fold(
            onSuccess = { extracted -> "Content from $cleaned:\n$extracted" },
            onFailure = { err -> "Failed to read $cleaned: ${err.message}" }
        )
    }

    companion object {
        const val SERVER_ID = "builtin_device_tools"

        val definitions: List<McpToolDefinition> = listOf(
            McpToolDefinition(
                name = "get_current_datetime",
                description = "Get the phone's exact current local date, day of week, time, and timezone.",
                inputSchemaJson = """{"type":"object","properties":{}}"""
            ),
            McpToolDefinition(
                name = "calculate_math",
                description = "Evaluate an arithmetic or scientific math expression accurately (supports +, -, *, /, ^, parentheses, sqrt, sin, cos, tan, log, ln, abs, round, pi, e).",
                inputSchemaJson = """{"type":"object","properties":{"expression":{"type":"string","description":"Math expression to calculate, e.g. '(4285 * 1.18) / 12'"}},"required":["expression"]}"""
            ),
            McpToolDefinition(
                name = "get_device_status",
                description = "Get this Android phone's hardware profile, battery percentage, charging status, and network connectivity.",
                inputSchemaJson = """{"type":"object","properties":{}}"""
            ),
            McpToolDefinition(
                name = "web_search",
                description = "Search the live web using FTC-Search (multi-engine fusion + deep page reading) to find up-to-date facts, local guides, news, or developer docs.",
                inputSchemaJson = """{"type":"object","properties":{"query":{"type":"string","description":"Search query"},"max_results":{"type":"integer","description":"Number of results (3-6)"}},"required":["query"]}"""
            ),
            McpToolDefinition(
                name = "fetch_webpage",
                description = "Fetch and read structured, query-focused content (sections, tables, lists, code) from a specific https:// webpage URL.",
                inputSchemaJson = """{"type":"object","properties":{"url":{"type":"string","description":"Full https:// URL to read"},"focus":{"type":"string","description":"Optional topic or keywords to focus passage extraction on"}},"required":["url"]}"""
            )
        )

        /**
         * Pure recursive-descent math expression evaluator (safe, zero eval/script injection).
         */
        internal fun evaluateMathExpression(expr: String): Double {
            val s = expr.replace(",", "").replace("×", "*").replace("÷", "/")
            var pos = -1
            var ch = 0

            fun nextChar() {
                pos++
                ch = if (pos < s.length) s[pos].code else -1
            }

            fun eat(charToEat: Int): Boolean {
                while (ch == ' '.code) nextChar()
                if (ch == charToEat) {
                    nextChar()
                    return true
                }
                return false
            }

            lateinit var parseExpression: () -> Double
            lateinit var parseTerm: () -> Double
            lateinit var parseFactor: () -> Double

            parseFactor = {
                if (eat('+'.code)) {
                    parseFactor()
                } else if (eat('-'.code)) {
                    -parseFactor()
                } else {
                    var x: Double
                    val startPos = pos
                    if (eat('('.code)) {
                        x = parseExpression()
                        if (!eat(')'.code)) throw IllegalArgumentException("Missing ')'")
                    } else if ((ch in '0'.code..'9'.code) || ch == '.'.code) {
                        while ((ch in '0'.code..'9'.code) || ch == '.'.code) nextChar()
                        x = s.substring(startPos, pos).toDouble()
                    } else if (ch in 'a'.code..'z'.code || ch in 'A'.code..'Z'.code) {
                        while (ch in 'a'.code..'z'.code || ch in 'A'.code..'Z'.code) nextChar()
                        val ident = s.substring(startPos, pos).lowercase(Locale.US)
                        x = when (ident) {
                            "pi" -> Math.PI
                            "e" -> Math.E
                            else -> {
                                val arg = if (eat('('.code)) {
                                    val v = parseExpression()
                                    if (!eat(')'.code)) throw IllegalArgumentException("Missing ')' after $ident")
                                    v
                                } else {
                                    parseFactor()
                                }
                                when (ident) {
                                    "sqrt" -> sqrt(arg)
                                    "abs" -> abs(arg)
                                    "round" -> round(arg)
                                    "sin" -> sin(arg)
                                    "cos" -> cos(arg)
                                    "tan" -> tan(arg)
                                    "log" -> log10(arg)
                                    "ln" -> ln(arg)
                                    else -> throw IllegalArgumentException("Unknown function '$ident'")
                                }
                            }
                        }
                    } else {
                        throw IllegalArgumentException("Unexpected character '${if (ch >= 0) ch.toChar() else '?'}'")
                    }
                    if (eat('^'.code)) {
                        x = x.pow(parseFactor())
                    }
                    x
                }
            }

            parseTerm = {
                var x = parseFactor()
                while (true) {
                    x = when {
                        eat('*'.code) -> x * parseFactor()
                        eat('/'.code) -> {
                            val d = parseFactor()
                            if (d == 0.0) throw ArithmeticException("Division by zero")
                            x / d
                        }
                        eat('%'.code) -> x % parseFactor()
                        else -> break
                    }
                }
                x
            }

            parseExpression = {
                var x = parseTerm()
                while (true) {
                    x = when {
                        eat('+'.code) -> x + parseTerm()
                        eat('-'.code) -> x - parseTerm()
                        else -> break
                    }
                }
                x
            }

            nextChar()
            val value = parseExpression()
            while (ch == ' '.code) nextChar()
            if (pos < s.length) {
                throw IllegalArgumentException("Unexpected trailing input '${s.substring(pos)}'")
            }
            if (value.isNaN() || value.isInfinite()) {
                throw ArithmeticException("Result is not finite")
            }
            return value
        }
    }
}
