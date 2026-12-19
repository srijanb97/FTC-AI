package com.localside.ai.ui.components

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.BitmapFactory
import android.media.MediaPlayer
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.localside.ai.search.WebSource
import com.localside.ai.util.AttachedDocument
import com.localside.ai.util.AudioAttachmentHelper
import com.localside.ai.util.DocumentAttachmentHelper
import com.localside.ai.util.ImageAttachmentHelper
import com.localside.ai.util.VoiceClipRecorder
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MediaPickerController(
    val openGallery: () -> Unit,
    val openCamera: () -> Unit,
    val openDocument: () -> Unit,
    val startAudioRecording: () -> Unit,
    val stopAndAttachAudio: () -> Unit,
    val cancelAudioRecording: () -> Unit,
    val isRecordingAudio: Boolean,
    val recordingElapsedMs: Long,
    val recordingAmplitude: Float
)

@Composable
fun rememberMediaPickerController(
    onImageAttached: (String) -> Unit,
    onAudioAttached: (filePath: String, durationMs: Long) -> Unit,
    onDocumentAttached: (AttachedDocument) -> Unit = {},
    onMessage: (String) -> Unit
): MediaPickerController {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val mainHandler = remember { Handler(Looper.getMainLooper()) }
    var pendingCameraUriString by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingCameraFilePath by rememberSaveable { mutableStateOf<String?>(null) }

    val recorder = remember(context) { VoiceClipRecorder(context.applicationContext) }
    var isRecordingAudio by remember { mutableStateOf(false) }
    var recordingElapsedMs by remember { mutableLongStateOf(0L) }
    var recordingAmplitude by remember { mutableFloatStateOf(0f) }

    DisposableEffect(recorder) {
        onDispose {
            recorder.cancel()
        }
    }

    val documentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            onMessage("Reading attached file...")
            scope.launch {
                DocumentAttachmentHelper.loadDocument(context, uri)
                    .onSuccess { doc ->
                        onDocumentAttached(doc)
                        onMessage("Attached ${doc.displayName}")
                    }
                    .onFailure { err ->
                        onMessage(err.message ?: "Could not read selected file.")
                    }
            }
        }
    }

    val galleryLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                ImageAttachmentHelper.saveResizedAttachment(context, uri)
                    .onSuccess { onImageAttached(it) }
                    .onFailure { onMessage(it.message ?: "Could not load selected image") }
            }
        }
    }

    val cameraLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { success ->
        val uri = pendingCameraUriString?.let { Uri.parse(it) }
        val tempPath = pendingCameraFilePath
        pendingCameraUriString = null
        pendingCameraFilePath = null

        if (success && uri != null) {
            scope.launch {
                ImageAttachmentHelper.saveResizedAttachment(context, uri)
                    .onSuccess { savedPath ->
                        onImageAttached(savedPath)
                        tempPath?.let { runCatching { File(it).delete() } }
                    }
                    .onFailure {
                        onMessage(it.message ?: "Could not process captured photo")
                        tempPath?.let { runCatching { File(it).delete() } }
                    }
            }
        } else {
            tempPath?.let { runCatching { File(it).delete() } }
        }
    }

    fun launchCameraNow() {
        runCatching {
            val (file, uri) = ImageAttachmentHelper.createCameraCaptureFileAndUri(context)
            pendingCameraFilePath = file.absolutePath
            pendingCameraUriString = uri.toString()
            cameraLauncher.launch(uri)
        }.onFailure { err ->
            onMessage(err.message ?: "Camera unavailable on this device")
        }
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            launchCameraNow()
        } else {
            onMessage("Camera permission is needed to take a photo.")
        }
    }

    fun startRecordingNow() {
        if (isRecordingAudio) return
        isRecordingAudio = true
        recordingElapsedMs = 0L
        recordingAmplitude = 0f
        recorder.start(
            onProgress = { elapsed, amp ->
                mainHandler.post {
                    recordingElapsedMs = elapsed
                    recordingAmplitude = amp
                }
            },
            onFinished = { result ->
                mainHandler.post {
                    isRecordingAudio = false
                    recordingElapsedMs = 0L
                    recordingAmplitude = 0f
                    result.onSuccess { clip ->
                        onAudioAttached(clip.filePath, clip.durationMs)
                    }.onFailure { err ->
                        onMessage(err.message ?: "Could not record voice clip.")
                    }
                }
            }
        )
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            startRecordingNow()
        } else {
            onMessage("Microphone permission is needed to record voice clips.")
        }
    }

    return MediaPickerController(
        openGallery = {
            galleryLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
            )
        },
        openCamera = {
            val hasPerm = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.CAMERA
            ) == PackageManager.PERMISSION_GRANTED
            if (hasPerm) {
                launchCameraNow()
            } else {
                cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
            }
        },
        openDocument = {
            documentLauncher.launch(
                arrayOf(
                    "application/pdf",
                    "text/*",
                    "application/json",
                    "application/xml",
                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                    "*/*"
                )
            )
        },
        startAudioRecording = {
            val hasPerm = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO
            ) == PackageManager.PERMISSION_GRANTED
            if (hasPerm) {
                startRecordingNow()
            } else {
                micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
        },
        stopAndAttachAudio = {
            if (isRecordingAudio) {
                recorder.stopAndSave()
            }
        },
        cancelAudioRecording = {
            if (isRecordingAudio) {
                recorder.cancel()
                isRecordingAudio = false
                recordingElapsedMs = 0L
                recordingAmplitude = 0f
            }
        },
        isRecordingAudio = isRecordingAudio,
        recordingElapsedMs = recordingElapsedMs,
        recordingAmplitude = recordingAmplitude
    )
}

@Composable
fun PendingDocumentBar(
    document: AttachedDocument,
    visionSupportedByCurrentModel: Boolean,
    onRemove: () -> Unit,
    onSwitchToVisionModel: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val needsVision = document.isScannedPdf && !visionSupportedByCurrentModel

    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f),
        shape = RoundedCornerShape(12.dp),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                modifier = Modifier.size(30.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Default.Description,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }

            if (!needsVision) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = document.summaryLabel,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (document.isScannedPdf) {
                            "Scanned PDF · stays attached for follow-ups (Vision)"
                        } else {
                            "${FormatUtils.formatBytes(document.sizeBytes)} · stays attached for follow-up questions"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            } else {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "${document.displayName} is a scanned PDF. Switch to Gemma 4 for Vision.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f)
                    )
                    if (onSwitchToVisionModel != null) {
                        Spacer(Modifier.width(6.dp))
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier.clickable(onClick = onSwitchToVisionModel)
                        ) {
                            Text(
                                text = "Switch",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }

            IconButton(onClick = onRemove, modifier = Modifier.size(24.dp)) {
                Icon(
                    Icons.Default.Close,
                    contentDescription = "Detach file",
                    modifier = Modifier.size(15.dp)
                )
            }
        }
    }
}

data class ComposerPlusAction(
    val icon: ImageVector,
    val title: String,
    val subtitle: String? = null,
    val badge: String? = null,
    val active: Boolean = false,
    val dividerBefore: Boolean = false,
    val onClick: () -> Unit
)

@Composable
fun ComposerPlusMenuButton(
    actions: List<ComposerPlusAction>,
    hasActiveFeature: Boolean = false
) {
    var expanded by remember { mutableStateOf(false) }

    Box {
        CompactIconButton(
            icon = Icons.Default.Add,
            contentDescription = "More tools and attachments",
            active = expanded || hasActiveFeature,
            onClick = { expanded = true },
            size = 32.dp,
            iconSize = 18.dp
        )

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            containerColor = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(16.dp),
            border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.outlineVariant)
        ) {
            actions.forEach { action ->
                if (action.dividerBefore) {
                    HorizontalDivider(
                        thickness = 0.6.dp,
                        color = MaterialTheme.colorScheme.outlineVariant,
                        modifier = Modifier.padding(vertical = 2.dp)
                    )
                }
                DropdownMenuItem(
                    leadingIcon = {
                        Icon(
                            imageVector = action.icon,
                            contentDescription = null,
                            tint = if (action.active) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.size(18.dp)
                        )
                    },
                    text = {
                        Column(verticalArrangement = Arrangement.spacedBy(1.dp)) {
                            Text(
                                text = action.title,
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = if (action.active) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (action.active) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                }
                            )
                            if (!action.subtitle.isNullOrBlank()) {
                                Text(
                                    text = action.subtitle,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    },
                    trailingIcon = action.badge?.let { badgeText ->
                        {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = if (action.active) {
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant
                                }
                            ) {
                                Text(
                                    text = badgeText,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Medium,
                                    color = if (action.active) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.onSurfaceVariant
                                    },
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                )
                            }
                        }
                    },
                    onClick = {
                        expanded = false
                        action.onClick()
                    }
                )
            }
        }
    }
}

@Composable
fun VoiceRecordingBar(
    elapsedMs: Long,
    amplitude: Float,
    onCancel: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier
) {
    val pulseTransition = rememberInfiniteTransition(label = "voice_rec_pulse")
    val dotAlpha by pulseTransition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(550),
            repeatMode = RepeatMode.Reverse
        ),
        label = "rec_dot_alpha"
    )

    Surface(
        color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.55f),
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.45f)),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 4.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.error.copy(alpha = dotAlpha))
            )

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Recording native audio · ${AudioAttachmentHelper.formatDuration(elapsedMs)} / 0:30",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Spacer(Modifier.height(3.dp))
                // Compact live audio level bars
                Row(
                    horizontalArrangement = Arrangement.spacedBy(3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.height(14.dp)
                ) {
                    val weights = listOf(0.45f, 0.75f, 1f, 0.65f, 0.9f, 0.55f, 0.8f, 0.4f, 0.7f, 0.5f)
                    weights.forEach { w ->
                        val barH = (4f + (10f * amplitude * w)).dp
                        Box(
                            modifier = Modifier
                                .width(3.dp)
                                .height(barH)
                                .clip(RoundedCornerShape(2.dp))
                                .background(MaterialTheme.colorScheme.error.copy(alpha = 0.85f))
                        )
                    }
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = "Speak in any language",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            CompactIconButton(
                icon = Icons.Default.Close,
                contentDescription = "Cancel recording",
                onClick = onCancel,
                size = 30.dp,
                iconSize = 15.dp
            )
            CompactIconButton(
                icon = Icons.Default.Check,
                contentDescription = "Attach voice clip",
                onClick = onDone,
                containerColor = MaterialTheme.colorScheme.primary,
                tint = MaterialTheme.colorScheme.onPrimary,
                size = 30.dp,
                iconSize = 16.dp
            )
        }
    }
}

@Composable
fun PendingAudioBar(
    audioPath: String,
    durationMs: Long,
    audioSupportedByCurrentModel: Boolean,
    onRemove: () -> Unit,
    onSwitchToAudioModel: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    var isPlaying by remember(audioPath) { mutableStateOf(false) }
    var player by remember(audioPath) { mutableStateOf<MediaPlayer?>(null) }

    DisposableEffect(audioPath) {
        onDispose {
            runCatching {
                player?.stop()
                player?.release()
            }
            player = null
        }
    }

    fun togglePlayback() {
        if (isPlaying) {
            runCatching {
                player?.stop()
                player?.release()
            }
            player = null
            isPlaying = false
        } else {
            runCatching {
                val mp = MediaPlayer().apply {
                    setDataSource(audioPath)
                    setOnCompletionListener {
                        runCatching { it.release() }
                        player = null
                        isPlaying = false
                    }
                    prepare()
                    start()
                }
                player = mp
                isPlaying = true
            }.onFailure {
                isPlaying = false
            }
        }
    }

    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.72f),
        shape = RoundedCornerShape(12.dp),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            CompactIconButton(
                icon = if (isPlaying) Icons.Default.Stop else Icons.Default.PlayArrow,
                contentDescription = if (isPlaying) "Stop playback" else "Play voice clip",
                active = true,
                onClick = { togglePlayback() },
                size = 30.dp,
                iconSize = 16.dp
            )

            Icon(
                imageVector = Icons.Default.GraphicEq,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(16.dp)
            )

            if (audioSupportedByCurrentModel) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Voice clip · ${AudioAttachmentHelper.formatDuration(durationMs)}",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = "Raw audio · AI hears your native language directly",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            } else {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Selected model is text-only. Switch to Gemma 4 for native voice audio.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f)
                    )
                    if (onSwitchToAudioModel != null) {
                        Spacer(Modifier.width(6.dp))
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier.clickable(onClick = onSwitchToAudioModel)
                        ) {
                            Text(
                                text = "Switch",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }

            IconButton(onClick = onRemove, modifier = Modifier.size(24.dp)) {
                Icon(
                    Icons.Default.Close,
                    contentDescription = "Remove voice clip",
                    modifier = Modifier.size(15.dp)
                )
            }
        }
    }
}

@Composable
fun LocalImageThumbnail(
    imagePath: String,
    size: Dp = 76.dp,
    modifier: Modifier = Modifier
) {
    val bitmap by produceState<ImageBitmap?>(initialValue = null, imagePath) {
        value = withContext(Dispatchers.IO) {
            runCatching { BitmapFactory.decodeFile(imagePath)?.asImageBitmap() }.getOrNull()
        }
    }

    bitmap?.let { img ->
        Image(
            bitmap = img,
            contentDescription = "Attached image",
            contentScale = ContentScale.Crop,
            modifier = modifier
                .size(size)
                .clip(RoundedCornerShape(12.dp))
        )
    }
}

@Composable
fun PendingImageBar(
    imagePath: String,
    visionSupportedByCurrentModel: Boolean,
    onRemove: () -> Unit,
    onSwitchToVisionModel: (() -> Unit)? = null
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
        shape = RoundedCornerShape(12.dp),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
    ) {
        Row(
            modifier = Modifier.padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box {
                LocalImageThumbnail(imagePath = imagePath, size = 56.dp)
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .size(20.dp)
                ) {
                    IconButton(onClick = onRemove, modifier = Modifier.size(20.dp)) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = "Remove image",
                            modifier = Modifier.size(13.dp)
                        )
                    }
                }
            }

            if (visionSupportedByCurrentModel) {
                Text(
                    text = "Image attached · ready for Gemma 4 Vision",
                    style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.weight(1f)
                )
            } else {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Selected model is text-only. Switch to Gemma 4 for vision.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f)
                    )
                    if (onSwitchToVisionModel != null) {
                        Spacer(Modifier.width(6.dp))
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier.clickable(onClick = onSwitchToVisionModel)
                        ) {
                            Text(
                                text = "Switch",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun WebSourcesStrip(
    sources: List<WebSource>,
    modifier: Modifier = Modifier
) {
    if (sources.isEmpty()) return
    val context = LocalContext.current

    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Default.Public,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(14.dp)
        )
        sources.forEachIndexed { idx, source ->
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.75f),
                modifier = Modifier.clickable {
                    runCatching {
                        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(source.url)).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        context.startActivity(intent)
                    }
                }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = "[${idx + 1}] ${source.domain}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.size(11.dp)
                    )
                }
            }
        }
    }
}
