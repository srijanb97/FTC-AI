package com.localside.ai.ui.components

import java.util.Locale

object FormatUtils {
    fun formatBytes(bytes: Long): String {
        if (bytes <= 0L) return "0 B"
        val kb = 1024.0
        val mb = kb * 1024.0
        val gb = mb * 1024.0
        return when {
            bytes >= gb -> String.format(Locale.US, "%.2f GB", bytes / gb)
            bytes >= mb -> String.format(Locale.US, "%.0f MB", bytes / mb)
            bytes >= kb -> String.format(Locale.US, "%.0f KB", bytes / kb)
            else -> "$bytes B"
        }
    }

    fun formatSpeed(bytesPerSec: Long): String {
        if (bytesPerSec <= 0L) return ""
        return "${formatBytes(bytesPerSec)}/s"
    }

    fun formatTps(tps: Double): String {
        if (tps <= 0.0) return "--"
        return String.format(Locale.US, "%.1f tok/s", tps)
    }

    fun formatTtft(ms: Long): String {
        if (ms <= 0L) return "--"
        return if (ms >= 1000L) {
            String.format(Locale.US, "%.2fs", ms / 1000.0)
        } else {
            "${ms}ms"
        }
    }
}
