package com.localside.ai.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Psychology
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

private data class SettingGuideItem(
    val icon: ImageVector,
    val title: String,
    val recommended: String,
    val whatItIs: String,
    val whatChangingDoes: String
)

private val SettingsGuideItems = listOf(
    SettingGuideItem(
        icon = Icons.Default.Psychology,
        title = "Memory (Long-Term & In-Chat)",
        recommended = "ON",
        whatItIs = "Lets Neo remember personal facts and preferences across all your chats (stored 100% locally on your phone), while keeping every active conversation's history and recent photos intact.",
        whatChangingDoes = "When ON, you can say 'Remember that...' in chat or add facts here (like your diet, preferred language, or coding style) and Neo will use them automatically. Turn OFF or tap × anytime to remove memories."
    ),
    SettingGuideItem(
        icon = Icons.Default.Psychology,
        title = "Thinking Mode & Budget",
        recommended = "OFF for quick chat · ON (512–1024) for math/logic",
        whatItIs = "Lets the AI pause and work through tough questions on virtual 'scratch paper' before giving you the final answer. You can tap the Thinking arrow in chat to see or hide its thought steps.",
        whatChangingDoes = "Turning it ON makes answers smarter for puzzles, coding, and math, but takes a few extra seconds. Higher token budget gives the AI more room to think deeply before replying."
    ),
    SettingGuideItem(
        icon = Icons.Default.Person,
        title = "System Instruction (Persona)",
        recommended = "Balanced",
        whatItIs = "Tells the AI what 'hat' to wear — like a helpful everyday assistant, a concise summarizer, a software engineer, a patient teacher, or your own custom rules.",
        whatChangingDoes = "Switching personas immediately changes the tone, style, and format of replies. Choosing Custom lets you write permanent rules like 'Always reply in bullet points' or 'Explain like I'm 12'."
    ),
    SettingGuideItem(
        icon = Icons.Default.Tune,
        title = "Sampling & Quality (Presets, Temperature, Top-K, Top-P)",
        recommended = "Balanced preset (Temp 0.70)",
        whatItIs = "Controls how creative versus predictable the AI's word choices are. Quick Presets (Code/Precise, Balanced, Creative) set all three dials for you automatically.",
        whatChangingDoes = "• Lower Temperature (0.1–0.3): Focused, factual, repeatable — best for coding, translation, and exact answers.\n• Higher Temperature (0.9–1.2): More imaginative and varied — great for brainstorming or stories (too high can sound quirky).\n• Top-K & Top-P: Narrow or widen the pool of candidate words the AI picks from. Lower = safer wording; higher = richer vocabulary."
    ),
    SettingGuideItem(
        icon = Icons.Default.Tune,
        title = "Repetition Guard",
        recommended = "Light",
        whatItIs = "A gentle safety net that stops smaller on-device models from accidentally repeating the same sentence or getting stuck in a loop.",
        whatChangingDoes = "OFF lets the model speak completely freely. Light prevents awkward loops with no downsides. Strong pushes harder for fresh wording (useful if a model repeats itself, though occasionally stricter for code)."
    ),
    SettingGuideItem(
        icon = Icons.Default.Bolt,
        title = "Low-RAM / Lite Mode & Adaptive Context (1K–16K)",
        recommended = "Low-RAM Auto · Adaptive Context",
        whatItIs = "• Low-RAM Mode automatically activates on phones with ≤6 GB RAM: uses CPU-first execution (preventing GPU shader memory spikes), lowers background thread priority so scrolling/typing stays smooth, starts at 1K–2K context, skips heavy tool schemas on tiny models, and frees RAM when you switch apps.\n• Adaptive Context Window auto-scales from 1K to 16K based on free RAM and task size.",
        whatChangingDoes = "• Low-RAM Auto (Recommended): Automatically protects 4–6 GB phones from lag while letting 8–16 GB phones run at full GPU/NPU speed.\n• Low-RAM On/Off: Lets you manually force Lite Mode on any phone to save battery/RAM, or disable it to experiment with GPU."
    ),
    SettingGuideItem(
        icon = Icons.Default.Bolt,
        title = "Speculative Decoding & Activation Precision",
        recommended = "Adaptive · Auto",
        whatItIs = "Under-the-hood speed and math settings for the AI engine.\n• Speculative Decoding guesses multiple words ahead to speed up Gemma 4.\n• Activation Precision chooses between fast 16-bit math (FP16) and extra-exact 32-bit math (FP32).",
        whatChangingDoes = "• Speculative Decoding ON/Adaptive boosts speed with zero quality loss on supported models (automatically paused in Low-RAM Mode).\n• FP16 runs faster and uses less battery/RAM; FP32 is slightly slower and only needed if you notice weird symbols on an older device."
    ),
    SettingGuideItem(
        icon = Icons.Default.Memory,
        title = "Accelerator (Hardware)",
        recommended = "Auto",
        whatItIs = "Chooses which chip inside your phone runs the AI: your dedicated AI chip (Google Tensor NPU on Pixel 10/11), your graphics chip (GPU), or your main processor (CPU).",
        whatChangingDoes = "Auto picks Tensor NPU on Pixel 10/11, GPU on 8 GB+ phones, and smooth CPU (XNNPACK) on ≤6 GB phones. Only override to GPU or CPU if you want to compare speeds."
    ),
    SettingGuideItem(
        icon = Icons.Default.Public,
        title = "Web Search (Neo Search)",
        recommended = "Default OFF · 5 sources · Zero API keys needed",
        whatItIs = "Controls Neo Search, a built-in multi-engine search & deep page reader (DuckDuckGo, Bing, Wikivoyage, Wikipedia, StackOverflow, GitHub, and live World News RSS) with BM25+ passage ranking so your local AI reads real facts instead of listing links.",
        whatChangingDoes = "• Default ON automatically searches the web for every new chat (you can always toggle Web Search per chat inside the + button).\n• Sources per query (3 / 5 / 8): More sources give deeper detail, while fewer reply faster.\n• Optional BYOK keys (Tavily, Brave Search, or SearXNG): Completely optional — zero-key Neo Search works out of the box."
    ),
    SettingGuideItem(
        icon = Icons.Default.Extension,
        title = "MCP Tools, Android Actions & Scheduled Jobs (v2)",
        recommended = "Master switch ON · Built-in Tools & Android Actions ON",
        whatItIs = "Gives capable models (Gemma 4, Qwen 2.5) safe local tools:\n• Neo Device Tools: live clock, exact math, battery/network status, web search & page reader.\n• Neo Android Actions: set alarms, start timers, open Maps navigation, pre-fill Calendar events, and schedule recurring daily/weekday/weekly AI briefings & reminders via WorkManager.",
        whatChangingDoes = "Toggle individual tool groups on/off here, or manage your scheduled daily jobs directly in Settings → Scheduled Jobs (run now, pause, or delete anytime). Automatically skipped on ultra-tiny <1B models to keep responses fast."
    ),
    SettingGuideItem(
        icon = Icons.Default.Key,
        title = "Hugging Face Token (Optional)",
        recommended = "Leave blank unless needed",
        whatItIs = "A personal access key from huggingface.co. All built-in Neo models are 100% open and do NOT need a token.",
        whatChangingDoes = "Only needed if you paste a custom link to a gated or private model repo on Hugging Face that asks you to sign in before downloading."
    ),
    SettingGuideItem(
        icon = Icons.Default.Public,
        title = "Feedback & Play Store Reviews",
        recommended = "Share bugs, ideas & ratings anytime",
        whatItIs = "Lets you rate Neo right inside the app via Google Play In-App Review or send categorized bug reports, feature requests, and model speed notes via GitHub or Email/Share.",
        whatChangingDoes = "Device diagnostics (app version, Android OS, and hardware chip) are opt-in and never include your chats, photos, voice clips, or saved memories."
    )
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsWalkthroughSheet(
    onReplayWelcomeTour: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Settings Guide",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Plain-English walkthrough of what each setting does",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                CompactIconButton(
                    icon = Icons.Default.Close,
                    contentDescription = "Close guide",
                    onClick = onDismiss,
                    size = 32.dp,
                    iconSize = 16.dp
                )
            }

            Spacer(Modifier.height(10.dp))

            // Beginner reassurance banner
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "New to local AI? Every default setting in Neo is already tuned to work great out of the box — you never have to touch advanced dials unless you want to experiment!",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.padding(10.dp)
                )
            }

            Spacer(Modifier.height(10.dp))

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                SettingsGuideItems.forEach { item ->
                    SettingGuideCard(item)
                }

                // Helpful shortcut to replay the 4-screen Welcome tour
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Want to see the intro again?",
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "Replay the 4-screen Welcome & Greener AI overview",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        CompactPill(
                            text = "Replay",
                            selected = true,
                            onClick = {
                                onDismiss()
                                onReplayWelcomeTour()
                            }
                        )
                    }
                }

                Spacer(Modifier.height(8.dp))
            }
        }
    }
}

@Composable
private fun SettingGuideCard(item: SettingGuideItem) {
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
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(9.dp),
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                    modifier = Modifier.size(30.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = item.icon,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = item.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = "Recommended: ${item.recommended}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.tertiary,
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            Text(
                text = "What it is",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = item.whatItIs,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Text(
                text = "What changing it does",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                text = item.whatChangingDoes,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
