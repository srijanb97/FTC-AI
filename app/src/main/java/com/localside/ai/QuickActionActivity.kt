package com.localside.ai

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.localside.ai.data.AiToolPreset
import com.localside.ai.data.AiToolPresets
import com.localside.ai.engine.StreamEvent
import com.localside.ai.ui.components.MarkdownCodeText
import com.localside.ai.ui.theme.LocalSideTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Companion overlay triggered when the user highlights text or code in ANY Android app
 * and selects "LocalSide AI" from the system text-selection toolbar (ACTION_PROCESS_TEXT).
 */
class QuickActionActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val selectedText = intent?.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString().orEmpty().trim()
        val isReadOnly = intent?.getBooleanExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true) ?: true
        val container = (application as LocalSideApplication).container

        setContent {
            LocalSideTheme {
                QuickActionSheet(
                    selectedText = selectedText,
                    canReplace = !isReadOnly,
                    container = container,
                    onReplace = { replacement ->
                        val resultIntent = Intent().putExtra(Intent.EXTRA_PROCESS_TEXT, replacement)
                        setResult(Activity.RESULT_OK, resultIntent)
                        finish()
                    },
                    onOpenFullApp = {
                        val openIntent = Intent(this, MainActivity::class.java).apply {
                            action = Intent.ACTION_SEND
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, selectedText)
                        }
                        startActivity(openIntent)
                        finish()
                    },
                    onClose = { finish() }
                )
            }
        }
    }
}

@Composable
private fun QuickActionSheet(
    selectedText: String,
    canReplace: Boolean,
    container: AppContainer,
    onReplace: (String) -> Unit,
    onOpenFullApp: () -> Unit,
    onClose: () -> Unit
) {
    val quickTools = remember {
        listOfNotNull(
            AiToolPresets.byId("summarize"),
            AiToolPresets.byId("rewrite"),
            AiToolPresets.byId("explain"),
            AiToolPresets.byId("code_explain"),
            AiToolPresets.byId("code_debug"),
            AiToolPresets.byId("translate")
        )
    }

    var selectedTool by remember { mutableStateOf<AiToolPreset>(quickTools.first()) }
    var output by remember { mutableStateOf("") }
    var status by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var runningJob by remember { mutableStateOf<Job?>(null) }

    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current

    val readyModels = remember { container.modelRepository.models.value.filter { it.isReady } }
    val activeModel = remember(readyModels) {
        val prefId = container.settingsStore.settings.value.selectedToolModelId
            ?: container.settingsStore.settings.value.selectedChatModelId
        readyModels.firstOrNull { it.spec.id == prefId } ?: readyModels.firstOrNull()
    }

    fun executeTool(tool: AiToolPreset) {
        val model = activeModel
        if (model == null) {
            error = "No offline model downloaded yet. Open LocalSide AI to download a model."
            return
        }
        runningJob?.cancel()
        runningJob = scope.launch {
            output = ""
            error = null
            status = "Loading ${model.spec.name}..."
            val load = container.inferenceEngine.loadModel(
                modelId = model.spec.id,
                modelName = model.spec.name,
                modelPath = model.localPath!!,
                isTensorNpuModel = model.spec.isTensorNpuVariant,
                backendPreference = container.settingsStore.settings.value.backendPreference,
                systemPrompt = tool.systemPrompt,
                sampling = tool.sampling
            )
            if (load.isFailure) {
                error = load.exceptionOrNull()?.message ?: "Failed to load model"
                status = null
                return@launch
            }
            container.inferenceEngine.resetConversation(tool.systemPrompt, tool.sampling)
            status = "Running ${tool.title} on ${load.getOrNull()?.badgeLabel}..."
            val defaultOption = tool.secondaryOptions.firstOrNull().orEmpty()
            val prompt = tool.buildUserPrompt(selectedText, defaultOption)
            container.inferenceEngine.generateStream(prompt).collect { ev ->
                when (ev) {
                    is StreamEvent.Token -> output = ev.accumulated
                    is StreamEvent.Completed -> {
                        output = ev.fullText
                        status = null
                    }
                    is StreamEvent.Error -> {
                        error = ev.message
                        status = null
                    }
                }
            }
        }
    }

    Surface(
        shape = RoundedCornerShape(22.dp),
        tonalElevation = 6.dp,
        modifier = Modifier
            .fillMaxWidth()
            .padding(8.dp)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "LocalSide AI Companion",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = activeModel?.spec?.name ?: "No model downloaded",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = {
                    container.inferenceEngine.cancelGeneration()
                    onClose()
                }) {
                    Icon(Icons.Default.Close, contentDescription = "Close")
                }
            }

            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = selectedText.ifBlank { "(No text selected)" },
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(10.dp)
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                quickTools.forEach { tool ->
                    FilterChip(
                        selected = selectedTool.id == tool.id,
                        onClick = { selectedTool = tool },
                        label = { Text(tool.title) }
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = { executeTool(selectedTool) },
                    enabled = selectedText.isNotBlank() && activeModel != null && status == null,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Run Offline")
                }
                OutlinedButton(onClick = onOpenFullApp) {
                    Text("Open Full App")
                }
            }

            status?.let { s ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    CircularProgressIndicator(modifier = Modifier.size(14.dp), strokeWidth = 2.dp)
                    Text(s, style = MaterialTheme.typography.bodySmall)
                }
            }

            error?.let { e ->
                Text(e, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }

            if (output.isNotEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 260.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    MarkdownCodeText(text = output)
                }

                Spacer(Modifier.height(2.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedButton(
                        onClick = { clipboard.setText(AnnotatedString(output)) },
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Copy")
                    }
                    if (canReplace) {
                        Button(
                            onClick = { onReplace(output) },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Replace Text")
                        }
                    }
                }
            }
        }
    }
}
