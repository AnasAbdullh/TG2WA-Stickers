package com.tg2wa.stickers.ui.home

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import com.tg2wa.stickers.BuildConfig
import com.tg2wa.stickers.R
import com.tg2wa.stickers.ui.theme.OceanicBackground
import com.tg2wa.stickers.ui.theme.OceanicBorder
import com.tg2wa.stickers.ui.theme.OceanicCyan
import com.tg2wa.stickers.ui.theme.OceanicError
import com.tg2wa.stickers.ui.theme.OceanicMint
import com.tg2wa.stickers.ui.theme.OceanicSurface
import com.tg2wa.stickers.ui.theme.OceanicSurfaceInset
import com.tg2wa.stickers.ui.theme.OceanicTextMuted
import com.tg2wa.stickers.ui.theme.OceanicTextPrimary
import com.tg2wa.stickers.update.LatestReleaseInfo

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsTab(
    inlineUpdateState: InlineUpdateState,
    autoCrashReportingEnabled: Boolean,
    hasPacksToExport: Boolean,
    isBackupBusy: Boolean,
    onCheckForUpdates: () -> Unit,
    onOpenAvailableUpdate: (LatestReleaseInfo) -> Unit,
    onExportBackupClick: () -> Unit,
    onRestoreBackupClick: () -> Unit,
    onAutoCrashReportingChange: (Boolean) -> Unit,
    onReportIssueClick: () -> Unit,
    onOpenAdvancedSettings: () -> Unit,
    bottomPadding: Dp
) {
    val context = LocalContext.current
    val appIconBitmap = remember(context.packageName) {
        runCatching {
            context.packageManager.getApplicationIcon(context.packageName)
                .toBitmap(width = 128, height = 128)
                .asImageBitmap()
        }.getOrNull()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(OceanicBackground)
    ) {
        TopAppBar(
            title = {
                Text(
                    text = stringResource(R.string.nav_settings),
                    fontSize = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
            },
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = OceanicBackground,
                titleContentColor = OceanicTextPrimary
            )
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 4.dp,
                bottom = 20.dp + bottomPadding
            ),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item(key = "section_version") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SectionLabel(stringResource(R.string.settings_section_version))
                    OceanicCard {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            if (appIconBitmap != null) {
                                Image(
                                    bitmap = appIconBitmap,
                                    contentDescription = stringResource(R.string.app_name),
                                    modifier = Modifier
                                        .size(44.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                )
                            } else {
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = OceanicSurfaceInset,
                                    modifier = Modifier.size(44.dp)
                                ) {}
                            }

                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = stringResource(
                                        R.string.settings_version_title,
                                        BuildConfig.VERSION_NAME
                                    ),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = OceanicTextPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                InlineUpdateStatusBadge(
                                    state = inlineUpdateState,
                                    onUpdateClick = onOpenAvailableUpdate
                                )
                            }

                            val isChecking = inlineUpdateState is InlineUpdateState.Checking
                            OutlinedButton(
                                onClick = onCheckForUpdates,
                                enabled = !isChecking,
                                shape = RoundedCornerShape(50),
                                border = BorderStroke(1.dp, OceanicBorder),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                                modifier = Modifier.height(34.dp)
                            ) {
                                if (isChecking) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(14.dp),
                                        strokeWidth = 2.dp,
                                        color = OceanicCyan
                                    )
                                } else {
                                    Text(
                                        text = stringResource(R.string.action_check_short),
                                        style = MaterialTheme.typography.labelLarge,
                                        color = OceanicTextPrimary
                                    )
                                }
                            }
                        }
                    }
                }
            }

            item(key = "section_backup") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SectionLabel(stringResource(R.string.settings_section_backup))
                    OceanicCard {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            if (isBackupBusy) {
                                LinearProgressIndicator(
                                    color = OceanicCyan,
                                    trackColor = OceanicBorder,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                            SettingsRow(
                                icon = {
                                    Icon(
                                        imageVector = Icons.Default.Upload,
                                        contentDescription = null,
                                        tint = OceanicCyan,
                                        modifier = Modifier.size(20.dp)
                                    )
                                },
                                title = stringResource(R.string.backup_export_row_title),
                                enabled = hasPacksToExport && !isBackupBusy,
                                onClick = onExportBackupClick,
                                trailing = {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                        contentDescription = null,
                                        tint = OceanicTextMuted,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            )
                            HorizontalDivider(color = OceanicBorder, thickness = 1.dp)
                            SettingsRow(
                                icon = {
                                    Icon(
                                        imageVector = Icons.Default.Download,
                                        contentDescription = null,
                                        tint = OceanicCyan,
                                        modifier = Modifier.size(20.dp)
                                    )
                                },
                                title = stringResource(R.string.backup_restore_row_title),
                                enabled = !isBackupBusy,
                                onClick = onRestoreBackupClick,
                                trailing = {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                        contentDescription = null,
                                        tint = OceanicTextMuted,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            )
                        }
                    }
                }
            }

            item(key = "section_diagnostics") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SectionLabel(stringResource(R.string.settings_section_diagnostics))
                    OceanicCard {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            SettingsRow(
                                icon = {
                                    Icon(
                                        imageVector = Icons.Default.Security,
                                        contentDescription = null,
                                        tint = OceanicCyan,
                                        modifier = Modifier.size(20.dp)
                                    )
                                },
                                title = stringResource(R.string.auto_crash_reports_title),
                                onClick = { onAutoCrashReportingChange(!autoCrashReportingEnabled) },
                                trailing = {
                                    Switch(
                                        checked = autoCrashReportingEnabled,
                                        onCheckedChange = onAutoCrashReportingChange
                                    )
                                }
                            )
                            HorizontalDivider(color = OceanicBorder, thickness = 1.dp)
                            SettingsRow(
                                icon = {
                                    Icon(
                                        imageVector = Icons.Default.BugReport,
                                        contentDescription = null,
                                        tint = OceanicCyan,
                                        modifier = Modifier.size(20.dp)
                                    )
                                },
                                title = stringResource(R.string.report_issue_button),
                                onClick = onReportIssueClick,
                                trailing = {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                        contentDescription = null,
                                        tint = OceanicTextMuted,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            )
                            HorizontalDivider(color = OceanicBorder, thickness = 1.dp)
                            SettingsRow(
                                icon = {
                                    Icon(
                                        imageVector = Icons.Default.Tune,
                                        contentDescription = null,
                                        tint = OceanicCyan,
                                        modifier = Modifier.size(20.dp)
                                    )
                                },
                                title = stringResource(R.string.settings_advanced_title),
                                subtitle = stringResource(R.string.settings_advanced_subtitle),
                                onClick = onOpenAdvancedSettings,
                                trailing = {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                        contentDescription = null,
                                        tint = OceanicTextMuted,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            )
                        }
                    }
                }
            }

            item(key = "section_about") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    SectionLabel(stringResource(R.string.settings_section_about))
                    OceanicCard {
                        Column(modifier = Modifier.fillMaxWidth()) {
                            SettingsRow(
                                icon = {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_telegram),
                                        contentDescription = null,
                                        tint = OceanicCyan,
                                        modifier = Modifier.size(20.dp)
                                    )
                                },
                                title = stringResource(R.string.telegram_bot_card_title),
                                subtitle = stringResource(R.string.telegram_bot_row_subtitle),
                                onClick = {
                                    runCatching {
                                        context.startActivity(
                                            Intent(
                                                Intent.ACTION_VIEW,
                                                Uri.parse("https://t.me/AnasStickerBridgeBot")
                                            )
                                        )
                                    }
                                },
                                trailing = {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                        contentDescription = null,
                                        tint = OceanicTextMuted,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            )
                            HorizontalDivider(color = OceanicBorder, thickness = 1.dp)
                            SettingsRow(
                                icon = {
                                    Icon(
                                        painter = painterResource(R.drawable.ic_github),
                                        contentDescription = null,
                                        tint = OceanicTextPrimary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                },
                                title = stringResource(R.string.developer_attribution),
                                subtitle = stringResource(R.string.github_open_source_subtitle),
                                onClick = {
                                    runCatching {
                                        context.startActivity(
                                            Intent(
                                                Intent.ACTION_VIEW,
                                                Uri.parse("https://github.com/AnasAbdullh/TG2WA-Stickers")
                                            )
                                        )
                                    }
                                },
                                trailing = {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                        contentDescription = null,
                                        tint = OceanicTextMuted,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelSmall,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.8.sp,
        color = OceanicTextMuted,
        modifier = Modifier.padding(horizontal = 4.dp)
    )
}

@Composable
private fun InlineUpdateStatusBadge(
    state: InlineUpdateState,
    onUpdateClick: (LatestReleaseInfo) -> Unit
) {
    when (state) {
        InlineUpdateState.Idle -> {
            Text(
                text = stringResource(R.string.update_idle_hint),
                style = MaterialTheme.typography.bodySmall,
                color = OceanicTextMuted
            )
        }
        InlineUpdateState.Checking -> {
            Text(
                text = stringResource(R.string.update_checking),
                style = MaterialTheme.typography.bodySmall,
                color = OceanicCyan
            )
        }
        is InlineUpdateState.UpToDate -> {
            Surface(
                shape = RoundedCornerShape(50),
                color = OceanicMint.copy(alpha = 0.16f)
            ) {
                Text(
                    text = stringResource(R.string.update_inline_up_to_date),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = OceanicMint,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                )
            }
        }
        is InlineUpdateState.UpdateAvailable -> {
            Surface(
                onClick = { onUpdateClick(state.release) },
                shape = RoundedCornerShape(50),
                color = OceanicCyan.copy(alpha = 0.18f),
                border = BorderStroke(1.dp, OceanicCyan.copy(alpha = 0.5f))
            ) {
                Text(
                    text = stringResource(
                        R.string.update_inline_available,
                        state.release.resolvedVersion
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = OceanicCyan,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                )
            }
        }
        InlineUpdateState.Error -> {
            Text(
                text = stringResource(R.string.update_inline_error),
                style = MaterialTheme.typography.bodySmall,
                color = OceanicError
            )
        }
    }
}

@Composable
private fun SettingsRow(
    icon: @Composable () -> Unit,
    title: String,
    subtitle: String? = null,
    enabled: Boolean = true,
    onClick: () -> Unit,
    trailing: @Composable () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier.size(28.dp),
            contentAlignment = Alignment.Center
        ) {
            icon()
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = if (enabled) OceanicTextPrimary else OceanicTextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = OceanicTextMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        trailing()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ReportIssueDialog(
    isSending: Boolean,
    onSubmit: (note: String, category: IssueCategory?, onFailed: (String?) -> Unit) -> Unit,
    onDismiss: () -> Unit
) {
    var issueNote by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf<IssueCategory?>(null) }
    var inlineError by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = {
            if (!isSending) onDismiss()
        },
        containerColor = OceanicSurface,
        title = {
            Text(text = stringResource(R.string.report_issue_dialog_title))
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = stringResource(R.string.report_issue_dialog_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = OceanicTextMuted
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    IssueCategory.entries.forEach { cat ->
                        val labelRes = when (cat) {
                            IssueCategory.CONVERSION -> R.string.issue_category_conversion
                            IssueCategory.WHATSAPP_ADD -> R.string.issue_category_whatsapp
                            IssueCategory.UI_DISPLAY -> R.string.issue_category_ui
                            IssueCategory.SUGGESTION -> R.string.issue_category_suggestion
                        }
                        val isSelected = selectedCategory == cat
                        FilterChip(
                            selected = isSelected,
                            onClick = {
                                if (!isSending) {
                                    selectedCategory = if (isSelected) null else cat
                                }
                            },
                            label = { Text(stringResource(labelRes)) },
                            shape = RoundedCornerShape(50),
                            colors = FilterChipDefaults.filterChipColors(
                                containerColor = OceanicSurfaceInset,
                                labelColor = OceanicTextMuted,
                                selectedContainerColor = OceanicCyan,
                                selectedLabelColor = Color(0xFF042230)
                            )
                        )
                    }
                }

                OutlinedTextField(
                    value = issueNote,
                    onValueChange = {
                        issueNote = it.take(1000)
                        if (inlineError != null) inlineError = null
                    },
                    label = { Text(stringResource(R.string.report_issue_input_label)) },
                    placeholder = { Text(stringResource(R.string.report_issue_input_placeholder)) },
                    minLines = 3,
                    maxLines = 6,
                    enabled = !isSending,
                    modifier = Modifier.fillMaxWidth()
                )
                inlineError?.let { msg ->
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = OceanicError
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    inlineError = null
                    onSubmit(issueNote, selectedCategory) { err ->
                        inlineError = err
                    }
                },
                enabled = issueNote.isNotBlank() && !isSending
            ) {
                if (isSending) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.report_issue_sending))
                } else {
                    Text(stringResource(R.string.report_issue_send))
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isSending
            ) {
                Text(stringResource(R.string.action_cancel))
            }
        }
    )
}
