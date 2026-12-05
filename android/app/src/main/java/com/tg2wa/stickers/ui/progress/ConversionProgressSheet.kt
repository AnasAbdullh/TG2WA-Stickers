package com.tg2wa.stickers.ui.progress

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.tg2wa.stickers.R
import com.tg2wa.stickers.domain.model.ConversionProgress
import com.tg2wa.stickers.domain.model.ConversionStage

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ConversionProgressSheet(
    progress: ConversionProgress,
    onCancel: () -> Unit,
    onDismiss: () -> Unit,
    onViewPack: (String) -> Unit
) {
    if (progress.stage == ConversionStage.IDLE) return

    val isRunning = progress.stage in setOf(
        ConversionStage.FETCHING_METADATA,
        ConversionStage.DOWNLOADING,
        ConversionStage.CONVERTING,
        ConversionStage.VALIDATING
    )
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = {
            if (!isRunning) onDismiss()
        },
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                when (progress.stage) {
                    ConversionStage.COMPLETED -> Icon(
                        imageVector = Icons.Default.CheckCircle,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(28.dp)
                    )
                    ConversionStage.FAILED -> Icon(
                        imageVector = Icons.Default.ErrorOutline,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(28.dp)
                    )
                    else -> Unit
                }

                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = when (progress.stage) {
                            ConversionStage.COMPLETED -> stringResource(R.string.progress_title_complete)
                            ConversionStage.FAILED -> stringResource(R.string.progress_title_failed)
                            ConversionStage.CANCELLED -> stringResource(R.string.progress_title_cancelled)
                            else -> stringResource(R.string.progress_title_running)
                        },
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    if (progress.packTitle.isNotBlank()) {
                        Text(
                            text = progress.packTitle,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            if (isRunning) {
                if (progress.total > 0) {
                    LinearProgressIndicator(
                        progress = { progress.fraction },
                        modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }

            val statusText = when (progress.stage) {
                ConversionStage.FAILED -> progress.errorMessage ?: stringResource(R.string.progress_unexpected_error)
                ConversionStage.COMPLETED -> {
                    val count = progress.createdPackIdentifiers.size
                    if (count > 1) {
                        stringResource(R.string.progress_split_summary, count)
                    } else {
                        stringResource(R.string.progress_ready_summary)
                    }
                }
                else -> progress.message.ifBlank { stringResource(R.string.progress_preparing) }
            }

            Text(
                text = statusText,
                style = MaterialTheme.typography.bodyMedium,
                color = if (progress.stage == ConversionStage.FAILED) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.onSurface
                }
            )

            if (!progress.warningMessage.isNullOrBlank()) {
                Text(
                    text = progress.warningMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary
                )
            }

            Spacer(modifier = Modifier.height(4.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (isRunning) {
                    OutlinedButton(onClick = onCancel) {
                        Text(stringResource(R.string.action_cancel))
                    }
                } else {
                    OutlinedButton(onClick = onDismiss) {
                        Text(stringResource(R.string.action_close))
                    }
                    val firstId = progress.createdPackIdentifiers.firstOrNull()
                    if (progress.stage == ConversionStage.COMPLETED && firstId != null) {
                        Spacer(modifier = Modifier.size(12.dp))
                        Button(onClick = { onViewPack(firstId) }) {
                            Text(stringResource(R.string.action_preview_export))
                        }
                    }
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}
