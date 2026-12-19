package com.localside.ai.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.AirplanemodeActive
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.Eco
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.WaterDrop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.localside.ai.ui.theme.GoogleSansFlexFamily
import kotlinx.coroutines.launch

/**
 * First-launch swipeable 4-screen onboarding modal for FTC-AI:
 * 1. Welcome to FTC-AI
 * 2. What FTC-AI is & how it works in plain layman terms
 * 3. Built for Greener AI (sustainable on-device efficiency)
 * 4. Reminder to share a review once the user has tried the app enough
 */
@Composable
fun OnboardingModal(
    onFinish: () -> Unit
) {
    val pagerState = rememberPagerState(initialPage = 0, pageCount = { 4 })
    val scope = rememberCoroutineScope()
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f

    val cyan = if (isDark) Color(0xFF38BDF8) else Color(0xFF0284C7)
    val indigo = if (isDark) Color(0xFF7AA2F7) else Color(0xFF2563EB)
    val violet = if (isDark) Color(0xFFA78BFA) else Color(0xFF7C3AED)
    val emerald = if (isDark) Color(0xFF34D399) else Color(0xFF059669)
    val amber = if (isDark) Color(0xFFFBBF24) else Color(0xFFD97706)

    val activeAccent by animateColorAsState(
        targetValue = when (pagerState.currentPage) {
            0 -> cyan
            1 -> indigo
            2 -> emerald
            else -> amber
        },
        animationSpec = tween(350),
        label = "onboarding_accent"
    )

    Dialog(
        onDismissRequest = onFinish,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = true,
            dismissOnClickOutside = false
        )
    ) {
        Surface(
            shape = RoundedCornerShape(28.dp),
            color = MaterialTheme.colorScheme.surface,
            border = BorderStroke(
                width = 1.dp,
                brush = Brush.linearGradient(
                    colors = listOf(
                        activeAccent.copy(alpha = if (isDark) 0.65f else 0.45f),
                        violet.copy(alpha = if (isDark) 0.45f else 0.28f),
                        activeAccent.copy(alpha = if (isDark) 0.65f else 0.45f)
                    )
                )
            ),
            tonalElevation = 0.dp,
            modifier = Modifier
                .padding(horizontal = 16.dp, vertical = 24.dp)
                .widthIn(max = 460.dp)
                .fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // Top bar: page counter + Skip
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "${pagerState.currentPage + 1} / 4",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = FontWeight.Medium
                    )
                    if (pagerState.currentPage < 3) {
                        TextButton(onClick = onFinish) {
                            Text(
                                text = "Skip",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        Spacer(Modifier.height(36.dp))
                    }
                }

                // Swipeable 4-screen pager
                HorizontalPager(
                    state = pagerState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 380.dp, max = 460.dp)
                ) { page ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 4.dp, vertical = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        when (page) {
                            0 -> WelcomeSlide(cyan = cyan, indigo = indigo, violet = violet, isDark = isDark)
                            1 -> HowItWorksSlide(accent = indigo, isDark = isDark)
                            2 -> GreenerAiSlide(emerald = emerald, cyan = cyan, isDark = isDark)
                            else -> ReviewSlide(amber = amber, violet = violet, isDark = isDark)
                        }
                    }
                }

                Spacer(Modifier.height(14.dp))

                // Animated pill page indicators
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    repeat(4) { idx ->
                        val selected = pagerState.currentPage == idx
                        val dotWidth by animateDpAsState(
                            targetValue = if (selected) 24.dp else 7.dp,
                            animationSpec = tween(260),
                            label = "dot_w_$idx"
                        )
                        Box(
                            modifier = Modifier
                                .height(7.dp)
                                .width(dotWidth)
                                .clip(CircleShape)
                                .background(
                                    if (selected) activeAccent else MaterialTheme.colorScheme.outlineVariant
                                )
                                .clickable {
                                    scope.launch { pagerState.animateScrollToPage(idx) }
                                }
                        )
                    }
                }

                Spacer(Modifier.height(16.dp))

                // Bottom navigation row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (pagerState.currentPage > 0) {
                        TextButton(
                            onClick = {
                                scope.launch {
                                    pagerState.animateScrollToPage(pagerState.currentPage - 1)
                                }
                            }
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text("Back", style = MaterialTheme.typography.labelLarge)
                        }
                    } else {
                        Spacer(Modifier.width(64.dp))
                    }

                    val isLast = pagerState.currentPage == 3
                    Button(
                        onClick = {
                            if (isLast) {
                                onFinish()
                            } else {
                                scope.launch {
                                    pagerState.animateScrollToPage(pagerState.currentPage + 1)
                                }
                            }
                        },
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        )
                    ) {
                        Text(
                            text = if (isLast) "Get Started" else "Next",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                        if (!isLast) {
                            Spacer(Modifier.width(4.dp))
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WelcomeSlide(
    cyan: Color,
    indigo: Color,
    violet: Color,
    isDark: Boolean
) {
    val transition = rememberInfiniteTransition(label = "onboarding_orb")
    val angle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(7500, easing = LinearEasing)),
        label = "angle"
    )
    val pulse by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1800, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "pulse"
    )

    Spacer(Modifier.height(6.dp))

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(104.dp)
    ) {
        Canvas(modifier = Modifier.size(104.dp)) {
            val center = Offset(size.width / 2f, size.height / 2f)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        cyan.copy(alpha = if (isDark) 0.28f else 0.16f),
                        violet.copy(alpha = if (isDark) 0.12f else 0.06f),
                        Color.Transparent
                    ),
                    center = center,
                    radius = size.minDimension * 0.5f
                )
            )
            rotate(degrees = angle, pivot = center) {
                drawCircle(
                    brush = Brush.sweepGradient(
                        colors = listOf(cyan, indigo, violet, cyan),
                        center = center
                    ),
                    radius = size.minDimension * 0.37f,
                    center = center,
                    style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Round)
                )
            }
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        cyan.copy(alpha = 0.85f + 0.15f * pulse),
                        indigo.copy(alpha = 0.7f),
                        violet.copy(alpha = 0.25f)
                    ),
                    center = center,
                    radius = size.minDimension * 0.2f
                ),
                radius = size.minDimension * 0.18f,
                center = center
            )
        }
        Icon(
            imageVector = Icons.Default.AutoAwesome,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.size(22.dp)
        )
    }

    Spacer(Modifier.height(16.dp))

    val titleBrush = Brush.linearGradient(colors = listOf(cyan, indigo, violet))
    Text(
        text = "WELCOME TO",
        style = TextStyle(
            brush = titleBrush,
            fontFamily = GoogleSansFlexFamily,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 2.4.sp
        )
    )
    Spacer(Modifier.height(4.dp))
    Text(
        text = "FTC-AI",
        style = MaterialTheme.typography.headlineMedium,
        fontWeight = FontWeight.Bold,
        textAlign = TextAlign.Center
    )

    Spacer(Modifier.height(10.dp))

    Text(
        text = "Your private, ultra-fast AI assistant that lives directly on your phone — free, open-source, and always ready.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(horizontal = 8.dp)
    )

    Spacer(Modifier.height(18.dp))

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (isDark) 0.55f else 0.7f),
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            text = "Swipe left to see how it works, how it helps build greener AI, and how to get the most out of it.",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(12.dp)
        )
    }
}

@Composable
private fun HowItWorksSlide(accent: Color, isDark: Boolean) {
    SlideHeroBadge(icon = Icons.Default.DownloadDone, accent = accent, isDark = isDark)

    Spacer(Modifier.height(14.dp))

    Text(
        text = "AI Right Inside Your Phone",
        style = MaterialTheme.typography.titleLarge,
        fontWeight = FontWeight.Bold,
        textAlign = TextAlign.Center
    )
    Spacer(Modifier.height(6.dp))
    Text(
        text = "Think of it like downloading songs for offline listening — except you download an AI brain instead.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center
    )

    Spacer(Modifier.height(14.dp))

    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        OnboardingInfoRow(
            icon = Icons.Default.DownloadDone,
            accent = accent,
            title = "1. Pick & download a model once",
            body = "Choose a free open-source model like Gemma 4 or Qwen in the Models tab. Downloads continue smoothly even if you switch apps."
        )
        OnboardingInfoRow(
            icon = Icons.Default.Lock,
            accent = accent,
            title = "2. Your chats stay 100% private",
            body = "Your messages, camera photos, and voice clips are processed locally on your device — never sent to external servers."
        )
        OnboardingInfoRow(
            icon = Icons.Default.AirplanemodeActive,
            accent = accent,
            title = "3. Works anywhere, even offline",
            body = "Use it on flights, commutes, or poor signal. Turn on optional Web Search inside the + menu whenever you want live news."
        )
    }
}

@Composable
private fun GreenerAiSlide(emerald: Color, cyan: Color, isDark: Boolean) {
    SlideHeroBadge(icon = Icons.Default.Eco, accent = emerald, isDark = isDark)

    Spacer(Modifier.height(14.dp))

    Text(
        text = "Built for Greener AI",
        style = MaterialTheme.typography.titleLarge,
        fontWeight = FontWeight.Bold,
        textAlign = TextAlign.Center
    )
    Spacer(Modifier.height(6.dp))
    Text(
        text = "Every question answered locally on your phone is one less trip to a massive power-hungry data center.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center
    )

    Spacer(Modifier.height(14.dp))

    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        OnboardingInfoRow(
            icon = Icons.Default.Bolt,
            accent = emerald,
            title = "A fraction of the energy",
            body = "Compact on-device models run on your phone's ultra-efficient AI chip instead of giant cloud GPU farms."
        )
        OnboardingInfoRow(
            icon = Icons.Default.WaterDrop,
            accent = cyan,
            title = "Zero data-center water",
            body = "Cloud AI servers evaporate millions of liters of fresh water for cooling. Local AI uses zero data-center cooling water."
        )
        OnboardingInfoRow(
            icon = Icons.Default.Eco,
            accent = emerald,
            title = "Smarter, right-sized models",
            body = "Everyday writing, translation, summarizing, and coding don't need a warehouse of servers — your pocket chip handles them cleanly."
        )
    }
}

@Composable
private fun ReviewSlide(amber: Color, violet: Color, isDark: Boolean) {
    SlideHeroBadge(icon = Icons.Default.Star, accent = amber, isDark = isDark)

    Spacer(Modifier.height(16.dp))

    Text(
        text = "Love FTC-AI? Leave a Review!",
        style = MaterialTheme.typography.titleLarge,
        fontWeight = FontWeight.Bold,
        textAlign = TextAlign.Center
    )
    Spacer(Modifier.height(10.dp))
    Text(
        text = "No rush at all — explore FTC-AI, try chatting offline, compare models side-by-side, and test voice & camera features first.",
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
        modifier = Modifier.padding(horizontal = 6.dp)
    )

    Spacer(Modifier.height(14.dp))

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = amber.copy(alpha = if (isDark) 0.12f else 0.10f),
        border = BorderStroke(0.8.dp, amber.copy(alpha = 0.35f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                repeat(5) {
                    Icon(
                        imageVector = Icons.Default.Star,
                        contentDescription = null,
                        tint = amber,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
            Text(
                text = "Once you've used FTC-AI enough, submitting an honest review helps more people discover free, private, greener AI!",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center
            )
        }
    }

    Spacer(Modifier.height(12.dp))

    Text(
        text = "Tip: Tap the ? icon in Settings anytime for a plain-English guide to every setting.",
        style = MaterialTheme.typography.labelSmall,
        color = violet,
        textAlign = TextAlign.Center
    )
}

@Composable
private fun SlideHeroBadge(
    icon: ImageVector,
    accent: Color,
    isDark: Boolean
) {
    Surface(
        shape = CircleShape,
        color = accent.copy(alpha = if (isDark) 0.16f else 0.11f),
        border = BorderStroke(1.2.dp, accent.copy(alpha = 0.45f)),
        modifier = Modifier.size(72.dp)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = accent,
                modifier = Modifier.size(34.dp)
            )
        }
    }
}

@Composable
private fun OnboardingInfoRow(
    icon: ImageVector,
    accent: Color,
    title: String,
    body: String
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(10.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = accent.copy(alpha = 0.14f),
                modifier = Modifier.size(32.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(17.dp)
                    )
                }
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = body,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
