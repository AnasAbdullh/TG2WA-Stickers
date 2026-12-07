package com.tg2wa.stickers.ui.common

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.tg2wa.stickers.R
import com.tg2wa.stickers.ui.theme.oceanicColors
import com.tg2wa.stickers.update.LatestReleaseInfo

@Composable
fun UpdateAvailableDialog(
    release: LatestReleaseInfo,
    onUpdateClick: (LatestReleaseInfo) -> Unit,
    onIgnoreClick: (LatestReleaseInfo) -> Unit,
    onDismiss: () -> Unit
) {
    val oceanic = MaterialTheme.oceanicColors
    val badgeText = release.resolvedTagName.ifBlank { "v${release.resolvedVersion}" }
    val showReleaseTitle = release.title.isNotBlank() &&
        !release.title.equals(badgeText, ignoreCase = true) &&
        !release.title.equals(release.resolvedVersion, ignoreCase = true)

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = oceanic.surfaceHigh,
        title = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = stringResource(R.string.update_dialog_title),
                        modifier = Modifier.weight(1f),
                        fontWeight = FontWeight.Bold
                    )
                    Surface(
                        color = oceanic.cyan.copy(alpha = 0.16f),
                        contentColor = oceanic.cyan,
                        border = BorderStroke(1.dp, oceanic.cyan.copy(alpha = 0.45f)),
                        shape = RoundedCornerShape(50)
                    ) {
                        Text(
                            text = badgeText,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                        )
                    }
                }
                if (release.abiLabel.isNotBlank()) {
                    Surface(
                        color = oceanic.surfaceInset,
                        border = BorderStroke(1.dp, oceanic.border),
                        shape = RoundedCornerShape(50)
                    ) {
                        Text(
                            text = release.abiLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = oceanic.textMuted,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 220.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (showReleaseTitle) {
                    Text(
                        text = release.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = oceanic.textPrimary
                    )
                }
                Text(
                    text = release.changelog.ifBlank {
                        stringResource(R.string.update_no_changelog)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = oceanic.textMuted
                )
            }
        },
        confirmButton = {
            Button(onClick = { onUpdateClick(release) }) {
                Text(stringResource(R.string.update_action_update))
            }
        },
        dismissButton = {
            OutlinedButton(onClick = { onIgnoreClick(release) }) {
                Text(stringResource(R.string.update_action_ignore))
            }
        }
    )
}
