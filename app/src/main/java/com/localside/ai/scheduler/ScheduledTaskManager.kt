package com.localside.ai.scheduler

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class TaskFrequency(val label: String) {
    DAILY("Daily"),
    WEEKDAYS("Weekdays"),
    WEEKLY("Weekly"),
    ONCE("Once");

    companion object {
        fun fromString(raw: String?): TaskFrequency {
            return when (raw?.trim()?.lowercase(Locale.US)) {
                "weekday", "weekdays", "mon-fri", "workdays" -> WEEKDAYS
                "weekly", "week" -> WEEKLY
                "once", "one_off", "one-time", "onetime", "single" -> ONCE
                else -> DAILY
            }
        }
    }
}

data class ScheduledTaskSpec(
    val id: String,
    val title: String,
    val prompt: String,
    val hour: Int,
    val minute: Int,
    val frequency: TaskFrequency = TaskFrequency.DAILY,
    val useWebSearch: Boolean = true,
    val enabled: Boolean = true,
    val createdAtMs: Long = System.currentTimeMillis(),
    val lastRunAtMs: Long = 0L,
    val lastResultSummary: String = "",
    val lastSessionId: Long? = null
) {
    val formattedTime: String
        get() = formatHourMinute(hour, minute)

    val scheduleSummary: String
        get() = "${frequency.label} · $formattedTime" + if (useWebSearch) " · Web" else " · Reminder"

    companion object {
        fun formatHourMinute(hour: Int, minute: Int): String {
            val h = hour.coerceIn(0, 23)
            val m = minute.coerceIn(0, 59)
            val amPm = if (h < 12) "AM" else "PM"
            val hour12 = when {
                h == 0 -> 12
                h > 12 -> h - 12
                else -> h
            }
            return String.format(Locale.US, "%d:%02d %s", hour12, m, amPm)
        }
    }
}

/**
 * Persists and schedules recurring or one-time Neo background tasks using AndroidX WorkManager.
 * Uses battery-friendly WorkManager (zero SCHEDULE_EXACT_ALARM Play Store policy friction) and
 * survives device reboots automatically.
 */
class ScheduledTaskManager(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _tasks = MutableStateFlow(loadTasks())
    val tasks: StateFlow<List<ScheduledTaskSpec>> = _tasks.asStateFlow()

    fun listTasks(): List<ScheduledTaskSpec> = _tasks.value

    fun getTask(taskId: String): ScheduledTaskSpec? = _tasks.value.firstOrNull { it.id == taskId }

    fun createTask(
        title: String,
        prompt: String,
        hour: Int,
        minute: Int,
        frequency: TaskFrequency = TaskFrequency.DAILY,
        useWebSearch: Boolean = true
    ): ScheduledTaskSpec {
        val cleanTitle = title.trim().ifBlank { prompt.trim().take(36).ifBlank { "Scheduled Task" } }
        val cleanPrompt = prompt.trim().ifBlank { cleanTitle }
        val spec = ScheduledTaskSpec(
            id = "job_${UUID.randomUUID().toString().take(8)}",
            title = cleanTitle,
            prompt = cleanPrompt,
            hour = hour.coerceIn(0, 23),
            minute = minute.coerceIn(0, 59),
            frequency = frequency,
            useWebSearch = useWebSearch,
            enabled = true,
            createdAtMs = System.currentTimeMillis()
        )
        val updated = _tasks.value + spec
        persist(updated)
        enqueueWork(spec)
        return spec
    }

    fun toggleTask(taskId: String, enabled: Boolean): ScheduledTaskSpec? {
        val existing = getTask(taskId) ?: return null
        val updatedItem = existing.copy(enabled = enabled)
        val updated = _tasks.value.map { if (it.id == taskId) updatedItem else it }
        persist(updated)
        if (enabled) {
            enqueueWork(updatedItem)
        } else {
            cancelWork(taskId)
        }
        return updatedItem
    }

    fun deleteTask(taskId: String): Boolean {
        val existed = _tasks.value.any { it.id == taskId }
        if (!existed) return false
        cancelWork(taskId)
        persist(_tasks.value.filterNot { it.id == taskId })
        return true
    }

    fun recordRunOutcome(
        taskId: String,
        summary: String,
        sessionId: Long?,
        disableAfterOnce: Boolean = false
    ) {
        val updated = _tasks.value.map { task ->
            if (task.id == taskId) {
                task.copy(
                    lastRunAtMs = System.currentTimeMillis(),
                    lastResultSummary = summary.take(220),
                    lastSessionId = sessionId ?: task.lastSessionId,
                    enabled = if (disableAfterOnce && task.frequency == TaskFrequency.ONCE) false else task.enabled
                )
            } else {
                task
            }
        }
        persist(updated)
    }

    fun runNow(taskId: String): Boolean {
        val spec = getTask(taskId) ?: return false
        val input = Data.Builder()
            .putString(ScheduledTaskWorker.KEY_TASK_ID, spec.id)
            .putBoolean(ScheduledTaskWorker.KEY_MANUAL_TRIGGER, true)
            .build()
        val request = OneTimeWorkRequestBuilder<ScheduledTaskWorker>()
            .setInputData(input)
            .addTag(workNameFor(spec.id))
            .build()
        runCatching {
            WorkManager.getInstance(appContext).enqueueUniqueWork(
                "${workNameFor(spec.id)}_now",
                ExistingWorkPolicy.REPLACE,
                request
            )
        }.onFailure { err ->
            Log.w(TAG, "Failed to enqueue immediate run for ${spec.id}: ${err.message}")
        }
        return true
    }

    private fun enqueueWork(spec: ScheduledTaskSpec) {
        val delayMs = computeInitialDelayMs(
            nowMillis = System.currentTimeMillis(),
            hour = spec.hour,
            minute = spec.minute,
            frequency = spec.frequency
        )
        val input = Data.Builder()
            .putString(ScheduledTaskWorker.KEY_TASK_ID, spec.id)
            .build()
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(if (spec.useWebSearch) NetworkType.CONNECTED else NetworkType.NOT_REQUIRED)
            .build()
        val uniqueName = workNameFor(spec.id)

        runCatching {
            val wm = WorkManager.getInstance(appContext)
            when (spec.frequency) {
                TaskFrequency.ONCE -> {
                    val req = OneTimeWorkRequestBuilder<ScheduledTaskWorker>()
                        .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
                        .setInputData(input)
                        .setConstraints(constraints)
                        .addTag(uniqueName)
                        .build()
                    wm.enqueueUniqueWork(uniqueName, ExistingWorkPolicy.REPLACE, req)
                }
                TaskFrequency.WEEKLY -> {
                    val req = PeriodicWorkRequestBuilder<ScheduledTaskWorker>(7, TimeUnit.DAYS)
                        .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
                        .setInputData(input)
                        .setConstraints(constraints)
                        .addTag(uniqueName)
                        .build()
                    wm.enqueueUniquePeriodicWork(uniqueName, ExistingPeriodicWorkPolicy.UPDATE, req)
                }
                TaskFrequency.DAILY,
                TaskFrequency.WEEKDAYS -> {
                    val req = PeriodicWorkRequestBuilder<ScheduledTaskWorker>(24, TimeUnit.HOURS)
                        .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
                        .setInputData(input)
                        .setConstraints(constraints)
                        .addTag(uniqueName)
                        .build()
                    wm.enqueueUniquePeriodicWork(uniqueName, ExistingPeriodicWorkPolicy.UPDATE, req)
                }
            }
        }.onFailure { err ->
            Log.w(TAG, "Failed to schedule WorkManager job ${spec.id}: ${err.message}")
        }
    }

    private fun cancelWork(taskId: String) {
        runCatching {
            WorkManager.getInstance(appContext).cancelUniqueWork(workNameFor(taskId))
        }.onFailure { err ->
            Log.w(TAG, "Failed to cancel WorkManager job $taskId: ${err.message}")
        }
    }

    private fun loadTasks(): List<ScheduledTaskSpec> {
        val raw = prefs.getString(KEY_TASKS_JSON, null) ?: return emptyList()
        return runCatching {
            val arr = JsonParser.parseString(raw).asJsonArray
            buildList {
                for (el in arr) {
                    if (!el.isJsonObject) continue
                    val obj = el.asJsonObject
                    val id = obj.get("id")?.asString ?: continue
                    val title = obj.get("title")?.asString.orEmpty()
                    val prompt = obj.get("prompt")?.asString.orEmpty()
                    val hour = obj.get("hour")?.asInt ?: 8
                    val minute = obj.get("minute")?.asInt ?: 0
                    val freq = TaskFrequency.fromString(obj.get("frequency")?.asString)
                    val useWeb = obj.get("useWebSearch")?.asBoolean ?: true
                    val enabled = obj.get("enabled")?.asBoolean ?: true
                    val createdAt = obj.get("createdAtMs")?.asLong ?: 0L
                    val lastRunAt = obj.get("lastRunAtMs")?.asLong ?: 0L
                    val lastSummary = obj.get("lastResultSummary")?.asString.orEmpty()
                    val lastSession = obj.get("lastSessionId")?.takeIf { !it.isJsonNull }?.asLong
                    add(
                        ScheduledTaskSpec(
                            id = id,
                            title = title,
                            prompt = prompt,
                            hour = hour.coerceIn(0, 23),
                            minute = minute.coerceIn(0, 59),
                            frequency = freq,
                            useWebSearch = useWeb,
                            enabled = enabled,
                            createdAtMs = createdAt,
                            lastRunAtMs = lastRunAt,
                            lastResultSummary = lastSummary,
                            lastSessionId = lastSession
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun persist(tasks: List<ScheduledTaskSpec>) {
        val arr = JsonArray()
        tasks.forEach { t ->
            arr.add(
                JsonObject().apply {
                    addProperty("id", t.id)
                    addProperty("title", t.title)
                    addProperty("prompt", t.prompt)
                    addProperty("hour", t.hour)
                    addProperty("minute", t.minute)
                    addProperty("frequency", t.frequency.name)
                    addProperty("useWebSearch", t.useWebSearch)
                    addProperty("enabled", t.enabled)
                    addProperty("createdAtMs", t.createdAtMs)
                    addProperty("lastRunAtMs", t.lastRunAtMs)
                    addProperty("lastResultSummary", t.lastResultSummary)
                    if (t.lastSessionId != null) {
                        addProperty("lastSessionId", t.lastSessionId)
                    }
                }
            )
        }
        prefs.edit().putString(KEY_TASKS_JSON, arr.toString()).apply()
        _tasks.value = tasks
    }

    companion object {
        private const val TAG = "ScheduledTaskManager"
        private const val PREFS_NAME = "localside_scheduled_tasks"
        private const val KEY_TASKS_JSON = "tasks_json"

        fun workNameFor(taskId: String): String = "neo_sched_$taskId"

        /**
         * Pure scheduling helper: computes milliseconds from [nowMillis] until the next
         * occurrence of [hour]:[minute] in [timeZone], skipping Saturday/Sunday for [TaskFrequency.WEEKDAYS].
         */
        fun computeInitialDelayMs(
            nowMillis: Long,
            hour: Int,
            minute: Int,
            frequency: TaskFrequency,
            timeZone: TimeZone = TimeZone.getDefault()
        ): Long {
            val target = Calendar.getInstance(timeZone).apply {
                timeInMillis = nowMillis
                set(Calendar.HOUR_OF_DAY, hour.coerceIn(0, 23))
                set(Calendar.MINUTE, minute.coerceIn(0, 59))
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            if (target.timeInMillis <= nowMillis + 5_000L) {
                target.add(Calendar.DAY_OF_YEAR, 1)
            }
            if (frequency == TaskFrequency.WEEKDAYS) {
                while (
                    target.get(Calendar.DAY_OF_WEEK) == Calendar.SATURDAY ||
                    target.get(Calendar.DAY_OF_WEEK) == Calendar.SUNDAY
                ) {
                    target.add(Calendar.DAY_OF_YEAR, 1)
                }
            }
            return (target.timeInMillis - nowMillis).coerceAtLeast(15_000L)
        }
    }
}
