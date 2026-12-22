package com.localside.ai.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FeedbackHelperTest {

    private val sampleDiagnostics = DeviceDiagnostics(
        appVersion = "1.2.2",
        androidRelease = "16",
        sdkInt = 36,
        deviceSummary = "Google Pixel 11",
        hardwareSummary = "Google Tensor G6 (Pixel 11) · 12.0 GB RAM",
        activeModelName = "Gemma 4 E2B (Tensor G6 TPU)",
        activeBackendLabel = "Tensor NPU"
    )

    @Test
    fun `releasePackageId strips debug suffix and builds valid Play Store URIs`() {
        assertEquals("com.localside.ai", FeedbackHelper.releasePackageId("com.localside.ai.debug"))
        assertEquals("com.localside.ai", FeedbackHelper.releasePackageId("com.localside.ai"))
        assertEquals(
            "market://details?id=com.localside.ai",
            FeedbackHelper.buildPlayStoreMarketUri("com.localside.ai.debug")
        )
        assertEquals(
            "https://play.google.com/store/apps/details?id=com.localside.ai",
            FeedbackHelper.buildPlayStoreWebUrl("com.localside.ai.debug")
        )
        assertEquals("srijanb1997@gmail.com", FeedbackHelper.SUPPORT_EMAIL)
    }

    @Test
    fun `shouldTriggerInAppReview waits for minimum usage and respects 30-day cooldown`() {
        val now = 2_000_000_000_000L

        assertFalse(FeedbackHelper.shouldTriggerInAppReview(completedReplyCount = 0, lastReviewPromptAtMs = 0L, nowMs = now))
        assertFalse(FeedbackHelper.shouldTriggerInAppReview(completedReplyCount = 4, lastReviewPromptAtMs = 0L, nowMs = now))
        assertTrue(FeedbackHelper.shouldTriggerInAppReview(completedReplyCount = 5, lastReviewPromptAtMs = 0L, nowMs = now))

        // Within 30-day cooldown -> must not prompt
        val tenDaysAgo = now - (10L * 24L * 60L * 60L * 1000L)
        assertFalse(FeedbackHelper.shouldTriggerInAppReview(completedReplyCount = 20, lastReviewPromptAtMs = tenDaysAgo, nowMs = now))

        // Past 30-day cooldown -> eligible again
        val thirtyOneDaysAgo = now - (31L * 24L * 60L * 60L * 1000L)
        assertTrue(FeedbackHelper.shouldTriggerInAppReview(completedReplyCount = 20, lastReviewPromptAtMs = thirtyOneDaysAgo, nowMs = now))
    }

    @Test
    fun `formatted feedback respects diagnostics opt-in toggle and builds pre-filled GitHub issue URL`() {
        val withDiag = FeedbackHelper.buildFormattedFeedbackBody(
            category = FeedbackCategory.BUG,
            message = "PDF attachment button feels slow on large files.",
            diagnostics = sampleDiagnostics,
            includeDiagnostics = true
        )
        assertTrue(withDiag.contains("Category: Bug"))
        assertTrue(withDiag.contains("Google Pixel 11"))
        assertTrue(withDiag.contains("No chat data included"))

        val withoutDiag = FeedbackHelper.buildFormattedFeedbackBody(
            category = FeedbackCategory.FEATURE,
            message = "Please add dark AMOLED pure black mode.",
            diagnostics = sampleDiagnostics,
            includeDiagnostics = false
        )
        assertTrue(withoutDiag.contains("Category: Feature"))
        assertFalse(withoutDiag.contains("Google Pixel 11"))

        val ghUrl = FeedbackHelper.buildGitHubIssueUrl(
            category = FeedbackCategory.FEATURE,
            message = "Please add dark AMOLED pure black mode.",
            diagnostics = sampleDiagnostics,
            includeDiagnostics = true
        )
        assertTrue(ghUrl.startsWith("https://github.com/srijanb97/FTC-AI/issues/new?"))
        assertTrue(ghUrl.contains("labels=enhancement"))
        assertTrue(ghUrl.contains("title=%5BFeature%5D"))
    }
}
