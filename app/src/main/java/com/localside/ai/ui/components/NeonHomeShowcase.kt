package com.localside.ai.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.NorthEast
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.localside.ai.ui.theme.GoogleSansFlexFamily
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.delay

private data class NeonThemePalette(
    val cyan: Color,
    val indigo: Color,
    val violet: Color,
    val mint: Color,
    val auraAlpha: Float,
    val borderAlpha: Float,
    val cardBg: Color,
    val coreBg: Color
)

@Composable
private fun rememberNeonPalette(): NeonThemePalette {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val surface = MaterialTheme.colorScheme.surface
    return remember(isDark, surface) {
        if (isDark) {
            // Luminous electric neon tuned for Antigravity obsidian (#0A0C10)
            NeonThemePalette(
                cyan = Color(0xFF38BDF8),
                indigo = Color(0xFF7AA2F7),
                violet = Color(0xFFC084FC),
                mint = Color(0xFF34D399),
                auraAlpha = 0.28f,
                borderAlpha = 0.72f,
                cardBg = Color(0xFF0F131C),
                coreBg = Color(0xFF0C1018)
            )
        } else {
            // Crisp iridescent neon-glass tuned for pure white (#FFFFFF)
            NeonThemePalette(
                cyan = Color(0xFF06B6D4),
                indigo = Color(0xFF2563EB),
                violet = Color(0xFF7C3AED),
                mint = Color(0xFF059669),
                auraAlpha = 0.14f,
                borderAlpha = 0.48f,
                cardBg = Color(0xFFFFFFFF),
                coreBg = Color(0xFFFFFFFF)
            )
        }
    }
}

private data class NeonStarterItem(
    val prompt: String,
    val icon: ImageVector,
    val accentSelector: (NeonThemePalette) -> Color
)

@Composable
fun NeonHomeEmptyState(
    modelName: String,
    supportsVision: Boolean,
    onPickPrompt: (String) -> Unit
) {
    val palette = rememberNeonPalette()
    val infinite = rememberInfiniteTransition(label = "ftc_neon_home")

    val orbAngle by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 5600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "orb_rotation"
    )
    val counterAngle by infinite.animateFloat(
        initialValue = 360f,
        targetValue = 0f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 8400, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "orb_counter_rotation"
    )
    val pulse by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2400, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "neon_pulse"
    )
    val shimmerShift by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 3600, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "neon_shimmer"
    )

    val starters = remember {
        listOf(
            NeonStarterItem(
                prompt = "Write a Kotlin coroutine debounce helper",
                icon = Icons.Default.Code,
                accentSelector = { it.cyan }
            ),
            NeonStarterItem(
                prompt = "Explain TCP vs QUIC in 4 concise bullets",
                icon = Icons.Default.AutoAwesome,
                accentSelector = { it.violet }
            ),
            NeonStarterItem(
                prompt = "Debug Python mutable default argument bug",
                icon = Icons.Default.BugReport,
                accentSelector = { it.mint }
            )
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 18.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Animated Neon Neural Orb
        NeonAiOrb(
            palette = palette,
            angle = orbAngle,
            counterAngle = counterAngle,
            pulse = pulse
        )

        Spacer(Modifier.height(14.dp))

        // Shimmering Neon "FTC-AI" brand wordmark
        val brandBrush = Brush.linearGradient(
            colors = listOf(palette.cyan, palette.indigo, palette.violet, palette.cyan),
            start = Offset(-140f + shimmerShift * 420f, 0f),
            end = Offset(140f + shimmerShift * 420f, 80f)
        )
        Text(
            text = "FTC-AI",
            style = TextStyle(
                brush = brandBrush,
                fontFamily = GoogleSansFlexFamily,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 2.6.sp
            )
        )

        Spacer(Modifier.height(4.dp))

        // Active Model Name
        Text(
            text = modelName,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 12.dp)
        )

        Spacer(Modifier.height(8.dp))

        // Pulsing neon status pill
        val dotAlpha = 0.55f + (pulse * 0.45f)
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = palette.cardBg,
            border = BorderStroke(
                width = 0.9.dp,
                brush = Brush.horizontalGradient(
                    listOf(
                        palette.cyan.copy(alpha = palette.borderAlpha * 0.7f),
                        palette.violet.copy(alpha = palette.borderAlpha * 0.7f)
                    )
                )
            )
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 11.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Canvas(modifier = Modifier.size(7.dp)) {
                    drawCircle(
                        color = palette.mint.copy(alpha = dotAlpha * 0.38f),
                        radius = size.minDimension * 0.75f
                    )
                    drawCircle(
                        color = palette.mint.copy(alpha = dotAlpha),
                        radius = size.minDimension * 0.44f
                    )
                }
                Text(
                    text = if (supportsVision) "Offline · Text + Vision" else "Offline · Local",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.Medium
                )
            }
        }

        Spacer(Modifier.height(22.dp))

        // Animated neon starter query cards
        Column(
            modifier = Modifier.widthIn(max = 420.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            starters.forEachIndexed { idx, item ->
                NeonStarterQueryCard(
                    item = item,
                    index = idx,
                    palette = palette,
                    shimmerShift = shimmerShift,
                    onClick = { onPickPrompt(item.prompt) }
                )
            }
        }
    }
}

@Composable
fun NeonNoModelsWelcomeCard(
    hardwareSummary: String,
    isTensor: Boolean,
    onGoToModels: () -> Unit
) {
    val palette = rememberNeonPalette()
    val infinite = rememberInfiniteTransition(label = "ftc_neon_welcome")
    val angle by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 6000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "welcome_angle"
    )
    val pulse by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2500, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "welcome_pulse"
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .padding(20.dp),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            color = palette.cardBg,
            border = BorderStroke(
                width = 1.1.dp,
                brush = Brush.linearGradient(
                    colors = listOf(
                        palette.cyan.copy(alpha = palette.borderAlpha),
                        palette.indigo.copy(alpha = palette.borderAlpha * 0.7f),
                        palette.violet.copy(alpha = palette.borderAlpha)
                    )
                )
            ),
            shape = RoundedCornerShape(20.dp),
            modifier = Modifier.widthIn(max = 420.dp)
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalAlignment = Alignment.Start
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    NeonAiOrb(
                        palette = palette,
                        angle = angle,
                        counterAngle = 360f - angle,
                        pulse = pulse,
                        compact = true
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "FTC-AI",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )
                        HardwareBadge(label = hardwareSummary, isTensorNpu = isTensor)
                    }
                }
                Text(
                    text = "Download an open-source Qwen or Gemma model to start offline chat, vision, voice, live news, MCP tools, and side-by-side comparisons.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(2.dp))
                CompactPill(
                    text = "Browse Models",
                    selected = true,
                    icon = Icons.Default.Download,
                    onClick = onGoToModels
                )
            }
        }
    }
}

@Composable
private fun NeonAiOrb(
    palette: NeonThemePalette,
    angle: Float,
    counterAngle: Float,
    pulse: Float,
    compact: Boolean = false
) {
    val outerSize = if (compact) 56.dp else 94.dp
    val coreSize = if (compact) 34.dp else 54.dp
    val iconSize = if (compact) 18.dp else 26.dp

    Box(
        modifier = Modifier.size(outerSize),
        contentAlignment = Alignment.Center
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val maxR = size.minDimension / 2f

            // Soft breathing neon aura
            val glowRadius = maxR * (0.86f + pulse * 0.14f)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        palette.indigo.copy(alpha = palette.auraAlpha * (0.75f + pulse * 0.35f)),
                        palette.cyan.copy(alpha = palette.auraAlpha * 0.45f),
                        Color.Transparent
                    ),
                    center = center,
                    radius = glowRadius
                ),
                radius = glowRadius,
                center = center
            )

            // Outer rotating sweep neon ring
            val ringRadius = maxR * 0.72f
            rotate(degrees = angle, pivot = center) {
                drawCircle(
                    brush = Brush.sweepGradient(
                        colors = listOf(
                            palette.cyan,
                            palette.indigo,
                            palette.violet,
                            palette.mint,
                            palette.cyan
                        ),
                        center = center
                    ),
                    radius = ringRadius,
                    center = center,
                    style = Stroke(width = if (compact) 2.2.dp.toPx() else 2.6.dp.toPx(), cap = StrokeCap.Round)
                )
            }

            // Inner counter-rotating subtle accent ring
            val innerRingRadius = maxR * 0.58f
            rotate(degrees = counterAngle, pivot = center) {
                drawCircle(
                    brush = Brush.sweepGradient(
                        colors = listOf(
                            Color.Transparent,
                            palette.violet.copy(alpha = 0.65f),
                            palette.cyan.copy(alpha = 0.75f),
                            Color.Transparent
                        ),
                        center = center
                    ),
                    radius = innerRingRadius,
                    center = center,
                    style = Stroke(width = 1.2.dp.toPx(), cap = StrokeCap.Round)
                )
            }

            // Two orbiting neon particles
            val rad1 = angle * (PI / 180.0)
            val orb1 = Offset(
                x = center.x + (ringRadius * cos(rad1)).toFloat(),
                y = center.y + (ringRadius * sin(rad1)).toFloat()
            )
            drawCircle(
                color = palette.cyan.copy(alpha = 0.38f),
                radius = if (compact) 4.dp.toPx() else 6.dp.toPx(),
                center = orb1
            )
            drawCircle(
                color = palette.cyan,
                radius = if (compact) 2.dp.toPx() else 2.8.dp.toPx(),
                center = orb1
            )

            val rad2 = (counterAngle + 150f) * (PI / 180.0)
            val orb2 = Offset(
                x = center.x + (innerRingRadius * cos(rad2)).toFloat(),
                y = center.y + (innerRingRadius * sin(rad2)).toFloat()
            )
            drawCircle(
                color = palette.violet.copy(alpha = 0.38f),
                radius = if (compact) 3.5.dp.toPx() else 5.dp.toPx(),
                center = orb2
            )
            drawCircle(
                color = palette.violet,
                radius = if (compact) 1.6.dp.toPx() else 2.3.dp.toPx(),
                center = orb2
            )
        }

        // Crisp glass core with glowing spark icon
        Surface(
            shape = CircleShape,
            color = palette.coreBg,
            border = BorderStroke(
                0.8.dp,
                palette.indigo.copy(alpha = 0.45f)
            ),
            modifier = Modifier.size(coreSize)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Default.AutoAwesome,
                    contentDescription = "FTC-AI",
                    tint = palette.indigo,
                    modifier = Modifier.size(iconSize)
                )
            }
        }
    }
}

@Composable
private fun NeonStarterQueryCard(
    item: NeonStarterItem,
    index: Int,
    palette: NeonThemePalette,
    shimmerShift: Float,
    onClick: () -> Unit
) {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(index * 85L)
        visible = true
    }

    val entranceAlpha by animateFloatAsState(
        targetValue = if (visible) 1f else 0f,
        animationSpec = tween(durationMillis = 360, easing = FastOutSlowInEasing),
        label = "starter_alpha_$index"
    )
    val entranceOffsetY by animateFloatAsState(
        targetValue = if (visible) 0f else 18f,
        animationSpec = tween(durationMillis = 360, easing = FastOutSlowInEasing),
        label = "starter_offset_$index"
    )

    val accent = item.accentSelector(palette)
    val phase = ((shimmerShift + index * 0.28f) % 1f)
    val borderBrush = Brush.linearGradient(
        colors = listOf(
            accent.copy(alpha = palette.borderAlpha * 0.25f),
            accent.copy(alpha = palette.borderAlpha),
            palette.indigo.copy(alpha = palette.borderAlpha * 0.85f),
            accent.copy(alpha = palette.borderAlpha * 0.25f)
        ),
        start = Offset(-220f + phase * 820f, 0f),
        end = Offset(120f + phase * 820f, 120f)
    )

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = palette.cardBg,
        border = BorderStroke(1.dp, borderBrush),
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer {
                alpha = entranceAlpha
                translationY = entranceOffsetY
            }
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 13.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = accent.copy(alpha = 0.14f),
                modifier = Modifier.size(28.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = item.icon,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(15.dp)
                    )
                }
            }
            Text(
                text = item.prompt,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            Icon(
                imageVector = Icons.Default.NorthEast,
                contentDescription = "Try prompt",
                tint = accent.copy(alpha = 0.85f),
                modifier = Modifier.size(14.dp)
            )
        }
    }
}
