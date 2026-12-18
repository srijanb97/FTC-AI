package com.localside.ai.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val SlotAColor = Color(0xFF3B82F6) // Clean blue (Model A)
val SlotBColor = Color(0xFF8B5CF6) // Clean violet (Model B)
val CodeBgDark = Color(0xFF0D1017)
val CodeHeaderDark = Color(0xFF151923)
val CodeTextLight = Color(0xFFE6EDF3)
val TensorBadgeColor = Color(0xFF10B981)

// Antigravity-inspired deep obsidian dark theme
private val AntigravityDarkColors = darkColorScheme(
    primary = Color(0xFF7AA2F7),
    onPrimary = Color(0xFF08101E),
    primaryContainer = Color(0xFF182235),
    onPrimaryContainer = Color(0xFFDCE8FF),
    secondary = Color(0xFFA78BFA),
    onSecondary = Color(0xFF1E1038),
    secondaryContainer = Color(0xFF211C33),
    onSecondaryContainer = Color(0xFFE9DDFF),
    tertiary = Color(0xFF34D399),
    onTertiary = Color(0xFF052E1E),
    background = Color(0xFF0A0C10),
    onBackground = Color(0xFFF0F4F8),
    surface = Color(0xFF0E1117),
    onSurface = Color(0xFFF0F4F8),
    surfaceVariant = Color(0xFF161B22),
    onSurfaceVariant = Color(0xFF8B949E),
    surfaceContainerLowest = Color(0xFF07090C),
    surfaceContainerLow = Color(0xFF0E1117),
    surfaceContainer = Color(0xFF131720),
    surfaceContainerHigh = Color(0xFF191E2A),
    surfaceContainerHighest = Color(0xFF212836),
    outline = Color(0xFF30363D),
    outlineVariant = Color(0xFF21262D),
    error = Color(0xFFF87171),
    onError = Color(0xFF3B0909),
    errorContainer = Color(0xFF331418),
    onErrorContainer = Color(0xFFFECACA)
)

// Pure white, ultra-minimalist light theme
private val PureWhiteLightColors = lightColorScheme(
    primary = Color(0xFF111318),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFF3F4F6),
    onPrimaryContainer = Color(0xFF111318),
    secondary = Color(0xFF3F3F46),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFF4F4F5),
    onSecondaryContainer = Color(0xFF18181B),
    tertiary = Color(0xFF059669),
    onTertiary = Color(0xFFFFFFFF),
    background = Color(0xFFFFFFFF),
    onBackground = Color(0xFF09090B),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF09090B),
    surfaceVariant = Color(0xFFF5F5F7),
    onSurfaceVariant = Color(0xFF71717A),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFFFFFF),
    surfaceContainer = Color(0xFFFAFAFB),
    surfaceContainerHigh = Color(0xFFF4F4F5),
    surfaceContainerHighest = Color(0xFFEBECEF),
    outline = Color(0xFFD4D4D8),
    outlineVariant = Color(0xFFE4E4E7),
    error = Color(0xFFDC2626),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFEF2F2),
    onErrorContainer = Color(0xFF991B1B)
)

@Composable
fun LocalSideTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) AntigravityDarkColors else PureWhiteLightColors

    MaterialTheme(
        colorScheme = colorScheme,
        content = content
    )
}
