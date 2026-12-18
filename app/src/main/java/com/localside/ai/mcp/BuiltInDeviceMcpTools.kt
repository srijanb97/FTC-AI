package com.localside.ai.mcp

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.localside.ai.engine.DeviceHardwareProfile
import com.localside.ai.search.WebSearchClient
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Built-in local Android MCP server ("LocalSide Device Tools") that works out-of-the-box
 * with zero external setup: live device clock, accurate math calculator, phone status,
 * and on-demand webpage text reader.
 */
class BuiltInDeviceMcpTools(
    context: Context,
    private val hardwareProfile: DeviceHardwareProfile
) {
    private val appContext = context.applicationContext
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    fun serverConfig(enabled: Boolean = true): McpServerConfig = McpServerConfig(
        id = SERVER_ID,
        name = "LocalSide Device Tools",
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
            "fetch_webpage" -> executeFetchWebpage(args.get("url")?.asString.orEmpty())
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

    private fun executeFetchWebpage(url: String): String {
        val cleaned = url.trim()
        if (!cleaned.startsWith("http://") && !cleaned.startsWith("https://")) {
            return "Error: URL must start with http:// or https://"
        }
        return runCatching {
            val req = Request.Builder()
                .url(cleaned)
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 16; Pixel 11) AppleWebKit/537.36 Chrome/131.0 Mobile Safari/537.36")
                .header("Accept", "text/html,application/xhtml+xml;q=0.9,*/*;q=0.8")
                .build()
            httpClient.newCall(req).execute().use { res ->
                if (!res.isSuccessful) {
                    return@runCatching "HTTP ${res.code} fetching $cleaned"
                }
                val body = res.body?.string().orEmpty().take(300_000)
                val extracted = WebSearchClient.extractReadableText(body, maxChars = 1400)
                if (extracted.isBlank()) {
                    "Fetched $cleaned but could not extract readable text."
                } else {
                    "Content from $cleaned:\n$extracted"
                }
            }
        }.getOrElse { err ->
            "Failed to fetch $cleaned: ${err.message}"
        }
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
                name = "fetch_webpage",
                description = "Fetch and read the main readable text content from a specific https:// webpage URL.",
                inputSchemaJson = """{"type":"object","properties":{"url":{"type":"string","description":"Full https:// URL to read"}},"required":["url"]}"""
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
