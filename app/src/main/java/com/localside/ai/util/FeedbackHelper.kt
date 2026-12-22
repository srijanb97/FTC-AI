package com.localside.ai.util

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import com.google.android.play.core.review.ReviewManagerFactory
import com.localside.ai.BuildConfig
import com.localside.ai.engine.DeviceHardwareProfile
import java.net.URLEncoder
import java.util.Locale

enum class FeedbackCategory(
    val label: String,
    val githubLabel: String,
    val titlePrefix: String,
    val placeholder: String
) {
    BUG(
        label = "Bug",
        githubLabel = "bug",
        titlePrefix = "[Bug]",
        placeholder = "What happened, which model were you using, and how can we reproduce it?"
    ),
    FEATURE(
        label = "Feature",
        githubLabel = "enhancement",
        titlePrefix = "[Feature]",
        placeholder = "What feature or workflow would make Neo more useful for you?"
    ),
    PERFORMANCE(
        label = "Model / Speed",
        githubLabel = "performance",
        titlePrefix = "[Model/Speed]",
        placeholder = "Share model name, token speed, memory behavior, or answer quality notes..."
    ),
    GENERAL(
        label = "General",
        githubLabel = "feedback",
        titlePrefix = "[Feedback]",
        placeholder = "Tell us what you love or what we can polish next..."
    )
}

data class DeviceDiagnostics(
    val appVersion: String,
    val androidRelease: String,
    val sdkInt: Int,
    val deviceSummary: String,
    val hardwareSummary: String,
    val activeModelName: String? = null,
    val activeBackendLabel: String? = null
) {
    fun toCompactLine(): String {
        val modelPart = activeModelName?.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
        return "Neo v$appVersion · Android $androidRelease (API $sdkInt) · $deviceSummary · $hardwareSummary$modelPart"
    }

    fun toMarkdownBlock(): String = buildString {
        appendLine("### Device Diagnostics (No chat data included)")
        appendLine("- **App**: Neo v$appVersion")
        appendLine("- **Android**: $androidRelease (API $sdkInt)")
        appendLine("- **Device**: $deviceSummary")
        appendLine("- **Hardware**: $hardwareSummary")
        if (!activeModelName.isNullOrBlank()) {
            val backend = activeBackendLabel?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
            appendLine("- **Active Model**: $activeModelName$backend")
        }
    }.trim()
}

/**
 * Play Store In-App Review & structured user feedback helper for Neo.
 *
 * - Uses Google Play In-App Review API (`ReviewManagerFactory`) for frictionless ratings
 *   without leaving the app, with graceful fallback to the Google Play Store listing.
 * - Supports pre-filled GitHub issue submission and Android Share/Email feedback with
 *   optional anonymized device diagnostics (never includes chats, memories, or files).
 */
object FeedbackHelper {
    const val GITHUB_REPO_URL = "https://github.com/srijanb97/FTC-AI"
    const val SUPPORT_EMAIL = "srijanb1997@gmail.com"
    const val RELEASE_PACKAGE_ID = "com.localside.ai"
    const val MIN_REPLIES_FOR_AUTO_REVIEW = 5
    const val REVIEW_PROMPT_COOLDOWN_MS = 30L * 24L * 60L * 60L * 1000L // 30 days

    fun releasePackageId(rawPackageName: String = BuildConfig.APPLICATION_ID): String {
        return rawPackageName.removeSuffix(".debug").ifBlank { RELEASE_PACKAGE_ID }
    }

    fun buildPlayStoreMarketUri(rawPackageName: String = BuildConfig.APPLICATION_ID): String {
        return "market://details?id=${releasePackageId(rawPackageName)}"
    }

    fun buildPlayStoreWebUrl(rawPackageName: String = BuildConfig.APPLICATION_ID): String {
        return "https://play.google.com/store/apps/details?id=${releasePackageId(rawPackageName)}"
    }

    /**
     * Returns true when the user has meaningfully used Neo (>= [MIN_REPLIES_FOR_AUTO_REVIEW]
     * completed replies) and hasn't been prompted in the last 30 days.
     */
    fun shouldTriggerInAppReview(
        completedReplyCount: Int,
        lastReviewPromptAtMs: Long,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        if (completedReplyCount < MIN_REPLIES_FOR_AUTO_REVIEW) return false
        if (lastReviewPromptAtMs > 0L && (nowMs - lastReviewPromptAtMs) < REVIEW_PROMPT_COOLDOWN_MS) {
            return false
        }
        return true
    }

    fun buildDiagnostics(
        hardwareProfile: DeviceHardwareProfile,
        activeModelName: String? = null,
        activeBackendLabel: String? = null
    ): DeviceDiagnostics {
        val device = listOf(hardwareProfile.manufacturer, hardwareProfile.model)
            .filter { it.isNotBlank() }
            .joinToString(" ")
            .ifBlank { "Android Device" }
        return DeviceDiagnostics(
            appVersion = BuildConfig.VERSION_NAME.removeSuffix("-debug"),
            androidRelease = Build.VERSION.RELEASE ?: "Unknown",
            sdkInt = Build.VERSION.SDK_INT,
            deviceSummary = device,
            hardwareSummary = hardwareProfile.shortHardwareSummary,
            activeModelName = activeModelName,
            activeBackendLabel = activeBackendLabel
        )
    }

    fun buildFormattedFeedbackBody(
        category: FeedbackCategory,
        message: String,
        diagnostics: DeviceDiagnostics?,
        includeDiagnostics: Boolean
    ): String {
        val cleanMsg = message.trim()
        return buildString {
            appendLine("Category: ${category.label}")
            appendLine()
            if (cleanMsg.isNotBlank()) {
                appendLine(cleanMsg)
            } else {
                appendLine("(Describe your feedback here)")
            }
            if (includeDiagnostics && diagnostics != null) {
                appendLine()
                appendLine("---")
                append(diagnostics.toMarkdownBlock())
            }
        }.trim()
    }

    fun buildGitHubIssueUrl(
        category: FeedbackCategory,
        message: String,
        diagnostics: DeviceDiagnostics?,
        includeDiagnostics: Boolean
    ): String {
        val firstLine = message.trim()
            .lineSequence()
            .firstOrNull { it.isNotBlank() }
            ?.take(64)
            ?: "${category.label} report from Android app"
        val title = "${category.titlePrefix} $firstLine"
        val body = buildFormattedFeedbackBody(category, message, diagnostics, includeDiagnostics)
        val encodedTitle = URLEncoder.encode(title, "UTF-8")
        val encodedBody = URLEncoder.encode(body, "UTF-8")
        val encodedLabel = URLEncoder.encode(category.githubLabel, "UTF-8")
        return "$GITHUB_REPO_URL/issues/new?title=$encodedTitle&body=$encodedBody&labels=$encodedLabel"
    }

    /**
     * Launches Google Play's native In-App Review dialog.
     *
     * When [openStoreFallbackOnFailure] is true (explicit user tap in Settings / Feedback sheet),
     * falls back to opening the Play Store listing if the Play Review API is unavailable
     * (e.g., sideloaded build or unsupported store environment).
     * When false (background automatic prompt), fails silently per Google Play UX guidelines.
     */
    fun launchInAppReview(
        activity: Activity?,
        openStoreFallbackOnFailure: Boolean,
        onFinished: ((usedFallbackStore: Boolean) -> Unit)? = null
    ) {
        if (activity == null || activity.isFinishing || activity.isDestroyed) {
            onFinished?.invoke(false)
            return
        }
        runCatching {
            val manager = ReviewManagerFactory.create(activity)
            val request = manager.requestReviewFlow()
            request.addOnCompleteListener { task ->
                if (task.isSuccessful) {
                    val reviewInfo = task.result
                    val flow = manager.launchReviewFlow(activity, reviewInfo)
                    flow.addOnCompleteListener {
                        onFinished?.invoke(false)
                    }
                } else if (openStoreFallbackOnFailure) {
                    openPlayStoreListing(activity)
                    onFinished?.invoke(true)
                } else {
                    onFinished?.invoke(false)
                }
            }
        }.onFailure {
            if (openStoreFallbackOnFailure) {
                openPlayStoreListing(activity)
                onFinished?.invoke(true)
            } else {
                onFinished?.invoke(false)
            }
        }
    }

    fun openPlayStoreListing(context: Context): Boolean {
        val marketIntent = Intent(Intent.ACTION_VIEW, Uri.parse(buildPlayStoreMarketUri(context.packageName))).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val openedMarket = runCatching {
            context.startActivity(marketIntent)
            true
        }.getOrDefault(false)
        if (openedMarket) return true

        val webIntent = Intent(Intent.ACTION_VIEW, Uri.parse(buildPlayStoreWebUrl(context.packageName))).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(webIntent)
            true
        }.getOrDefault(false)
    }

    fun openGitHubFeedback(
        context: Context,
        category: FeedbackCategory,
        message: String,
        diagnostics: DeviceDiagnostics?,
        includeDiagnostics: Boolean
    ): Boolean {
        val url = buildGitHubIssueUrl(category, message, diagnostics, includeDiagnostics)
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    fun shareFeedbackText(
        context: Context,
        category: FeedbackCategory,
        message: String,
        diagnostics: DeviceDiagnostics?,
        includeDiagnostics: Boolean
    ): Boolean {
        val subject = "Neo ${category.label} Feedback (v${BuildConfig.VERSION_NAME.removeSuffix("-debug")})"
        val body = buildFormattedFeedbackBody(category, message, diagnostics, includeDiagnostics)
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_EMAIL, arrayOf(SUPPORT_EMAIL))
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_TEXT, body)
        }
        val chooser = Intent.createChooser(sendIntent, "Send Neo Feedback").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(chooser)
            true
        }.getOrDefault(false)
    }
}
