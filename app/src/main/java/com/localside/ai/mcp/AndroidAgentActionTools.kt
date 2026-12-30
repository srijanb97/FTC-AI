package com.localside.ai.mcp

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.AlarmClock
import android.provider.CalendarContract
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.localside.ai.scheduler.ScheduledTaskManager
import com.localside.ai.scheduler.ScheduledTaskSpec
import com.localside.ai.scheduler.TaskFrequency
import com.localside.ai.util.DeviceLocationHelper
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * Built-in v2 Android Agent Actions MCP server ("Neo Android Actions").
 * Exposes safe, Play-Store-compliant Android intents, GPS location & WorkManager schedulers
 * to on-device tool-calling models (Gemma 4, Qwen 2.5, etc.):
 * - Live GPS Location (foreground-only LocationManager + Geocoder)
 * - Alarms & Timers (AlarmClock intents)
 * - Maps & Navigation (clickable Google Maps links + geo:/google.navigation: intents)
 * - Calendar Events (ACTION_INSERT pre-filled Calendar intent, zero WRITE_CALENDAR permission)
 * - Daily / Recurring AI Schedulers (WorkManager via ScheduledTaskManager)
 */
class AndroidAgentActionTools(
    context: Context,
    private val scheduledTaskManager: ScheduledTaskManager
) {
    private val appContext = context.applicationContext

    fun serverConfig(enabled: Boolean = true): McpServerConfig = McpServerConfig(
        id = SERVER_ID,
        name = "Neo Android Actions",
        url = "local://android-actions",
        isBuiltIn = true,
        enabled = enabled,
        tools = definitions
    )

    fun execute(toolName: String, argumentsJson: String): String {
        val args = runCatching {
            JsonParser.parseString(argumentsJson.ifBlank { "{}" }).asJsonObject
        }.getOrDefault(JsonObject())

        return when (toolName) {
            "get_current_location" -> executeGetCurrentLocation()
            "set_alarm" -> executeSetAlarm(args)
            "set_timer" -> executeSetTimer(args)
            "open_maps" -> executeOpenMaps(args)
            "create_calendar_event" -> executeCreateCalendarEvent(args)
            "schedule_task" -> executeScheduleTask(args)
            "list_scheduled_tasks" -> executeListScheduledTasks()
            "cancel_scheduled_task" -> executeCancelScheduledTask(args)
            else -> "Unknown Android action tool: $toolName"
        }
    }

    private fun executeGetCurrentLocation(): String {
        val res = DeviceLocationHelper.getCurrentLocationBlocking(appContext)
        return res.fold(
            onSuccess = { loc ->
                val pinUrl = buildGoogleMapsWebUrl(loc.coordsLabel, "search")
                buildString {
                    appendLine("Current Device GPS Location:")
                    if (loc.areaLabel.isNotBlank()) {
                        appendLine("Area / City: ${loc.areaLabel}")
                    }
                    if (loc.fullAddress.isNotBlank() && loc.fullAddress != loc.areaLabel) {
                        appendLine("Address: ${loc.fullAddress}")
                    }
                    appendLine("Coordinates: ${loc.coordsLabel} (accuracy ~${loc.accuracyMeters.toInt()}m)")
                    appendLine("Google Maps Pin: [Current Location]($pinUrl)")
                    append("Use this location automatically to answer 'nearest / near me / closest' questions and include clickable [Open in Google Maps](url) links via open_maps.")
                }
            },
            onFailure = { err ->
                "Unable to get GPS location: ${err.message ?: "Turn on Location/GPS and allow Location permission for Neo."}"
            }
        )
    }

    private fun executeSetAlarm(args: JsonObject): String {
        val hour = args.get("hour")?.asInt?.coerceIn(0, 23)
            ?: return "Error: 'hour' (0-23) is required."
        val minute = args.get("minute")?.asInt?.coerceIn(0, 59) ?: 0
        val label = args.get("label")?.asString?.trim().orEmpty()
        val daysRaw = buildList {
            args.get("days")?.let { el ->
                if (el.isJsonArray) {
                    el.asJsonArray.forEach { d -> add(d.asString) }
                } else if (el.isJsonPrimitive) {
                    el.asString.split(",", " ").filter { it.isNotBlank() }.forEach { add(it) }
                }
            }
        }
        val calendarDays = parseAlarmDays(daysRaw)

        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, hour)
            putExtra(AlarmClock.EXTRA_MINUTES, minute)
            if (label.isNotBlank()) {
                putExtra(AlarmClock.EXTRA_MESSAGE, label)
            }
            if (calendarDays.isNotEmpty()) {
                putIntegerArrayListExtra(AlarmClock.EXTRA_DAYS, ArrayList(calendarDays))
            }
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        val launched = launchIntentSafe(intent) || launchIntentSafe(
            Intent(intent).apply { putExtra(AlarmClock.EXTRA_SKIP_UI, false) }
        )

        val timeText = ScheduledTaskSpec.formatHourMinute(hour, minute)
        val daySuffix = if (daysRaw.isNotEmpty()) " (${daysRaw.joinToString(", ")})" else ""
        val labelSuffix = if (label.isNotBlank()) " labeled \"$label\"" else ""
        return if (launched) {
            "Alarm set for $timeText$daySuffix$labelSuffix."
        } else {
            "Could not find a Clock app on this phone to set the $timeText alarm."
        }
    }

    private fun executeSetTimer(args: JsonObject): String {
        val seconds = args.get("seconds")?.asInt ?: 0
        if (seconds <= 0) {
            return "Error: 'seconds' must be a positive integer."
        }
        val label = args.get("label")?.asString?.trim().orEmpty()

        val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, seconds)
            if (label.isNotBlank()) {
                putExtra(AlarmClock.EXTRA_MESSAGE, label)
            }
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        val launched = launchIntentSafe(intent) || launchIntentSafe(
            Intent(intent).apply { putExtra(AlarmClock.EXTRA_SKIP_UI, false) }
        )
        val durationText = formatDurationSeconds(seconds)
        val labelSuffix = if (label.isNotBlank()) " for \"$label\"" else ""
        return if (launched) {
            "Timer started for $durationText$labelSuffix."
        } else {
            "Could not find a Clock app on this phone to start a $durationText timer."
        }
    }

    private fun executeOpenMaps(args: JsonObject): String {
        val query = args.get("query")?.asString?.trim().orEmpty()
        if (query.isEmpty()) return "Error: 'query' (destination or place name) is required."
        val mode = args.get("mode")?.asString?.trim().orEmpty().ifBlank { "search" }
        val modeLower = mode.lowercase(Locale.US)
        val explicitNav = modeLower in setOf("drive", "driving", "car", "walk", "walking", "bike", "bicycling", "cycling", "transit", "navigate", "directions")
        val launchNow = args.get("launch_now")?.asBoolean ?: false

        val webSearchUrl = buildGoogleMapsWebUrl(query = query, mode = "search")
        val webDirectionsUrl = buildGoogleMapsWebUrl(query = query, mode = if (explicitNav) modeLower else "directions")

        var launchedNow = false
        if (launchNow) {
            val uriString = buildMapsUri(query = query, mode = mode)
            val primary = Intent(Intent.ACTION_VIEW, Uri.parse(uriString)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            val fallback = Intent(
                Intent.ACTION_VIEW,
                Uri.parse(if (explicitNav) webDirectionsUrl else webSearchUrl)
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            launchedNow = launchIntentSafe(primary) || launchIntentSafe(fallback)
        }

        val primaryLink = if (explicitNav) {
            "[Directions in Google Maps]($webDirectionsUrl)"
        } else {
            "[Open in Google Maps]($webSearchUrl)"
        }

        return buildString {
            appendLine("Place: $query")
            appendLine("Primary link (include verbatim in your reply): $primaryLink")
            if (!explicitNav) {
                appendLine("Directions link (optional): [Get Directions]($webDirectionsUrl)")
            }
            if (launchNow) {
                appendLine(
                    if (launchedNow) "App status: Opened Google Maps directly on device."
                    else "App status: Could not auto-launch Maps app; user can tap the link above."
                )
            } else {
                appendLine("App status: Link generated (kept user in Neo chat).")
            }
            append(
                "Reply format guide: Present each place as a clean bullet with **bold place name** + concise location context, followed by $primaryLink verbatim. End with a brief tip to tap the link for live routes."
            )
        }
    }

    private fun executeCreateCalendarEvent(args: JsonObject): String {
        val title = args.get("title")?.asString?.trim().orEmpty()
        if (title.isEmpty()) return "Error: 'title' is required for a calendar event."
        val startIso = args.get("start_iso")?.asString?.trim().orEmpty()
        val durationMins = (args.get("duration_minutes")?.asInt ?: 60).coerceIn(5, 1440)
        val location = args.get("location")?.asString?.trim().orEmpty()
        val description = args.get("description")?.asString?.trim().orEmpty()

        val startMillis = parseIsoDateTimeMillis(startIso) ?: (System.currentTimeMillis() + 3_600_000L)
        val endMillis = startMillis + durationMins * 60_000L

        val intent = Intent(Intent.ACTION_INSERT).apply {
            data = CalendarContract.Events.CONTENT_URI
            putExtra(CalendarContract.Events.TITLE, title)
            putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startMillis)
            putExtra(CalendarContract.EXTRA_EVENT_END_TIME, endMillis)
            if (location.isNotBlank()) {
                putExtra(CalendarContract.Events.EVENT_LOCATION, location)
            }
            if (description.isNotBlank()) {
                putExtra(CalendarContract.Events.DESCRIPTION, description)
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        val startDisplay = SimpleDateFormat("EEE, MMM d 'at' h:mm a", Locale.US).format(startMillis)
        return if (launchIntentSafe(intent)) {
            "Opened Calendar to save \"$title\" on $startDisplay ($durationMins min)."
        } else {
            "Could not find a Calendar app on this phone to create \"$title\"."
        }
    }

    private fun executeScheduleTask(args: JsonObject): String {
        val prompt = args.get("prompt")?.asString?.trim().orEmpty()
        val title = args.get("title")?.asString?.trim().orEmpty().ifBlank { prompt.take(36) }
        if (prompt.isEmpty() && title.isEmpty()) {
            return "Error: 'prompt' (what to run or remind) is required."
        }
        val hour = (args.get("hour")?.asInt ?: 8).coerceIn(0, 23)
        val minute = (args.get("minute")?.asInt ?: 0).coerceIn(0, 59)
        val frequency = TaskFrequency.fromString(args.get("frequency")?.asString)
        val useWebSearch = args.get("use_web_search")?.asBoolean ?: true

        val created = scheduledTaskManager.createTask(
            title = title,
            prompt = prompt.ifBlank { title },
            hour = hour,
            minute = minute,
            frequency = frequency,
            useWebSearch = useWebSearch
        )
        return "Scheduled task \"${created.title}\" (ID: ${created.id}) for ${created.scheduleSummary}. You can manage or test it anytime in Settings → Scheduled Jobs."
    }

    private fun executeListScheduledTasks(): String {
        val tasks = scheduledTaskManager.listTasks()
        if (tasks.isEmpty()) {
            return "No scheduled tasks exist yet."
        }
        return buildString {
            appendLine("Scheduled Neo tasks (${tasks.size}):")
            tasks.forEachIndexed { idx, task ->
                val state = if (task.enabled) "Active" else "Paused"
                appendLine("${idx + 1}. [${task.id}] ${task.title} — ${task.scheduleSummary} ($state)")
                appendLine("   Prompt: ${task.prompt}")
                if (task.lastResultSummary.isNotBlank()) {
                    appendLine("   Last run: ${task.lastResultSummary}")
                }
            }
        }.trim()
    }

    private fun executeCancelScheduledTask(args: JsonObject): String {
        val taskId = args.get("task_id")?.asString?.trim().orEmpty()
        if (taskId.isEmpty()) return "Error: 'task_id' is required."
        val deleted = scheduledTaskManager.deleteTask(taskId)
        return if (deleted) {
            "Cancelled and removed scheduled task $taskId."
        } else {
            "No scheduled task found with ID '$taskId'."
        }
    }

    private fun launchIntentSafe(intent: Intent): Boolean {
        return runCatching {
            appContext.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    companion object {
        const val SERVER_ID = "builtin_android_actions"

        val definitions: List<McpToolDefinition> = listOf(
            McpToolDefinition(
                name = "get_current_location",
                description = "Get the user's live GPS location (neighborhood, city, address, and coordinates) from this Android phone. ALWAYS call this automatically whenever the user asks for the nearest, closest, or nearby places, or local weather/directions — never ask the user to type their location.",
                inputSchemaJson = """{"type":"object","properties":{}}"""
            ),
            McpToolDefinition(
                name = "set_alarm",
                description = "Set an alarm on the user's Android Clock app at a specific 24-hour time with an optional label and repeat days.",
                inputSchemaJson = """{"type":"object","properties":{"hour":{"type":"integer","description":"Hour of day in 24h format (0-23)"},"minute":{"type":"integer","description":"Minute (0-59), default 0"},"label":{"type":"string","description":"Optional alarm label"},"days":{"type":"array","items":{"type":"string"},"description":"Optional repeat days e.g. ['MON','TUE','WED','THU','FRI']"}},"required":["hour"]}"""
            ),
            McpToolDefinition(
                name = "set_timer",
                description = "Start a countdown timer in the Android Clock app for a given duration in seconds.",
                inputSchemaJson = """{"type":"object","properties":{"seconds":{"type":"integer","description":"Total timer duration in seconds (e.g. 300 for 5 minutes)"},"label":{"type":"string","description":"Optional timer label"}},"required":["seconds"]}"""
            ),
            McpToolDefinition(
                name = "open_maps",
                description = "Generate a clickable Google Maps link for a place, station, restaurant, or destination, and optionally launch the Maps app. Keep launch_now=false (default) when sharing links or listing places; set launch_now=true ONLY if the user explicitly asks to open Maps or start navigation immediately. Always include the returned [Open in Google Maps](url) markdown link verbatim in your answer.",
                inputSchemaJson = """{"type":"object","properties":{"query":{"type":"string","description":"Place name, station, address, or destination"},"mode":{"type":"string","description":"'search' (default), 'driving', 'walking', 'bicycling', or 'transit'"},"launch_now":{"type":"boolean","description":"Set true ONLY to immediately launch the Maps app; keep false (default) to return clickable links in chat"}},"required":["query"]}"""
            ),
            McpToolDefinition(
                name = "create_calendar_event",
                description = "Open the Android Calendar app pre-filled with a new event for the user to confirm and save.",
                inputSchemaJson = """{"type":"object","properties":{"title":{"type":"string","description":"Event title"},"start_iso":{"type":"string","description":"Start date/time in ISO-8601 format e.g. '2026-12-31T15:00'"},"duration_minutes":{"type":"integer","description":"Duration in minutes (default 60)"},"location":{"type":"string","description":"Optional event location"},"description":{"type":"string","description":"Optional notes"}},"required":["title"]}"""
            ),
            McpToolDefinition(
                name = "schedule_task",
                description = "Schedule a recurring (daily, weekdays, weekly) or one-time background Neo job such as a morning news briefing or daily reminder.",
                inputSchemaJson = """{"type":"object","properties":{"title":{"type":"string","description":"Short name for the job"},"prompt":{"type":"string","description":"Search query or reminder prompt to run"},"hour":{"type":"integer","description":"Hour in 24h format (0-23)"},"minute":{"type":"integer","description":"Minute (0-59)"},"frequency":{"type":"string","description":"'daily', 'weekdays', 'weekly', or 'once'"},"use_web_search":{"type":"boolean","description":"True to fetch live web briefings, false for offline reminder"}},"required":["title","prompt","hour"]}"""
            ),
            McpToolDefinition(
                name = "list_scheduled_tasks",
                description = "List all active and paused scheduled Neo background jobs with their IDs and schedules.",
                inputSchemaJson = """{"type":"object","properties":{}}"""
            ),
            McpToolDefinition(
                name = "cancel_scheduled_task",
                description = "Cancel and delete a scheduled Neo background job by its task_id.",
                inputSchemaJson = """{"type":"object","properties":{"task_id":{"type":"string","description":"The task ID returned by schedule_task or list_scheduled_tasks"}},"required":["task_id"]}"""
            )
        )

        /**
         * Pure helper converting day strings ("MON", "Tuesday", "weekdays", etc.) into
         * [Calendar] day constants for Android's [AlarmClock.EXTRA_DAYS].
         */
        fun parseAlarmDays(days: List<String>): List<Int> {
            val out = linkedSetOf<Int>()
            for (raw in days) {
                when (raw.trim().lowercase(Locale.US)) {
                    "sun", "sunday" -> out += Calendar.SUNDAY
                    "mon", "monday" -> out += Calendar.MONDAY
                    "tue", "tues", "tuesday" -> out += Calendar.TUESDAY
                    "wed", "wednesday" -> out += Calendar.WEDNESDAY
                    "thu", "thur", "thurs", "thursday" -> out += Calendar.THURSDAY
                    "fri", "friday" -> out += Calendar.FRIDAY
                    "sat", "saturday" -> out += Calendar.SATURDAY
                    "weekdays", "weekday" -> {
                        out += listOf(
                            Calendar.MONDAY,
                            Calendar.TUESDAY,
                            Calendar.WEDNESDAY,
                            Calendar.THURSDAY,
                            Calendar.FRIDAY
                        )
                    }
                    "weekend", "weekends" -> {
                        out += listOf(Calendar.SATURDAY, Calendar.SUNDAY)
                    }
                    "daily", "everyday" -> {
                        out += listOf(
                            Calendar.SUNDAY,
                            Calendar.MONDAY,
                            Calendar.TUESDAY,
                            Calendar.WEDNESDAY,
                            Calendar.THURSDAY,
                            Calendar.FRIDAY,
                            Calendar.SATURDAY
                        )
                    }
                }
            }
            return out.toList()
        }

        /**
         * Pure helper building a standard Android geo: or google.navigation: URI string.
         */
        fun buildMapsUri(query: String, mode: String = "search"): String {
            val encoded = java.net.URLEncoder.encode(query.trim(), "UTF-8").replace("+", "%20")
            val navMode = when (mode.trim().lowercase(Locale.US)) {
                "drive", "driving", "car", "navigate", "directions" -> "d"
                "walk", "walking" -> "w"
                "bike", "bicycling", "cycling" -> "b"
                "two_wheeler", "motorcycle" -> "l"
                else -> null
            }
            return if (navMode != null) {
                "google.navigation:q=$encoded&mode=$navMode"
            } else {
                "geo:0,0?q=$encoded"
            }
        }

        /**
         * Pure helper building a universal clickable https://www.google.com/maps/... link
         * that opens directly in the Google Maps Android app (via App Links) or browser.
         */
        fun buildGoogleMapsWebUrl(query: String, mode: String = "search"): String {
            val encoded = java.net.URLEncoder.encode(query.trim(), "UTF-8").replace("+", "%20")
            return when (mode.trim().lowercase(Locale.US)) {
                "drive", "driving", "car" ->
                    "https://www.google.com/maps/dir/?api=1&destination=$encoded&travelmode=driving"
                "walk", "walking" ->
                    "https://www.google.com/maps/dir/?api=1&destination=$encoded&travelmode=walking"
                "bike", "bicycling", "cycling" ->
                    "https://www.google.com/maps/dir/?api=1&destination=$encoded&travelmode=bicycling"
                "transit" ->
                    "https://www.google.com/maps/dir/?api=1&destination=$encoded&travelmode=transit"
                "navigate", "directions" ->
                    "https://www.google.com/maps/dir/?api=1&destination=$encoded"
                else ->
                    "https://www.google.com/maps/search/?api=1&query=$encoded"
            }
        }

        /**
         * Pure helper parsing common ISO-8601 date-time formats into epoch millis.
         */
        fun parseIsoDateTimeMillis(
            raw: String,
            timeZone: TimeZone = TimeZone.getDefault()
        ): Long? {
            val cleaned = raw.trim()
            if (cleaned.isEmpty()) return null
            val patterns = listOf(
                "yyyy-MM-dd'T'HH:mm:ssXXX",
                "yyyy-MM-dd'T'HH:mmXXX",
                "yyyy-MM-dd'T'HH:mm:ss",
                "yyyy-MM-dd'T'HH:mm",
                "yyyy-MM-dd HH:mm:ss",
                "yyyy-MM-dd HH:mm",
                "yyyy-MM-dd"
            )
            for (pattern in patterns) {
                val parsed = runCatching {
                    SimpleDateFormat(pattern, Locale.US).apply {
                        isLenient = false
                        if (!pattern.contains("XXX")) {
                            this.timeZone = timeZone
                        }
                    }.parse(cleaned)?.time
                }.getOrNull()
                if (parsed != null) return parsed
            }
            return null
        }

        fun formatDurationSeconds(seconds: Int): String {
            val hrs = seconds / 3600
            val mins = (seconds % 3600) / 60
            val secs = seconds % 60
            return buildList {
                if (hrs > 0) add("${hrs}h")
                if (mins > 0) add("${mins}m")
                if (secs > 0 || isEmpty()) add("${secs}s")
            }.joinToString(" ")
        }
    }
}
