package com.localside.ai.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddLink
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.localside.ai.data.DownloadStatus
import com.localside.ai.data.HuggingFaceModelFile
import com.localside.ai.data.HuggingFaceRepoInspector
import com.localside.ai.data.ModelCategory
import com.localside.ai.data.ModelEntry
import com.localside.ai.data.ModelFamily
import com.localside.ai.ui.components.CompactIconButton
import com.localside.ai.ui.components.CompactPill
import com.localside.ai.ui.components.FormatUtils
import com.localside.ai.ui.components.HardwareBadge
import com.localside.ai.ui.viewmodel.LocalSideViewModel
import kotlinx.coroutines.launch

private enum class CatalogFilter(val label: String) {
    ALL("All"),
    LITE("Lite ≤4GB"),
    DOWNLOADED("Ready"),
    GEMMA("Gemma"),
    QWEN("Qwen"),
    CODING("Code")
}

@Composable
fun ModelsScreen(viewModel: LocalSideViewModel) {
    val context = LocalContext.current
    val models by viewModel.models.collectAsStateWithLifecycle()
    var activeFilter by remember { mutableStateOf(CatalogFilter.ALL) }
    var showAddUrlDialog by remember { mutableStateOf(false) }

    val notificationPermLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { /* Foreground download service runs either way; permission enables live progress notification */ }

    fun ensureNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.importLocalModel(uri)
        }
    }

    val filteredModels = remember(models, activeFilter) {
        when (activeFilter) {
            CatalogFilter.ALL -> models
            CatalogFilter.LITE -> models.filter { it.spec.minRecommendedRamGb <= 4 }
            CatalogFilter.DOWNLOADED -> models.filter { it.isReady }
            CatalogFilter.GEMMA -> models.filter { it.spec.family == ModelFamily.GEMMA }
            CatalogFilter.QWEN -> models.filter { it.spec.family == ModelFamily.QWEN }
            CatalogFilter.CODING -> models.filter { it.spec.category == ModelCategory.CODING }
        }
    }

    val usedBytes = remember(models) { viewModel.getUsedModelsStorageBytes() }
    val freeBytes = remember(models) { viewModel.getAvailableStorageBytes() }

    LazyColumn(
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        // Minimalistic hardware + storage bar with compact icon actions
        item {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        HardwareBadge(
                            label = viewModel.hardwareProfile.shortHardwareSummary,
                            isTensorNpu = viewModel.hardwareProfile.supportsTensorNpu
                        )
                        Text(
                            text = "Used ${FormatUtils.formatBytes(usedBytes)} · Free ${FormatUtils.formatBytes(freeBytes)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        CompactIconButton(
                            icon = Icons.Default.FolderOpen,
                            contentDescription = "Import local .litertlm file",
                            onClick = { filePicker.launch(arrayOf("*/*")) }
                        )
                        CompactIconButton(
                            icon = Icons.Default.AddLink,
                            contentDescription = "Add custom Hugging Face URL",
                            onClick = { showAddUrlDialog = true }
                        )
                    }
                }
            }
        }

        // Slim filter pills
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                CatalogFilter.entries.forEach { filter ->
                    CompactPill(
                        text = filter.label,
                        selected = activeFilter == filter,
                        onClick = { activeFilter = filter }
                    )
                }
            }
        }

        items(filteredModels, key = { it.spec.id }) { entry ->
            ModelCatalogCard(
                entry = entry,
                deviceRamGb = viewModel.hardwareProfile.totalRamGb,
                onDownload = {
                    ensureNotificationPermission()
                    viewModel.downloadModel(entry.spec.id)
                },
                onPause = { viewModel.cancelDownload(entry.spec.id) },
                onStopDiscard = { viewModel.stopAndDiscardDownload(entry.spec.id) },
                onDelete = { viewModel.deleteModel(entry.spec.id) }
            )
        }
    }

    if (showAddUrlDialog) {
        AddHuggingFaceModelDialog(
            onDismiss = { showAddUrlDialog = false },
            onInspectRepo = { raw -> viewModel.inspectHuggingFaceRepo(raw) },
            onSelectFile = { file ->
                ensureNotificationPermission()
                viewModel.addAndDownloadHuggingFaceFile(file)
                showAddUrlDialog = false
            },
            onDirectUrl = { url ->
                ensureNotificationPermission()
                viewModel.addCustomUrlModel("", url)
                showAddUrlDialog = false
            }
        )
    }
}

@Composable
private fun ModelCatalogCard(
    entry: ModelEntry,
    deviceRamGb: Double,
    onDownload: () -> Unit,
    onPause: () -> Unit,
    onStopDiscard: () -> Unit,
    onDelete: () -> Unit
) {
    val spec = entry.spec
    val progress = entry.downloadProgress
    val isCompactDevice = deviceRamGb > 0 && deviceRamGb < 6.5
    val tightRam = deviceRamGb > 0 && deviceRamGb < (spec.minRecommendedRamGb - 0.5)
    val smoothForCompact = isCompactDevice && spec.minRecommendedRamGb <= 4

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
                Column(modifier = Modifier.weight(1f)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = spec.name,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (progress.status == DownloadStatus.DOWNLOADED) {
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = "Ready offline",
                                tint = MaterialTheme.colorScheme.tertiary,
                                modifier = Modifier.size(15.dp)
                            )
                        }
                    }
                    Text(
                        text = "${spec.parameterLabel} · ${spec.quantizationLabel} · ${
                            FormatUtils.formatBytes(
                                if (entry.actualSizeBytes > 0L) entry.actualSizeBytes else spec.expectedSizeBytes
                            )
                        }",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Spacer(Modifier.size(8.dp))

                // Compact icon-first action controls right on the header row
                when (progress.status) {
                    DownloadStatus.DOWNLOADED -> {
                        CompactIconButton(
                            icon = Icons.Default.DeleteOutline,
                            contentDescription = "Delete model",
                            onClick = onDelete,
                            size = 32.dp,
                            iconSize = 16.dp
                        )
                    }
                    DownloadStatus.DOWNLOADING -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            CompactIconButton(
                                icon = Icons.Default.Pause,
                                contentDescription = "Pause download",
                                onClick = onPause,
                                active = true,
                                size = 32.dp,
                                iconSize = 16.dp
                            )
                            CompactIconButton(
                                icon = Icons.Default.Close,
                                contentDescription = "Stop and discard partial download",
                                onClick = onStopDiscard,
                                tint = MaterialTheme.colorScheme.error,
                                size = 32.dp,
                                iconSize = 16.dp
                            )
                        }
                    }
                    DownloadStatus.ERROR -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            CompactIconButton(
                                icon = Icons.Default.Refresh,
                                contentDescription = "Retry download",
                                onClick = onDownload,
                                active = true,
                                size = 32.dp,
                                iconSize = 16.dp
                            )
                            if (progress.bytesDownloaded > 0L || spec.isCustom) {
                                CompactIconButton(
                                    icon = Icons.Default.Close,
                                    contentDescription = "Discard partial download",
                                    onClick = if (spec.isCustom) onDelete else onStopDiscard,
                                    size = 32.dp,
                                    iconSize = 16.dp
                                )
                            }
                        }
                    }
                    DownloadStatus.NOT_DOWNLOADED -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            val hasPartial = progress.bytesDownloaded > 0L
                            CompactIconButton(
                                icon = if (hasPartial) Icons.Default.PlayArrow else Icons.Default.Download,
                                contentDescription = if (hasPartial) "Resume download" else "Download model",
                                onClick = onDownload,
                                enabled = spec.downloadUrl.isNotBlank(),
                                active = hasPartial,
                                size = 32.dp,
                                iconSize = 16.dp
                            )
                            if (hasPartial || spec.isCustom) {
                                CompactIconButton(
                                    icon = if (spec.isCustom) Icons.Default.DeleteOutline else Icons.Default.Close,
                                    contentDescription = if (spec.isCustom) "Remove custom model" else "Clear partial download",
                                    onClick = if (spec.isCustom) onDelete else onStopDiscard,
                                    size = 32.dp,
                                    iconSize = 16.dp
                                )
                            }
                        }
                    }
                }
            }

            Text(
                text = spec.description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

            if (tightRam) {
                Text(
                    text = "May lag on ${String.format(java.util.Locale.US, "%.0f", deviceRamGb)} GB RAM · needs ${spec.minRecommendedRamGb} GB+",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error
                )
            } else if (smoothForCompact) {
                Text(
                    text = "${spec.badgeText ?: "Ultra-Light"} · Smooth on this phone",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.tertiary,
                    fontWeight = FontWeight.Medium
                )
            }

            if (progress.status == DownloadStatus.DOWNLOADING) {
                LinearProgressIndicator(
                    progress = { progress.fraction },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(RoundedCornerShape(999.dp))
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "${FormatUtils.formatBytes(progress.bytesDownloaded)} / ${FormatUtils.formatBytes(progress.totalBytes)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = FormatUtils.formatSpeed(progress.speedBytesPerSec),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            } else if (progress.status == DownloadStatus.NOT_DOWNLOADED && progress.bytesDownloaded > 0L) {
                LinearProgressIndicator(
                    progress = { progress.fraction },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(RoundedCornerShape(999.dp))
                )
                Text(
                    text = "Paused · ${FormatUtils.formatBytes(progress.bytesDownloaded)} saved (tap ▶ to resume)",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else if (progress.status == DownloadStatus.ERROR) {
                Text(
                    text = progress.errorMessage ?: "Download failed",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

@Composable
private fun AddHuggingFaceModelDialog(
    onDismiss: () -> Unit,
    onInspectRepo: suspend (String) -> Result<List<HuggingFaceModelFile>>,
    onSelectFile: (HuggingFaceModelFile) -> Unit,
    onDirectUrl: (String) -> Unit
) {
    var query by remember { mutableStateOf("") }
    var isLoading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var files by remember { mutableStateOf<List<HuggingFaceModelFile>>(emptyList()) }
    val scope = rememberCoroutineScope()

    fun runScan() {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return
        if (HuggingFaceRepoInspector.isDirectModelUrl(trimmed)) {
            onDirectUrl(trimmed)
            return
        }
        isLoading = true
        error = null
        files = emptyList()
        scope.launch {
            val res = onInspectRepo(trimmed)
            isLoading = false
            res.onSuccess { list ->
                files = list
            }.onFailure { err ->
                error = err.message ?: "Failed to inspect repo"
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surface,
        title = {
            Text("Add from Hugging Face", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Paste an owner/repo ID (e.g. litert-community/Qwen3-0.6B) or Hugging Face URL to scan .litertlm files.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        placeholder = { Text("owner/repo or HF URL") },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodySmall,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f)
                    )
                    CompactIconButton(
                        icon = Icons.Default.Search,
                        contentDescription = "Scan Hugging Face repo",
                        active = query.isNotBlank() && !isLoading,
                        enabled = query.isNotBlank() && !isLoading,
                        onClick = { runScan() },
                        size = 36.dp,
                        iconSize = 18.dp
                    )
                }

                if (isLoading) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.padding(vertical = 4.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                        Text("Scanning repository...", style = MaterialTheme.typography.bodySmall)
                    }
                }

                error?.let { err ->
                    Text(
                        text = err,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }

                if (files.isNotEmpty()) {
                    Text(
                        text = "Tap a model file to download:",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 240.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        files.forEach { file ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surface,
                                border = BorderStroke(0.7.dp, MaterialTheme.colorScheme.outlineVariant),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { onSelectFile(file) }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = file.fileName,
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Medium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        val tags = buildList {
                                            if (file.sizeBytes > 0L) add(FormatUtils.formatBytes(file.sizeBytes))
                                            if (file.supportsVision) add("Vision")
                                            if (file.isTensorNpu) add("Tensor NPU")
                                        }.joinToString(" · ")
                                        Text(
                                            text = tags.ifBlank { ".litertlm" },
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                    Icon(
                                        imageVector = Icons.Default.Download,
                                        contentDescription = "Download",
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(16.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (HuggingFaceRepoInspector.isDirectModelUrl(query)) {
                TextButton(onClick = { onDirectUrl(query.trim()) }) {
                    Text("Download")
                }
            } else {
                TextButton(
                    onClick = { runScan() },
                    enabled = query.isNotBlank() && !isLoading
                ) {
                    Text("Scan")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Close")
            }
        }
    )
}
