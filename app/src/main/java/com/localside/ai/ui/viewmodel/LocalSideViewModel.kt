package com.localside.ai.ui.viewmodel

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.localside.ai.LocalSideApplication
import com.localside.ai.data.AiToolPreset
import com.localside.ai.data.AiToolPresets
import com.localside.ai.data.AppSettings
import com.localside.ai.data.ChatMessageEntity
import com.localside.ai.data.ChatSessionEntity
import com.localside.ai.data.CompareRunEntity
import com.localside.ai.data.ModelEntry
import com.localside.ai.engine.ActiveBackend
import com.localside.ai.engine.BackendPreference
import com.localside.ai.engine.DeviceHardwareProfile
import com.localside.ai.engine.InferenceMetrics
import com.localside.ai.engine.LoadedModelState
import com.localside.ai.engine.LocalInferenceEngine
import com.localside.ai.engine.PrecisionPreference
import com.localside.ai.engine.RepetitionGuard
import com.localside.ai.engine.SamplingParameters
import com.localside.ai.engine.SpeculativePreference
import com.localside.ai.engine.StreamEvent
import com.localside.ai.engine.SystemPersona
import com.localside.ai.search.WebSearchClient
import com.localside.ai.search.WebSource
import com.localside.ai.search.WebSourceSerializer
import com.localside.ai.util.AudioAttachmentHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class AppTab(val label: String) {
    CHAT("Chat"),
    COMPARE("Compare"),
    TOOLS("Tools"),
    MODELS("Models"),
    SETTINGS("Settings")
}

enum class CompareSlotPhase {
    IDLE,
    LOADING,
    STREAMING,
    DONE,
    ERROR
}

data class CompareSlotState(
    val modelId: String? = null,
    val modelName: String = "Select model",
    val phase: CompareSlotPhase = CompareSlotPhase.IDLE,
    val output: String = "",
    val backend: ActiveBackend? = null,
    val tokensPerSec: Double = 0.0,
    val ttftMs: Long = 0L,
    val error: String? = null
)

data class CompareUiState(
    val prompt: String = "",
    val codingMode: Boolean = false,
    val webSearchEnabled: Boolean = false,
    val attachedImagePath: String? = null,
    val attachedAudioPath: String? = null,
    val attachedAudioDurationMs: Long = 0L,
    val searchStatus: String? = null,
    val webSources: List<WebSource> = emptyList(),
    val isRunning: Boolean = false,
    val slotA: CompareSlotState = CompareSlotState(),
    val slotB: CompareSlotState = CompareSlotState(),
    val lastRunId: Long? = null,
    val selectedWinner: String? = null,
    val history: List<CompareRunEntity> = emptyList()
)

data class ToolsUiState(
    val selectedTool: AiToolPreset = AiToolPresets.all.first(),
    val selectedOption: String = AiToolPresets.all.first().secondaryOptions.firstOrNull().orEmpty(),
    val inputText: String = "",
    val attachedImagePath: String? = null,
    val attachedAudioPath: String? = null,
    val attachedAudioDurationMs: Long = 0L,
    val webSearchEnabled: Boolean = false,
    val webSources: List<WebSource> = emptyList(),
    val outputText: String = "",
    val isRunning: Boolean = false,
    val statusText: String? = null,
    val metrics: InferenceMetrics? = null,
    val error: String? = null
)

data class ChatUiState(
    val sessions: List<ChatSessionEntity> = emptyList(),
    val activeSessionId: Long? = null,
    val messages: List<ChatMessageEntity> = emptyList(),
    val attachedImagePath: String? = null,
    val attachedAudioPath: String? = null,
    val attachedAudioDurationMs: Long = 0L,
    val webSearchEnabled: Boolean = false,
    val mcpEnabled: Boolean = true,
    val searchStatus: String? = null,
    val streamingSources: List<WebSource> = emptyList(),
    val streamingReply: String = "",
    val isGenerating: Boolean = false,
    val error: String? = null
)

class LocalSideViewModel(application: Application) : AndroidViewModel(application) {
    private val container = (application as LocalSideApplication).container
    val hardwareProfile: DeviceHardwareProfile = container.hardwareProfile
    private val database = container.database
    private val settingsStore = container.settingsStore
    private val webSearchClient = container.webSearchClient
    private val mcpManager = container.mcpManager
    private val modelRepository = container.modelRepository
    private val engine = container.inferenceEngine

    val models: StateFlow<List<ModelEntry>> = modelRepository.models
    val settings: StateFlow<AppSettings> = settingsStore.settings
    val engineState: StateFlow<LoadedModelState> = engine.state
    val mcpServers: StateFlow<List<com.localside.ai.mcp.McpServerConfig>> = mcpManager.servers

    private val _selectedTab = MutableStateFlow(AppTab.CHAT)
    val selectedTab: StateFlow<AppTab> = _selectedTab.asStateFlow()

    private val _chatState = MutableStateFlow(ChatUiState())
    val chatState: StateFlow<ChatUiState> = _chatState.asStateFlow()

    private val _compareState = MutableStateFlow(CompareUiState())
    val compareState: StateFlow<CompareUiState> = _compareState.asStateFlow()

    private val _toolsState = MutableStateFlow(ToolsUiState())
    val toolsState: StateFlow<ToolsUiState> = _toolsState.asStateFlow()

    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

    private var activeGenerationJob: Job? = null

    init {
        loadInitialData()
        observeModelsForDefaults()
    }

    private fun loadInitialData() {
        val defaultWeb = settings.value.webSearchDefaultOn
        _toolsState.update { it.copy(webSearchEnabled = defaultWeb) }
        viewModelScope.launch(Dispatchers.IO) {
            val sessions = database.listSessions()
            val activeSession = sessions.firstOrNull()
            val messages = activeSession?.let { database.listMessages(it.id) }.orEmpty()
            val compareHistory = database.listCompareRuns()

            _chatState.update {
                it.copy(
                    sessions = sessions,
                    activeSessionId = activeSession?.id,
                    messages = messages,
                    webSearchEnabled = defaultWeb
                )
            }
            _compareState.update {
                it.copy(
                    history = compareHistory,
                    webSearchEnabled = defaultWeb
                )
            }
        }
    }

    private fun observeModelsForDefaults() {
        viewModelScope.launch {
            models.collect { allModels ->
                val ready = allModels.filter { it.isReady }
                if (ready.isEmpty()) return@collect

                val current = settings.value
                val validChat = ready.firstOrNull { it.spec.id == current.selectedChatModelId } ?: ready.first()
                val validTool = ready.firstOrNull { it.spec.id == current.selectedToolModelId } ?: validChat
                val validA = ready.firstOrNull { it.spec.id == current.compareModelAId } ?: ready.first()
                val validB = ready.firstOrNull { it.spec.id == current.compareModelBId }
                    ?: ready.firstOrNull { it.spec.id != validA.spec.id }
                    ?: ready.first()

                if (validChat.spec.id != current.selectedChatModelId ||
                    validTool.spec.id != current.selectedToolModelId ||
                    validA.spec.id != current.compareModelAId ||
                    validB.spec.id != current.compareModelBId
                ) {
                    settingsStore.update {
                        it.copy(
                            selectedChatModelId = validChat.spec.id,
                            selectedToolModelId = validTool.spec.id,
                            compareModelAId = validA.spec.id,
                            compareModelBId = validB.spec.id
                        )
                    }
                }

                _compareState.update { state ->
                    state.copy(
                        slotA = state.slotA.copy(modelId = validA.spec.id, modelName = validA.spec.name),
                        slotB = state.slotB.copy(modelId = validB.spec.id, modelName = validB.spec.name)
                    )
                }
            }
        }
    }

    fun selectTab(tab: AppTab) {
        _selectedTab.value = tab
    }

    fun showMessage(msg: String) {
        _snackbarMessage.value = msg
    }

    fun clearSnackbar() {
        _snackbarMessage.value = null
    }

    fun handleIncomingSharedText(sharedText: String) {
        val cleaned = sharedText.trim()
        if (cleaned.isEmpty()) return
        _toolsState.update { it.copy(inputText = cleaned, error = null) }
        _selectedTab.value = AppTab.TOOLS
        _snackbarMessage.value = "Loaded shared text into Free AI Tools"
    }

    // --- Model Management ---

    fun downloadModel(modelId: String) {
        modelRepository.startDownload(modelId)
    }

    fun cancelDownload(modelId: String) {
        modelRepository.cancelDownload(modelId)
    }

    fun stopAndDiscardDownload(modelId: String) {
        modelRepository.stopAndDiscardDownload(modelId)
        _snackbarMessage.value = "Download stopped and partial file cleared"
    }

    fun deleteModel(modelId: String) {
        viewModelScope.launch {
            if (engineState.value.modelId == modelId) {
                engine.unload()
            }
            modelRepository.deleteModel(modelId)
            _snackbarMessage.value = "Model removed from device storage"
        }
    }

    fun importLocalModel(uri: Uri) {
        viewModelScope.launch {
            _snackbarMessage.value = "Importing model file..."
            val result = modelRepository.importLocalModel(uri)
            result.onSuccess { spec ->
                _snackbarMessage.value = "Imported ${spec.name}"
            }.onFailure { err ->
                _snackbarMessage.value = err.message ?: "Import failed"
            }
        }
    }

    fun addCustomUrlModel(name: String, url: String) {
        val result = modelRepository.addCustomUrlModel(name, url)
        result.onSuccess { spec ->
            modelRepository.startDownload(spec.id)
            _snackbarMessage.value = "Downloading ${spec.name}..."
        }.onFailure { err ->
            _snackbarMessage.value = err.message ?: "Invalid URL"
        }
    }

    suspend fun inspectHuggingFaceRepo(rawInput: String): Result<List<com.localside.ai.data.HuggingFaceModelFile>> {
        return com.localside.ai.data.HuggingFaceRepoInspector.listCompatibleFiles(
            rawInput = rawInput,
            hfToken = settings.value.huggingFaceToken
        )
    }

    fun addAndDownloadHuggingFaceFile(file: com.localside.ai.data.HuggingFaceModelFile) {
        val result = modelRepository.addHuggingFaceFile(file)
        result.onSuccess { spec ->
            modelRepository.startDownload(spec.id)
            _snackbarMessage.value = "Downloading ${spec.name}..."
        }.onFailure { err ->
            _snackbarMessage.value = err.message ?: "Could not add model"
        }
    }

    fun getAvailableStorageBytes(): Long = modelRepository.getAvailableStorageBytes()
    fun getUsedModelsStorageBytes(): Long = modelRepository.getUsedModelsStorageBytes()

    // --- Settings ---

    fun updateBackendPreference(preference: BackendPreference) {
        settingsStore.update { it.copy(backendPreference = preference) }
        viewModelScope.launch {
            engine.unload()
            _snackbarMessage.value = "Hardware preference set to ${preference.label}"
        }
    }

    fun updateTemperature(temp: Float) {
        settingsStore.update { it.copy(temperature = temp.coerceIn(0.05f, 1.3f)) }
    }

    fun updateTopK(topK: Int) {
        settingsStore.update { it.copy(topK = topK.coerceIn(1, 100)) }
    }

    fun updateTopP(topP: Float) {
        settingsStore.update { it.copy(topP = topP.coerceIn(0.1f, 1.0f)) }
    }

    fun applySamplingPreset(preset: SamplingParameters, label: String) {
        settingsStore.update {
            it.copy(
                temperature = preset.temperature.toFloat(),
                topK = preset.topK,
                topP = preset.topP.toFloat()
            )
        }
        _snackbarMessage.value = "Applied $label sampling"
    }

    fun updateThinkingEnabled(enabled: Boolean) {
        settingsStore.update { it.copy(thinkingEnabled = enabled) }
    }

    fun updateThinkingBudget(budget: Int) {
        settingsStore.update { it.copy(thinkingBudget = budget) }
    }

    fun updateRepetitionGuard(guard: RepetitionGuard) {
        settingsStore.update { it.copy(repetitionGuard = guard) }
    }

    fun updateMaxContextTokens(tokens: Int) {
        settingsStore.update { it.copy(maxContextTokens = tokens) }
        viewModelScope.launch {
            engine.unload()
            _snackbarMessage.value = if (tokens == 0) "Context window set to Auto" else "Context window set to ${tokens / 1024}K"
        }
    }

    fun updateMaxOutputTokens(tokens: Int) {
        settingsStore.update { it.copy(maxOutputTokens = tokens) }
    }

    fun updateSpeculativeMode(mode: SpeculativePreference) {
        settingsStore.update { it.copy(speculativeMode = mode) }
        viewModelScope.launch {
            engine.unload()
            _snackbarMessage.value = "Speculative decoding: ${mode.label}"
        }
    }

    fun updateActivationPrecision(precision: PrecisionPreference) {
        settingsStore.update { it.copy(activationPrecision = precision) }
        viewModelScope.launch {
            engine.unload()
            _snackbarMessage.value = "Activation precision: ${precision.label}"
        }
    }

    fun updatePersona(persona: SystemPersona) {
        settingsStore.update { it.copy(persona = persona) }
    }

    fun updateCustomSystemPrompt(prompt: String) {
        settingsStore.update { it.copy(persona = SystemPersona.CUSTOM, customSystemPrompt = prompt.trim()) }
        _snackbarMessage.value = "Custom system instruction saved"
    }

    fun updateWebSearchDepth(depth: Int) {
        settingsStore.update { it.copy(webSearchDepth = depth.coerceIn(1, 10)) }
    }

    fun updateWebSearchDefaultOn(enabled: Boolean) {
        settingsStore.update { it.copy(webSearchDefaultOn = enabled) }
        _chatState.update { it.copy(webSearchEnabled = enabled) }
        _compareState.update { it.copy(webSearchEnabled = enabled) }
        _toolsState.update { it.copy(webSearchEnabled = enabled) }
    }

    fun updateHuggingFaceToken(token: String) {
        settingsStore.update { it.copy(huggingFaceToken = token.trim()) }
        _snackbarMessage.value = if (token.isBlank()) "Hugging Face token cleared" else "Hugging Face token saved"
    }

    fun updateCustomSearchUrl(url: String) {
        settingsStore.update { it.copy(customSearchUrl = url.trim()) }
        _snackbarMessage.value = if (url.isBlank()) {
            "Using built-in DuckDuckGo + Wikipedia web search"
        } else {
            "Custom SearXNG search endpoint saved"
        }
    }

    fun completeOnboarding() {
        settingsStore.update { it.copy(hasCompletedOnboarding = true) }
    }

    fun replayOnboarding() {
        settingsStore.update { it.copy(hasCompletedOnboarding = false) }
    }

    // --- Chat ---

    fun selectChatModel(modelId: String) {
        settingsStore.update { it.copy(selectedChatModelId = modelId) }
    }

    fun switchToVisionModelForChat(): Boolean {
        val visionModel = models.value.firstOrNull { it.isReady && it.spec.supportsVision } ?: return false
        selectChatModel(visionModel.spec.id)
        _snackbarMessage.value = "Switched to ${visionModel.spec.name} (Vision)"
        return true
    }

    fun switchToAudioModelForChat(): Boolean {
        val audioModel = models.value.firstOrNull { it.isReady && it.spec.supportsAudio } ?: return false
        selectChatModel(audioModel.spec.id)
        _snackbarMessage.value = "Switched to ${audioModel.spec.name} (Native Audio)"
        return true
    }

    fun setChatAttachment(imagePath: String?) {
        _chatState.update { it.copy(attachedImagePath = imagePath, error = null) }
    }

    fun setChatAudioAttachment(audioPath: String?, durationMs: Long = 0L) {
        val previous = _chatState.value.attachedAudioPath
        if (previous != null && previous != audioPath) {
            AudioAttachmentHelper.cleanupClip(previous)
        }
        _chatState.update {
            it.copy(
                attachedAudioPath = audioPath,
                attachedAudioDurationMs = if (audioPath != null) durationMs else 0L,
                error = null
            )
        }
    }

    fun toggleChatWebSearch(enabled: Boolean) {
        _chatState.update { it.copy(webSearchEnabled = enabled) }
    }

    fun createNewChat() {
        stopActiveGeneration()
        AudioAttachmentHelper.cleanupClip(_chatState.value.attachedAudioPath)
        viewModelScope.launch(Dispatchers.IO) {
            val session = database.createSession("New Chat", settings.value.selectedChatModelId)
            val sessions = database.listSessions()
            _chatState.update {
                it.copy(
                    sessions = sessions,
                    activeSessionId = session.id,
                    messages = emptyList(),
                    attachedImagePath = null,
                    attachedAudioPath = null,
                    attachedAudioDurationMs = 0L,
                    webSearchEnabled = settings.value.webSearchDefaultOn,
                    streamingSources = emptyList(),
                    streamingReply = "",
                    searchStatus = null,
                    error = null
                )
            }
            engine.resetConversation(
                systemPrompt = settings.value.resolvedSystemPrompt(),
                sampling = currentChatSampling()
            )
        }
    }

    fun openChatSession(sessionId: Long) {
        stopActiveGeneration()
        viewModelScope.launch(Dispatchers.IO) {
            val messages = database.listMessages(sessionId)
            _chatState.update {
                it.copy(
                    activeSessionId = sessionId,
                    messages = messages,
                    streamingReply = "",
                    streamingSources = emptyList(),
                    searchStatus = null,
                    error = null
                )
            }
            engine.resetConversation(
                systemPrompt = settings.value.resolvedSystemPrompt(),
                sampling = currentChatSampling()
            )
        }
    }

    fun deleteChatSession(sessionId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            database.deleteSession(sessionId)
            val remaining = database.listSessions()
            val next = remaining.firstOrNull()
            val messages = next?.let { database.listMessages(it.id) }.orEmpty()
            _chatState.update {
                it.copy(
                    sessions = remaining,
                    activeSessionId = next?.id,
                    messages = messages
                )
            }
        }
    }

    fun sendChatMessage(rawPrompt: String) {
        val currentChat = _chatState.value
        val imagePath = currentChat.attachedImagePath
        val audioPath = currentChat.attachedAudioPath
        val audioDurationMs = currentChat.attachedAudioDurationMs
        val trimmedInput = rawPrompt.trim()

        val prompt = trimmedInput.ifEmpty {
            when {
                audioPath != null && imagePath != null ->
                    "Listen carefully to the voice clip in its original language and inspect the attached image, then respond."
                audioPath != null ->
                    "Listen carefully to this spoken voice clip in its original language and respond directly."
                imagePath != null -> "Describe this image and highlight any key details."
                else -> ""
            }
        }
        if (prompt.isEmpty() || currentChat.isGenerating) return

        val model = findReadyModel(settings.value.selectedChatModelId)
        if (model == null) {
            _chatState.update { it.copy(error = "Download a model in the Models tab first (Qwen 3 0.6B is only 328 MB!).") }
            return
        }

        if (imagePath != null && !model.spec.supportsVision) {
            _chatState.update {
                it.copy(error = "${model.spec.name} is text-only. Switch to Gemma 4 E2B or E4B to send images/camera photos.")
            }
            return
        }

        if (audioPath != null && !model.spec.supportsAudio) {
            _chatState.update {
                it.copy(error = "${model.spec.name} is text-only. Switch to Gemma 4 E2B or E4B to send native voice clips.")
            }
            return
        }

        val displayUserMessage = when {
            audioPath != null && trimmedInput.isNotEmpty() ->
                "$trimmedInput\n[Voice clip · ${AudioAttachmentHelper.formatDuration(audioDurationMs)}]"
            audioPath != null ->
                "Voice clip (${AudioAttachmentHelper.formatDuration(audioDurationMs)})"
            else -> prompt
        }

        val useWebSearch = currentChat.webSearchEnabled
        val currentSettings = settings.value

        activeGenerationJob?.cancel()
        activeGenerationJob = viewModelScope.launch {
            try {
                val sessionId = withContext(Dispatchers.IO) {
                    val existingId = _chatState.value.activeSessionId
                    if (existingId != null) {
                        if (_chatState.value.messages.isEmpty()) {
                            database.updateSessionTitle(existingId, displayUserMessage.take(42))
                        }
                        existingId
                    } else {
                        database.createSession(displayUserMessage.take(42), model.spec.id).id
                    }
                }

                withContext(Dispatchers.IO) {
                    database.insertMessage(
                        sessionId = sessionId,
                        isUser = true,
                        content = displayUserMessage,
                        imagePath = imagePath
                    )
                }

                val updatedMessages = withContext(Dispatchers.IO) { database.listMessages(sessionId) }
                val updatedSessions = withContext(Dispatchers.IO) { database.listSessions() }

                _chatState.update {
                    it.copy(
                        sessions = updatedSessions,
                        activeSessionId = sessionId,
                        messages = updatedMessages,
                        attachedImagePath = null,
                        attachedAudioPath = null,
                        attachedAudioDurationMs = 0L,
                        streamingReply = "",
                        streamingSources = emptyList(),
                        searchStatus = if (useWebSearch) "Searching the web..." else null,
                        isGenerating = true,
                        error = null
                    )
                }

                var foundSources: List<WebSource> = emptyList()
                val finalPrompt = if (useWebSearch) {
                    val searchRes = webSearchClient.search(
                        query = prompt,
                        customSearxngBaseUrl = currentSettings.customSearchUrl,
                        maxResults = currentSettings.webSearchDepth,
                        onStatus = { status ->
                            _chatState.update { it.copy(searchStatus = status) }
                        }
                    )
                    searchRes.onSuccess { res ->
                        foundSources = res.sources
                        val readDetail = if (res.pagesReadCount > 0) {
                            " · read ${res.pagesReadCount} articles"
                        } else {
                            ""
                        }
                        _chatState.update {
                            it.copy(
                                streamingSources = res.sources,
                                searchStatus = "${res.providerName}: ${res.sources.size} sources$readDetail"
                            )
                        }
                    }.onFailure { err ->
                        _chatState.update {
                            it.copy(searchStatus = "Web search skipped (${err.message}); answering offline...")
                        }
                    }
                    WebSearchClient.buildGroundedPrompt(prompt, foundSources)
                } else {
                    prompt
                }

                val (mcpToolSig, mcpToolProviders) = if (_chatState.value.mcpEnabled) {
                    mcpManager.buildLiteRtToolProviders { activity ->
                        _chatState.update { it.copy(searchStatus = activity) }
                    }
                } else {
                    "" to emptyList()
                }

                val loadResult = engine.loadModel(
                    modelId = model.spec.id,
                    modelName = model.spec.name,
                    modelPath = model.localPath!!,
                    isTensorNpuModel = model.spec.isTensorNpuVariant,
                    supportsVision = model.spec.supportsVision,
                    supportsAudio = model.spec.supportsAudio,
                    backendPreference = currentSettings.backendPreference,
                    systemPrompt = currentSettings.resolvedSystemPrompt(),
                    sampling = currentChatSampling(),
                    runtimeTuning = currentSettings.toEngineRuntimeTuning(),
                    tools = mcpToolProviders,
                    toolSignature = mcpToolSig
                )

                if (loadResult.isFailure) {
                    _chatState.update {
                        it.copy(
                            isGenerating = false,
                            searchStatus = null,
                            error = loadResult.exceptionOrNull()?.message ?: "Failed to load ${model.spec.name}"
                        )
                    }
                    return@launch
                }

                val images = listOfNotNull(imagePath)
                val audios = listOfNotNull(audioPath)
                val genTuning = currentSettings.toGenerationTuning()
                val priorHistory = updatedMessages
                    .dropLast(1) // exclude current user message being sent now
                    .map { it.isUser to it.content }

                // Proactive sliding-window rollover if KV cache is approaching capacity
                val currentTokens = engine.getCurrentTokenCount()
                val contextLimit = engineState.value.estimatedContextLimit.coerceAtLeast(1024)
                val incomingEstimate = (finalPrompt.length / 3) + 128 +
                    (if (images.isNotEmpty()) 320 else 0) +
                    (if (audios.isNotEmpty()) 400 else 0) +
                    (if (genTuning.thinkingEnabled) genTuning.thinkingBudget.coerceAtMost(512) else 0)

                if (currentTokens > 0 && currentTokens + incomingEstimate > (contextLimit * 0.78).toInt()) {
                    _chatState.update { it.copy(searchStatus = "Context full · refreshing memory...") }
                    engine.compactConversation(
                        recentTurns = priorHistory,
                        baseSystemPrompt = currentSettings.resolvedSystemPrompt(),
                        sampling = currentChatSampling(),
                        tools = mcpToolProviders,
                        toolSignature = mcpToolSig
                    )
                }

                var attempt = 0
                var completedTurn = false
                while (attempt < 2 && !completedTurn) {
                    var shouldRetryAfterCompaction = false
                    engine.generateStream(
                        prompt = finalPrompt,
                        imagePaths = images,
                        audioPaths = audios,
                        tuning = genTuning
                    ).collect { event ->
                        when (event) {
                            is StreamEvent.Token -> {
                                _chatState.update {
                                    it.copy(
                                        streamingReply = event.accumulated,
                                        searchStatus = null
                                    )
                                }
                            }
                            is StreamEvent.Completed -> {
                                completedTurn = true
                                withContext(Dispatchers.IO) {
                                    database.insertMessage(
                                        sessionId = sessionId,
                                        isUser = false,
                                        content = event.fullText,
                                        modelName = model.spec.name,
                                        backendLabel = event.metrics.activeBackend.badgeLabel,
                                        tokensPerSec = event.metrics.tokensPerSecond,
                                        ttftMs = event.metrics.timeToFirstTokenMs,
                                        sourcesJson = WebSourceSerializer.toJson(foundSources).ifBlank { null }
                                    )
                                }
                                val refreshed = withContext(Dispatchers.IO) { database.listMessages(sessionId) }
                                _chatState.update {
                                    it.copy(
                                        messages = refreshed,
                                        streamingReply = "",
                                        streamingSources = emptyList(),
                                        searchStatus = null,
                                        isGenerating = false
                                    )
                                }
                            }
                            is StreamEvent.Error -> {
                                if (attempt == 0 && LocalInferenceEngine.isContextFullError(event.message)) {
                                    val observed = engine.getCurrentTokenCount()
                                    if (observed >= 512) {
                                        engine.recordTighterContextLimit(observed)
                                    }
                                    shouldRetryAfterCompaction = true
                                } else {
                                    completedTurn = true
                                    _chatState.update {
                                        it.copy(
                                            isGenerating = false,
                                            streamingReply = "",
                                            searchStatus = null,
                                            error = event.message
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (shouldRetryAfterCompaction) {
                        attempt++
                        _chatState.update {
                            it.copy(
                                streamingReply = "",
                                searchStatus = "Context full · auto-compacting & retrying...",
                                error = null
                            )
                        }
                        engine.compactConversation(
                            recentTurns = priorHistory.takeLast(2),
                            baseSystemPrompt = currentSettings.resolvedSystemPrompt(),
                            sampling = currentChatSampling(),
                            tools = mcpToolProviders,
                            toolSignature = mcpToolSig
                        )
                        _snackbarMessage.value = "Context refreshed automatically (recent memory kept)"
                    } else {
                        break
                    }
                }
            } catch (_: CancellationException) {
                val partial = _chatState.value.streamingReply.trim()
                val activeSid = _chatState.value.activeSessionId
                if (partial.isNotEmpty() && activeSid != null) {
                    withContext(Dispatchers.IO) {
                        database.insertMessage(
                            sessionId = activeSid,
                            isUser = false,
                            content = "$partial\n\n_(stopped)_",
                            modelName = model.spec.name,
                            backendLabel = engineState.value.activeBackend?.badgeLabel,
                            sourcesJson = null
                        )
                    }
                    val refreshed = withContext(Dispatchers.IO) { database.listMessages(activeSid) }
                    _chatState.update { it.copy(messages = refreshed) }
                }
                _chatState.update {
                    it.copy(
                        streamingReply = "",
                        streamingSources = emptyList(),
                        searchStatus = null,
                        isGenerating = false
                    )
                }
            } finally {
                // Always clean up temporary voice clip after AI has processed it
                AudioAttachmentHelper.cleanupClip(audioPath)
            }
        }
    }

    // --- Side-by-Side Compare ---

    fun updateComparePrompt(prompt: String) {
        _compareState.update { it.copy(prompt = prompt) }
    }

    fun toggleCompareCodingMode(enabled: Boolean) {
        _compareState.update { it.copy(codingMode = enabled) }
    }

    fun toggleCompareWebSearch(enabled: Boolean) {
        _compareState.update { it.copy(webSearchEnabled = enabled) }
    }

    fun setCompareAttachment(imagePath: String?) {
        _compareState.update { it.copy(attachedImagePath = imagePath) }
    }

    fun setCompareAudioAttachment(audioPath: String?, durationMs: Long = 0L) {
        val previous = _compareState.value.attachedAudioPath
        if (previous != null && previous != audioPath) {
            AudioAttachmentHelper.cleanupClip(previous)
        }
        _compareState.update {
            it.copy(
                attachedAudioPath = audioPath,
                attachedAudioDurationMs = if (audioPath != null) durationMs else 0L
            )
        }
    }

    fun selectCompareModelA(modelId: String) {
        settingsStore.update { it.copy(compareModelAId = modelId) }
        val model = models.value.firstOrNull { it.spec.id == modelId }
        _compareState.update {
            it.copy(slotA = it.slotA.copy(modelId = modelId, modelName = model?.spec?.name ?: "Select model"))
        }
    }

    fun selectCompareModelB(modelId: String) {
        settingsStore.update { it.copy(compareModelBId = modelId) }
        val model = models.value.firstOrNull { it.spec.id == modelId }
        _compareState.update {
            it.copy(slotB = it.slotB.copy(modelId = modelId, modelName = model?.spec?.name ?: "Select model"))
        }
    }

    fun runSideBySideComparison() {
        val state = _compareState.value
        val imagePath = state.attachedImagePath
        val audioPath = state.attachedAudioPath
        val prompt = state.prompt.trim().ifEmpty {
            when {
                audioPath != null -> "Listen carefully to this spoken voice clip in its original language and respond directly."
                imagePath != null -> "Describe what you see in this image."
                else -> ""
            }
        }
        if (prompt.isEmpty() || state.isRunning) return

        val modelA = findReadyModel(state.slotA.modelId ?: settings.value.compareModelAId)
        val modelB = findReadyModel(state.slotB.modelId ?: settings.value.compareModelBId)

        if (modelA == null || modelB == null) {
            _snackbarMessage.value = "Download at least 2 models (e.g. Qwen + Gemma) in the Models tab to compare side-by-side."
            return
        }

        val currentSettings = settings.value
        val systemPrompt = if (state.codingMode) {
            SystemPersona.ENGINEER.prompt
        } else {
            currentSettings.resolvedSystemPrompt()
        }
        val sampling = if (state.codingMode) SamplingParameters.CODING else currentChatSampling()

        activeGenerationJob?.cancel()
        activeGenerationJob = viewModelScope.launch {
            try {
                _compareState.update {
                    it.copy(
                        isRunning = true,
                        selectedWinner = null,
                        lastRunId = null,
                        attachedAudioPath = null,
                        attachedAudioDurationMs = 0L,
                        webSources = emptyList(),
                        searchStatus = if (state.webSearchEnabled) "Searching web for both models..." else null,
                        slotA = CompareSlotState(
                            modelId = modelA.spec.id,
                            modelName = modelA.spec.name,
                            phase = CompareSlotPhase.LOADING
                        ),
                        slotB = CompareSlotState(
                            modelId = modelB.spec.id,
                            modelName = modelB.spec.name,
                            phase = CompareSlotPhase.IDLE
                        )
                    )
                }

                var sources: List<WebSource> = emptyList()
                val effectivePrompt = if (state.webSearchEnabled) {
                    webSearchClient.search(
                        query = prompt,
                        customSearxngBaseUrl = currentSettings.customSearchUrl,
                        maxResults = currentSettings.webSearchDepth,
                        onStatus = { status ->
                            _compareState.update { it.copy(searchStatus = status) }
                        }
                    )
                        .onSuccess { res ->
                            sources = res.sources
                            val readDetail = if (res.pagesReadCount > 0) " · read ${res.pagesReadCount} pages" else ""
                            _compareState.update {
                                it.copy(
                                    webSources = res.sources,
                                    searchStatus = "${res.providerName}: ${res.sources.size} sources$readDetail"
                                )
                            }
                        }
                        .onFailure {
                            _compareState.update { it.copy(searchStatus = "Web search unavailable; running offline") }
                        }
                    WebSearchClient.buildGroundedPrompt(prompt, sources)
                } else {
                    prompt
                }

                val images = listOfNotNull(imagePath)
                val audios = listOfNotNull(audioPath)

                val resultA = runSingleCompareSlot(
                    model = modelA,
                    prompt = effectivePrompt,
                    imagePaths = images,
                    audioPaths = audios,
                    systemPrompt = systemPrompt,
                    sampling = sampling
                ) { updatedSlot ->
                    _compareState.update { it.copy(slotA = updatedSlot) }
                }

                if (modelA.spec.id == modelB.spec.id) {
                    engine.resetConversation(systemPrompt, sampling)
                }

                val resultB = runSingleCompareSlot(
                    model = modelB,
                    prompt = effectivePrompt,
                    imagePaths = images,
                    audioPaths = audios,
                    systemPrompt = systemPrompt,
                    sampling = sampling
                ) { updatedSlot ->
                    _compareState.update { it.copy(slotB = updatedSlot) }
                }

                val savedId = withContext(Dispatchers.IO) {
                    database.insertCompareRun(
                        CompareRunEntity(
                            id = 0L,
                            prompt = prompt,
                            modelAName = modelA.spec.name,
                            modelBName = modelB.spec.name,
                            outputA = resultA.output,
                            outputB = resultB.output,
                            backendA = resultA.backend?.badgeLabel ?: "-",
                            backendB = resultB.backend?.badgeLabel ?: "-",
                            tpsA = resultA.tokensPerSec,
                            tpsB = resultB.tokensPerSec,
                            ttftA = resultA.ttftMs,
                            ttftB = resultB.ttftMs,
                            winner = null,
                            createdAt = System.currentTimeMillis()
                        )
                    )
                }
                val updatedHistory = withContext(Dispatchers.IO) { database.listCompareRuns() }

                _compareState.update {
                    it.copy(
                        isRunning = false,
                        searchStatus = null,
                        lastRunId = savedId,
                        history = updatedHistory
                    )
                }
            } finally {
                AudioAttachmentHelper.cleanupClip(audioPath)
            }
        }
    }

    private suspend fun runSingleCompareSlot(
        model: ModelEntry,
        prompt: String,
        imagePaths: List<String>,
        audioPaths: List<String>,
        systemPrompt: String,
        sampling: SamplingParameters,
        onUpdate: (CompareSlotState) -> Unit
    ): CompareSlotState {
        var slot = CompareSlotState(
            modelId = model.spec.id,
            modelName = model.spec.name,
            phase = CompareSlotPhase.LOADING
        )
        onUpdate(slot)

        if (imagePaths.isNotEmpty() && !model.spec.supportsVision) {
            slot = slot.copy(
                phase = CompareSlotPhase.ERROR,
                error = "${model.spec.name} is text-only (pick Gemma 4 for vision comparison)."
            )
            onUpdate(slot)
            return slot
        }

        if (audioPaths.isNotEmpty() && !model.spec.supportsAudio) {
            slot = slot.copy(
                phase = CompareSlotPhase.ERROR,
                error = "${model.spec.name} is text-only (pick Gemma 4 for native voice audio)."
            )
            onUpdate(slot)
            return slot
        }

        val currentSettings = settings.value
        val loadResult = engine.loadModel(
            modelId = model.spec.id,
            modelName = model.spec.name,
            modelPath = model.localPath!!,
            isTensorNpuModel = model.spec.isTensorNpuVariant,
            supportsVision = model.spec.supportsVision,
            supportsAudio = model.spec.supportsAudio,
            backendPreference = currentSettings.backendPreference,
            systemPrompt = systemPrompt,
            sampling = sampling,
            runtimeTuning = currentSettings.toEngineRuntimeTuning()
        )

        if (loadResult.isFailure) {
            slot = slot.copy(
                phase = CompareSlotPhase.ERROR,
                error = loadResult.exceptionOrNull()?.message ?: "Failed to load ${model.spec.name}"
            )
            onUpdate(slot)
            return slot
        }

        engine.resetConversation(systemPrompt, sampling)

        slot = slot.copy(
            phase = CompareSlotPhase.STREAMING,
            backend = loadResult.getOrNull()
        )
        onUpdate(slot)

        try {
            engine.generateStream(
                prompt = prompt,
                imagePaths = imagePaths,
                audioPaths = audioPaths,
                tuning = currentSettings.toGenerationTuning()
            ).collect { event ->
                when (event) {
                    is StreamEvent.Token -> {
                        slot = slot.copy(output = event.accumulated)
                        onUpdate(slot)
                    }
                    is StreamEvent.Completed -> {
                        slot = slot.copy(
                            phase = CompareSlotPhase.DONE,
                            output = event.fullText,
                            backend = event.metrics.activeBackend,
                            tokensPerSec = event.metrics.tokensPerSecond,
                            ttftMs = event.metrics.timeToFirstTokenMs
                        )
                        onUpdate(slot)
                    }
                    is StreamEvent.Error -> {
                        slot = slot.copy(phase = CompareSlotPhase.ERROR, error = event.message)
                        onUpdate(slot)
                    }
                }
            }
        } catch (ce: CancellationException) {
            slot = slot.copy(phase = CompareSlotPhase.DONE)
            onUpdate(slot)
            throw ce
        }
        return slot
    }

    fun voteCompareWinner(winnerLabel: String) {
        val runId = _compareState.value.lastRunId ?: return
        _compareState.update { it.copy(selectedWinner = winnerLabel) }
        viewModelScope.launch(Dispatchers.IO) {
            database.updateCompareWinner(runId, winnerLabel)
            val updated = database.listCompareRuns()
            _compareState.update { it.copy(history = updated) }
        }
    }

    // --- Free AI Tools & Coding Studio ---

    fun selectTool(preset: AiToolPreset) {
        _toolsState.update {
            it.copy(
                selectedTool = preset,
                selectedOption = preset.secondaryOptions.firstOrNull().orEmpty(),
                error = null
            )
        }
    }

    fun selectToolOption(option: String) {
        _toolsState.update { it.copy(selectedOption = option) }
    }

    fun updateToolInput(text: String) {
        _toolsState.update { it.copy(inputText = text) }
    }

    fun setToolAttachment(imagePath: String?) {
        _toolsState.update { it.copy(attachedImagePath = imagePath, error = null) }
    }

    fun setToolAudioAttachment(audioPath: String?, durationMs: Long = 0L) {
        val previous = _toolsState.value.attachedAudioPath
        if (previous != null && previous != audioPath) {
            AudioAttachmentHelper.cleanupClip(previous)
        }
        _toolsState.update {
            it.copy(
                attachedAudioPath = audioPath,
                attachedAudioDurationMs = if (audioPath != null) durationMs else 0L,
                error = null
            )
        }
    }

    fun toggleToolWebSearch(enabled: Boolean) {
        _toolsState.update { it.copy(webSearchEnabled = enabled) }
    }

    fun selectToolModel(modelId: String) {
        settingsStore.update { it.copy(selectedToolModelId = modelId) }
    }

    fun switchToVisionModelForTools(): Boolean {
        val visionModel = models.value.firstOrNull { it.isReady && it.spec.supportsVision } ?: return false
        selectToolModel(visionModel.spec.id)
        _snackbarMessage.value = "Switched to ${visionModel.spec.name} (Vision)"
        return true
    }

    fun switchToAudioModelForTools(): Boolean {
        val audioModel = models.value.firstOrNull { it.isReady && it.spec.supportsAudio } ?: return false
        selectToolModel(audioModel.spec.id)
        _snackbarMessage.value = "Switched to ${audioModel.spec.name} (Native Audio)"
        return true
    }

    fun runSelectedTool() {
        val state = _toolsState.value
        val imagePath = state.attachedImagePath
        val audioPath = state.attachedAudioPath
        val input = state.inputText.trim().ifEmpty {
            when {
                audioPath != null -> "Listen carefully to the spoken audio clip in its original language and perform the requested task."
                imagePath != null -> "Analyze this image for the selected task."
                else -> ""
            }
        }
        if (input.isEmpty() || state.isRunning) return

        val model = findReadyModel(settings.value.selectedToolModelId ?: settings.value.selectedChatModelId)
        if (model == null) {
            _toolsState.update { it.copy(error = "Download a model in the Models tab first to run offline tools.") }
            return
        }

        if (imagePath != null && !model.spec.supportsVision) {
            _toolsState.update {
                it.copy(error = "${model.spec.name} is text-only. Switch to Gemma 4 E2B or E4B to attach images or code screenshots.")
            }
            return
        }

        if (audioPath != null && !model.spec.supportsAudio) {
            _toolsState.update {
                it.copy(error = "${model.spec.name} is text-only. Switch to Gemma 4 E2B or E4B to process native voice clips.")
            }
            return
        }

        val currentSettings = settings.value
        val tool = state.selectedTool
        val basePrompt = tool.buildUserPrompt(input, state.selectedOption)

        activeGenerationJob?.cancel()
        activeGenerationJob = viewModelScope.launch {
            try {
                _toolsState.update {
                    it.copy(
                        isRunning = true,
                        attachedAudioPath = null,
                        attachedAudioDurationMs = 0L,
                        outputText = "",
                        webSources = emptyList(),
                        metrics = null,
                        error = null,
                        statusText = if (state.webSearchEnabled) "Searching the web..." else "Loading ${model.spec.name}..."
                    )
                }

                var sources: List<WebSource> = emptyList()
                val builtPrompt = if (state.webSearchEnabled) {
                    webSearchClient.search(
                        query = input,
                        customSearxngBaseUrl = currentSettings.customSearchUrl,
                        maxResults = currentSettings.webSearchDepth,
                        onStatus = { status ->
                            _toolsState.update { it.copy(statusText = status) }
                        }
                    )
                        .onSuccess { res ->
                            sources = res.sources
                            val readDetail = if (res.pagesReadCount > 0) " (${res.pagesReadCount} read)" else ""
                            _toolsState.update {
                                it.copy(
                                    webSources = res.sources,
                                    statusText = "${res.providerName}: ${res.sources.size} sources$readDetail · loading ${model.spec.name}..."
                                )
                            }
                        }
                        .onFailure {
                            _toolsState.update { it.copy(statusText = "Web search skipped · running offline...") }
                        }
                    WebSearchClient.buildGroundedPrompt(basePrompt, sources)
                } else {
                    basePrompt
                }

                val loadResult = engine.loadModel(
                    modelId = model.spec.id,
                    modelName = model.spec.name,
                    modelPath = model.localPath!!,
                    isTensorNpuModel = model.spec.isTensorNpuVariant,
                    supportsVision = model.spec.supportsVision,
                    supportsAudio = model.spec.supportsAudio,
                    backendPreference = currentSettings.backendPreference,
                    systemPrompt = tool.systemPrompt,
                    sampling = tool.sampling,
                    runtimeTuning = currentSettings.toEngineRuntimeTuning()
                )

                if (loadResult.isFailure) {
                    _toolsState.update {
                        it.copy(
                            isRunning = false,
                            statusText = null,
                            error = loadResult.exceptionOrNull()?.message ?: "Failed to initialize model"
                        )
                    }
                    return@launch
                }

                engine.resetConversation(tool.systemPrompt, tool.sampling)
                _toolsState.update {
                    it.copy(statusText = "Running ${tool.title} on ${loadResult.getOrNull()?.badgeLabel}...")
                }

                engine.generateStream(
                    prompt = builtPrompt,
                    imagePaths = listOfNotNull(imagePath),
                    audioPaths = listOfNotNull(audioPath),
                    tuning = currentSettings.toGenerationTuning()
                ).collect { event ->
                    when (event) {
                        is StreamEvent.Token -> {
                            _toolsState.update { it.copy(outputText = event.accumulated) }
                        }
                        is StreamEvent.Completed -> {
                            _toolsState.update {
                                it.copy(
                                    outputText = event.fullText,
                                    metrics = event.metrics,
                                    isRunning = false,
                                    statusText = null
                                )
                            }
                        }
                        is StreamEvent.Error -> {
                            _toolsState.update {
                                it.copy(
                                    isRunning = false,
                                    statusText = null,
                                    error = event.message
                                )
                            }
                        }
                    }
                }
            } catch (_: CancellationException) {
                _toolsState.update { it.copy(isRunning = false, statusText = null) }
            } finally {
                AudioAttachmentHelper.cleanupClip(audioPath)
            }
        }
    }

    // --- MCP (Model Context Protocol) Tools ---

    fun toggleChatMcp(enabled: Boolean) {
        _chatState.update { it.copy(mcpEnabled = enabled) }
        val count = mcpManager.activeToolCount()
        _snackbarMessage.value = if (enabled) {
            "MCP Tools ON ($count active)"
        } else {
            "MCP Tools OFF"
        }
    }

    fun addMcpServer(name: String, url: String, authToken: String) {
        viewModelScope.launch {
            val res = mcpManager.addServer(name, url, authToken)
            res.onSuccess { server ->
                _chatState.update { it.copy(mcpEnabled = true) }
                _snackbarMessage.value = "Connected ${server.name} (${server.tools.size} tools)"
            }.onFailure { err ->
                _snackbarMessage.value = err.message ?: "Could not connect to MCP server"
            }
        }
    }

    fun syncMcpServer(serverId: String) {
        viewModelScope.launch {
            val res = mcpManager.syncServer(serverId)
            res.onSuccess { server ->
                _snackbarMessage.value = "Synced ${server.name}: ${server.tools.size} tools"
            }.onFailure { err ->
                _snackbarMessage.value = err.message ?: "MCP sync failed"
            }
        }
    }

    fun toggleMcpServer(serverId: String, enabled: Boolean) {
        mcpManager.toggleServer(serverId, enabled)
    }

    fun deleteMcpServer(serverId: String) {
        mcpManager.deleteServer(serverId)
        _snackbarMessage.value = "MCP server removed"
    }

    fun stopActiveGeneration() {
        engine.cancelGeneration()
        activeGenerationJob?.cancel()
        activeGenerationJob = null
        _chatState.update { it.copy(isGenerating = false, searchStatus = null) }
        _compareState.update { it.copy(isRunning = false, searchStatus = null) }
        _toolsState.update { it.copy(isRunning = false, statusText = null) }
    }

    private fun findReadyModel(preferredId: String?): ModelEntry? {
        val ready = models.value.filter { it.isReady }
        if (ready.isEmpty()) return null
        return ready.firstOrNull { it.spec.id == preferredId } ?: ready.first()
    }

    private fun currentChatSampling(): SamplingParameters = settings.value.toSamplingParameters()
}
