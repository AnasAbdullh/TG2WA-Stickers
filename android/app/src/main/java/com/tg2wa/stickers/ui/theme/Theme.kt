package com.tg2wa.stickers.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val LightColors = lightColorScheme(
    primary = Color(0xFF006D43),
    onPrimary = Color.White,
    primaryContainer = Color(0xFF8FF8C0),
    onPrimaryContainer = Color(0xFF002111),
    secondary = Color(0xFF006783),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFBBE9FF),
    onSecondaryContainer = Color(0xFF001F2A),
    tertiary = Color(0xFF4D6357),
    background = Color(0xFFF6FBF6),
    surface = Color(0xFFF6FBF6),
    surfaceContainer = Color(0xFFEAF1EC)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF73DBA5),
    onPrimary = Color(0xFF003821),
    primaryContainer = Color(0xFF005231),
    onPrimaryContainer = Color(0xFF8FF8C0),
    secondary = Color(0xFF66D3FF),
    onSecondary = Color(0xFF003546),
    secondaryContainer = Color(0xFF004D63),
    onSecondaryContainer = Color(0xFFBBE9FF),
    background = Color(0xFF0F1512),
    surface = Color(0xFF0F1512),
    surfaceContainer = Color(0xFF19211D)
)

@Composable
fun TG2WATheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> DarkColors
        else -> LightColors
    }

    MaterialTheme(
        colorScheme = colorScheme,
        content = content
    )
}
