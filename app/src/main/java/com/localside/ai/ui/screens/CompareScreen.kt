package com.localside.ai.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.material.icons.automirrored.filled.CompareArrows
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.ViewColumn
import androidx.compose.material.icons.filled.ViewStream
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
import com.localside.ai.ui.theme.SlotAColor
import com.localside.ai.ui.theme.SlotBColor
import com.localside.ai.ui.viewmodel.AppTab
import com.localside.ai.ui.viewmodel.CompareSlotPhase
import com.localside.ai.ui.viewmodel.CompareSlotState
import com.localside.ai.ui.viewmodel.LocalSideViewModel

@Composable
fun CompareScreen(viewModel: LocalSideViewModel) {
    val state by viewModel.compareState.collectAsStateWithLifecycle()
    val models by viewModel.models.collectAsStateWithLifecycle()
    val readyModels = remember(models) { models.filter { it.isReady } }
    val modelAEntry = remember(readyModels, state.slotA.modelId) { readyModels.firstOrNull { it.spec.id == state.slotA.modelId } }
    val modelBEntry = remember(readyModels, state.slotB.modelId) { readyModels.firstOrNull { it.spec.id == state.slotB.modelId } }

    var pickingSlot by remember { mutableStateOf<String?>(null) }
    var forceSideBySide by remember { mutableStateOf(true) }

    val mediaController = rememberMediaPickerController(
        onImageAttached = { path -> viewModel.setCompareAttachment(path) },
        onAudioAttached = { path, durationMs -> viewModel.setCompareAudioAttachment(path, durationMs) },
        onDocumentAttached = { doc -> viewModel.setCompareDocument(doc) },
        onMessage = { msg -> viewModel.showMessage(msg) }
    )

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isWide = maxWidth >= 560.dp
        val showColumnsSideBySide = isWide || forceSideBySide

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Compact dual model selector row + layout toggle icon
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SlotSelectorPill(
                    label = "A",
                    modelName = state.slotA.modelName,
                    accent = SlotAColor,
                    onClick = { pickingSlot = "A" },
                    modifier = Modifier.weight(1f)
                )
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.CompareArrows,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp)
                )
                SlotSelectorPill(
                    label = "B",
                    modelName = state.slotB.modelName,
                    accent = SlotBColor,
                    onClick = { pickingSlot = "B" },
                    modifier = Modifier.weight(1f)
                )
                if (!isWide) {
                    CompactIconButton(
                        icon = if (forceSideBySide) Icons.Default.ViewStream else Icons.Default.ViewColumn,
                        contentDescription = "Toggle split or stacked view",
                        onClick = { forceSideBySide = !forceSideBySide },
                        size = 32.dp,
                        iconSize = 16.dp
                    )
                }
            }

            // Minimalist unified prompt + compact icon toolbar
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
                        if (state.prompt.isEmpty()) {
                            Text(
                                text = "Compare prompt...",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        BasicTextField(
                            value = state.prompt,
                            onValueChange = { viewModel.updateComparePrompt(it) },
                            textStyle = MaterialTheme.typography.bodyMedium.copy(
                                color = MaterialTheme.colorScheme.onSurface
                            ),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                            minLines = 2,
                            maxLines = 5,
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
                                    subtitle = "Compare how both models analyze a file",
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
                                    icon = Icons.Default.Code,
                                    title = "Coding Mode",
                                    subtitle = "Low-temp engineer persona",
                                    badge = if (state.codingMode) "ON" else "OFF",
                                    active = state.codingMode,
                                    dividerBefore = true,
                                    onClick = { viewModel.toggleCompareCodingMode(!state.codingMode) }
                                ),
                                ComposerPlusAction(
                                    icon = Icons.Default.Public,
                                    title = "Deep Web Search",
                                    subtitle = "Ground both models on live pages",
                                    badge = if (state.webSearchEnabled) "ON" else "OFF",
                                    active = state.webSearchEnabled,
                                    onClick = { viewModel.toggleCompareWebSearch(!state.webSearchEnabled) }
                                )
                            )
                            ComposerPlusMenuButton(
                                actions = plusActions,
                                hasActiveFeature = state.codingMode ||
                                    state.webSearchEnabled ||
                                    mediaController.isRecordingAudio ||
                                    state.attachedAudioPath != null ||
                                    state.attachedImagePath != null ||
                                    state.attachedDocument != null
                            )
                            if (state.codingMode) {
                                CompactPill(
                                    text = "Code",
                                    selected = true,
                                    icon = Icons.Default.Code,
                                    onClick = { viewModel.toggleCompareCodingMode(false) }
                                )
                            }
                            if (state.webSearchEnabled) {
                                CompactPill(
                                    text = "Web",
                                    selected = true,
                                    icon = Icons.Default.Public,
                                    onClick = { viewModel.toggleCompareWebSearch(false) }
                                )
                            }
                        }

                        if (state.isRunning) {
                            CompactIconButton(
                                icon = Icons.Default.Stop,
                                contentDescription = "Stop comparison",
                                onClick = { viewModel.stopActiveGeneration() },
                                containerColor = MaterialTheme.colorScheme.error,
                                tint = MaterialTheme.colorScheme.onError,
                                size = 34.dp,
                                iconSize = 17.dp
                            )
                        } else {
                            val canRun = (
                                state.prompt.isNotBlank() ||
                                    state.attachedImagePath != null ||
                                    state.attachedAudioPath != null ||
                                    state.attachedDocument != null
                                ) && readyModels.isNotEmpty() && !mediaController.isRecordingAudio
                            CompactIconButton(
                                icon = Icons.Default.PlayArrow,
                                contentDescription = "Run both models",
                                onClick = { viewModel.runSideBySideComparison() },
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
                    visionSupportedByCurrentModel =
                        modelAEntry?.spec?.supportsVision == true && modelBEntry?.spec?.supportsVision == true,
                    onRemove = { viewModel.setCompareDocument(null) }
                )
            }

            state.attachedAudioPath?.let { audioPath ->
                PendingAudioBar(
                    audioPath = audioPath,
                    durationMs = state.attachedAudioDurationMs,
                    audioSupportedByCurrentModel =
                        modelAEntry?.spec?.supportsAudio == true && modelBEntry?.spec?.supportsAudio == true,
                    onRemove = { viewModel.setCompareAudioAttachment(null) }
                )
            }

            state.attachedImagePath?.let { path ->
                PendingImageBar(
                    imagePath = path,
                    visionSupportedByCurrentModel =
                        modelAEntry?.spec?.supportsVision == true && modelBEntry?.spec?.supportsVision == true,
                    onRemove = { viewModel.setCompareAttachment(null) }
                )
            }

            state.searchStatus?.let { s ->
                Text(
                    text = s,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            if (state.webSources.isNotEmpty()) {
                WebSourcesStrip(sources = state.webSources)
            }

            if (readyModels.size < 2) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(0.7.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Download 2+ models to compare side-by-side.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f)
                        )
                        CompactIconButton(
                            icon = Icons.Default.Download,
                            contentDescription = "Open Models",
                            active = true,
                            onClick = { viewModel.selectTab(AppTab.MODELS) },
                            size = 30.dp,
                            iconSize = 15.dp
                        )
                    }
                }
            }

            if (showColumnsSideBySide) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    CompareOutputCard(
                        badge = "A",
                        accent = SlotAColor,
                        slot = state.slotA,
                        sources = state.webSources,
                        modifier = Modifier.weight(1f)
                    )
                    CompareOutputCard(
                        badge = "B",
                        accent = SlotBColor,
                        slot = state.slotB,
                        sources = state.webSources,
                        modifier = Modifier.weight(1f)
                    )
                }
            } else {
                CompareOutputCard(
                    badge = "A",
                    accent = SlotAColor,
                    slot = state.slotA,
                    sources = state.webSources,
                    modifier = Modifier.fillMaxWidth()
                )
                CompareOutputCard(
                    badge = "B",
                    accent = SlotBColor,
                    slot = state.slotB,
                    sources = state.webSources,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            if (state.lastRunId != null && !state.isRunning) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Winner:",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    listOf("Model A", "Tie", "Model B").forEach { option ->
                        CompactPill(
                            text = option,
                            selected = state.selectedWinner == option,
                            onClick = { viewModel.voteCompareWinner(option) }
                        )
                    }
                }
            }

            if (state.history.isNotEmpty()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "Recent",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                state.history.take(4).forEach { run ->
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(0.6.dp, MaterialTheme.colorScheme.outlineVariant),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { viewModel.updateComparePrompt(run.prompt) }
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text(
                                text = run.prompt,
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                fontWeight = FontWeight.Medium
                            )
                            Text(
                                text = "${run.modelAName} (${FormatUtils.formatTps(run.tpsA)}) · ${run.modelBName} (${FormatUtils.formatTps(run.tpsB)})" +
                                    (run.winner?.let { " · $it" } ?: ""),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }

    pickingSlot?.let { slot ->
        ModelPickerBottomSheet(
            title = if (slot == "A") "Model A" else "Model B",
            models = models,
            selectedModelId = if (slot == "A") state.slotA.modelId else state.slotB.modelId,
            onSelect = { id ->
                if (slot == "A") viewModel.selectCompareModelA(id) else viewModel.selectCompareModelB(id)
            },
            onGoToModels = { viewModel.selectTab(AppTab.MODELS) },
            onDismiss = { pickingSlot = null }
        )
    }
}

@Composable
private fun SlotSelectorPill(
    label: String,
    modelName: String,
    accent: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(0.8.dp, accent.copy(alpha = 0.55f)),
        color = MaterialTheme.colorScheme.surface,
        modifier = modifier.clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Surface(shape = RoundedCornerShape(5.dp), color = accent) {
                Text(
                    text = label,
                    color = Color.White,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                )
            }
            Text(
                text = modelName,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun CompareOutputCard(
    badge: String,
    accent: Color,
    slot: CompareSlotState,
    sources: List<com.localside.ai.search.WebSource> = emptyList(),
    modifier: Modifier = Modifier
) {
    val clipboard = LocalClipboardManager.current

    Surface(
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.outlineVariant),
        color = MaterialTheme.colorScheme.surface,
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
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
                    Surface(shape = RoundedCornerShape(5.dp), color = accent) {
                        Text(
                            text = badge,
                            color = Color.White,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                        )
                    }
                    Text(
                        text = slot.modelName,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (slot.output.isNotEmpty()) {
                    IconButton(
                        onClick = { clipboard.setText(AnnotatedString(slot.output)) },
                        modifier = Modifier.size(24.dp)
                    ) {
                        Icon(
                            Icons.Default.ContentCopy,
                            contentDescription = "Copy",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
            }

            if (slot.backend != null || slot.tokensPerSec > 0.0) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    slot.backend?.let {
                        HardwareBadge(label = it.badgeLabel, isTensorNpu = it == ActiveBackend.TENSOR_NPU)
                    }
                    if (slot.tokensPerSec > 0.0) {
                        Text(
                            text = "${FormatUtils.formatTps(slot.tokensPerSec)} · ${FormatUtils.formatTtft(slot.ttftMs)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            when (slot.phase) {
                CompareSlotPhase.IDLE -> {
                    Text(
                        text = "Idle",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                CompareSlotPhase.LOADING -> {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 1.8.dp)
                        Text(
                            text = "Loading...",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                CompareSlotPhase.STREAMING -> {
                    if (slot.output.isEmpty()) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            CircularProgressIndicator(modifier = Modifier.size(12.dp), strokeWidth = 1.8.dp)
                            Text("Thinking...", style = MaterialTheme.typography.bodySmall)
                        }
                    } else {
                        MarkdownCodeText(text = slot.output, isStreaming = true, sources = sources)
                    }
                }
                CompareSlotPhase.DONE -> {
                    MarkdownCodeText(text = slot.output.ifBlank { "(empty)" }, sources = sources)
                }
                CompareSlotPhase.ERROR -> {
                    Text(
                        text = slot.error ?: "Error",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }
}
