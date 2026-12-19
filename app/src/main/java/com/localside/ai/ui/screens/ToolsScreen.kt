package com.localside.ai.ui.screens

import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.localside.ai.data.AiToolPresets
import com.localside.ai.data.ToolGroup
import com.localside.ai.engine.ActiveBackend
import com.localside.ai.ui.components.CompactIconButton
import com.localside.ai.ui.components.CompactPill
import com.localside.ai.ui.components.ComposerPlusAction
import com.localside.ai.ui.components.ComposerPlusMenuButton
import com.localside.ai.ui.components.FormatUtils
import com.localside.ai.ui.components.HardwareBadge
import com.localside.ai.ui.components.MarkdownCodeText
import com.localside.ai.ui.components.ModelPickerBottomSheet
import com.localside.ai.ui.components.PendingAudioBar
import com.localside.ai.ui.components.PendingDocumentBar
import com.localside.ai.ui.components.PendingImageBar
import com.localside.ai.ui.components.VoiceRecordingBar
import com.localside.ai.ui.components.WebSourcesStrip
import com.localside.ai.ui.components.rememberMediaPickerController
import com.localside.ai.ui.viewmodel.AppTab
import com.localside.ai.ui.viewmodel.LocalSideViewModel

@Composable
fun ToolsScreen(viewModel: LocalSideViewModel) {
    val state by viewModel.toolsState.collectAsStateWithLifecycle()
    val models by viewModel.models.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()

    val readyModels = remember(models) { models.filter { it.isReady } }
    val selectedModel = remember(models, settings.selectedToolModelId, settings.selectedChatModelId) {
        readyModels.firstOrNull { it.spec.id == settings.selectedToolModelId }
            ?: readyModels.firstOrNull { it.spec.id == settings.selectedChatModelId }
            ?: readyModels.firstOrNull()
    }
    val hasAnyVisionModel = remember(readyModels) { readyModels.any { it.spec.supportsVision } }
    val hasAnyAudioModel = remember(readyModels) { readyModels.any { it.spec.supportsAudio } }

    var activeGroup by remember(state.selectedTool.group) { mutableStateOf(state.selectedTool.group) }
    var showModelPicker by remember { mutableStateOf(false) }

    val toolsInGroup = remember(activeGroup) {
        AiToolPresets.all.filter { it.group == activeGroup }
    }
    val clipboard = LocalClipboardManager.current
    val context = LocalContext.current

    val mediaController = rememberMediaPickerController(
        onImageAttached = { path -> viewModel.setToolAttachment(path) },
        onAudioAttached = { path, durationMs -> viewModel.setToolAudioAttachment(path, durationMs) },
        onDocumentAttached = { doc -> viewModel.setToolDocument(doc) },
        onMessage = { msg -> viewModel.showMessage(msg) }
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Top row: Everyday / Coding toggle pills + compact model selector pill
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                CompactPill(
                    text = "Tools",
                    selected = activeGroup == ToolGroup.EVERYDAY,
                    icon = Icons.Default.AutoFixHigh,
                    onClick = {
                        activeGroup = ToolGroup.EVERYDAY
                        viewModel.selectTool(AiToolPresets.all.first { it.group == ToolGroup.EVERYDAY })
                    }
                )
                CompactPill(
                    text = "Code",
                    selected = activeGroup == ToolGroup.CODING,
                    icon = Icons.Default.Code,
                    onClick = {
                        activeGroup = ToolGroup.CODING
                        viewModel.selectTool(AiToolPresets.all.first { it.group == ToolGroup.CODING })
                    }
                )
            }

            Surface(
                shape = RoundedCornerShape(999.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.clickable { showModelPicker = true }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Text(
                        text = selectedModel?.spec?.name?.take(16) ?: "Model",
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Icon(Icons.Default.KeyboardArrowDown, contentDescription = null, modifier = Modifier.size(14.dp))
                }
            }
        }

        // Tool preset pills
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            toolsInGroup.forEach { tool ->
                CompactPill(
                    text = tool.title,
                    selected = state.selectedTool.id == tool.id,
                    onClick = { viewModel.selectTool(tool) }
                )
            }
        }

        // Secondary option pills
        if (state.selectedTool.secondaryOptions.isNotEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                state.selectedTool.secondaryOptions.forEach { opt ->
                    CompactPill(
                        text = opt,
                        selected = state.selectedOption == opt,
                        onClick = { viewModel.selectToolOption(opt) }
                    )
                }
            }
        }

        // Minimalist input card + compact icon bar
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.outlineVariant),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(modifier = Modifier.fillMaxWidth()) {
                    if (state.inputText.isEmpty()) {
                        Text(
                            text = state.selectedTool.inputHint,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    BasicTextField(
                        value = state.inputText,
                        onValueChange = { viewModel.updateToolInput(it) },
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            color = MaterialTheme.colorScheme.onSurface
                        ),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        minLines = 4,
                        maxLines = 10,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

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
                                subtitle = "Summarize, translate, or analyze a file",
                                active = state.attachedDocument != null,
                                onClick = { mediaController.openDocument() }
                            ),
                            ComposerPlusAction(
                                icon = Icons.Default.Mic,
                                title = if (mediaController.isRecordingAudio) "Stop & Attach Voice" else "Record Voice Clip",
                                subtitle = "Raw audio · any language",
                                active = mediaController.isRecordingAudio || state.attachedAudioPath != null,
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
                                subtitle = "Take a photo",
                                onClick = { mediaController.openCamera() }
                            ),
                            ComposerPlusAction(
                                icon = Icons.Default.Image,
                                title = "Photo Gallery",
                                subtitle = "Attach an image",
                                onClick = { mediaController.openGallery() }
                            ),
                            ComposerPlusAction(
                                icon = Icons.Default.Public,
                                title = "Deep Web Search",
                                subtitle = "Include live web context",
                                badge = if (state.webSearchEnabled) "ON" else "OFF",
                                active = state.webSearchEnabled,
                                dividerBefore = true,
                                onClick = { viewModel.toggleToolWebSearch(!state.webSearchEnabled) }
                            )
                        )
                        ComposerPlusMenuButton(
                            actions = plusActions,
                            hasActiveFeature = state.webSearchEnabled ||
                                mediaController.isRecordingAudio ||
                                state.attachedAudioPath != null ||
                                state.attachedImagePath != null ||
                                state.attachedDocument != null
                        )
                        if (state.webSearchEnabled) {
                            CompactPill(
                                text = "Web",
                                selected = true,
                                icon = Icons.Default.Public,
                                onClick = { viewModel.toggleToolWebSearch(false) }
                            )
                        }
                    }

                    if (state.isRunning) {
                        CompactIconButton(
                            icon = Icons.Default.Stop,
                            contentDescription = "Stop",
                            onClick = { viewModel.stopActiveGeneration() },
                            containerColor = MaterialTheme.colorScheme.error,
                            tint = MaterialTheme.colorScheme.onError,
                            size = 34.dp,
                            iconSize = 17.dp
                        )
                    } else {
                        val canRun = (
                            state.inputText.isNotBlank() ||
                                state.attachedImagePath != null ||
                                state.attachedAudioPath != null ||
                                state.attachedDocument != null
                            ) && readyModels.isNotEmpty() && !mediaController.isRecordingAudio
                        CompactIconButton(
                            icon = Icons.Default.PlayArrow,
                            contentDescription = "Run tool",
                            onClick = { viewModel.runSelectedTool() },
                            enabled = canRun,
                            active = canRun,
                            size = 34.dp,
                            iconSize = 18.dp
                        )
                    }
                }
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

        state.attachedDocument?.let { doc ->
            PendingDocumentBar(
                document = doc,
                visionSupportedByCurrentModel = selectedModel?.spec?.supportsVision == true,
                onRemove = { viewModel.setToolDocument(null) },
                onSwitchToVisionModel = if (hasAnyVisionModel) {
                    { viewModel.switchToVisionModelForTools() }
                } else {
                    { viewModel.selectTab(AppTab.MODELS) }
                }
            )
        }

        state.attachedAudioPath?.let { audioPath ->
            PendingAudioBar(
                audioPath = audioPath,
                durationMs = state.attachedAudioDurationMs,
                audioSupportedByCurrentModel = selectedModel?.spec?.supportsAudio == true,
                onRemove = { viewModel.setToolAudioAttachment(null) },
                onSwitchToAudioModel = if (hasAnyAudioModel) {
                    { viewModel.switchToAudioModelForTools() }
                } else {
                    { viewModel.selectTab(AppTab.MODELS) }
                }
            )
        }

        state.attachedImagePath?.let { path ->
            PendingImageBar(
                imagePath = path,
                visionSupportedByCurrentModel = selectedModel?.spec?.supportsVision == true,
                onRemove = { viewModel.setToolAttachment(null) },
                onSwitchToVisionModel = if (hasAnyVisionModel) {
                    { viewModel.switchToVisionModelForTools() }
                } else {
                    { viewModel.selectTab(AppTab.MODELS) }
                }
            )
        }

        state.error?.let { err ->
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.errorContainer,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = err,
                    color = MaterialTheme.colorScheme.onErrorContainer,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(10.dp)
                )
            }
        }

        if (state.isRunning || state.outputText.isNotEmpty()) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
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
                            if (state.isRunning) {
                                CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 1.8.dp)
                            }
                            Text(
                                text = state.statusText ?: state.selectedTool.title,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (state.outputText.isNotEmpty()) {
                            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                IconButton(
                                    onClick = { clipboard.setText(AnnotatedString(state.outputText)) },
                                    modifier = Modifier.size(26.dp)
                                ) {
                                    Icon(Icons.Default.ContentCopy, contentDescription = "Copy", modifier = Modifier.size(15.dp))
                                }
                                IconButton(
                                    onClick = {
                                        val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                            type = "text/plain"
                                            putExtra(Intent.EXTRA_TEXT, state.outputText)
                                        }
                                        context.startActivity(Intent.createChooser(shareIntent, "Share output"))
                                    },
                                    modifier = Modifier.size(26.dp)
                                ) {
                                    Icon(Icons.Default.Share, contentDescription = "Share", modifier = Modifier.size(15.dp))
                                }
                            }
                        }
                    }

                    state.metrics?.let { m ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            HardwareBadge(
                                label = m.activeBackend.badgeLabel,
                                isTensorNpu = m.activeBackend == ActiveBackend.TENSOR_NPU
                            )
                            Text(
                                text = "${FormatUtils.formatTps(m.tokensPerSecond)} · ${FormatUtils.formatTtft(m.timeToFirstTokenMs)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    if (state.webSources.isNotEmpty()) {
                        WebSourcesStrip(sources = state.webSources)
                    }

                    if (state.outputText.isNotEmpty()) {
                        MarkdownCodeText(text = state.outputText, sources = state.webSources)
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
    }

    if (showModelPicker) {
        ModelPickerBottomSheet(
            title = "Select Model",
            models = models,
            selectedModelId = selectedModel?.spec?.id,
            onSelect = { viewModel.selectToolModel(it) },
            onGoToModels = { viewModel.selectTab(AppTab.MODELS) },
            onDismiss = { showModelPicker = false }
        )
    }
}
