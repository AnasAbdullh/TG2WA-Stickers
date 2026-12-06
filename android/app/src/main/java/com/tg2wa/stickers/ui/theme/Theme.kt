package com.tg2wa.stickers.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

val OceanicBackground = Color(0xFF0A121C)
val OceanicSurface = Color(0xFF132030)
val OceanicSurfaceHigh = Color(0xFF19293D)
val OceanicSurfaceInset = Color(0xFF0D1724)
val OceanicBorder = Color(0xFF1E2F42)
val OceanicCyan = Color(0xFF38BDF8)
val OceanicMint = Color(0xFF4ADE80)
val OceanicTextPrimary = Color(0xFFF1F5F9)
val OceanicTextMuted = Color(0xFF8CA0B5)
val OceanicError = Color(0xFFF87171)

private val OceanicDarkColors = darkColorScheme(
    primary = OceanicCyan,
    onPrimary = Color(0xFF052032),
    primaryContainer = Color(0xFF12344D),
    onPrimaryContainer = Color(0xFFBAE6FD),
    secondary = OceanicMint,
    onSecondary = Color(0xFF052E16),
    secondaryContainer = Color(0xFF113825),
    onSecondaryContainer = Color(0xFFBBF7D0),
    tertiary = OceanicCyan,
    onTertiary = Color(0xFF052032),
    background = OceanicBackground,
    onBackground = OceanicTextPrimary,
    surface = OceanicBackground,
    onSurface = OceanicTextPrimary,
    surfaceVariant = OceanicSurface,
    onSurfaceVariant = OceanicTextMuted,
    surfaceContainerLowest = OceanicBackground,
    surfaceContainerLow = OceanicSurfaceInset,
    surfaceContainer = OceanicSurface,
    surfaceContainerHigh = OceanicSurfaceHigh,
    surfaceContainerHighest = Color(0xFF21354D),
    outline = OceanicBorder,
    outlineVariant = OceanicBorder,
    error = OceanicError,
    onError = Color(0xFF450A0A)
)

@Composable
fun TG2WATheme(
    darkTheme: Boolean = true,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    @Suppress("UNUSED_PARAMETER")
    val ignoredDark = darkTheme
    @Suppress("UNUSED_PARAMETER")
    val ignoredDynamic = dynamicColor

    MaterialTheme(
        colorScheme = OceanicDarkColors,
        content = content
    )
}
