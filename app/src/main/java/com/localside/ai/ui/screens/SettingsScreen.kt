package com.localside.ai.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Feedback
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.localside.ai.BuildConfig
import com.localside.ai.engine.BackendPreference
import com.localside.ai.engine.PrecisionPreference
import com.localside.ai.engine.RepetitionGuard
import com.localside.ai.engine.SamplingParameters
import com.localside.ai.engine.SpeculativePreference
import com.localside.ai.engine.SystemPersona
import com.localside.ai.ui.components.AddMcpServerDialog
import com.localside.ai.ui.components.CompactIconButton
import com.localside.ai.ui.components.CompactPill
import com.localside.ai.ui.components.FeedbackBottomSheet
import com.localside.ai.ui.components.HardwareBadge
import com.localside.ai.ui.components.McpServerRowCard
import com.localside.ai.ui.components.SettingsWalkthroughSheet
import com.localside.ai.ui.components.findActivity
import com.localside.ai.ui.viewmodel.LocalSideViewModel
import com.localside.ai.util.FeedbackHelper
import java.util.Locale

@Composable
fun SettingsScreen(viewModel: LocalSideViewModel) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val mcpServers by viewModel.mcpServers.collectAsStateWithLifecycle()
    val memories by viewModel.memories.collectAsStateWithLifecycle()
    val engineState by viewModel.engineState.collectAsStateWithLifecycle()
    val profile = viewModel.hardwareProfile
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    var hfTokenInput by remember(settings.huggingFaceToken) { mutableStateOf(settings.huggingFaceToken) }
    var searchUrlInput by remember(settings.customSearchUrl) { mutableStateOf(settings.customSearchUrl) }
    var tavilyKeyInput by remember(settings.tavilyApiKey) { mutableStateOf(settings.tavilyApiKey) }
    var braveKeyInput by remember(settings.braveSearchApiKey) { mutableStateOf(settings.braveSearchApiKey) }
    var customPromptInput by remember(settings.customSystemPrompt) { mutableStateOf(settings.customSystemPrompt) }
    var newMemoryInput by remember { mutableStateOf("") }
    var showFineSampling by remember { mutableStateOf(false) }
    var showAddMcpDialog by remember { mutableStateOf(false) }
    var showHelpGuide by remember { mutableStateOf(false) }
    var showFeedbackSheet by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Header with Settings Guide (?) help icon
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 2.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = "Settings",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "Tap ? for a plain-English guide to every option",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            CompactIconButton(
                icon = Icons.AutoMirrored.Outlined.HelpOutline,
                contentDescription = "Settings walkthrough guide",
                active = showHelpGuide,
                onClick = { showHelpGuide = true },
                size = 34.dp,
                iconSize = 18.dp
            )
        }

        // 1. Hardware summary
        MinimalSectionCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Hardware", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                HardwareBadge(
                    label = if (profile.supportsTensorNpu) "Tensor NPU" else "Universal",
                    isTensorNpu = profile.supportsTensorNpu
                )
            }
            Text(
                "${profile.manufacturer} ${profile.model} · ${profile.socModel.ifBlank { profile.tensorGeneration.displayLabel }} · ${
                    String.format(Locale.US, "%.1f GB RAM", profile.totalRamGb)
                }",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // 1b. Long-Term Memory Bank
        MinimalSectionCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Memory", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(
                        "Remember facts across chats · say \"Remember that...\"",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = settings.memoryEnabled,
                    onCheckedChange = { viewModel.updateMemoryEnabled(it) }
                )
            }

            AnimatedVisibility(visible = settings.memoryEnabled) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = newMemoryInput,
                            onValueChange = { newMemoryInput = it },
                            placeholder = { Text("e.g., I'm vegetarian, prefer concise replies") },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodySmall,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.weight(1f)
                        )
                        CompactIconButton(
                            icon = Icons.Default.Add,
                            contentDescription = "Add memory",
                            active = newMemoryInput.isNotBlank(),
                            enabled = newMemoryInput.isNotBlank(),
                            onClick = {
                                viewModel.addUserMemory(newMemoryInput)
                                newMemoryInput = ""
                            },
                            size = 34.dp,
                            iconSize = 18.dp
                        )
                    }

                    if (memories.isEmpty()) {
                        Text(
                            text = "No saved memories yet. Say \"Remember that...\" in chat or add one above.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        memories.forEach { mem ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = mem.content,
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.weight(1f)
                                    )
                                    CompactIconButton(
                                        icon = Icons.Default.Close,
                                        contentDescription = "Delete memory",
                                        onClick = { viewModel.deleteUserMemory(mem.id) },
                                        size = 24.dp,
                                        iconSize = 13.dp
                                    )
                                }
                            }
                        }
                        if (memories.size > 1) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End
                            ) {
                                CompactPill(
                                    text = "Clear all (${memories.size})",
                                    selected = false,
                                    onClick = { viewModel.clearAllUserMemories() }
                                )
                            }
                        }
                    }
                }
            }
        }

        // 2. Reasoning / Thinking Mode
        MinimalSectionCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Thinking Mode", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(
                        "Step-by-step reasoning for Qwen 3 & Gemma 4",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = settings.thinkingEnabled,
                    onCheckedChange = { viewModel.updateThinkingEnabled(it) }
                )
            }
            AnimatedVisibility(visible = settings.thinkingEnabled) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "Thinking Budget (tokens)",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        listOf(256, 512, 1024, 2048).forEach { budget ->
                            CompactPill(
                                text = "$budget",
                                selected = settings.thinkingBudget == budget,
                                onClick = { viewModel.updateThinkingBudget(budget) }
                            )
                        }
                    }
                }
            }
        }

        // 3. System Persona & Custom Instruction
        MinimalSectionCard {
            Text("System Instruction", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                SystemPersona.entries.forEach { persona ->
                    CompactPill(
                        text = persona.label,
                        selected = settings.persona == persona,
                        onClick = { viewModel.updatePersona(persona) }
                    )
                }
            }
            if (settings.persona == SystemPersona.CUSTOM) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Bottom,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = customPromptInput,
                        onValueChange = { customPromptInput = it },
                        placeholder = { Text("e.g., Answer concisely, show Kotlin code first...") },
                        minLines = 2,
                        maxLines = 4,
                        textStyle = MaterialTheme.typography.bodySmall,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.weight(1f)
                    )
                    CompactIconButton(
                        icon = Icons.Default.Check,
                        contentDescription = "Save custom system instruction",
                        active = true,
                        onClick = { viewModel.updateCustomSystemPrompt(customPromptInput) },
                        size = 34.dp,
                        iconSize = 17.dp
                    )
                }
            } else {
                Text(
                    text = settings.persona.prompt,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // 4. Sampling Presets + Fine Sliders + Repetition Guard
        MinimalSectionCard {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { showFineSampling = !showFineSampling },
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("Sampling & Quality", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Icon(
                    imageVector = if (showFineSampling) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = "Toggle fine sliders",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            }

            // Quick sampling presets
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                CompactPill(
                    text = "Code / Precise",
                    selected = settings.temperature <= 0.25f,
                    onClick = { viewModel.applySamplingPreset(SamplingParameters.CODING, "Code / Precise") }
                )
                CompactPill(
                    text = "Balanced",
                    selected = settings.temperature in 0.6f..0.75f,
                    onClick = { viewModel.applySamplingPreset(SamplingParameters.BALANCED, "Balanced") }
                )
                CompactPill(
                    text = "Creative",
                    selected = settings.temperature >= 0.9f,
                    onClick = { viewModel.applySamplingPreset(SamplingParameters.CREATIVE, "Creative") }
                )
            }

            AnimatedVisibility(visible = showFineSampling) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    SliderLabelRow("Temperature", String.format(Locale.US, "%.2f", settings.temperature))
                    Slider(
                        value = settings.temperature,
                        onValueChange = { viewModel.updateTemperature(it) },
                        valueRange = 0.05f..1.2f
                    )
                    SliderLabelRow("Top-K", "${settings.topK}")
                    Slider(
                        value = settings.topK.toFloat(),
                        onValueChange = { viewModel.updateTopK(it.toInt()) },
                        valueRange = 5f..80f
                    )
                    SliderLabelRow("Top-P", String.format(Locale.US, "%.2f", settings.topP))
                    Slider(
                        value = settings.topP,
                        onValueChange = { viewModel.updateTopP(it) },
                        valueRange = 0.5f..1.0f
                    )
                }
            }

            // Repetition Guard
            Text(
                "Repetition Guard",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                RepetitionGuard.entries.forEach { guard ->
                    CompactPill(
                        text = guard.label,
                        selected = settings.repetitionGuard == guard,
                        onClick = { viewModel.updateRepetitionGuard(guard) }
                    )
                }
            }
        }

        // 5. Context Window, Max Output, Speculative Decoding & Precision
        MinimalSectionCard {
            Text("Context & Speed", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)

            Text(
                if (settings.maxContextTokens == 0) {
                    "Context Window · Adaptive (auto-scales 2K–16K to chat, PDFs, web & live RAM)"
                } else {
                    "Context Window · Fixed ${settings.maxContextTokens / 1024}K (clamped to device RAM & model limit)"
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf(0 to "Adaptive", 2048 to "2K", 4096 to "4K", 8192 to "8K", 16384 to "16K").forEach { (tok, lbl) ->
                    CompactPill(
                        text = lbl,
                        selected = settings.maxContextTokens == tok,
                        onClick = { viewModel.updateMaxContextTokens(tok) }
                    )
                }
            }

            Text(
                "Max Reply Length",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                listOf(0 to "Auto", 256 to "256", 512 to "512", 1024 to "1K", 2048 to "2K").forEach { (tok, lbl) ->
                    CompactPill(
                        text = lbl,
                        selected = settings.maxOutputTokens == tok,
                        onClick = { viewModel.updateMaxOutputTokens(tok) }
                    )
                }
            }

            Text(
                "Speculative Decoding (Gemma 4 boost)",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SpeculativePreference.entries.forEach { mode ->
                    CompactPill(
                        text = mode.label,
                        selected = settings.speculativeMode == mode,
                        onClick = { viewModel.updateSpeculativeMode(mode) }
                    )
                }
            }

            Text(
                "Activation Precision",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                PrecisionPreference.entries.forEach { prec ->
                    CompactPill(
                        text = prec.label,
                        selected = settings.activationPrecision == prec,
                        onClick = { viewModel.updateActivationPrecision(prec) }
                    )
                }
            }
        }

        // 6. Hardware Accelerator
        MinimalSectionCard {
            Text("Accelerator", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            BackendPreference.entries.forEach { pref ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { viewModel.updateBackendPreference(pref) }
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(
                        selected = settings.backendPreference == pref,
                        onClick = { viewModel.updateBackendPreference(pref) }
                    )
                    Column(modifier = Modifier.padding(start = 4.dp)) {
                        Text(pref.label, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                        Text(
                            pref.description,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }

        // 7. Web Search Grounding (FTC-Search)
        MinimalSectionCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Web Search (FTC-Search)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(
                        "Default ON for new chats · zero API keys required",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = settings.webSearchDefaultOn,
                    onCheckedChange = { viewModel.updateWebSearchDefaultOn(it) }
                )
            }

            Text(
                "Sources per query",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(3, 5, 8).forEach { count ->
                    CompactPill(
                        text = "$count sources",
                        selected = settings.webSearchDepth == count,
                        onClick = { viewModel.updateWebSearchDepth(count) }
                    )
                }
            }

            Text(
                "Optional BYOK Search Providers (zero-key local search works automatically)",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = tavilyKeyInput,
                    onValueChange = { tavilyKeyInput = it },
                    placeholder = { Text("Optional Tavily API key (tvly-...)") },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodySmall,
                    visualTransformation = PasswordVisualTransformation(),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f)
                )
                CompactIconButton(
                    icon = Icons.Default.Check,
                    contentDescription = "Save Tavily API key",
                    active = true,
                    onClick = { viewModel.updateTavilyApiKey(tavilyKeyInput) },
                    size = 34.dp,
                    iconSize = 17.dp
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = braveKeyInput,
                    onValueChange = { braveKeyInput = it },
                    placeholder = { Text("Optional Brave Search API key") },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodySmall,
                    visualTransformation = PasswordVisualTransformation(),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f)
                )
                CompactIconButton(
                    icon = Icons.Default.Check,
                    contentDescription = "Save Brave Search API key",
                    active = true,
                    onClick = { viewModel.updateBraveSearchApiKey(braveKeyInput) },
                    size = 34.dp,
                    iconSize = 17.dp
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = searchUrlInput,
                    onValueChange = { searchUrlInput = it },
                    placeholder = { Text("Optional SearXNG URL") },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodySmall,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f)
                )
                CompactIconButton(
                    icon = Icons.Default.Check,
                    contentDescription = "Save search endpoint",
                    active = true,
                    onClick = { viewModel.updateCustomSearchUrl(searchUrlInput) },
                    size = 34.dp,
                    iconSize = 17.dp
                )
            }
        }

        // 8. MCP Servers (Model Context Protocol)
        MinimalSectionCard {
            val activeTools = remember(mcpServers) { mcpServers.filter { it.enabled }.sumOf { it.tools.size } }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("MCP Tools & Servers", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(
                        if (settings.mcpEnabled) {
                            "$activeTools active tools · Streamable HTTP + Local"
                        } else {
                            "Disabled · turn ON to let AI call tools"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = settings.mcpEnabled,
                    onCheckedChange = { viewModel.updateMcpEnabled(it) }
                )
            }
            AnimatedVisibility(visible = settings.mcpEnabled) {
                Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        CompactPill(
                            text = "Add Server",
                            selected = true,
                            icon = Icons.Default.Add,
                            onClick = { showAddMcpDialog = true }
                        )
                    }
                    mcpServers.forEach { server ->
                        McpServerRowCard(
                            server = server,
                            onToggle = { enabled -> viewModel.toggleMcpServer(server.id, enabled) },
                            onSync = { viewModel.syncMcpServer(server.id) },
                            onDelete = { viewModel.deleteMcpServer(server.id) }
                        )
                    }
                }
            }
        }

        // 9. Optional Hugging Face Token
        MinimalSectionCard {
            Text("Hugging Face Token (Optional)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = hfTokenInput,
                    onValueChange = { hfTokenInput = it },
                    placeholder = { Text("hf_... (only for gated repos)") },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodySmall,
                    visualTransformation = PasswordVisualTransformation(),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f)
                )
                CompactIconButton(
                    icon = Icons.Default.Check,
                    contentDescription = "Save Hugging Face token",
                    active = true,
                    onClick = { viewModel.updateHuggingFaceToken(hfTokenInput) },
                    size = 34.dp,
                    iconSize = 17.dp
                )
            }
        }

        // 10. Feedback, Reviews & Support (Play Store Ready)
        MinimalSectionCard {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Feedback & Reviews", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(
                        "FTC-AI v${BuildConfig.VERSION_NAME.removeSuffix("-debug")} · Rate on Play Store or share ideas",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CompactPill(
                    text = "Rate on Play Store",
                    selected = true,
                    icon = Icons.Default.Star,
                    onClick = {
                        FeedbackHelper.launchInAppReview(
                            activity = activity,
                            openStoreFallbackOnFailure = true
                        ) { usedStore ->
                            viewModel.showMessage(
                                if (usedStore) "Opening FTC-AI on Google Play..." else "Thanks for reviewing FTC-AI!"
                            )
                        }
                    }
                )
                CompactPill(
                    text = "Send Feedback",
                    selected = false,
                    icon = Icons.Default.Feedback,
                    onClick = { showFeedbackSheet = true }
                )
            }
        }

        Spacer(Modifier.height(12.dp))
    }

    if (showAddMcpDialog) {
        AddMcpServerDialog(
            onDismiss = { showAddMcpDialog = false },
            onAdd = { name, url, token -> viewModel.addMcpServer(name, url, token) }
        )
    }

    if (showHelpGuide) {
        SettingsWalkthroughSheet(
            onReplayWelcomeTour = { viewModel.replayOnboarding() },
            onDismiss = { showHelpGuide = false }
        )
    }

    if (showFeedbackSheet) {
        val diagnostics = remember(profile, engineState.modelName, engineState.activeBackend) {
            FeedbackHelper.buildDiagnostics(
                hardwareProfile = profile,
                activeModelName = engineState.modelName,
                activeBackendLabel = engineState.activeBackend?.badgeLabel
            )
        }
        FeedbackBottomSheet(
            diagnostics = diagnostics,
            onFeedbackNotice = { msg -> viewModel.showMessage(msg) },
            onDismiss = { showFeedbackSheet = false }
        )
    }
}

@Composable
private fun SliderLabelRow(title: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(title, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun MinimalSectionCard(content: @Composable () -> Unit) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(0.8.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            content()
        }
    }
}
