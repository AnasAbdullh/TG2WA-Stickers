package com.tg2wa.stickers.ui.common

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.tg2wa.stickers.R
import com.tg2wa.stickers.domain.export.StickerOutlineColor
import com.tg2wa.stickers.domain.export.StickerOutlineConfig
import com.tg2wa.stickers.domain.export.StickerOutlinePreset
import com.tg2wa.stickers.ui.theme.oceanicColors

@Composable
fun CheckerboardBackground(
    modifier: Modifier = Modifier,
    cellSize: Dp = 8.dp,
    contentAlignment: Alignment = Alignment.Center,
    content: @Composable BoxScope.() -> Unit
) {
    val oceanic = MaterialTheme.oceanicColors
    val lightCell = if (oceanic.isDark) Color(0xFF1F3042) else Color(0xFFF1F5F9)
    val darkCell = if (oceanic.isDark) Color(0xFF152230) else Color(0xFFE2E8F0)

    Box(
        modifier = modifier,
        contentAlignment = contentAlignment
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val step = cellSize.toPx().coerceAtLeast(4f)
            val cols = (size.width / step).toInt() + 1
            val rows = (size.height / step).toInt() + 1
            for (r in 0..rows) {
                for (c in 0..cols) {
                    val color = if ((r + c) % 2 == 0) lightCell else darkCell
                    drawRect(
                        color = color,
                        topLeft = Offset(c * step, r * step),
                        size = Size(step, step)
                    )
                }
            }
        }
        content()
    }
}

@Composable
fun StickerOutlineSelector(
    config: StickerOutlineConfig,
    enabled: Boolean = true,
    onConfigChange: (StickerOutlineConfig) -> Unit
) {
    val oceanic = MaterialTheme.oceanicColors

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text(
            text = stringResource(R.string.outline_section_title),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = oceanic.textPrimary
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            StickerOutlinePreset.entries.forEach { preset ->
                val labelRes = when (preset) {
                    StickerOutlinePreset.NONE -> R.string.outline_preset_none
                    StickerOutlinePreset.THIN -> R.string.outline_preset_thin
                    StickerOutlinePreset.MEDIUM -> R.string.outline_preset_medium
                    StickerOutlinePreset.THICK -> R.string.outline_preset_thick
                }
                val selected = config.preset == preset
                FilterChip(
                    selected = selected,
                    enabled = enabled,
                    onClick = { onConfigChange(config.copy(preset = preset)) },
                    label = {
                        Text(
                            text = stringResource(labelRes),
                            maxLines = 1,
                            softWrap = false
                        )
                    },
                    shape = RoundedCornerShape(50),
                    border = FilterChipDefaults.filterChipBorder(
                        enabled = enabled,
                        selected = selected,
                        borderColor = oceanic.border,
                        selectedBorderColor = oceanic.cyan
                    ),
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = oceanic.surfaceInset,
                        labelColor = oceanic.textMuted,
                        selectedContainerColor = oceanic.cyan,
                        selectedLabelColor = oceanic.onAccent
                    )
                )
            }
        }

        if (config.isEnabled) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                StickerOutlineColor.entries.forEach { colorOption ->
                    val selected = config.color == colorOption
                    val swatchColor = Color(colorOption.argb)
                    val descRes = when (colorOption) {
                        StickerOutlineColor.WHITE -> R.string.outline_color_white
                        StickerOutlineColor.BLACK -> R.string.outline_color_black
                        StickerOutlineColor.OCEANIC_CYAN -> R.string.outline_color_cyan
                    }
                    val checkTint = if (colorOption == StickerOutlineColor.WHITE) {
                        Color(0xFF0F172A)
                    } else {
                        Color.White
                    }
                    Box(
                        modifier = Modifier
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(swatchColor)
                            .border(
                                BorderStroke(
                                    width = if (selected) 2.5.dp else 1.dp,
                                    color = if (selected) oceanic.cyan else oceanic.border
                                ),
                                shape = CircleShape
                            )
                            .clickable(enabled = enabled) {
                                onConfigChange(config.copy(color = colorOption))
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        if (selected) {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = stringResource(descRes),
                                tint = checkTint,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
