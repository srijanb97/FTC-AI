package com.localside.ai.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.localside.ai.LocalSideApplication
import com.localside.ai.MainActivity
import com.localside.ai.R
import com.localside.ai.data.DownloadStatus
import com.localside.ai.data.ModelEntry
import com.localside.ai.ui.components.FormatUtils
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Foreground Service (dataSync) that keeps large on-device model downloads alive
 * when the user switches to another app or locks the screen, preventing Android
 * from freezing the process or severing TCP sockets ("Software caused connection abort").
 */
class ModelDownloadService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var observerJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var lastNotificationUpdateMs: Long = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val repo = (application as LocalSideApplication).container.modelRepository

        if (intent?.action == ACTION_PAUSE_ALL) {
            repo.pauseAllDownloads()
            stopSelfCleanly()
            return START_NOT_STICKY
        }

        // Promote to foreground immediately so Android 12–16+ never throws ForegroundServiceDidNotStartInTimeException
        val active = repo.models.value.filter { it.downloadProgress.status == DownloadStatus.DOWNLOADING }
        val initialNotification = buildNotification(active)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    initialNotification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                )
            } else {
                startForeground(NOTIFICATION_ID, initialNotification)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Unable to enter foreground mode: ${t.message}")
            stopSelf()
            return START_NOT_STICKY
        }

        acquireWakeLock()
        startObservingDownloads()

        return START_NOT_STICKY
    }

    private fun startObservingDownloads() {
        if (observerJob?.isActive == true) return
        val repo = (application as LocalSideApplication).container.modelRepository
        val nm = getSystemService(NotificationManager::class.java)

        observerJob = serviceScope.launch {
            var emptyGraceJob: Job? = null
            repo.models.collect { allModels ->
                val downloading = allModels.filter { it.downloadProgress.status == DownloadStatus.DOWNLOADING }
                if (downloading.isEmpty()) {
                    if (emptyGraceJob?.isActive != true) {
                        emptyGraceJob = serviceScope.launch {
                            delay(1_200L)
                            val stillEmpty = repo.models.value.none {
                                it.downloadProgress.status == DownloadStatus.DOWNLOADING
                            }
                            if (stillEmpty) {
                                stopSelfCleanly()
                            }
                        }
                    }
                } else {
                    emptyGraceJob?.cancel()
                    emptyGraceJob = null
                    val now = System.currentTimeMillis()
                    if (now - lastNotificationUpdateMs >= 450L) {
                        lastNotificationUpdateMs = now
                        runCatching {
                            nm.notify(NOTIFICATION_ID, buildNotification(downloading))
                        }
                    }
                }
            }
        }
    }

    private fun buildNotification(downloading: List<ModelEntry>): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val pauseIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, ModelDownloadService::class.java).apply {
                action = ACTION_PAUSE_ALL
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val primary = downloading.firstOrNull()
        val title = when {
            primary == null -> "FTC-AI · Preparing model download..."
            downloading.size == 1 -> "Downloading ${primary.spec.name}"
            else -> "Downloading ${downloading.size} AI models"
        }

        val progress = primary?.downloadProgress
        val pct = ((progress?.fraction ?: 0f) * 100).toInt().coerceIn(0, 100)
        val hasTotal = (progress?.totalBytes ?: 0L) > 0L

        val contentText = if (progress != null) {
            buildString {
                append(FormatUtils.formatBytes(progress.bytesDownloaded))
                if (hasTotal) {
                    append(" / ")
                    append(FormatUtils.formatBytes(progress.totalBytes))
                    append(" ($pct%)")
                }
                if (progress.speedBytesPerSec > 0L) {
                    append(" · ")
                    append(FormatUtils.formatSpeed(progress.speedBytesPerSec))
                }
            }
        } else {
            "Keeping download active in background..."
        }

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_ftc_neon_mono)
            .setContentTitle(title)
            .setContentText(contentText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openAppIntent)
            .addAction(0, "Pause", pauseIntent)

        if (hasTotal) {
            builder.setProgress(100, pct, false)
        } else {
            builder.setProgress(0, 0, true)
        }

        return builder.build()
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "Model Downloads",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "Shows progress while FTC-AI downloads models in the background."
                    setShowBadge(false)
                }
                nm.createNotificationChannel(channel)
            }
        }
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        runCatching {
            val pm = getSystemService(PowerManager::class.java)
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "FTC-AI:ModelDownload").apply {
                setReferenceCounted(false)
                acquire(2 * 60 * 60 * 1000L) // 2 hour safety ceiling
            }
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        }
        wakeLock = null
    }

    private fun stopSelfCleanly() {
        releaseWakeLock()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        observerJob?.cancel()
        serviceScope.cancel()
        releaseWakeLock()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "ModelDownloadService"
        private const val CHANNEL_ID = "ftc_ai_model_downloads"
        private const val NOTIFICATION_ID = 4102
        const val ACTION_PAUSE_ALL = "com.localside.ai.action.PAUSE_ALL_DOWNLOADS"

        fun start(context: Context) {
            runCatching {
                val intent = Intent(context.applicationContext, ModelDownloadService::class.java)
                ContextCompat.startForegroundService(context.applicationContext, intent)
            }.onFailure { err ->
                Log.w(TAG, "Could not start foreground download service: ${err.message}")
            }
        }
    }
}
