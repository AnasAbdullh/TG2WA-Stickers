package com.tg2wa.stickers.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

enum class ThemeMode(val storageValue: String) {
    SYSTEM("system"),
    DARK("dark"),
    LIGHT("light");

    companion object {
        fun fromStorage(value: String?): ThemeMode =
            entries.firstOrNull { it.storageValue.equals(value, ignoreCase = true) } ?: SYSTEM
    }
}

@Immutable
data class OceanicColors(
    val background: Color,
    val surface: Color,
    val surfaceHigh: Color,
    val surfaceInset: Color,
    val border: Color,
    val cyan: Color,
    val mint: Color,
    val textPrimary: Color,
    val textMuted: Color,
    val error: Color,
    val onAccent: Color,
    val isDark: Boolean
)

val OceanicDarkPalette = OceanicColors(
    background = Color(0xFF0A121C),
    surface = Color(0xFF132030),
    surfaceHigh = Color(0xFF19293D),
    surfaceInset = Color(0xFF0D1724),
    border = Color(0xFF1E2F42),
    cyan = Color(0xFF38BDF8),
    mint = Color(0xFF4ADE80),
    textPrimary = Color(0xFFF1F5F9),
    textMuted = Color(0xFF8CA0B5),
    error = Color(0xFFF87171),
    onAccent = Color(0xFF042230),
    isDark = true
)

val OceanicLightPalette = OceanicColors(
    background = Color(0xFFF4F7FA),
    surface = Color(0xFFFFFFFF),
    surfaceHigh = Color(0xFFF8FAFC),
    surfaceInset = Color(0xFFEAF0F6),
    border = Color(0xFFE2E8F0),
    cyan = Color(0xFF0284C7),
    mint = Color(0xFF16A34A),
    textPrimary = Color(0xFF0F172A),
    textMuted = Color(0xFF64748B),
    error = Color(0xFFDC2626),
    onAccent = Color.White,
    isDark = false
)

val LocalOceanicColors = staticCompositionLocalOf { OceanicDarkPalette }

val MaterialTheme.oceanicColors: OceanicColors
    @Composable
    get() = LocalOceanicColors.current

@Composable
fun oceanicSwitchColors(): SwitchColors {
    val oceanic = MaterialTheme.oceanicColors
    return if (oceanic.isDark) {
        SwitchDefaults.colors(
            checkedThumbColor = Color(0xFF07131C),
            checkedTrackColor = oceanic.mint,
            checkedBorderColor = oceanic.mint,
            uncheckedThumbColor = Color(0xFFE2EEF8),
            uncheckedTrackColor = Color(0xFF1E3244),
            uncheckedBorderColor = Color(0xFF5682A3)
        )
    } else {
        SwitchDefaults.colors(
            checkedThumbColor = Color.White,
            checkedTrackColor = oceanic.mint,
            checkedBorderColor = oceanic.mint,
            uncheckedThumbColor = Color(0xFF475569),
            uncheckedTrackColor = Color(0xFFCBD5E1),
            uncheckedBorderColor = Color(0xFF64748B)
        )
    }
}

private val OceanicDarkColorScheme = darkColorScheme(
    primary = OceanicDarkPalette.cyan,
    onPrimary = Color(0xFF052032),
    primaryContainer = Color(0xFF12344D),
    onPrimaryContainer = Color(0xFFBAE6FD),
    secondary = OceanicDarkPalette.mint,
    onSecondary = Color(0xFF052E16),
    secondaryContainer = Color(0xFF113825),
    onSecondaryContainer = Color(0xFFBBF7D0),
    tertiary = OceanicDarkPalette.cyan,
    onTertiary = Color(0xFF052032),
    background = OceanicDarkPalette.background,
    onBackground = OceanicDarkPalette.textPrimary,
    surface = OceanicDarkPalette.background,
    onSurface = OceanicDarkPalette.textPrimary,
    surfaceVariant = OceanicDarkPalette.surface,
    onSurfaceVariant = OceanicDarkPalette.textMuted,
    surfaceContainerLowest = OceanicDarkPalette.background,
    surfaceContainerLow = OceanicDarkPalette.surfaceInset,
    surfaceContainer = OceanicDarkPalette.surface,
    surfaceContainerHigh = OceanicDarkPalette.surfaceHigh,
    surfaceContainerHighest = Color(0xFF21354D),
    outline = OceanicDarkPalette.border,
    outlineVariant = OceanicDarkPalette.border,
    error = OceanicDarkPalette.error,
    onError = Color(0xFF450A0A)
)

private val OceanicLightColorScheme = lightColorScheme(
    primary = OceanicLightPalette.cyan,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE0F2FE),
    onPrimaryContainer = Color(0xFF0C4A6E),
    secondary = OceanicLightPalette.mint,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDCFCE7),
    onSecondaryContainer = Color(0xFF14532D),
    tertiary = OceanicLightPalette.cyan,
    onTertiary = Color.White,
    background = OceanicLightPalette.background,
    onBackground = OceanicLightPalette.textPrimary,
    surface = OceanicLightPalette.background,
    onSurface = OceanicLightPalette.textPrimary,
    surfaceVariant = OceanicLightPalette.surface,
    onSurfaceVariant = OceanicLightPalette.textMuted,
    surfaceContainerLowest = OceanicLightPalette.surface,
    surfaceContainerLow = OceanicLightPalette.surfaceInset,
    surfaceContainer = OceanicLightPalette.surface,
    surfaceContainerHigh = OceanicLightPalette.surfaceHigh,
    surfaceContainerHighest = Color(0xFFCBD5E1),
    outline = Color(0xFF64748B),
    outlineVariant = Color(0xFFCBD5E1),
    error = OceanicLightPalette.error,
    onError = Color.White
)

@Composable
fun TG2WATheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    content: @Composable () -> Unit
) {
    val isDark = when (themeMode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.DARK -> true
        ThemeMode.LIGHT -> false
    }
    val palette = if (isDark) OceanicDarkPalette else OceanicLightPalette
    val colorScheme = if (isDark) OceanicDarkColorScheme else OceanicLightColorScheme

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val insetsController = WindowCompat.getInsetsController(window, view)
            insetsController.isAppearanceLightStatusBars = !isDark
            insetsController.isAppearanceLightNavigationBars = !isDark
        }
    }

    CompositionLocalProvider(LocalOceanicColors provides palette) {
        MaterialTheme(
            colorScheme = colorScheme,
            content = content
        )
    }
}
