package com.localside.ai.ui.components

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.localside.ai.util.DeviceDiagnostics
import com.localside.ai.util.FeedbackCategory
import com.localside.ai.util.FeedbackHelper

internal fun Context.findActivity(): Activity? {
    var ctx: Context? = this
    while (ctx is ContextWrapper) {
        if (ctx is Activity) return ctx
        ctx = ctx.baseContext
    }
    return null
}

/**
 * Play Store–ready Feedback & Rating sheet for FTC-AI.
 *
 * Lets users:
 * 1. Rate FTC-AI natively via Google Play In-App Review (or open the Play Store listing directly).
 * 2. Submit categorized feedback (Bug, Feature, Model/Speed, General) with optional anonymized
 *    device diagnostics via GitHub Issues, Email/Share sheet, or clipboard copy.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FeedbackBottomSheet(
    diagnostics: DeviceDiagnostics,
    onFeedbackNotice: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val context = LocalContext.current
    val activity = remember(context) { context.findActivity() }
    val clipboard = LocalClipboardManager.current
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val amber = if (isDark) Color(0xFFFBBF24) else Color(0xFFD97706)

    var selectedCategory by remember { mutableStateOf(FeedbackCategory.GENERAL) }
    var messageInput by remember { mutableStateOf("") }
    var includeDiagnostics by remember { mutableStateOf(true) }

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
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Feedback & Reviews",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Help shape FTC-AI on Google Play",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                CompactIconButton(
                    icon = Icons.Default.Close,
                    contentDescription = "Close feedback",
                    onClick = onDismiss,
                    size = 32.dp,
                    iconSize = 16.dp
                )
            }

            // 1. Google Play Rating Card
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = amber.copy(alpha = if (isDark) 0.11f else 0.08f),
                border = BorderStroke(0.8.dp, amber.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        repeat(5) {
                            Icon(
                                imageVector = Icons.Default.Star,
                                contentDescription = null,
                                tint = amber,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                        Spacer(Modifier.width(2.dp))
                        Text(
                            text = "Enjoying FTC-AI?",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    Text(
                        text = "Your Play Store rating helps more people discover free, private, greener on-device AI.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CompactPill(
                            text = "Rate on Play Store",
                            selected = true,
                            icon = Icons.Default.Star,
                            onClick = {
                                FeedbackHelper.launchInAppReview(
                                    activity = activity,
                                    openStoreFallbackOnFailure = true
                                ) { usedStore ->
                                    onFeedbackNotice(
                                        if (usedStore) "Opening FTC-AI on Google Play..." else "Thanks for reviewing FTC-AI!"
                                    )
                                }
                            }
                        )
                        CompactPill(
                            text = "Store Page",
                            selected = false,
                            icon = Icons.AutoMirrored.Filled.OpenInNew,
                            onClick = {
                                val opened = FeedbackHelper.openPlayStoreListing(context)
                                onFeedbackNotice(
                                    if (opened) "Opening Google Play Store..." else "Could not open Play Store"
                                )
                            }
                        )
                    }
                }
            }

            // 2. Structured Feedback Composer
            Text(
                text = "Send Feedback or Bug Report",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FeedbackCategory.entries.forEach { category ->
                    CompactPill(
                        text = category.label,
                        selected = selectedCategory == category,
                        onClick = { selectedCategory = category }
                    )
                }
            }

            OutlinedTextField(
                value = messageInput,
                onValueChange = { messageInput = it },
                placeholder = {
                    Text(
                        text = selectedCategory.placeholder,
                        style = MaterialTheme.typography.bodySmall
                    )
                },
                minLines = 3,
                maxLines = 6,
                textStyle = MaterialTheme.typography.bodySmall,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            )

            // 3. Optional Anonymized Device Info Toggle
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Include device diagnostics",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "App version, Android OS & hardware only · zero chat data",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = includeDiagnostics,
                            onCheckedChange = { includeDiagnostics = it }
                        )
                    }
                    if (includeDiagnostics) {
                        Text(
                            text = diagnostics.toCompactLine(),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            // 4. Send Actions (GitHub, Email/Share, Copy)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = {
                        val opened = FeedbackHelper.openGitHubFeedback(
                            context = context,
                            category = selectedCategory,
                            message = messageInput,
                            diagnostics = diagnostics,
                            includeDiagnostics = includeDiagnostics
                        )
                        if (opened) {
                            onFeedbackNotice("Opening pre-filled GitHub feedback form...")
                            onDismiss()
                        } else {
                            onFeedbackNotice("Could not open browser")
                        }
                    },
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Default.BugReport,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("GitHub", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold)
                }

                OutlinedButton(
                    onClick = {
                        val shared = FeedbackHelper.shareFeedbackText(
                            context = context,
                            category = selectedCategory,
                            message = messageInput,
                            diagnostics = diagnostics,
                            includeDiagnostics = includeDiagnostics
                        )
                        if (shared) {
                            onDismiss()
                        } else {
                            onFeedbackNotice("No share or email app available")
                        }
                    },
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Default.Share,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                    Text("Email / Share", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Medium)
                }

                CompactIconButton(
                    icon = Icons.Default.ContentCopy,
                    contentDescription = "Copy feedback text",
                    onClick = {
                        val formatted = FeedbackHelper.buildFormattedFeedbackBody(
                            category = selectedCategory,
                            message = messageInput,
                            diagnostics = diagnostics,
                            includeDiagnostics = includeDiagnostics
                        )
                        clipboard.setText(AnnotatedString(formatted))
                        onFeedbackNotice("Feedback & diagnostics copied")
                    },
                    size = 38.dp,
                    iconSize = 17.dp
                )
            }

            Spacer(Modifier.height(4.dp))
        }
    }
}
