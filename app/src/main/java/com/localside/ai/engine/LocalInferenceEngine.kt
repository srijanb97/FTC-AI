package com.localside.ai.engine

import android.content.Context
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.google.ai.edge.litertlm.ActivationDataType
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.BackendType
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Modality
import com.google.ai.edge.litertlm.ModelInfo
import com.google.ai.edge.litertlm.NoRepeatNgramConfig
import com.google.ai.edge.litertlm.RepetitionPenaltyConfig
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.SpeculativeDecodingConfig
import com.google.ai.edge.litertlm.SpeculativeDecodingMode
import com.google.ai.edge.litertlm.ThinkingConfig
import com.google.ai.edge.litertlm.ToolProvider
import java.io.File
import java.util.concurrent.Executors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

data class LoadedModelState(
    val modelId: String? = null,
    val modelName: String? = null,
    val modelPath: String? = null,
    val activeBackend: ActiveBackend? = null,
    val visionEnabled: Boolean = false,
    val audioEnabled: Boolean = false,
    val isLoading: Boolean = false,
    val isGenerating: Boolean = false,
    val conversationTokens: Int = 0,
    val estimatedContextLimit: Int = 4096,
    val modelMaxContextTokens: Int = 4096,
    val maxSafeContextTokens: Int = 4096,
    val isAdaptiveContext: Boolean = true,
    val canExpandContext: Boolean = false,
    val contextReason: String = "Adaptive",
    val activeToolCount: Int = 0,
    val statusMessage: String? = null,
    val lastError: String? = null
)

/**
 * Owns LiteRT-LM Engine and Conversation strictly on a single background executor thread.
 * Supports Pixel Tensor NPU + GPU -> CPU fallback, Gemma 4 multimodal vision & native audio,
 * speculative decoding, adaptive context window sizing & runtime expansion, activation precision,
 * thinking/reasoning budget, repetition guards, dynamic MCP tool calling via OpenApiTool/ToolProvider,
 * and automatic sliding-window context rollover.
 */
class LocalInferenceEngine(
    context: Context,
    val hardwareProfile: DeviceHardwareProfile
) {
    private val appContext = context.applicationContext
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(
            {
                runCatching {
                    Process.setThreadPriority(
                        if (hardwareProfile.isCompactRamDevice) {
                            Process.THREAD_PRIORITY_BACKGROUND
                        } else {
                            Process.THREAD_PRIORITY_LESS_FAVORABLE
                        }
                    )
                }
                runnable.run()
            },
            "LocalSide-LiteRT-LM"
        ).apply { isDaemon = true }
    }
    private val dispatcher: CoroutineDispatcher = executor.asCoroutineDispatcher()
    private val mutex = Mutex()

    private var engine: Engine? = null
    private var conversation: Conversation? = null
    private var currentModelId: String? = null
    private var currentModelPath: String? = null
    private var currentModelName: String? = null
    private var currentIsTensorNpuModel: Boolean = false
    private var currentModelPrefersCpu: Boolean = false
    private var currentLowRamMode: Boolean = hardwareProfile.isCompactRamDevice
    private var currentCatalogContextTokens: Int = AdaptiveContextPlanner.DEFAULT_FALLBACK_CONTEXT
    private var currentBackendPreference: BackendPreference = BackendPreference.AUTO
    private var currentBackend: ActiveBackend? = null
    private var currentVisionEnabled: Boolean = false
    private var currentAudioEnabled: Boolean = false
    private var currentRequestedVision: Boolean = false
    private var currentRequestedAudio: Boolean = false
    private var currentRuntimeTuning: EngineRuntimeTuning = EngineRuntimeTuning()
    private var currentBaseSystemPrompt: String = DEFAULT_SYSTEM_PROMPT
    private var currentSampling: SamplingParameters = SamplingParameters.BALANCED
    private var currentRequestedToolSignature: String = ""
    private var currentSessionTag: String = ""
    private var learnedContextLimit: Int = AdaptiveContextPlanner.DEFAULT_FALLBACK_CONTEXT
    private var currentModelCapTokens: Int = AdaptiveContextPlanner.DEFAULT_FALLBACK_CONTEXT
    private var currentMaxSafeContextTokens: Int = AdaptiveContextPlanner.DEFAULT_FALLBACK_CONTEXT
    private var currentIsDynamicContextModel: Boolean = false
    private var currentContextReason: String = "Adaptive"
    private var imagesSentInConversation: Int = 0

    @Volatile
    private var generating: Boolean = false

    private val _state = MutableStateFlow(LoadedModelState())
    val state: StateFlow<LoadedModelState> = _state.asStateFlow()

    /** Returns true if the engine already holds an active, live KV-cache for this exact chat session. */
    fun isSessionWarm(sessionTag: String, modelPath: String?): Boolean {
        return engine != null &&
            conversation != null &&
            sessionTag.isNotBlank() &&
            currentSessionTag == sessionTag &&
            (modelPath == null || currentModelPath == modelPath)
    }

    suspend fun loadModel(
        modelId: String,
        modelName: String,
        modelPath: String,
        isTensorNpuModel: Boolean,
        supportsVision: Boolean = false,
        supportsAudio: Boolean = false,
        backendPreference: BackendPreference,
        systemPrompt: String = DEFAULT_SYSTEM_PROMPT,
        sampling: SamplingParameters = SamplingParameters.BALANCED,
        runtimeTuning: EngineRuntimeTuning = EngineRuntimeTuning(),
        tools: List<ToolProvider> = emptyList(),
        toolSignature: String = "",
        sessionTag: String = "",
        seedHistory: List<Pair<Boolean, String>> = emptyList(),
        modelCatalogContextTokens: Int = AdaptiveContextPlanner.DEFAULT_FALLBACK_CONTEXT,
        contextDemand: ContextDemand = ContextDemand(),
        explicitAdaptiveContextOverride: Int? = null,
        lowRamMode: Boolean = hardwareProfile.isCompactRamDevice,
        modelPrefersCpu: Boolean = false,
        forceReload: Boolean = false
    ): Result<ActiveBackend> = withContext(dispatcher) {
        mutex.withLock {
            // Dynamically tune background priority whenever Low-RAM mode changes
            runCatching {
                Process.setThreadPriority(
                    if (lowRamMode) Process.THREAD_PRIORITY_BACKGROUND else Process.THREAD_PRIORITY_LESS_FAVORABLE
                )
            }

            val file = File(modelPath)
            if (!file.exists() || file.length() <= 0L) {
                val msg = "Model file not found on device: $modelName"
                _state.value = LoadedModelState(lastError = msg)
                return@withLock Result.failure(IllegalStateException(msg))
            }

            val normalizedBasePrompt = systemPrompt.ifBlank { DEFAULT_SYSTEM_PROMPT }

            // Reuse warm engine if same model, requested capabilities, and runtime tuning match
            // AND no explicit adaptive context tier upgrade is requested.
            if (!forceReload &&
                explicitAdaptiveContextOverride == null &&
                engine != null &&
                currentModelPath == modelPath &&
                currentBackend != null &&
                currentRuntimeTuning == runtimeTuning &&
                currentLowRamMode == lowRamMode &&
                currentModelPrefersCpu == modelPrefersCpu &&
                (!supportsVision || currentRequestedVision) &&
                (!supportsAudio || currentRequestedAudio)
            ) {
                val sessionChanged = sessionTag.isNotBlank() && sessionTag != currentSessionTag
                if (sessionChanged ||
                    normalizedBasePrompt != currentBaseSystemPrompt ||
                    sampling != currentSampling ||
                    toolSignature != currentRequestedToolSignature
                ) {
                    val budgets = AdaptiveContextPlanner.groundingBudgetsFor(learnedContextLimit)
                    val effectivePrompt = if (seedHistory.isNotEmpty()) {
                        buildCompactedSystemPrompt(
                            baseSystemPrompt = normalizedBasePrompt,
                            recentTurns = seedHistory,
                            maxTurns = budgets.compactMaxTurns,
                            maxCharsPerTurn = budgets.compactMaxCharsPerTurn
                        )
                    } else {
                        normalizedBasePrompt
                    }
                    recreateConversationLocked(
                        baseSystemPrompt = normalizedBasePrompt,
                        effectiveSystemPrompt = effectivePrompt,
                        sampling = sampling,
                        tools = tools,
                        toolSignature = toolSignature,
                        sessionTag = sessionTag
                    )
                }
                return@withLock Result.success(currentBackend!!)
            }

            releaseLocked()

            val candidates = BackendSelector.resolveBackendOrder(
                isTensorNpuModel = isTensorNpuModel,
                hardwareProfile = hardwareProfile,
                preference = backendPreference,
                preferCpuForLowRam = lowRamMode,
                modelPrefersCpu = modelPrefersCpu
            )
            if (candidates.isEmpty()) {
                val msg = "$modelName is compiled specifically for Google Tensor NPU and cannot run on ${hardwareProfile.shortHardwareSummary}. Download a Universal (GPU/CPU) model instead."
                _state.value = LoadedModelState(
                    modelId = modelId,
                    modelName = modelName,
                    lastError = msg
                )
                return@withLock Result.failure(IllegalStateException(msg))
            }

            _state.value = LoadedModelState(
                modelId = modelId,
                modelName = modelName,
                modelPath = modelPath,
                isLoading = true,
                statusMessage = if (explicitAdaptiveContextOverride != null) {
                    "Expanding context to ${AdaptiveContextPlanner.formatK(explicitAdaptiveContextOverride)}..."
                } else {
                    "Loading $modelName..."
                }
            )

            // Probe actual modalities, audio backends, maxContextTokens, and dynamic context support
            var probedHasAudio: Boolean? = null
            var probedAudioBackends: List<BackendType> = emptyList()
            var probedMaxContext: Int? = null
            var probedDynamicContext: Boolean? = null
            runCatching {
                ModelInfo.from(modelPath).use { info ->
                    probedHasAudio = info.inputModalities().audio
                    if (probedHasAudio == true) {
                        probedAudioBackends = info.supportedBackends(Modality.AUDIO)
                    }
                    val reportedMax = info.maxContextTokens()
                    if (reportedMax >= 512) {
                        probedMaxContext = reportedMax
                    }
                    probedDynamicContext = info.isDynamicContext()
                }
            }.onFailure { err ->
                Log.d(TAG, "ModelInfo probe skipped for $modelName: ${err.message}")
            }
            val effectiveSupportsAudio = probedHasAudio ?: supportsAudio
            val modelCapTokens = (probedMaxContext ?: modelCatalogContextTokens)
                .coerceAtLeast(1024)
            val isDynamicModel = probedDynamicContext ?: !isTensorNpuModel

            // Sample live device RAM and plan adaptive (or manual) context window size
            val liveMemory = DeviceHardwareProfile.sampleLiveMemory(appContext)
            val initialPlan = AdaptiveContextPlanner.planInitialWindow(
                userMaxContextTokens = runtimeTuning.maxContextTokens,
                isTensorNpuModel = isTensorNpuModel,
                modelCapTokens = modelCapTokens,
                isDynamicContextModel = isDynamicModel,
                modelSizeBytes = file.length(),
                memory = liveMemory,
                demand = contextDemand,
                multimodalActive = supportsVision || effectiveSupportsAudio,
                lowRamMode = lowRamMode
            )
            val contextPlan = if (explicitAdaptiveContextOverride != null && initialPlan.passMaxNumTokensToEngine) {
                val upgraded = explicitAdaptiveContextOverride.coerceIn(1024, initialPlan.maxSafeTokens)
                initialPlan.copy(
                    targetTokens = upgraded,
                    canExpandAtRuntime = initialPlan.isAdaptive && upgraded < initialPlan.maxSafeTokens,
                    reason = "Adaptive ${AdaptiveContextPlanner.formatK(upgraded)} (expanded)"
                )
            } else {
                initialPlan
            }

            Log.i(
                TAG,
                "Context plan for $modelName: target=${contextPlan.targetTokens}, maxSafe=${contextPlan.maxSafeTokens}, " +
                    "modelCap=${contextPlan.modelCapTokens}, dynamic=$isDynamicModel, availRam=${String.format(java.util.Locale.US, "%.2f", liveMemory.availableRamGb)}GB, " +
                    "reason=${contextPlan.reason}"
            )

            val requestedSpeculative = when (runtimeTuning.speculative) {
                SpeculativePreference.OFF -> null
                SpeculativePreference.ADAPTIVE -> SpeculativeDecodingConfig(SpeculativeDecodingMode.ADAPTIVE)
                SpeculativePreference.ON -> SpeculativeDecodingConfig(SpeculativeDecodingMode.ON)
            }
            val requestedPrecision = when (runtimeTuning.precision) {
                PrecisionPreference.AUTO -> null
                PrecisionPreference.FP16 -> ActivationDataType.FLOAT16
                PrecisionPreference.FP32 -> ActivationDataType.FLOAT32
            }

            val nativeLibDir = appContext.applicationInfo.nativeLibraryDir
            val tensorDispatchPresent = File(nativeLibDir, TENSOR_DISPATCH_LIB).exists()

            var lastFailure: Throwable? = null
            for (candidate in candidates) {
                if (candidate == ActiveBackend.TENSOR_NPU) {
                    Log.i(
                        TAG,
                        "Tensor NPU init: nativeLibraryDir=$nativeLibDir dispatchPresent=$tensorDispatchPresent"
                    )
                }

                // For AOT Tensor NPU bundles, prefer clean default runtime options first so unsupported
                // GPU/CPU tuning flags don't trigger unnecessary retries or failures.
                // For dynamic GPU/CPU models, build a graceful step-down KV token ladder so an OOM or
                // GPU driver limit automatically drops e.g. 16K -> 8K -> 4K -> default.
                val tuningPasses: List<Triple<Int?, SpeculativeDecodingConfig?, ActivationDataType?>> =
                    if (candidate == ActiveBackend.TENSOR_NPU || !contextPlan.passMaxNumTokensToEngine) {
                        buildList {
                            if (runtimeTuning.speculative == SpeculativePreference.ON) {
                                add(Triple(null, requestedSpeculative, null))
                            }
                            add(Triple(null, null, null))
                        }
                    } else {
                        val tokenLadder = AdaptiveContextPlanner.buildFallbackTokenLadder(contextPlan.targetTokens)
                        buildList {
                            tokenLadder.forEachIndexed { idx, tokTarget ->
                                if (idx == 0) {
                                    add(Triple(tokTarget, requestedSpeculative, requestedPrecision))
                                    if (requestedSpeculative != null || requestedPrecision != null) {
                                        add(Triple(tokTarget, null, null))
                                    }
                                } else {
                                    add(Triple(tokTarget, null, null))
                                }
                            }
                        }.distinct()
                    }

                val preferredAudioBackend: Backend? = if (effectiveSupportsAudio) {
                    when {
                        probedAudioBackends.contains(BackendType.CPU) -> Backend.CPU()
                        probedAudioBackends.contains(BackendType.NPU) && candidate == ActiveBackend.TENSOR_NPU ->
                            Backend.NPU(nativeLibraryDir = nativeLibDir)
                        probedAudioBackends.contains(BackendType.GPU) -> Backend.GPU()
                        else -> Backend.CPU()
                    }
                } else {
                    null
                }

                // Modality matrix: try Vision + Audio first, then gracefully degrade if an encoder isn't present
                data class ModalityAttempt(
                    val visionBackend: Backend?,
                    val visionActive: Boolean,
                    val audioBackend: Backend?,
                    val audioActive: Boolean
                )

                val modalityAttempts: List<ModalityAttempt> = buildList {
                    val primaryVision = if (supportsVision) toLiteRtBackend(candidate) else null
                    if (supportsVision && preferredAudioBackend != null) {
                        add(ModalityAttempt(primaryVision, true, preferredAudioBackend, true))
                        if (candidate != ActiveBackend.CPU) {
                            add(ModalityAttempt(Backend.CPU(), true, preferredAudioBackend, true))
                        }
                        add(ModalityAttempt(primaryVision, true, null, false))
                        if (candidate != ActiveBackend.CPU) {
                            add(ModalityAttempt(Backend.CPU(), true, null, false))
                        }
                        add(ModalityAttempt(null, false, null, false))
                    } else if (supportsVision) {
                        add(ModalityAttempt(primaryVision, true, null, false))
                        if (candidate != ActiveBackend.CPU) {
                            add(ModalityAttempt(Backend.CPU(), true, null, false))
                        }
                        add(ModalityAttempt(null, false, null, false))
                    } else if (preferredAudioBackend != null) {
                        add(ModalityAttempt(null, false, preferredAudioBackend, true))
                        add(ModalityAttempt(null, false, null, false))
                    } else {
                        add(ModalityAttempt(null, false, null, false))
                    }
                }

                for (modality in modalityAttempts) {
                    for ((maxTokens, specConfig, actType) in tuningPasses) {
                        var candidateEngine: Engine? = null
                        try {
                            val displayCtx = maxTokens ?: contextPlan.targetTokens
                            _state.value = _state.value.copy(
                                statusMessage = buildString {
                                    append("Initializing $modelName on ${candidate.badgeLabel}")
                                    append(" · ${AdaptiveContextPlanner.formatK(displayCtx)}")
                                    if (modality.visionActive) append(" · Vision")
                                    if (modality.audioActive) append(" · Audio")
                                    append("...")
                                }
                            )
                            val litertBackend = toLiteRtBackend(candidate)
                            val config = EngineConfig(
                                modelPath = modelPath,
                                backend = litertBackend,
                                visionBackend = modality.visionBackend,
                                audioBackend = modality.audioBackend,
                                maxNumTokens = maxTokens,
                                maxNumImages = if (modality.visionActive) MAX_IMAGES_PER_CONVERSATION else null,
                                cacheDir = appContext.cacheDir.absolutePath,
                                activationDataType = actType,
                                speculativeDecodingConfig = specConfig
                            )
                            val created = Engine(config)
                            created.initialize()
                            candidateEngine = created

                            val resolvedLimit = when {
                                maxTokens != null && maxTokens > 0 -> maxTokens
                                candidate == ActiveBackend.TENSOR_NPU -> modelCapTokens
                                else -> minOf(modelCapTokens, contextPlan.targetTokens)
                            }
                            val budgets = AdaptiveContextPlanner.groundingBudgetsFor(resolvedLimit)
                            val effectiveSystemPrompt = if (seedHistory.isNotEmpty()) {
                                buildCompactedSystemPrompt(
                                    baseSystemPrompt = normalizedBasePrompt,
                                    recentTurns = seedHistory,
                                    maxTurns = budgets.compactMaxTurns,
                                    maxCharsPerTurn = budgets.compactMaxCharsPerTurn
                                )
                            } else {
                                normalizedBasePrompt
                            }
                            val (conv, attachedToolCount) = createConversationSafe(
                                activeEngine = created,
                                safeSystemPrompt = effectiveSystemPrompt,
                                sampling = sampling,
                                tools = tools
                            )

                            engine = created
                            conversation = conv
                            imagesSentInConversation = 0
                            currentModelId = modelId
                            currentModelPath = modelPath
                            currentModelName = modelName
                            currentIsTensorNpuModel = isTensorNpuModel
                            currentModelPrefersCpu = modelPrefersCpu
                            currentLowRamMode = lowRamMode
                            currentCatalogContextTokens = modelCatalogContextTokens
                            currentBackendPreference = backendPreference
                            currentBackend = candidate
                            currentVisionEnabled = modality.visionActive
                            currentAudioEnabled = modality.audioActive
                            currentRequestedVision = supportsVision
                            currentRequestedAudio = supportsAudio
                            currentRuntimeTuning = runtimeTuning
                            currentBaseSystemPrompt = normalizedBasePrompt
                            currentSampling = sampling
                            currentRequestedToolSignature = toolSignature
                            currentSessionTag = sessionTag

                            learnedContextLimit = resolvedLimit
                            currentModelCapTokens = modelCapTokens
                            currentMaxSafeContextTokens = contextPlan.maxSafeTokens
                            currentIsDynamicContextModel = isDynamicModel && candidate != ActiveBackend.TENSOR_NPU
                            // If a larger target stepped down on fallback, cap maxSafe so we don't retry a failing tier
                            val effectiveMaxSafe = if (maxTokens != null && maxTokens < contextPlan.targetTokens) {
                                maxTokens
                            } else {
                                contextPlan.maxSafeTokens
                            }
                            currentMaxSafeContextTokens = effectiveMaxSafe
                            val canExpand = contextPlan.isAdaptive &&
                                currentIsDynamicContextModel &&
                                learnedContextLimit < currentMaxSafeContextTokens
                            currentContextReason = if (maxTokens != null && maxTokens < contextPlan.targetTokens) {
                                "Adaptive ${AdaptiveContextPlanner.formatK(learnedContextLimit)} (RAM-fitted)"
                            } else {
                                contextPlan.reason
                            }

                            val initialTokens = runCatching { conv.getTokenCount() }.getOrDefault(0)

                            _state.value = LoadedModelState(
                                modelId = modelId,
                                modelName = modelName,
                                modelPath = modelPath,
                                activeBackend = candidate,
                                visionEnabled = modality.visionActive,
                                audioEnabled = modality.audioActive,
                                isLoading = false,
                                isGenerating = false,
                                conversationTokens = initialTokens,
                                estimatedContextLimit = learnedContextLimit,
                                modelMaxContextTokens = currentModelCapTokens,
                                maxSafeContextTokens = currentMaxSafeContextTokens,
                                isAdaptiveContext = contextPlan.isAdaptive,
                                canExpandContext = canExpand,
                                contextReason = currentContextReason,
                                activeToolCount = attachedToolCount,
                                statusMessage = buildString {
                                    append("Ready on ${candidate.badgeLabel}")
                                    append(" · ${AdaptiveContextPlanner.formatK(learnedContextLimit)}")
                                    if (lowRamMode) append(" · Lite")
                                    if (modality.visionActive) append(" · Vision")
                                    if (modality.audioActive) append(" · Audio")
                                    if (attachedToolCount > 0) append(" · $attachedToolCount MCP")
                                }
                            )
                            Log.i(
                                TAG,
                                "Loaded $modelName on ${candidate.badgeLabel} (ctx=$learnedContextLimit/${currentMaxSafeContextTokens}, lowRam=$lowRamMode, vision=${modality.visionActive}, audio=${modality.audioActive}, mcpTools=$attachedToolCount)"
                            )
                            return@withLock Result.success(candidate)
                        } catch (e: Throwable) {
                            Log.w(
                                TAG,
                                "Init failed for $modelName on ${candidate.badgeLabel} (ctx=${maxTokens ?: "default"}, vision=${modality.visionActive}, audio=${modality.audioActive}): ${e.message}",
                                e
                            )
                            lastFailure = e
                            if (candidateEngine != null) {
                                runCatching { candidateEngine.close() }
                            }
                        }
                    }
                }
            }

            val rawErr = lastFailure?.message ?: "Failed to initialize $modelName on any backend."
            val errMsg = if (isTensorNpuModel) {
                buildString {
                    append("Tensor NPU init failed")
                    if (!tensorDispatchPresent) {
                        append(" (missing $TENSOR_DISPATCH_LIB in nativeLibraryDir)")
                    }
                    append(": ")
                    append(rawErr)
                    append("\n\nTip: Download 'Gemma 4 E2B (Universal)' in Models for instant GPU/CPU fallback.")
                }
            } else {
                rawErr
            }
            _state.value = LoadedModelState(
                modelId = modelId,
                modelName = modelName,
                lastError = errMsg
            )
            Result.failure(IllegalStateException(errMsg, lastFailure))
        }
    }

    /**
     * Attempts to expand the active engine's context window to the next safe tier (e.g., 1K -> 2K or 4K -> 8K -> 16K)
     * before falling back to sliding-window compaction. Re-checks live free RAM so expansion is always
     * OOM-safe. Returns the newly active context limit in tokens, or `null` if expansion is unavailable.
     */
    suspend fun expandContextWindowIfPossible(
        projectedUsedTokens: Int,
        recentTurns: List<Pair<Boolean, String>>,
        baseSystemPrompt: String = DEFAULT_SYSTEM_PROMPT,
        sampling: SamplingParameters = SamplingParameters.BALANCED,
        tools: List<ToolProvider> = emptyList(),
        toolSignature: String = "",
        sessionTag: String = currentSessionTag
    ): Int? {
        data class ExpansionSnapshot(
            val modelId: String,
            val modelName: String,
            val modelPath: String,
            val isNpu: Boolean,
            val prefersCpu: Boolean,
            val lowRam: Boolean,
            val vision: Boolean,
            val audio: Boolean,
            val backendPref: BackendPreference,
            val runtimeTuning: EngineRuntimeTuning,
            val catalogCtx: Int,
            val nextTier: Int
        )

        val snapshot = withContext(dispatcher) {
            mutex.withLock {
                val path = currentModelPath ?: return@withLock null
                val modelId = currentModelId ?: return@withLock null
                val modelName = currentModelName ?: return@withLock null
                val liveMemory = DeviceHardwareProfile.sampleLiveMemory(appContext)
                val liveMaxSafe = AdaptiveContextPlanner.computeMaxSafeTokens(
                    memory = liveMemory,
                    modelSizeBytes = File(path).length(),
                    modelCapTokens = currentModelCapTokens,
                    multimodalActive = currentVisionEnabled || currentAudioEnabled,
                    lowRamMode = currentLowRamMode
                ).coerceAtMost(currentMaxSafeContextTokens)

                val candidateNext = AdaptiveContextPlanner.planRuntimeExpansion(
                    currentLimitTokens = learnedContextLimit,
                    projectedUsedTokens = projectedUsedTokens,
                    maxSafeTokens = liveMaxSafe,
                    isAdaptiveMode = currentRuntimeTuning.maxContextTokens == 0,
                    canResizeEngine = currentIsDynamicContextModel
                ) ?: return@withLock null

                ExpansionSnapshot(
                    modelId = modelId,
                    modelName = modelName,
                    modelPath = path,
                    isNpu = currentIsTensorNpuModel,
                    prefersCpu = currentModelPrefersCpu,
                    lowRam = currentLowRamMode,
                    vision = currentRequestedVision,
                    audio = currentRequestedAudio,
                    backendPref = currentBackendPreference,
                    runtimeTuning = currentRuntimeTuning,
                    catalogCtx = currentCatalogContextTokens,
                    nextTier = candidateNext
                )
            }
        } ?: return null

        val reloadRes = loadModel(
            modelId = snapshot.modelId,
            modelName = snapshot.modelName,
            modelPath = snapshot.modelPath,
            isTensorNpuModel = snapshot.isNpu,
            supportsVision = snapshot.vision,
            supportsAudio = snapshot.audio,
            backendPreference = snapshot.backendPref,
            systemPrompt = baseSystemPrompt,
            sampling = sampling,
            runtimeTuning = snapshot.runtimeTuning,
            tools = tools,
            toolSignature = toolSignature,
            sessionTag = sessionTag,
            seedHistory = recentTurns,
            modelCatalogContextTokens = snapshot.catalogCtx,
            explicitAdaptiveContextOverride = snapshot.nextTier,
            lowRamMode = snapshot.lowRam,
            modelPrefersCpu = snapshot.prefersCpu,
            forceReload = true
        )
        return if (reloadRes.isSuccess && _state.value.estimatedContextLimit > 0) {
            _state.value.estimatedContextLimit
        } else {
            null
        }
    }

    suspend fun getCurrentTokenCount(): Int = withContext(dispatcher) {
        mutex.withLock {
            val count = runCatching { conversation?.getTokenCount() ?: 0 }.getOrDefault(0)
            _state.value = _state.value.copy(conversationTokens = count)
            count
        }
    }

    suspend fun getImagesSentInConversation(): Int = withContext(dispatcher) {
        mutex.withLock {
            imagesSentInConversation
        }
    }

    suspend fun recordTighterContextLimit(observedFullAtTokens: Int) = withContext(dispatcher) {
        mutex.withLock {
            if (observedFullAtTokens in 512..learnedContextLimit) {
                learnedContextLimit = observedFullAtTokens
                _state.value = _state.value.copy(
                    estimatedContextLimit = learnedContextLimit,
                    canExpandContext = false
                )
            }
        }
    }

    /**
     * Instantly rolls over the KV cache into a fresh Conversation (<50 ms, keeping model weights
     * warm in RAM/TPU) seeded with a compact rolling memory of recent exchanges (stripped of
     * internal thinking traces), scaled to the active context window size.
     */
    suspend fun compactConversation(
        recentTurns: List<Pair<Boolean, String>>,
        baseSystemPrompt: String = DEFAULT_SYSTEM_PROMPT,
        sampling: SamplingParameters = SamplingParameters.BALANCED,
        tools: List<ToolProvider> = emptyList(),
        toolSignature: String = "",
        sessionTag: String = currentSessionTag
    ): Boolean = withContext(dispatcher) {
        mutex.withLock {
            if (engine == null) return@withLock false
            val cleanBase = baseSystemPrompt.ifBlank { DEFAULT_SYSTEM_PROMPT }
            val budgets = AdaptiveContextPlanner.groundingBudgetsFor(learnedContextLimit)
            val memorySystemPrompt = buildCompactedSystemPrompt(
                baseSystemPrompt = cleanBase,
                recentTurns = recentTurns,
                maxTurns = budgets.compactMaxTurns,
                maxCharsPerTurn = budgets.compactMaxCharsPerTurn
            )
            recreateConversationLocked(
                baseSystemPrompt = cleanBase,
                effectiveSystemPrompt = memorySystemPrompt,
                sampling = sampling,
                tools = tools,
                toolSignature = toolSignature,
                sessionTag = sessionTag
            )
            true
        }
    }

    suspend fun resetConversation(
        systemPrompt: String = DEFAULT_SYSTEM_PROMPT,
        sampling: SamplingParameters = SamplingParameters.BALANCED,
        tools: List<ToolProvider> = emptyList(),
        toolSignature: String = "",
        sessionTag: String = ""
    ) = withContext(dispatcher) {
        mutex.withLock {
            if (engine != null) {
                val cleanBase = systemPrompt.ifBlank { DEFAULT_SYSTEM_PROMPT }
                recreateConversationLocked(
                    baseSystemPrompt = cleanBase,
                    effectiveSystemPrompt = cleanBase,
                    sampling = sampling,
                    tools = tools,
                    toolSignature = toolSignature,
                    sessionTag = sessionTag
                )
            } else {
                currentSessionTag = ""
            }
        }
    }

    fun generateStream(
        prompt: String,
        imagePaths: List<String> = emptyList(),
        audioPaths: List<String> = emptyList(),
        tuning: GenerationTuning = GenerationTuning()
    ): Flow<StreamEvent> = callbackFlow {
        withContext(dispatcher) {
            mutex.withLock {
                val activeConversation = conversation
                val activeBackend = currentBackend
                val activeName = currentModelName.orEmpty()
                if (activeConversation == null || activeBackend == null) {
                    trySend(StreamEvent.Error("No model is loaded yet. Download and select a model first."))
                    close()
                    return@withLock
                }

                val validImages = imagePaths.filter { File(it).let { f -> f.exists() && f.length() > 0L } }
                if (validImages.isNotEmpty() && !currentVisionEnabled) {
                    trySend(
                        StreamEvent.Error(
                            "$activeName is text-only. Switch to Gemma 4 E2B or Gemma 4 E4B for image & camera understanding."
                        )
                    )
                    close()
                    return@withLock
                }

                val validAudio = audioPaths.filter { File(it).let { f -> f.exists() && f.length() > 44L } }
                if (validAudio.isNotEmpty() && !currentAudioEnabled) {
                    trySend(
                        StreamEvent.Error(
                            "$activeName does not support native voice audio. Switch to Gemma 4 E2B or Gemma 4 E4B for multilingual voice audio."
                        )
                    )
                    close()
                    return@withLock
                }

                generating = true
                _state.value = _state.value.copy(isGenerating = true, lastError = null)

                val startMs = SystemClock.elapsedRealtime()
                var firstTokenMs = 0L
                var chunkCount = 0
                val answerBuilder = StringBuilder()
                val thoughtBuilder = StringBuilder()

                val repConfig = tuning.repetitionGuard.penalty?.let { penalty ->
                    RepetitionPenaltyConfig(repetitionPenalty = penalty)
                }
                val ngramConfig = tuning.repetitionGuard.ngramSize?.let { size ->
                    NoRepeatNgramConfig(noRepeatNgramSize = size)
                }
                val maxTokens = tuning.maxOutputTokens.takeIf { it > 0 }
                val thinkingConfig = ThinkingConfig(
                    enableThinking = tuning.thinkingEnabled,
                    thinkingTokenBudget = if (tuning.thinkingEnabled) tuning.thinkingBudget else 0
                )

                try {
                    val stream = if (validImages.isEmpty() && validAudio.isEmpty()) {
                        activeConversation.sendMessageStream(
                            text = prompt,
                            repetitionPenaltyConfig = repConfig,
                            noRepeatNgramConfig = ngramConfig,
                            maxOutputToken = maxTokens,
                            thinkingConfig = thinkingConfig
                        )
                    } else {
                        val defaultMultimodalPrompt = when {
                            validAudio.isNotEmpty() && validImages.isNotEmpty() ->
                                "Listen to the audio and inspect the image carefully, then respond."
                            validAudio.isNotEmpty() ->
                                "Listen carefully to this spoken audio clip in its original language and respond directly."
                            else -> "Describe this image in detail."
                        }
                        val parts = buildList<Content> {
                            validImages.forEach { path -> add(Content.ImageFile(path)) }
                            validAudio.forEach { path -> add(Content.AudioFile(path)) }
                            add(Content.Text(prompt.ifBlank { defaultMultimodalPrompt }))
                        }
                        if (validImages.isNotEmpty()) {
                            imagesSentInConversation += validImages.size
                        }
                        activeConversation.sendMessageStream(
                            contents = Contents.of(parts),
                            repetitionPenaltyConfig = repConfig,
                            noRepeatNgramConfig = ngramConfig,
                            maxOutputToken = maxTokens,
                            thinkingConfig = thinkingConfig
                        )
                    }

                    val streamThrottleMs = if (currentLowRamMode) 110L else 65L
                    var lastUiEmitMs = 0L
                    var pendingDelta = StringBuilder()

                    stream
                        .catch { err -> throw err }
                        .collect { message ->
                            val thoughtDelta = extractThoughtChannelDelta(message.channels)
                            val textDelta = message.toString()

                            if (thoughtDelta.isNotEmpty() || textDelta.isNotEmpty()) {
                                val nowMs = SystemClock.elapsedRealtime()
                                val isFirstChunk = firstTokenMs == 0L
                                if (isFirstChunk) {
                                    firstTokenMs = nowMs - startMs
                                }
                                chunkCount++
                                if (thoughtDelta.isNotEmpty()) {
                                    thoughtBuilder.append(thoughtDelta)
                                }
                                if (textDelta.isNotEmpty()) {
                                    answerBuilder.append(textDelta)
                                    pendingDelta.append(textDelta)
                                }
                                if (isFirstChunk || (nowMs - lastUiEmitMs) >= streamThrottleMs) {
                                    lastUiEmitMs = nowMs
                                    val (mergedThought, cleanAnswer) = splitThoughtAndAnswer(
                                        channelThought = thoughtBuilder.toString(),
                                        rawAnswer = answerBuilder.toString()
                                    )
                                    trySend(
                                        StreamEvent.Token(
                                            delta = pendingDelta.toString(),
                                            accumulated = composeDisplayContent(
                                                thought = mergedThought,
                                                answer = cleanAnswer
                                            ),
                                            thought = mergedThought
                                        )
                                    )
                                    pendingDelta = StringBuilder()
                                }
                            }
                        }

                    val totalMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
                    val (finalThought, finalCleanAnswer) = splitThoughtAndAnswer(
                        channelThought = thoughtBuilder.toString(),
                        rawAnswer = answerBuilder.toString()
                    )
                    val fullAnswer = composeDisplayContent(
                        thought = finalThought,
                        answer = finalCleanAnswer
                    ).trim()
                    val estimatedTokens = maxOf(chunkCount, (fullAnswer.length / 4).coerceAtLeast(1))
                    val metrics = InferenceMetrics(
                        timeToFirstTokenMs = firstTokenMs,
                        totalDurationMs = totalMs,
                        estimatedTokens = estimatedTokens,
                        activeBackend = activeBackend,
                        modelName = activeName
                    )
                    trySend(
                        StreamEvent.Completed(
                            fullText = fullAnswer,
                            metrics = metrics,
                            thought = finalThought.trim()
                        )
                    )
                } catch (ce: CancellationException) {
                    runCatching { activeConversation.cancelProcess() }
                    val totalMs = (SystemClock.elapsedRealtime() - startMs).coerceAtLeast(1L)
                    val (partialThought, partialAnswer) = splitThoughtAndAnswer(
                        channelThought = thoughtBuilder.toString(),
                        rawAnswer = answerBuilder.toString()
                    )
                    val partial = composeDisplayContent(
                        thought = partialThought,
                        answer = partialAnswer
                    ).trim()
                    if (partial.isNotEmpty()) {
                        trySend(
                            StreamEvent.Completed(
                                fullText = partial,
                                metrics = InferenceMetrics(
                                    timeToFirstTokenMs = firstTokenMs,
                                    totalDurationMs = totalMs,
                                    estimatedTokens = maxOf(chunkCount, 1),
                                    activeBackend = activeBackend,
                                    modelName = activeName
                                ),
                                thought = partialThought.trim()
                            )
                        )
                    }
                    throw ce
                } catch (e: Throwable) {
                    Log.e(TAG, "Inference error: ${e.message}", e)
                    val msg = e.message ?: "Generation failed."
                    _state.value = _state.value.copy(lastError = msg)
                    trySend(StreamEvent.Error(msg))
                } finally {
                    generating = false
                    val updatedTokens = runCatching { activeConversation.getTokenCount() }.getOrDefault(
                        _state.value.conversationTokens
                    )
                    _state.value = _state.value.copy(
                        isGenerating = false,
                        conversationTokens = updatedTokens
                    )
                }
            }
        }
        close()
        awaitClose {
            if (generating) {
                runCatching { conversation?.cancelProcess() }
            }
        }
    }

    fun cancelGeneration() {
        executor.execute {
            if (generating) {
                runCatching { conversation?.cancelProcess() }
            }
        }
    }

    /**
     * Releases loaded model weights immediately on the background executor ONLY when idle
     * (never interrupting an active reply). Triggered by [LocalSideApplication.onTrimMemory]
     * so Android reclaims RAM promptly on tight-memory phones.
     */
    fun unloadIfIdle(reason: String) {
        if (generating) return
        executor.execute {
            if (generating || engine == null) return@execute
            Log.i(TAG, "Auto-unloading idle model ($reason)")
            runCatching {
                conversation?.close()
                conversation = null
                engine?.close()
                engine = null
            }
            currentBackend = null
            currentSessionTag = ""
            imagesSentInConversation = 0
            _state.value = LoadedModelState(statusMessage = reason)
        }
    }

    suspend fun unload() = withContext(dispatcher) {
        mutex.withLock {
            releaseLocked()
        }
    }

    fun shutdown() {
        executor.execute {
            runCatching {
                if (generating) {
                    conversation?.cancelProcess()
                }
                conversation?.close()
                conversation = null
                engine?.close()
                engine = null
            }
            executor.shutdown()
        }
    }

    private fun createConversationSafe(
        activeEngine: Engine,
        safeSystemPrompt: String,
        sampling: SamplingParameters,
        tools: List<ToolProvider>
    ): Pair<Conversation, Int> {
        val sampler = SamplerConfig(
            topK = sampling.topK,
            topP = sampling.topP,
            temperature = sampling.temperature
        )
        if (tools.isNotEmpty()) {
            val withTools = runCatching {
                activeEngine.createConversation(
                    ConversationConfig(
                        systemInstruction = Contents.of(safeSystemPrompt),
                        tools = tools,
                        samplerConfig = sampler,
                        automaticToolCalling = true
                    )
                )
            }
            if (withTools.isSuccess) {
                return withTools.getOrThrow() to tools.size
            }
            Log.w(TAG, "Model rejected MCP tool registration; falling back to plain conversation: ${withTools.exceptionOrNull()?.message}")
        }
        val plain = activeEngine.createConversation(
            ConversationConfig(
                systemInstruction = Contents.of(safeSystemPrompt),
                samplerConfig = sampler
            )
        )
        return plain to 0
    }

    private suspend fun recreateConversationLocked(
        baseSystemPrompt: String,
        effectiveSystemPrompt: String,
        sampling: SamplingParameters,
        tools: List<ToolProvider> = emptyList(),
        toolSignature: String = "",
        sessionTag: String = currentSessionTag
    ) {
        waitForIdleLocked()
        conversation?.let { conv ->
            runCatching { conv.close() }
        }
        conversation = null

        val safeEffectivePrompt = effectiveSystemPrompt.ifBlank { DEFAULT_SYSTEM_PROMPT }
        val activeEngine = engine ?: return
        val (freshConv, attachedToolCount) = createConversationSafe(
            activeEngine = activeEngine,
            safeSystemPrompt = safeEffectivePrompt,
            sampling = sampling,
            tools = tools
        )
        conversation = freshConv
        imagesSentInConversation = 0
        currentBaseSystemPrompt = baseSystemPrompt.ifBlank { DEFAULT_SYSTEM_PROMPT }
        currentSampling = sampling
        currentRequestedToolSignature = toolSignature
        currentSessionTag = sessionTag
        val tokens = runCatching { freshConv.getTokenCount() }.getOrDefault(0)
        val backendLabel = currentBackend?.badgeLabel.orEmpty()
        _state.value = _state.value.copy(
            conversationTokens = tokens,
            activeToolCount = attachedToolCount,
            statusMessage = if (backendLabel.isNotBlank()) {
                buildString {
                    append("Ready on $backendLabel")
                    if (currentVisionEnabled) append(" · Vision")
                    if (currentAudioEnabled) append(" · Audio")
                    if (attachedToolCount > 0) append(" · $attachedToolCount MCP")
                }
            } else {
                _state.value.statusMessage
            },
            lastError = null
        )
    }

    private suspend fun releaseLocked() {
        waitForIdleLocked()
        conversation?.let { conv ->
            runCatching { conv.close() }
        }
        conversation = null
        imagesSentInConversation = 0
        engine?.let { eng ->
            runCatching { eng.close() }
        }
        engine = null
        currentModelId = null
        currentModelPath = null
        currentModelName = null
        currentBackend = null
        currentVisionEnabled = false
        currentAudioEnabled = false
        currentRequestedVision = false
        currentRequestedAudio = false
        currentRequestedToolSignature = ""
        currentSessionTag = ""
        _state.value = LoadedModelState()
    }

    private suspend fun waitForIdleLocked() {
        var attempts = 0
        while (generating && attempts < 50) {
            runCatching { conversation?.cancelProcess() }
            delay(100)
            attempts++
        }
    }

    private fun toLiteRtBackend(backend: ActiveBackend): Backend {
        return when (backend) {
            ActiveBackend.TENSOR_NPU -> Backend.NPU(
                nativeLibraryDir = appContext.applicationInfo.nativeLibraryDir
            )
            ActiveBackend.GPU -> Backend.GPU()
            ActiveBackend.CPU -> Backend.CPU()
        }
    }

    companion object {
        private const val TAG = "LocalInferenceEngine"
        private const val TENSOR_DISPATCH_LIB = "libLiteRtDispatch_GoogleTensor.so"
        const val MAX_IMAGES_PER_CONVERSATION = 4
        const val DEFAULT_SYSTEM_PROMPT =
            "You are a concise, accurate, on-device assistant named Neo. Answer directly without starting your response with your name or role label. " +
                "Format code clearly inside fenced markdown blocks with the language tag on its own line."

        private val CLOSED_THOUGHT_PATTERNS = listOf(
            Regex("""<\|channel>thought\b\s*(.*?)<channel\|>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)),
            Regex("""<\|channel>thinking\b\s*(.*?)<channel\|>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)),
            Regex("""<think>(.*?)</think>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)),
            Regex("""<thought>(.*?)</thought>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)),
            Regex("""<\|thought\|>(.*?)<\|/thought\|>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
        )

        private val OPEN_THOUGHT_PREFIXES = listOf(
            Regex("""^<\|channel>thought\b\s*""", RegexOption.IGNORE_CASE),
            Regex("""^<\|channel>thinking\b\s*""", RegexOption.IGNORE_CASE),
            Regex("""^<think>\s*""", RegexOption.IGNORE_CASE),
            Regex("""^<thought>\s*""", RegexOption.IGNORE_CASE),
            Regex("""^<\|thought\|>\s*""", RegexOption.IGNORE_CASE)
        )

        private val STRAY_CLOSE_MARKERS = listOf("<channel|>", "</think>", "</thought>", "<|/thought|>")

        private val LEADING_ROLE_PREFIX_PATTERNS = listOf(
            Regex("""^\s*(?:\*\*|__)?(?:Neo|Assistant|Model)(?:\*\*|__)?\s*[:\-–—]\s*(?:\*\*|__)?\s*""", RegexOption.IGNORE_CASE),
            Regex("""^\s*(?:\*\*|__)?(?:Neo|Assistant|Model)(?:\*\*|__)?\s*\n+\s*""", RegexOption.IGNORE_CASE),
            Regex("""^\s*Neo\s+(?=(?:Here|Sure|Certainly|Of\s+course|Yes|No|To\s+|The\s+|In\s+|For\s+|Below|Based|According|I\s+|I'|You\s+|Let|First|1\.|•|-\s))""")
        )

        internal fun stripLeadingAssistantPrefix(raw: String): String {
            var cleaned = raw.trimStart('\n')
            // Wait until enough characters have arrived to avoid trimming partial streaming tokens like "Ne"
            if (cleaned.length < 5) return cleaned
            for (pattern in LEADING_ROLE_PREFIX_PATTERNS) {
                val m = pattern.find(cleaned)
                if (m != null) {
                    cleaned = cleaned.substring(m.range.last + 1)
                    break
                }
            }
            return cleaned
        }

        internal fun extractThoughtChannelDelta(channels: Map<String, String>): String {
            if (channels.isEmpty()) return ""
            return buildString {
                channels.forEach { (key, value) ->
                    if (value.isNotEmpty() &&
                        (key.contains("thought", ignoreCase = true) ||
                            key.contains("think", ignoreCase = true) ||
                            key.contains("reason", ignoreCase = true))
                    ) {
                        append(value)
                    }
                }
            }
        }

        internal fun splitThoughtAndAnswer(channelThought: String, rawAnswer: String): Pair<String, String> {
            val thoughts = mutableListOf<String>()
            if (channelThought.isNotBlank()) {
                thoughts += channelThought.trim()
            }
            var remaining = rawAnswer

            // 1. Extract any complete tagged thinking blocks (Gemma 4 <|channel>thought...<channel|>, <think>...</think>, etc.)
            for (pattern in CLOSED_THOUGHT_PATTERNS) {
                while (true) {
                    val m = pattern.find(remaining) ?: break
                    val extracted = m.groupValues[1].trim()
                    if (extracted.isNotEmpty()) {
                        thoughts += extracted
                    }
                    remaining = remaining.removeRange(m.range)
                }
            }

            // 2. Handle LiteRT-LM forced-close leaks (e.g. Gemma 4 emitting stray <channel|> after budget close)
            for (marker in STRAY_CLOSE_MARKERS) {
                val idx = remaining.indexOf(marker, ignoreCase = true)
                if (idx >= 0) {
                    val before = remaining.substring(0, idx).trim()
                    val after = remaining.substring(idx + marker.length)
                    if (before.isNotEmpty()) {
                        thoughts += before
                    }
                    remaining = after
                }
            }

            // 3. Handle unclosed opening tag while still streaming thinking tokens
            val trimmedStart = remaining.trimStart()
            for (prefixRegex in OPEN_THOUGHT_PREFIXES) {
                val m = prefixRegex.find(trimmedStart)
                if (m != null) {
                    val streamingThought = trimmedStart.substring(m.range.last + 1).trim()
                    if (streamingThought.isNotEmpty()) {
                        thoughts += streamingThought
                    }
                    return thoughts.joinToString("\n\n") to ""
                }
            }

            return thoughts.joinToString("\n\n").trim() to stripLeadingAssistantPrefix(remaining)
        }

        internal fun composeDisplayContent(thought: String, answer: String): String {
            val cleanThought = thought.trim()
            if (cleanThought.isEmpty()) return answer
            return if (answer.isBlank()) {
                "<think>\n$cleanThought\n</think>"
            } else {
                "<think>\n$cleanThought\n</think>\n\n$answer"
            }
        }

        fun isContextFullError(message: String?): Boolean {
            if (message.isNullOrBlank()) return false
            val lower = message.lowercase()
            return lower.contains("max_num_tokens") ||
                lower.contains("max tokens") ||
                lower.contains("maximum number of tokens") ||
                lower.contains("context window") ||
                lower.contains("context length") ||
                lower.contains("kv cache") ||
                lower.contains("kv_cache") ||
                lower.contains("resource_exhausted") ||
                lower.contains("token limit") ||
                lower.contains("sequence length") ||
                lower.contains("input is too long") ||
                lower.contains("exceeds maximum")
        }

        internal fun buildCompactedSystemPrompt(
            baseSystemPrompt: String,
            recentTurns: List<Pair<Boolean, String>>,
            maxTurns: Int = 4,
            maxCharsPerTurn: Int = 240
        ): String {
            val cleanBase = baseSystemPrompt.ifBlank { DEFAULT_SYSTEM_PROMPT }
            val recent = recentTurns.takeLast(maxTurns).mapNotNull { (isUser, content) ->
                val (_, strippedAnswer) = splitThoughtAndAnswer("", content)
                val compact = strippedAnswer.replace(Regex("\\s+"), " ").trim().take(maxCharsPerTurn)
                if (compact.isBlank()) null else (if (isUser) "User: " else "Assistant: ") + compact
            }
            if (recent.isEmpty()) return cleanBase
            return buildString {
                appendLine(cleanBase)
                appendLine()
                appendLine("Recent conversation memory (earlier context was compacted to keep memory fresh):")
                recent.forEach { appendLine("- $it") }
            }
        }
    }
}
