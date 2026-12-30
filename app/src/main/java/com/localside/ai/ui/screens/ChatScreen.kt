package com.localside.ai.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddComment
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.localside.ai.data.ChatMessageEntity
import com.localside.ai.engine.ActiveBackend
import com.localside.ai.search.WebSource
import com.localside.ai.search.WebSourceSerializer
import com.localside.ai.ui.components.CompactIconButton
import com.localside.ai.ui.components.CompactPill
import com.localside.ai.ui.components.ComposerPlusAction
import com.localside.ai.ui.components.ComposerPlusMenuButton
import com.localside.ai.ui.components.FormatUtils
import com.localside.ai.ui.components.HardwareBadge
import com.localside.ai.ui.components.LocalImageThumbnail
import com.localside.ai.ui.components.MarkdownCodeText
import com.localside.ai.ui.components.ModelPickerBottomSheet
import com.localside.ai.ui.components.NeonHomeEmptyState
import com.localside.ai.ui.components.NeonNoModelsWelcomeCard
import com.localside.ai.ui.components.PendingAudioBar
import com.localside.ai.ui.components.PendingDocumentBar
import com.localside.ai.ui.components.PendingImageBar
import com.localside.ai.ui.components.VoiceRecordingBar
import com.localside.ai.ui.components.WebSourcesStrip
import com.localside.ai.ui.components.rememberMediaPickerController
import com.localside.ai.ui.viewmodel.AppTab
import com.localside.ai.ui.viewmodel.LocalSideViewModel
import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import com.localside.ai.util.DeviceLocationHelper
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(viewModel: LocalSideViewModel) {
    val context = LocalContext.current
    val chatState by viewModel.chatState.collectAsStateWithLifecycle()
    val models by viewModel.models.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val engineState by viewModel.engineState.collectAsStateWithLifecycle()

    val readyModels = remember(models) { models.filter { it.isReady } }
    val selectedModel = remember(models, settings.selectedChatModelId) {
        readyModels.firstOrNull { it.spec.id == settings.selectedChatModelId } ?: readyModels.firstOrNull()
    }
    val hasAnyVisionModel = remember(readyModels) { readyModels.any { it.spec.supportsVision } }
    val hasAnyAudioModel = remember(readyModels) { readyModels.any { it.spec.supportsAudio } }

    var input by remember { mutableStateOf("") }
    var showModelPicker by remember { mutableStateOf(false) }
    var showHistorySheet by remember { mutableStateOf(false) }
    var pendingLocationPrompt by remember { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()
    val isImeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0

    val locationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val granted = grants[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            grants[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        if (!granted) {
            viewModel.showMessage("Location permission denied — enable Location in Settings for auto nearby search")
        }
        val pending = pendingLocationPrompt
        pendingLocationPrompt = null
        if (pending != null) {
            viewModel.sendChatMessage(pending)
        }
    }

    fun sendOrRequestLocation(promptText: String) {
        if (DeviceLocationHelper.isNearbyOrLocationQuery(promptText) &&
            !DeviceLocationHelper.hasLocationPermission(context)
        ) {
            pendingLocationPrompt = promptText
            locationPermissionLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION
                )
            )
        } else {
            viewModel.sendChatMessage(promptText)
        }
    }

    // Track whether the user wants auto-follow to stay pinned to the bottom anchor during streaming.
    // Scrolling up pauses auto-follow immediately; scrolling back to the bottom (or sending a new
    // message) re-enables it so the viewport NEVER fights the user or jumps back up to the top of
    // a tall streaming bubble.
    var autoFollowBottom by remember { mutableStateOf(true) }
    val isNearBottom by remember {
        derivedStateOf { !listState.canScrollForward }
    }

    LaunchedEffect(listState.isScrollInProgress, isNearBottom) {
        if (listState.isScrollInProgress) {
            autoFollowBottom = isNearBottom
        } else if (isNearBottom) {
            autoFollowBottom = true
        }
    }

    val mediaController = rememberMediaPickerController(
        onImageAttached = { path -> viewModel.setChatAttachment(path) },
        onAudioAttached = { path, durationMs -> viewModel.setChatAudioAttachment(path, durationMs) },
        onDocumentAttached = { doc -> viewModel.setChatDocument(doc) },
        onMessage = { msg -> viewModel.showMessage(msg) }
    )

    // Scroll cleanly to the bottom anchor when new messages arrive or IME opens
    LaunchedEffect(chatState.messages.size, isImeVisible) {
        val anchorIndex = chatState.messages.size + if (chatState.isGenerating) 1 else 0
        if (anchorIndex > 0 && autoFollowBottom) {
            listState.scrollToItem(anchorIndex)
        }
    }

    // Smoothly keep the bottom of the growing streaming bubble visible without thrashing layout
    LaunchedEffect(chatState.streamingReply.length, chatState.isGenerating) {
        if (chatState.isGenerating && autoFollowBottom && !listState.isScrollInProgress) {
            delay(70)
            if (autoFollowBottom && !listState.isScrollInProgress) {
                val anchorIndex = chatState.messages.size + 1
                listState.scrollToItem(anchorIndex)
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        // Ultra-clean minimalist top header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            CompactIconButton(
                icon = Icons.Default.History,
                contentDescription = "Chat history",
                onClick = { showHistorySheet = true }
            )

            Surface(
                shape = RoundedCornerShape(999.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier
                    .weight(1f)
                    .clickable { showModelPicker = true }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = selectedModel?.spec?.name ?: "Select model",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        val baseSubtitle = engineState.statusMessage
                            ?: engineState.activeBackend?.badgeLabel
                            ?: viewModel.hardwareProfile.shortHardwareSummary
                        val subtitle = if (engineState.conversationTokens > 0 && !engineState.isLoading) {
                            val limitLabel = com.localside.ai.engine.AdaptiveContextPlanner.formatK(
                                engineState.estimatedContextLimit
                            )
                            val modeTag = if (engineState.canExpandContext) "↗" else ""
                            "$baseSubtitle · ${engineState.conversationTokens}/$limitLabel$modeTag"
                        } else {
                            baseSubtitle
                        }
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Icon(
                        imageVector = Icons.Default.KeyboardArrowDown,
                        contentDescription = "Switch model",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            CompactIconButton(
                icon = Icons.Default.AddComment,
                contentDescription = "New chat",
                onClick = { viewModel.createNewChat() }
            )
        }
        HorizontalDivider(thickness = 0.6.dp, color = MaterialTheme.colorScheme.outlineVariant)

        // Messages area
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            if (readyModels.isEmpty()) {
                NeonNoModelsWelcomeCard(
                    hardwareSummary = viewModel.hardwareProfile.shortHardwareSummary,
                    isTensor = viewModel.hardwareProfile.supportsTensorNpu,
                    onGoToModels = { viewModel.selectTab(AppTab.MODELS) }
                )
            } else if (chatState.messages.isEmpty() && !chatState.isGenerating) {
                NeonHomeEmptyState(
                    modelName = selectedModel?.spec?.name ?: "Local Model",
                    supportsVision = selectedModel?.spec?.supportsVision == true,
                    onPickPrompt = { prompt ->
                        autoFollowBottom = true
                        sendOrRequestLocation(prompt)
                    }
                )
            } else {
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(chatState.messages, key = { it.id }) { msg ->
                        ChatBubble(message = msg)
                    }

                    if (chatState.isGenerating) {
                        item(key = "streaming_reply") {
                            StreamingAssistantBubble(
                                text = chatState.streamingReply,
                                status = chatState.searchStatus
                                    ?: if (engineState.isLoading) engineState.statusMessage else null,
                                modelName = selectedModel?.spec?.name ?: "Model",
                                backend = engineState.activeBackend,
                                sources = chatState.streamingSources
                            )
                        }
                    }

                    // Bottom anchor item: scrolling here keeps the true bottom of tall streaming
                    // bubbles pinned to the bottom of the viewport instead of jumping to item top.
                    item(key = "chat_bottom_anchor") {
                        Spacer(modifier = Modifier.height(1.dp))
                    }
                }

                // Subtle jump-to-bottom button when user scrolled up during a long reply
                if (!isNearBottom && (chatState.isGenerating || chatState.messages.isNotEmpty())) {
                    CompactIconButton(
                        icon = Icons.Default.KeyboardArrowDown,
                        contentDescription = "Scroll to bottom",
                        active = true,
                        onClick = {
                            autoFollowBottom = true
                            coroutineScope.launch {
                                val anchorIndex = chatState.messages.size + if (chatState.isGenerating) 1 else 0
                                listState.animateScrollToItem(anchorIndex)
                            }
                        },
                        size = 34.dp,
                        iconSize = 18.dp,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 12.dp, bottom = 10.dp)
                    )
                }
            }
        }

        chatState.error?.let { err ->
            Surface(
                color = MaterialTheme.colorScheme.errorContainer,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                shape = RoundedCornerShape(10.dp)
            ) {
                Text(
                    text = err,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(10.dp)
                )
            }
        }

        if (mediaController.isRecordingAudio) {
            VoiceRecordingBar(
                elapsedMs = mediaController.recordingElapsedMs,
                amplitude = mediaController.recordingAmplitude,
                onCancel = { mediaController.cancelAudioRecording() },
                onDone = { mediaController.stopAndAttachAudio() }
            )
        }

        chatState.attachedAudioPath?.let { audioPath ->
            PendingAudioBar(
                audioPath = audioPath,
                durationMs = chatState.attachedAudioDurationMs,
                audioSupportedByCurrentModel = selectedModel?.spec?.supportsAudio == true,
                onRemove = { viewModel.setChatAudioAttachment(null) },
                onSwitchToAudioModel = if (hasAnyAudioModel) {
                    { viewModel.switchToAudioModelForChat() }
                } else {
                    { viewModel.selectTab(AppTab.MODELS) }
                }
            )
        }

        chatState.attachedDocument?.let { doc ->
            PendingDocumentBar(
                document = doc,
                visionSupportedByCurrentModel = selectedModel?.spec?.supportsVision == true,
                onRemove = { viewModel.setChatDocument(null) },
                onSwitchToVisionModel = if (hasAnyVisionModel) {
                    { viewModel.switchToVisionModelForChat() }
                } else {
                    { viewModel.selectTab(AppTab.MODELS) }
                }
            )
        }

        chatState.attachedImagePath?.let { path ->
            PendingImageBar(
                imagePath = path,
                visionSupportedByCurrentModel = selectedModel?.spec?.supportsVision == true,
                onRemove = { viewModel.setChatAttachment(null) },
                onSwitchToVisionModel = if (hasAnyVisionModel) {
                    { viewModel.switchToVisionModelForChat() }
                } else {
                    { viewModel.selectTab(AppTab.MODELS) }
                }
            )
        }

        // Minimalist Antigravity-style unified composer pill with + dropdown
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(modifier = Modifier.fillMaxWidth()) {
                    if (input.isEmpty()) {
                        Text(
                            text = when {
                                chatState.attachedDocument != null -> "Ask anything about ${chatState.attachedDocument?.displayName}..."
                                chatState.attachedAudioPath != null -> "Add instruction (e.g., Translate this sentence)..."
                                chatState.webSearchEnabled -> "Ask anything (deep web search on)..."
                                else -> "Ask anything..."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    BasicTextField(
                        value = input,
                        onValueChange = { input = it },
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            color = MaterialTheme.colorScheme.onSurface
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        maxLines = 5,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 24.dp)
                    )
                }

                // Clean + dropdown & active chips on left, Send / Stop on right
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val plusActions = listOf(
                            ComposerPlusAction(
                                icon = Icons.Default.Description,
                                title = "Attach File (PDF, Docs, Code)",
                                subtitle = "Stays attached for follow-up questions",
                                active = chatState.attachedDocument != null,
                                onClick = { mediaController.openDocument() }
                            ),
                            ComposerPlusAction(
                                icon = Icons.Default.Mic,
                                title = if (mediaController.isRecordingAudio) "Stop & Attach Voice" else "Record Voice Clip",
                                subtitle = "Raw audio · any language, no transliteration",
                                active = mediaController.isRecordingAudio || chatState.attachedAudioPath != null,
                                onClick = {
                                    if (mediaController.isRecordingAudio) {
                                        mediaController.stopAndAttachAudio()
                                    } else {
                                        mediaController.startAudioRecording()
                                    }
                                }
                            ),
                            ComposerPlusAction(
                                icon = Icons.Default.CameraAlt,
                                title = "Camera",
                                subtitle = "Take a photo for Gemma 4 Vision",
                                onClick = { mediaController.openCamera() }
                            ),
                            ComposerPlusAction(
                                icon = Icons.Default.Image,
                                title = "Photo Gallery",
                                subtitle = "Attach an image or screenshot",
                                onClick = { mediaController.openGallery() }
                            ),
                            ComposerPlusAction(
                                icon = Icons.Default.Public,
                                title = "Deep Web Search",
                                subtitle = "Neo Search multi-engine + deep page reader",
                                badge = if (chatState.webSearchEnabled) "ON" else "OFF",
                                active = chatState.webSearchEnabled,
                                dividerBefore = true,
                                onClick = { viewModel.toggleChatWebSearch(!chatState.webSearchEnabled) }
                            )
                        )
                        ComposerPlusMenuButton(
                            actions = plusActions,
                            hasActiveFeature = chatState.webSearchEnabled ||
                                mediaController.isRecordingAudio ||
                                chatState.attachedAudioPath != null ||
                                chatState.attachedImagePath != null ||
                                chatState.attachedDocument != null
                        )

                        if (chatState.webSearchEnabled) {
                            CompactPill(
                                text = "Web",
                                selected = true,
                                icon = Icons.Default.Public,
                                onClick = { viewModel.toggleChatWebSearch(false) }
                            )
                        }
                    }

                    if (chatState.isGenerating) {
                        CompactIconButton(
                            icon = Icons.Default.Stop,
                            contentDescription = "Stop generating",
                            onClick = { viewModel.stopActiveGeneration() },
                            containerColor = MaterialTheme.colorScheme.error,
                            tint = MaterialTheme.colorScheme.onError,
                            size = 34.dp,
                            iconSize = 17.dp
                        )
                    } else {
                        val canSend = (
                            input.isNotBlank() ||
                                chatState.attachedImagePath != null ||
                                chatState.attachedAudioPath != null ||
                                chatState.attachedDocument != null
                            ) && readyModels.isNotEmpty() && !mediaController.isRecordingAudio
                        CompactIconButton(
                            icon = Icons.Default.ArrowUpward,
                            contentDescription = "Send",
                            onClick = {
                                val toSend = input.trim()
                                if (toSend.isNotEmpty() ||
                                    chatState.attachedImagePath != null ||
                                    chatState.attachedAudioPath != null ||
                                    chatState.attachedDocument != null
                                ) {
                                    input = ""
                                    autoFollowBottom = true
                                    sendOrRequestLocation(toSend)
                                }
                            },
                            enabled = canSend,
                            active = canSend,
                            size = 34.dp,
                            iconSize = 18.dp
                        )
                    }
                }
            }
        }
    }

    if (showModelPicker) {
        ModelPickerBottomSheet(
            title = "Select Model",
            models = models,
            selectedModelId = selectedModel?.spec?.id,
            onSelect = { viewModel.selectChatModel(it) },
            onGoToModels = { viewModel.selectTab(AppTab.MODELS) },
            onDismiss = { showModelPicker = false }
        )
    }

    if (showHistorySheet) {
        ModalBottomSheet(
            onDismissRequest = { showHistorySheet = false },
            containerColor = MaterialTheme.colorScheme.surface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 18.dp)
                    .padding(bottom = 26.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "History",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    CompactPill(
                        text = "New",
                        selected = true,
                        icon = Icons.Default.AddComment,
                        onClick = {
                            showHistorySheet = false
                            viewModel.createNewChat()
                        }
                    )
                }
                Spacer(Modifier.height(10.dp))
                if (chatState.sessions.isEmpty()) {
                    Text(
                        text = "No conversations yet.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(chatState.sessions, key = { it.id }) { session ->
                            val isActive = session.id == chatState.activeSessionId
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = if (isActive) {
                                    MaterialTheme.colorScheme.surfaceVariant
                                } else {
                                    MaterialTheme.colorScheme.surface
                                },
                                border = BorderStroke(0.6.dp, MaterialTheme.colorScheme.outlineVariant),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        viewModel.openChatSession(session.id)
                                        showHistorySheet = false
                                    }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = session.title,
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    IconButton(
                                        onClick = { viewModel.deleteChatSession(session.id) },
                                        modifier = Modifier.size(28.dp)
                                    ) {
                                        Icon(
                                            Icons.Default.DeleteOutline,
                                            contentDescription = "Delete session",
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChatBubble(message: ChatMessageEntity) {
    val clipboard = LocalClipboardManager.current
    val alignment = if (message.isUser) Alignment.End else Alignment.Start
    val sources = remember(message.sourcesJson) { WebSourceSerializer.fromJson(message.sourcesJson) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = alignment
    ) {
        Surface(
            shape = RoundedCornerShape(
                topStart = 14.dp,
                topEnd = 14.dp,
                bottomStart = if (message.isUser) 14.dp else 4.dp,
                bottomEnd = if (message.isUser) 4.dp else 14.dp
            ),
            color = if (message.isUser) {
                MaterialTheme.colorScheme.surfaceVariant
            } else {
                MaterialTheme.colorScheme.surface
            },
            border = if (!message.isUser) {
                BorderStroke(0.7.dp, MaterialTheme.colorScheme.outlineVariant)
            } else {
                null
            },
            modifier = Modifier.widthIn(max = 680.dp)
        ) {
            Column(modifier = Modifier.padding(11.dp)) {
                if (!message.isUser) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                text = message.modelName ?: "Assistant",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            message.backendLabel?.let { backend ->
                                HardwareBadge(
                                    label = backend,
                                    isTensorNpu = backend.contains("Tensor", ignoreCase = true)
                                )
                            }
                        }
                        IconButton(
                            onClick = {
                                val cleanCopy = com.localside.ai.ui.components.MarkdownSegmentParser
                                    .stripThinking(message.content)
                                    .ifBlank { message.content }
                                clipboard.setText(AnnotatedString(cleanCopy))
                            },
                            modifier = Modifier.size(24.dp)
                        ) {
                            Icon(
                                Icons.Default.ContentCopy,
                                contentDescription = "Copy response",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                    Spacer(Modifier.height(5.dp))
                }

                message.imagePath?.let { imgPath ->
                    LocalImageThumbnail(imagePath = imgPath, size = 140.dp)
                    Spacer(Modifier.height(6.dp))
                }

                val placeCards = remember(sources) {
                    sources.filter { it.isPlaceCard || it.imageUrl.isNotBlank() }
                }
                val webOnlySources = remember(sources) {
                    sources.filterNot { it.isPlaceCard }
                }

                MarkdownCodeText(
                    text = message.content,
                    textColor = MaterialTheme.colorScheme.onSurface,
                    sources = webOnlySources
                )

                if (placeCards.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    com.localside.ai.ui.components.PlacePhotoCardsStrip(cards = placeCards)
                }

                if (webOnlySources.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    WebSourcesStrip(sources = webOnlySources)
                }

                if (!message.isUser && message.tokensPerSec > 0.0) {
                    Spacer(Modifier.height(5.dp))
                    Text(
                        text = "${FormatUtils.formatTps(message.tokensPerSec)} · ${FormatUtils.formatTtft(message.ttftMs)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun StreamingAssistantBubble(
    text: String,
    status: String?,
    modelName: String,
    backend: ActiveBackend?,
    sources: List<WebSource>
) {
    val placeCards = remember(sources) {
        sources.filter { it.isPlaceCard || it.imageUrl.isNotBlank() }
    }
    val webOnlySources = remember(sources) {
        sources.filterNot { it.isPlaceCard }
    }

    Surface(
        shape = RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp, bottomEnd = 14.dp, bottomStart = 4.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(0.7.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(11.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 1.8.dp)
                Text(
                    text = modelName,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold
                )
                backend?.let {
                    HardwareBadge(label = it.badgeLabel, isTensorNpu = it == ActiveBackend.TENSOR_NPU)
                }
            }
            if (placeCards.isNotEmpty()) {
                Spacer(Modifier.height(7.dp))
                com.localside.ai.ui.components.PlacePhotoCardsStrip(cards = placeCards)
            }
            if (webOnlySources.isNotEmpty()) {
                Spacer(Modifier.height(5.dp))
                WebSourcesStrip(sources = webOnlySources)
            }
            Spacer(Modifier.height(5.dp))
            if (text.isEmpty()) {
                Text(
                    text = status ?: "Thinking locally...",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                MarkdownCodeText(text = text, isStreaming = true, sources = webOnlySources)
            }
        }
    }
}
