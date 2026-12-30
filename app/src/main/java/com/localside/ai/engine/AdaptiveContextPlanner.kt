package com.localside.ai.engine

import kotlin.math.max
import kotlin.math.min

/**
 * Snapshot of live device memory at model initialization or context expansion time.
 */
data class MemorySnapshot(
    val totalRamGb: Double,
    val availableRamGb: Double,
    val isLowMemory: Boolean = false
)

/**
 * Workload demand estimate for a chat/tool turn, used to pick the smallest power-of-two
 * context window tier that comfortably fits the user's task without over-allocating KV cache RAM.
 */
data class ContextDemand(
    val historyChars: Int = 0,
    val promptChars: Int = 0,
    val hasDocument: Boolean = false,
    val documentTotalChars: Int = 0,
    val hasWebSearch: Boolean = false,
    val imageCount: Int = 0,
    val audioCount: Int = 0,
    val thinkingEnabled: Boolean = false,
    val thinkingBudget: Int = 512,
    val mcpToolCount: Int = 0
) {
    /**
     * Conservative estimate of total tokens required for this turn + comfortable reply headroom.
     */
    fun estimatedRequiredTokens(): Int {
        val historyToks = (historyChars / 3.5).toInt()
        val promptToks = (promptChars / 3.5).toInt()
        val docToks = if (hasDocument) {
            (documentTotalChars.coerceAtMost(9600) / 3.5).toInt().coerceAtLeast(700)
        } else {
            0
        }
        val webToks = if (hasWebSearch) 1100 else 0
        val mediaToks = (imageCount * 320) + (audioCount * 420)
        val thinkToks = if (thinkingEnabled) thinkingBudget.coerceAtMost(1536) else 0
        val toolSchemaToks = mcpToolCount * 95
        val systemAndReplyHeadroom = 900
        return historyToks + promptToks + docToks + webToks + mediaToks + thinkToks + toolSchemaToks + systemAndReplyHeadroom
    }
}

/**
 * Grounding & memory retention budgets scaled proportionally to the active context window.
 */
data class AdaptiveContextBudgets(
    val maxWebGroundingChars: Int,
    val maxDocumentChars: Int,
    val compactMaxTurns: Int,
    val compactMaxCharsPerTurn: Int,
    val compactionTriggerRatio: Double
)

/**
 * Planned context window configuration for initializing or expanding the LiteRT-LM engine.
 */
data class ContextWindowPlan(
    val targetTokens: Int,
    val maxSafeTokens: Int,
    val modelCapTokens: Int,
    val isAdaptive: Boolean,
    val canExpandAtRuntime: Boolean,
    val passMaxNumTokensToEngine: Boolean,
    val reason: String
)

/**
 * Adaptive Context Window Sizing planner for on-device LLMs.
 *
 * Balances three competing mobile constraints automatically:
 * 1. **Model architecture ceiling**: respects `ModelInfo.maxContextTokens()` and `isDynamicContext()`
 *    (never passing an unsupported `maxNumTokens` to AOT-compiled Tensor NPU graphs).
 * 2. **Device & live RAM safety**: computes a safe upper KV-cache ceiling from total RAM,
 *    live available RAM, low-memory pressure, model file size, and active multimodal encoders.
 * 3. **Workload-aware tiering & runtime growth**: starts on a lean tier (`2K` or `4K`) for snappy
 *    load times and low RAM usage, steps up automatically (`4K -> 8K -> 16K`) when heavy tasks
 *    (attached PDFs, deep web search, thinking mode, long chats) need room, and scales web/doc
 *    grounding budgets proportionally to the active window.
 */
object AdaptiveContextPlanner {
    val TIERS = listOf(1024, 2048, 4096, 8192, 16384)
    const val DEFAULT_FALLBACK_CONTEXT = 4096

    /**
     * Computes the maximum context window safely allocatable in RAM for this device & model.
     */
    fun computeMaxSafeTokens(
        memory: MemorySnapshot,
        modelSizeBytes: Long,
        modelCapTokens: Int,
        multimodalActive: Boolean,
        lowRamMode: Boolean = false
    ): Int {
        val normalizedModelCap = modelCapTokens.coerceAtLeast(1024)
        val modelSizeGb = modelSizeBytes.toDouble() / (1024.0 * 1024.0 * 1024.0)
        val multimodalMarginGb = if (multimodalActive) 0.45 else 0.0
        val effectiveAvailGb = (memory.availableRamGb - multimodalMarginGb).coerceAtLeast(0.0)

        val ramCeiling = when {
            memory.isLowMemory || effectiveAvailGb < 1.0 -> 1024
            lowRamMode -> when {
                effectiveAvailGb < 1.35 || (memory.totalRamGb < 4.6 && modelSizeGb >= 0.45) -> 1024
                else -> 2048
            }
            effectiveAvailGb < 1.3 -> 2048
            memory.totalRamGb < 6.5 || effectiveAvailGb < 2.2 -> {
                if (modelSizeGb >= 2.2) 2048 else 4096
            }
            memory.totalRamGb < 10.5 || effectiveAvailGb < 3.6 -> {
                if (modelSizeGb >= 3.0) 4096 else 8192
            }
            // 12 GB+ flagship devices (e.g., Pixel 11) with healthy free RAM
            effectiveAvailGb >= 4.4 && modelSizeGb < 3.6 -> 16384
            effectiveAvailGb >= 3.6 -> 8192
            else -> 4096
        }

        val capped = min(ramCeiling, normalizedModelCap)
        return TIERS.lastOrNull { it <= capped } ?: min(1024, normalizedModelCap)
    }

    /**
     * Plans the initial context window when loading a model.
     *
     * @param userMaxContextTokens `0` for Adaptive mode, or a manual fixed target (`1024`..`16384`).
     */
    fun planInitialWindow(
        userMaxContextTokens: Int,
        isTensorNpuModel: Boolean,
        modelCapTokens: Int,
        isDynamicContextModel: Boolean,
        modelSizeBytes: Long,
        memory: MemorySnapshot,
        demand: ContextDemand,
        multimodalActive: Boolean,
        lowRamMode: Boolean = false
    ): ContextWindowPlan {
        val safeModelCap = modelCapTokens.coerceAtLeast(1024)
        val maxSafe = computeMaxSafeTokens(
            memory = memory,
            modelSizeBytes = modelSizeBytes,
            modelCapTokens = safeModelCap,
            multimodalActive = multimodalActive,
            lowRamMode = lowRamMode
        )

        // AOT-compiled Tensor NPU bundles (and static-shape models) have a fixed graph KV size.
        // We never override maxNumTokens on AOT NPU so compiled signatures remain valid, while
        // still adapting prompt/grounding budgets and compaction thresholds to the real model cap.
        if (isTensorNpuModel || !isDynamicContextModel) {
            return ContextWindowPlan(
                targetTokens = safeModelCap,
                maxSafeTokens = safeModelCap,
                modelCapTokens = safeModelCap,
                isAdaptive = userMaxContextTokens == 0,
                canExpandAtRuntime = false,
                passMaxNumTokensToEngine = false,
                reason = if (isTensorNpuModel) "Fixed AOT Tensor NPU graph (${formatK(safeModelCap)})"
                else "Fixed model context (${formatK(safeModelCap)})"
            )
        }

        // User explicitly pinned a fixed context window in Settings
        if (userMaxContextTokens > 0) {
            val clamped = min(userMaxContextTokens, min(maxSafe, safeModelCap)).coerceAtLeast(1024)
            return ContextWindowPlan(
                targetTokens = clamped,
                maxSafeTokens = maxSafe,
                modelCapTokens = safeModelCap,
                isAdaptive = false,
                canExpandAtRuntime = false,
                passMaxNumTokensToEngine = true,
                reason = "Manual ${formatK(clamped)}"
            )
        }

        // True Adaptive mode (userMaxContextTokens == 0):
        // Pick the smallest tier that comfortably fits the workload + 25% growth headroom,
        // defaulting to 4K on 8GB+ phones, 2K on tight-RAM devices, and 1K on Low-RAM phones.
        val neededWithHeadroom = if (lowRamMode) {
            // Leaner headroom in Low-RAM Mode so simple queries stay in 1K until a doc/web/long chat arrives
            val baseDemand = (demand.historyChars / 3.5).toInt() +
                (demand.promptChars / 3.5).toInt() +
                (if (demand.hasDocument) 800 else 0) +
                (if (demand.hasWebSearch) 850 else 0) +
                (demand.imageCount * 280) + 420
            (baseDemand * 1.15).toInt()
        } else {
            (demand.estimatedRequiredTokens() * 1.25).toInt()
        }

        val floorTier = when {
            memory.isLowMemory || lowRamMode || memory.availableRamGb < 1.3 -> 1024
            memory.totalRamGb < 6.5 || memory.availableRamGb < 2.2 -> 2048
            else -> min(4096, maxSafe)
        }

        val desired = max(neededWithHeadroom, floorTier)
        val pickedTier = TIERS.firstOrNull { it >= desired && it <= maxSafe } ?: maxSafe

        val reason = when {
            pickedTier > 4096 && demand.hasDocument -> "Adaptive ${formatK(pickedTier)} (document + RAM)"
            pickedTier > 4096 && demand.hasWebSearch -> "Adaptive ${formatK(pickedTier)} (deep web + RAM)"
            pickedTier > 4096 && demand.historyChars > 4000 -> "Adaptive ${formatK(pickedTier)} (long chat)"
            pickedTier == 1024 -> "Adaptive 1K (Low-RAM guard)"
            pickedTier == 2048 -> if (lowRamMode) "Adaptive 2K (Low-RAM)" else "Adaptive 2K (low-RAM guard)"
            else -> "Adaptive ${formatK(pickedTier)} (max ${formatK(maxSafe)})"
        }

        return ContextWindowPlan(
            targetTokens = pickedTier,
            maxSafeTokens = maxSafe,
            modelCapTokens = safeModelCap,
            isAdaptive = true,
            canExpandAtRuntime = pickedTier < maxSafe,
            passMaxNumTokensToEngine = true,
            reason = reason
        )
    }

    /**
     * Decides whether an active conversation approaching capacity should seamlessly expand its
     * context window tier (e.g., `1K -> 2K` or `4K -> 8K -> 16K`) instead of discarding older
     * messages via compaction. Returns the next tier token count, or `null` if compaction should be used.
     */
    fun planRuntimeExpansion(
        currentLimitTokens: Int,
        projectedUsedTokens: Int,
        maxSafeTokens: Int,
        isAdaptiveMode: Boolean,
        canResizeEngine: Boolean
    ): Int? {
        if (!isAdaptiveMode || !canResizeEngine) return null
        if (currentLimitTokens >= maxSafeTokens) return null

        val desired = max((projectedUsedTokens * 1.35).toInt(), currentLimitTokens * 2)
        val nextTier = TIERS.firstOrNull { it > currentLimitTokens && it >= desired && it <= maxSafeTokens }
            ?: TIERS.firstOrNull { it > currentLimitTokens && it <= maxSafeTokens }
        return nextTier
    }

    /**
     * Produces fallback context token candidates if the GPU/CPU driver fails to allocate a large
     * KV cache (e.g., tries `16384 -> 8192 -> 4096 -> 2048 -> 1024 -> null`).
     */
    fun buildFallbackTokenLadder(targetTokens: Int?): List<Int?> {
        if (targetTokens == null) return listOf(null)
        val ladder = mutableListOf<Int?>()
        ladder += targetTokens
        for (tier in TIERS.asReversed()) {
            if (tier < targetTokens && tier >= 1024) {
                ladder += tier
            }
        }
        ladder += null
        return ladder.distinct()
    }

    /**
     * Scales web search grounding, PDF/doc injection, and compaction retention proportionally
     * to the active context window so larger adaptive windows deliver richer context and tighter
     * windows stay overflow-free.
     */
    fun groundingBudgetsFor(activeContextTokens: Int): AdaptiveContextBudgets {
        return when {
            activeContextTokens >= 14000 -> AdaptiveContextBudgets(
                maxWebGroundingChars = 9600,
                maxDocumentChars = 9000,
                compactMaxTurns = 16,
                compactMaxCharsPerTurn = 520,
                compactionTriggerRatio = 0.82
            )
            activeContextTokens >= 7000 -> AdaptiveContextBudgets(
                maxWebGroundingChars = 6200,
                maxDocumentChars = 5600,
                compactMaxTurns = 10,
                compactMaxCharsPerTurn = 420,
                compactionTriggerRatio = 0.80
            )
            activeContextTokens >= 3500 -> AdaptiveContextBudgets(
                maxWebGroundingChars = 3800,
                maxDocumentChars = 3200,
                compactMaxTurns = 6,
                compactMaxCharsPerTurn = 320,
                compactionTriggerRatio = 0.78
            )
            activeContextTokens >= 1800 -> AdaptiveContextBudgets(
                maxWebGroundingChars = 1900,
                maxDocumentChars = 1600,
                compactMaxTurns = 4,
                compactMaxCharsPerTurn = 220,
                compactionTriggerRatio = 0.74
            )
            else -> AdaptiveContextBudgets(
                maxWebGroundingChars = 1100,
                maxDocumentChars = 950,
                compactMaxTurns = 3,
                compactMaxCharsPerTurn = 160,
                compactionTriggerRatio = 0.72
            )
        }
    }

    fun formatK(tokens: Int): String {
        return if (tokens >= 1024 && tokens % 1024 == 0) {
            "${tokens / 1024}K"
        } else if (tokens >= 1000) {
            String.format(java.util.Locale.US, "%.1fK", tokens / 1000.0)
        } else {
            "$tokens"
        }
    }
}
