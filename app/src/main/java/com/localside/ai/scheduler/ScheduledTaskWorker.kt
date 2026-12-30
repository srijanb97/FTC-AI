package com.localside.ai.scheduler

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.localside.ai.LocalSideApplication
import com.localside.ai.MainActivity
import com.localside.ai.search.WebSearchClient
import com.localside.ai.search.WebSourceSerializer
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Battery-friendly background worker for Neo's v2 Scheduled Jobs:
 * - For web-enabled briefings (e.g., daily morning news/weather/research), runs Neo Search in the
 *   background, saves a crisp briefing session into Neo's local chat history, and posts a tap-to-open
 *   notification.
 * - For offline reminders/prompts, saves the scheduled prompt and posts an actionable notification
 *   that opens Neo straight into the chat.
 */
class ScheduledTaskWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val taskId = inputData.getString(KEY_TASK_ID) ?: return Result.success()
        val isManual = inputData.getBoolean(KEY_MANUAL_TRIGGER, false)
        val app = applicationContext as? LocalSideApplication ?: return Result.success()
        val container = app.container
        val taskManager = container.scheduledTaskManager
        val task = taskManager.getTask(taskId) ?: return Result.success()

        if (!task.enabled && !isManual) {
            return Result.success()
        }

        // For WEEKDAYS tasks (scheduled on a 24h periodic interval), skip weekends unless manually run
        if (!isManual && task.frequency == TaskFrequency.WEEKDAYS) {
            val dow = Calendar.getInstance().get(Calendar.DAY_OF_WEEK)
            if (dow == Calendar.SATURDAY || dow == Calendar.SUNDAY) {
                return Result.success()
            }
        }

        val currentSettings = container.settingsStore.settings.value
        val timeStamp = SimpleDateFormat("MMM d · h:mm a", Locale.US).format(Date())

        var sessionId: Long? = null
        var notifBody = task.prompt
        var summaryText = "Triggered at $timeStamp"
        var promptToRunOnTap: String? = null

        if (task.useWebSearch) {
            val searchRes = runCatching {
                container.webSearchClient.search(
                    query = task.prompt,
                    customSearxngBaseUrl = currentSettings.customSearchUrl,
                    maxResults = currentSettings.webSearchDepth.coerceIn(3, 5),
                    tavilyApiKey = currentSettings.tavilyApiKey,
                    braveApiKey = currentSettings.braveSearchApiKey
                )
            }.getOrNull()

            val sources = searchRes?.getOrNull()?.sources.orEmpty()
            val providerName = searchRes?.getOrNull()?.providerName ?: "Neo Search"

            val briefingText = if (sources.isNotEmpty()) {
                buildString {
                    appendLine("${task.title} ($timeStamp)")
                    appendLine()
                    sources.forEachIndexed { idx, src ->
                        appendLine("${idx + 1}. ${src.title} [${idx + 1}]")
                        val excerpt = src.pageExcerpt.ifBlank { src.snippet }.take(240).trim()
                        if (excerpt.isNotBlank()) {
                            appendLine(excerpt)
                        }
                        appendLine()
                    }
                    append("Ask a follow-up below for a deeper offline summary with your local AI model.")
                }.trim()
            } else {
                "Scheduled briefing ran at $timeStamp, but live web sources were unavailable offline. Tap to ask Neo directly."
            }

            sessionId = runCatching {
                val session = container.database.createSession(
                    title = "${task.title} (${SimpleDateFormat("MMM d", Locale.US).format(Date())})",
                    modelId = currentSettings.selectedChatModelId
                )
                container.database.insertMessage(
                    sessionId = session.id,
                    isUser = true,
                    content = "[Scheduled · ${task.scheduleSummary}] ${task.prompt}"
                )
                container.database.insertMessage(
                    sessionId = session.id,
                    isUser = false,
                    content = briefingText,
                    modelName = providerName,
                    backendLabel = "Scheduled",
                    sourcesJson = WebSourceSerializer.toJson(sources)
                )
                session.id
            }.onFailure { err ->
                Log.w(TAG, "Failed to persist scheduled briefing: ${err.message}")
            }.getOrNull()

            notifBody = if (sources.isNotEmpty()) {
                sources.take(2).joinToString(" · ") { it.title }
            } else {
                briefingText
            }
            summaryText = if (sources.isNotEmpty()) {
                "Fetched ${sources.size} sources at $timeStamp"
            } else {
                "No web sources available at $timeStamp"
            }
        } else {
            // Reminder / offline prompt: tapping the notification opens Neo and runs/loads the prompt
            promptToRunOnTap = task.prompt
            notifBody = task.prompt
            summaryText = "Reminder sent at $timeStamp"
        }

        taskManager.recordRunOutcome(
            taskId = task.id,
            summary = summaryText,
            sessionId = sessionId,
            disableAfterOnce = !isManual
        )

        postTaskNotification(
            task = task,
            body = notifBody,
            sessionId = sessionId,
            promptToRun = promptToRunOnTap
        )

        return Result.success()
    }

    private fun postTaskNotification(
        task: ScheduledTaskSpec,
        body: String,
        sessionId: Long?,
        promptToRun: String?
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                applicationContext,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }

        val nm = applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            ?: return

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Neo Scheduled Tasks",
                NotificationManager.IMPORTANCE_DEFAULT
            ).apply {
                description = "Daily AI briefings, web digests, and scheduled reminders"
            }
            nm.createNotificationChannel(channel)
        }

        val tapIntent = Intent(applicationContext, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            if (sessionId != null) {
                putExtra(EXTRA_OPEN_SESSION_ID, sessionId)
            }
            if (!promptToRun.isNullOrBlank()) {
                putExtra(EXTRA_RUN_SCHEDULED_PROMPT, promptToRun)
            }
            putExtra(EXTRA_SCHEDULED_TITLE, task.title)
        }
        val pi = PendingIntent.getActivity(
            applicationContext,
            task.id.hashCode(),
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(applicationContext, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle(task.title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setAutoCancel(true)
            .setContentIntent(pi)
            .build()

        nm.notify(task.id.hashCode(), notification)
    }

    companion object {
        private const val TAG = "ScheduledTaskWorker"
        const val CHANNEL_ID = "neo_scheduled_tasks"
        const val KEY_TASK_ID = "task_id"
        const val KEY_MANUAL_TRIGGER = "manual_trigger"
        const val EXTRA_OPEN_SESSION_ID = "com.localside.ai.EXTRA_OPEN_SESSION_ID"
        const val EXTRA_RUN_SCHEDULED_PROMPT = "com.localside.ai.EXTRA_RUN_SCHEDULED_PROMPT"
        const val EXTRA_SCHEDULED_TITLE = "com.localside.ai.EXTRA_SCHEDULED_TITLE"
    }
}
