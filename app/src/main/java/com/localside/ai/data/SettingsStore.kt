package com.localside.ai.data

import android.content.Context
import com.localside.ai.engine.BackendPreference
import com.localside.ai.engine.DeviceHardwareProfile
import com.localside.ai.engine.EngineRuntimeTuning
import com.localside.ai.engine.GenerationTuning
import com.localside.ai.engine.LowRamModePreference
import com.localside.ai.engine.PrecisionPreference
import com.localside.ai.engine.RepetitionGuard
import com.localside.ai.engine.SamplingParameters
import com.localside.ai.engine.SpeculativePreference
import com.localside.ai.engine.SystemPersona
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class AppSettings(
    val backendPreference: BackendPreference = BackendPreference.AUTO,
    val lowRamMode: LowRamModePreference = LowRamModePreference.AUTO,
    val selectedChatModelId: String? = null,
    val compareModelAId: String? = null,
    val compareModelBId: String? = null,
    val selectedToolModelId: String? = null,
    val huggingFaceToken: String = "",
    val customSearchUrl: String = "",
    // AI Efficacy & Tuning Settings
    val temperature: Float = 0.7f,
    val topK: Int = 40,
    val topP: Float = 0.95f,
    val thinkingEnabled: Boolean = false,
    val thinkingBudget: Int = 512,
    val repetitionGuard: RepetitionGuard = RepetitionGuard.LIGHT,
    val maxContextTokens: Int = 0, // 0 = Adaptive (or 1024, 2048, 4096, 8192, 16384)
    val maxOutputTokens: Int = 0, // 0 = auto (or 256, 512, 1024, 2048)
    val speculativeMode: SpeculativePreference = SpeculativePreference.ADAPTIVE,
    val activationPrecision: PrecisionPreference = PrecisionPreference.AUTO,
    val persona: SystemPersona = SystemPersona.BALANCED,
    val customSystemPrompt: String = "",
    val webSearchDepth: Int = 5,
    val webSearchDefaultOn: Boolean = false,
    val hasCompletedOnboarding: Boolean = false,
    val memoryEnabled: Boolean = true,
    val mcpEnabled: Boolean = true,
    val tavilyApiKey: String = "",
    val braveSearchApiKey: String = "",
    val completedReplyCount: Int = 0,
    val lastReviewPromptAtMs: Long = 0L
) {
    fun isLowRamActive(profile: DeviceHardwareProfile): Boolean = when (lowRamMode) {
        LowRamModePreference.ON -> true
        LowRamModePreference.OFF -> false
        LowRamModePreference.AUTO -> profile.isCompactRamDevice
    }

    fun resolvedSystemPrompt(): String {
        return if (persona == SystemPersona.CUSTOM && customSystemPrompt.isNotBlank()) {
            customSystemPrompt.trim()
        } else {
            persona.prompt.ifBlank { SystemPersona.BALANCED.prompt }
        }
    }

    fun toSamplingParameters(): SamplingParameters = SamplingParameters(
        topK = topK.coerceIn(1, 100),
        topP = topP.toDouble().coerceIn(0.1, 1.0),
        temperature = temperature.toDouble().coerceIn(0.05, 1.5)
    )

    fun toGenerationTuning(lowRamActive: Boolean = false): GenerationTuning = GenerationTuning(
        thinkingEnabled = thinkingEnabled,
        thinkingBudget = if (lowRamActive) thinkingBudget.coerceAtMost(256) else thinkingBudget,
        repetitionGuard = repetitionGuard,
        maxOutputTokens = if (lowRamActive && maxOutputTokens == 0) 512 else maxOutputTokens
    )

    fun toEngineRuntimeTuning(lowRamActive: Boolean = false): EngineRuntimeTuning = EngineRuntimeTuning(
        maxContextTokens = maxContextTokens,
        speculative = if (lowRamActive && speculativeMode == SpeculativePreference.ADAPTIVE) {
            SpeculativePreference.OFF
        } else {
            speculativeMode
        },
        precision = activationPrecision
    )
}

class SettingsStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _settings = MutableStateFlow(read())
    val settings: StateFlow<AppSettings> = _settings.asStateFlow()

    private fun read(): AppSettings {
        val backend = runCatching {
            BackendPreference.valueOf(prefs.getString(KEY_BACKEND, BackendPreference.AUTO.name)!!)
        }.getOrDefault(BackendPreference.AUTO)
        val lowRam = runCatching {
            LowRamModePreference.valueOf(prefs.getString(KEY_LOW_RAM_MODE, LowRamModePreference.AUTO.name)!!)
        }.getOrDefault(LowRamModePreference.AUTO)
        val repGuard = runCatching {
            RepetitionGuard.valueOf(prefs.getString(KEY_REP_GUARD, RepetitionGuard.LIGHT.name)!!)
        }.getOrDefault(RepetitionGuard.LIGHT)
        val speculative = runCatching {
            SpeculativePreference.valueOf(prefs.getString(KEY_SPECULATIVE, SpeculativePreference.ADAPTIVE.name)!!)
        }.getOrDefault(SpeculativePreference.ADAPTIVE)
        val precision = runCatching {
            PrecisionPreference.valueOf(prefs.getString(KEY_PRECISION, PrecisionPreference.AUTO.name)!!)
        }.getOrDefault(PrecisionPreference.AUTO)
        val persona = runCatching {
            SystemPersona.valueOf(prefs.getString(KEY_PERSONA, SystemPersona.BALANCED.name)!!)
        }.getOrDefault(SystemPersona.BALANCED)

        return AppSettings(
            backendPreference = backend,
            lowRamMode = lowRam,
            selectedChatModelId = prefs.getString(KEY_CHAT_MODEL, null),
            compareModelAId = prefs.getString(KEY_COMPARE_A, null),
            compareModelBId = prefs.getString(KEY_COMPARE_B, null),
            selectedToolModelId = prefs.getString(KEY_TOOL_MODEL, null),
            huggingFaceToken = prefs.getString(KEY_HF_TOKEN, "").orEmpty(),
            customSearchUrl = prefs.getString(KEY_CUSTOM_SEARCH_URL, "").orEmpty(),
            temperature = prefs.getFloat(KEY_TEMP, 0.7f),
            topK = prefs.getInt(KEY_TOP_K, 40),
            topP = prefs.getFloat(KEY_TOP_P, 0.95f),
            thinkingEnabled = prefs.getBoolean(KEY_THINKING_ENABLED, false),
            thinkingBudget = prefs.getInt(KEY_THINKING_BUDGET, 512),
            repetitionGuard = repGuard,
            maxContextTokens = prefs.getInt(KEY_MAX_CONTEXT, 0),
            maxOutputTokens = prefs.getInt(KEY_MAX_OUTPUT, 0),
            speculativeMode = speculative,
            activationPrecision = precision,
            persona = persona,
            customSystemPrompt = prefs.getString(KEY_CUSTOM_SYSTEM_PROMPT, "").orEmpty(),
            webSearchDepth = prefs.getInt(KEY_WEB_DEPTH, 5),
            webSearchDefaultOn = prefs.getBoolean(KEY_WEB_DEFAULT_ON, false),
            hasCompletedOnboarding = prefs.getBoolean(KEY_ONBOARDING_DONE, false),
            memoryEnabled = prefs.getBoolean(KEY_MEMORY_ENABLED, true),
            mcpEnabled = prefs.getBoolean(KEY_MCP_ENABLED, true),
            tavilyApiKey = prefs.getString(KEY_TAVILY_API_KEY, "").orEmpty(),
            braveSearchApiKey = prefs.getString(KEY_BRAVE_API_KEY, "").orEmpty(),
            completedReplyCount = prefs.getInt(KEY_COMPLETED_REPLIES, 0),
            lastReviewPromptAtMs = prefs.getLong(KEY_LAST_REVIEW_PROMPT, 0L)
        )
    }

    fun update(transform: (AppSettings) -> AppSettings) {
        val updated = transform(_settings.value)
        prefs.edit()
            .putString(KEY_BACKEND, updated.backendPreference.name)
            .putString(KEY_LOW_RAM_MODE, updated.lowRamMode.name)
            .putString(KEY_CHAT_MODEL, updated.selectedChatModelId)
            .putString(KEY_COMPARE_A, updated.compareModelAId)
            .putString(KEY_COMPARE_B, updated.compareModelBId)
            .putString(KEY_TOOL_MODEL, updated.selectedToolModelId)
            .putString(KEY_HF_TOKEN, updated.huggingFaceToken)
            .putString(KEY_CUSTOM_SEARCH_URL, updated.customSearchUrl)
            .putFloat(KEY_TEMP, updated.temperature)
            .putInt(KEY_TOP_K, updated.topK)
            .putFloat(KEY_TOP_P, updated.topP)
            .putBoolean(KEY_THINKING_ENABLED, updated.thinkingEnabled)
            .putInt(KEY_THINKING_BUDGET, updated.thinkingBudget)
            .putString(KEY_REP_GUARD, updated.repetitionGuard.name)
            .putInt(KEY_MAX_CONTEXT, updated.maxContextTokens)
            .putInt(KEY_MAX_OUTPUT, updated.maxOutputTokens)
            .putString(KEY_SPECULATIVE, updated.speculativeMode.name)
            .putString(KEY_PRECISION, updated.activationPrecision.name)
            .putString(KEY_PERSONA, updated.persona.name)
            .putString(KEY_CUSTOM_SYSTEM_PROMPT, updated.customSystemPrompt)
            .putInt(KEY_WEB_DEPTH, updated.webSearchDepth)
            .putBoolean(KEY_WEB_DEFAULT_ON, updated.webSearchDefaultOn)
            .putBoolean(KEY_ONBOARDING_DONE, updated.hasCompletedOnboarding)
            .putBoolean(KEY_MEMORY_ENABLED, updated.memoryEnabled)
            .putBoolean(KEY_MCP_ENABLED, updated.mcpEnabled)
            .putString(KEY_TAVILY_API_KEY, updated.tavilyApiKey)
            .putString(KEY_BRAVE_API_KEY, updated.braveSearchApiKey)
            .putInt(KEY_COMPLETED_REPLIES, updated.completedReplyCount)
            .putLong(KEY_LAST_REVIEW_PROMPT, updated.lastReviewPromptAtMs)
            .apply()
        _settings.value = updated
    }

    companion object {
        private const val PREFS_NAME = "localside_prefs"
        private const val KEY_BACKEND = "backend_preference"
        private const val KEY_LOW_RAM_MODE = "low_ram_mode"
        private const val KEY_CHAT_MODEL = "chat_model_id"
        private const val KEY_COMPARE_A = "compare_model_a"
        private const val KEY_COMPARE_B = "compare_model_b"
        private const val KEY_TOOL_MODEL = "tool_model_id"
        private const val KEY_HF_TOKEN = "hf_token"
        private const val KEY_CUSTOM_SEARCH_URL = "custom_search_url"
        private const val KEY_TEMP = "temperature"
        private const val KEY_TOP_K = "top_k"
        private const val KEY_TOP_P = "top_p"
        private const val KEY_THINKING_ENABLED = "thinking_enabled"
        private const val KEY_THINKING_BUDGET = "thinking_budget"
        private const val KEY_REP_GUARD = "repetition_guard"
        private const val KEY_MAX_CONTEXT = "max_context_tokens"
        private const val KEY_MAX_OUTPUT = "max_output_tokens"
        private const val KEY_SPECULATIVE = "speculative_mode"
        private const val KEY_PRECISION = "activation_precision"
        private const val KEY_PERSONA = "system_persona"
        private const val KEY_CUSTOM_SYSTEM_PROMPT = "custom_system_prompt"
        private const val KEY_WEB_DEPTH = "web_search_depth"
        private const val KEY_WEB_DEFAULT_ON = "web_search_default_on"
        private const val KEY_ONBOARDING_DONE = "has_completed_onboarding"
        private const val KEY_MEMORY_ENABLED = "memory_enabled"
        private const val KEY_MCP_ENABLED = "mcp_enabled"
        private const val KEY_TAVILY_API_KEY = "tavily_api_key"
        private const val KEY_BRAVE_API_KEY = "brave_search_api_key"
        private const val KEY_COMPLETED_REPLIES = "completed_reply_count"
        private const val KEY_LAST_REVIEW_PROMPT = "last_review_prompt_at_ms"
    }
}
