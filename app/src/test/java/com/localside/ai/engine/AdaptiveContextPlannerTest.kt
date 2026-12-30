package com.localside.ai.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdaptiveContextPlannerTest {

    private val pixel11Memory = MemorySnapshot(totalRamGb = 12.0, availableRamGb = 6.2, isLowMemory = false)
    private val mid8GbMemory = MemorySnapshot(totalRamGb = 8.0, availableRamGb = 3.4, isLowMemory = false)
    private val tightRamMemory = MemorySnapshot(totalRamGb = 6.0, availableRamGb = 1.4, isLowMemory = false)
    private val lowMemoryWarning = MemorySnapshot(totalRamGb = 12.0, availableRamGb = 1.1, isLowMemory = true)

    @Test
    fun `dynamic 32K model on 12GB Pixel starts lean at 4K for short chat and allows expansion`() {
        val plan = AdaptiveContextPlanner.planInitialWindow(
            userMaxContextTokens = 0,
            isTensorNpuModel = false,
            modelCapTokens = 32768,
            isDynamicContextModel = true,
            modelSizeBytes = 2_400_000_000L,
            memory = pixel11Memory,
            demand = ContextDemand(promptChars = 80),
            multimodalActive = true
        )

        assertEquals(4096, plan.targetTokens)
        assertEquals(16384, plan.maxSafeTokens)
        assertTrue(plan.isAdaptive)
        assertTrue(plan.canExpandAtRuntime)
        assertTrue(plan.passMaxNumTokensToEngine)
    }

    @Test
    fun `heavy PDF plus deep web search steps straight up to 8K or 16K on 12GB Pixel`() {
        val plan = AdaptiveContextPlanner.planInitialWindow(
            userMaxContextTokens = 0,
            isTensorNpuModel = false,
            modelCapTokens = 32768,
            isDynamicContextModel = true,
            modelSizeBytes = 2_400_000_000L,
            memory = pixel11Memory,
            demand = ContextDemand(
                historyChars = 9000,
                promptChars = 300,
                hasDocument = true,
                documentTotalChars = 12000,
                hasWebSearch = true,
                thinkingEnabled = true,
                thinkingBudget = 1024
            ),
            multimodalActive = true
        )

        assertTrue("Expected >= 8192 for heavy workload, got ${plan.targetTokens}", plan.targetTokens >= 8192)
        assertTrue(plan.targetTokens <= 16384)
    }

    @Test
    fun `tight RAM or Android lowMemory guard clamps context to 1K safely`() {
        val tightPlan = AdaptiveContextPlanner.planInitialWindow(
            userMaxContextTokens = 0,
            isTensorNpuModel = false,
            modelCapTokens = 32768,
            isDynamicContextModel = true,
            modelSizeBytes = 2_400_000_000L,
            memory = tightRamMemory,
            demand = ContextDemand(hasDocument = true, documentTotalChars = 20000),
            multimodalActive = true
        )
        assertEquals(1024, tightPlan.targetTokens)
        assertEquals(1024, tightPlan.maxSafeTokens)
        assertFalse(tightPlan.canExpandAtRuntime)

        val lowMemPlan = AdaptiveContextPlanner.planInitialWindow(
            userMaxContextTokens = 16384, // even manual 16K must clamp under lowMemory
            isTensorNpuModel = false,
            modelCapTokens = 32768,
            isDynamicContextModel = true,
            modelSizeBytes = 2_400_000_000L,
            memory = lowMemoryWarning,
            demand = ContextDemand(),
            multimodalActive = false
        )
        assertEquals(1024, lowMemPlan.targetTokens)
    }

    @Test
    fun `AOT Tensor NPU model preserves fixed graph context and does not override maxNumTokens`() {
        val plan = AdaptiveContextPlanner.planInitialWindow(
            userMaxContextTokens = 0,
            isTensorNpuModel = true,
            modelCapTokens = 4096,
            isDynamicContextModel = false,
            modelSizeBytes = 3_450_000_000L,
            memory = pixel11Memory,
            demand = ContextDemand(hasDocument = true, documentTotalChars = 15000),
            multimodalActive = true
        )

        assertEquals(4096, plan.targetTokens)
        assertFalse(plan.passMaxNumTokensToEngine)
        assertFalse(plan.canExpandAtRuntime)
    }

    @Test
    fun `runtime expansion steps up cleanly 4K to 8K to 16K and stops at ceiling`() {
        val step1 = AdaptiveContextPlanner.planRuntimeExpansion(
            currentLimitTokens = 4096,
            projectedUsedTokens = 3600,
            maxSafeTokens = 16384,
            isAdaptiveMode = true,
            canResizeEngine = true
        )
        assertEquals(8192, step1)

        val step2 = AdaptiveContextPlanner.planRuntimeExpansion(
            currentLimitTokens = 8192,
            projectedUsedTokens = 7100,
            maxSafeTokens = 16384,
            isAdaptiveMode = true,
            canResizeEngine = true
        )
        assertEquals(16384, step2)

        val step3 = AdaptiveContextPlanner.planRuntimeExpansion(
            currentLimitTokens = 16384,
            projectedUsedTokens = 15000,
            maxSafeTokens = 16384,
            isAdaptiveMode = true,
            canResizeEngine = true
        )
        assertNull(step3)

        // Manual mode must not silently expand
        val manualAttempt = AdaptiveContextPlanner.planRuntimeExpansion(
            currentLimitTokens = 4096,
            projectedUsedTokens = 3800,
            maxSafeTokens = 16384,
            isAdaptiveMode = false,
            canResizeEngine = true
        )
        assertNull(manualAttempt)
    }

    @Test
    fun `fallback token ladder steps down gracefully and grounding budgets scale monotonically`() {
        assertEquals(
            listOf(16384, 8192, 4096, 2048, 1024, null),
            AdaptiveContextPlanner.buildFallbackTokenLadder(16384)
        )
        assertEquals(
            listOf(4096, 2048, 1024, null),
            AdaptiveContextPlanner.buildFallbackTokenLadder(4096)
        )

        val b1k = AdaptiveContextPlanner.groundingBudgetsFor(1024)
        val b2k = AdaptiveContextPlanner.groundingBudgetsFor(2048)
        val b4k = AdaptiveContextPlanner.groundingBudgetsFor(4096)
        val b8k = AdaptiveContextPlanner.groundingBudgetsFor(8192)
        val b16k = AdaptiveContextPlanner.groundingBudgetsFor(16384)

        assertTrue(b1k.maxWebGroundingChars < b2k.maxWebGroundingChars)
        assertTrue(b2k.maxWebGroundingChars < b4k.maxWebGroundingChars)
        assertTrue(b4k.maxWebGroundingChars < b8k.maxWebGroundingChars)
        assertTrue(b8k.maxWebGroundingChars < b16k.maxWebGroundingChars)
        assertTrue(b1k.maxDocumentChars < b2k.maxDocumentChars)
        assertTrue(b2k.maxDocumentChars < b4k.maxDocumentChars)
        assertTrue(b4k.maxDocumentChars < b8k.maxDocumentChars)
        assertTrue(b8k.maxDocumentChars < b16k.maxDocumentChars)
    }

    @Test
    fun `8GB phone caps large 3GB model to 4K but allows 8K for compact models`() {
        val heavyModelCap = AdaptiveContextPlanner.computeMaxSafeTokens(
            memory = mid8GbMemory,
            modelSizeBytes = 3_400_000_000L,
            modelCapTokens = 32768,
            multimodalActive = true
        )
        val lightModelCap = AdaptiveContextPlanner.computeMaxSafeTokens(
            memory = mid8GbMemory,
            modelSizeBytes = 1_100_000_000L,
            modelCapTokens = 32768,
            multimodalActive = false
        )
        assertEquals(4096, heavyModelCap)
        assertEquals(8192, lightModelCap)
    }
}
