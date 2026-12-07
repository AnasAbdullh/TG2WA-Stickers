package com.tg2wa.stickers.ui.common

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GifBox
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.tg2wa.stickers.R
import com.tg2wa.stickers.domain.export.MediaExportFormat
import com.tg2wa.stickers.domain.export.StickerOutlineConfig
import com.tg2wa.stickers.ui.theme.oceanicColors
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MediaExportSheet(
    visible: Boolean,
    selectedCount: Int,
    hasAnimatedSelection: Boolean,
    isExporting: Boolean,
    exportCurrent: Int,
    exportTotal: Int,
    previewFile: File? = null,
    onSelectFormat: (MediaExportFormat, StickerOutlineConfig) -> Unit,
    onPermissionDenied: () -> Unit,
    onDismiss: () -> Unit
) {
    if (!visible) return

    val context = LocalContext.current
    val oceanic = MaterialTheme.oceanicColors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var pendingFormat by rememberSaveable { mutableStateOf<MediaExportFormat?>(null) }
    var outlineConfig by remember { mutableStateOf(StickerOutlineConfig()) }

    val legacyWritePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        val fmt = pendingFormat
        pendingFormat = null
        if (granted && fmt != null) {
            onSelectFormat(fmt, outlineConfig)
        } else if (!granted) {
            onPermissionDenied()
        }
    }

    fun triggerFormat(format: MediaExportFormat) {
        if (needsLegacyWritePermission(context)) {
            pendingFormat = format
            legacyWritePermissionLauncher.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
        } else {
            onSelectFormat(format, outlineConfig)
        }
    }

    ModalBottomSheet(
        onDismissRequest = { if (!isExporting) onDismiss() },
        sheetState = sheetState,
        containerColor = oceanic.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = stringResource(R.string.export_sheet_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = oceanic.textPrimary
            )
            Text(
                text = pluralStringResource(
                    R.plurals.export_sheet_subtitle_plural,
                    selectedCount,
                    selectedCount
                ),
                style = MaterialTheme.typography.bodySmall,
                color = oceanic.textMuted
            )

            if (previewFile != null && !isExporting) {
                CheckerboardBackground(
                    modifier = Modifier
                        .size(88.dp)
                        .align(Alignment.CenterHorizontally)
                        .clip(RoundedCornerShape(14.dp))
                        .padding(0.dp)
                ) {
                    AsyncImage(
                        model = ImageRequest.Builder(context)
                            .data(previewFile)
                            .size(256)
                            .build(),
                        contentDescription = null,
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(8.dp),
                        contentScale = ContentScale.Fit
                    )
                }
            }

            if (!isExporting && !hasAnimatedSelection) {
                StickerOutlineSelector(
                    config = outlineConfig,
                    onConfigChange = { outlineConfig = it }
                )
            }

            if (isExporting) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = stringResource(
                            R.string.export_in_progress,
                            exportCurrent,
                            exportTotal.coerceAtLeast(1)
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = oceanic.cyan,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (exportTotal > 0) {
                        LinearProgressIndicator(
                            progress = { (exportCurrent.toFloat() / exportTotal).coerceIn(0f, 1f) },
                            color = oceanic.cyan,
                            trackColor = oceanic.border,
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        LinearProgressIndicator(
                            color = oceanic.cyan,
                            trackColor = oceanic.border,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            } else {
                FormatOptionCard(
                    icon = Icons.Default.Image,
                    title = stringResource(R.string.export_format_png_title),
                    subtitle = stringResource(R.string.export_format_png_desc),
                    destination = stringResource(R.string.export_dest_pictures),
                    onClick = { triggerFormat(MediaExportFormat.PNG) }
                )

                if (hasAnimatedSelection) {
                    FormatOptionCard(
                        icon = Icons.Default.GifBox,
                        title = stringResource(R.string.export_format_gif_title),
                        subtitle = stringResource(R.string.export_format_gif_desc),
                        destination = stringResource(R.string.export_dest_pictures),
                        onClick = { triggerFormat(MediaExportFormat.GIF) }
                    )
                    FormatOptionCard(
                        icon = Icons.Default.VideoFile,
                        title = stringResource(R.string.export_format_mp4_title),
                        subtitle = stringResource(R.string.export_format_mp4_desc),
                        destination = stringResource(R.string.export_dest_movies),
                        onClick = { triggerFormat(MediaExportFormat.MP4) }
                    )
                }
            }

            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun FormatOptionCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    destination: String,
    onClick: () -> Unit
) {
    val oceanic = MaterialTheme.oceanicColors
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = oceanic.surfaceInset,
        border = BorderStroke(1.dp, oceanic.border),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = oceanic.cyan,
                modifier = Modifier.size(26.dp)
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = oceanic.textPrimary
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = oceanic.textMuted
                )
                Text(
                    text = destination,
                    style = MaterialTheme.typography.labelSmall,
                    color = oceanic.cyan.copy(alpha = 0.85f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

internal fun needsLegacyWritePermission(
    context: Context,
    sdkInt: Int = Build.VERSION.SDK_INT
): Boolean {
    if (sdkInt >= Build.VERSION_CODES.Q) return false
    return ContextCompat.checkSelfPermission(
        context,
        Manifest.permission.WRITE_EXTERNAL_STORAGE
    ) != PackageManager.PERMISSION_GRANTED
}
