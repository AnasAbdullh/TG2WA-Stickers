package com.tg2wa.stickers.ui.home

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.FolderSpecial
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.NewReleases
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import coil3.compose.AsyncImage
import com.tg2wa.stickers.R
import com.tg2wa.stickers.SavedTelegramPackRecord
import com.tg2wa.stickers.domain.model.ConversionProgress
import com.tg2wa.stickers.domain.model.ConversionStage
import com.tg2wa.stickers.domain.splitter.PackGroupUiModel
import com.tg2wa.stickers.ui.theme.oceanicColors
import com.tg2wa.stickers.update.LatestReleaseInfo
import com.tg2wa.stickers.update.RemoteNotice
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImportTab(
    inputText: String,
    inputError: String? = null,
    activeImports: List<ConversionProgress>,
    recentPackGroups: List<PackGroupUiModel>,
    savedTelegramPacks: List<SavedTelegramPackRecord>,
    bannerUpdate: LatestReleaseInfo? = null,
    activeNotice: RemoteNotice? = null,
    onViewUpdateClick: (LatestReleaseInfo) -> Unit = {},
    onDismissUpdateBanner: (LatestReleaseInfo) -> Unit = {},
    onOpenNoticeAction: (String) -> Unit = {},
    onDismissNotice: (RemoteNotice) -> Unit = {},
    onInputChange: (String) -> Unit,
    onPasteClick: () -> Unit,
    onImportClick: () -> Unit,
    onPreviewInputClick: () -> Unit,
    onCancelImport: (String?) -> Unit,
    onCreateFromDeviceClick: () -> Unit,
    onOpenVaultClick: () -> Unit,
    onOpenSavedTelegramPack: (SavedTelegramPackRecord) -> Unit,
    onRemoveSavedTelegramPack: (String) -> Unit,
    onClearSavedTelegramPacks: () -> Unit,
    onSeeAllPacksClick: () -> Unit,
    onGroupPrimaryAction: (PackGroupUiModel) -> Unit,
    onOpenGroupDetail: (PackGroupUiModel) -> Unit,
    bottomPadding: Dp
) {
    val oceanic = MaterialTheme.oceanicColors

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(oceanic.background)
    ) {
        TopAppBar(
            title = {
                Text(
                    text = stringResource(R.string.nav_import),
                    fontSize = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1
                )
            },
            actions = {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = oceanic.surface,
                    border = BorderStroke(1.dp, oceanic.border),
                    modifier = Modifier.padding(end = 14.dp)
                ) {
                    Text(
                        text = buildAnnotatedString {
                            withStyle(SpanStyle(color = oceanic.cyan, fontWeight = FontWeight.Bold)) {
                                append("TG")
                            }
                            withStyle(SpanStyle(color = oceanic.textMuted)) {
                                append(" → ")
                            }
                            withStyle(SpanStyle(color = oceanic.mint, fontWeight = FontWeight.Bold)) {
                                append("WA")
                            }
                        },
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = oceanic.background,
                titleContentColor = oceanic.textPrimary
            )
        )

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 4.dp,
                bottom = 16.dp + bottomPadding
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "top_banners") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    AnimatedVisibility(
                        visible = bannerUpdate != null,
                        enter = fadeIn() + expandVertically(),
                        exit = fadeOut() + shrinkVertically()
                    ) {
                        bannerUpdate?.let { release ->
                            UpdateBannerCard(
                                release = release,
                                onViewClick = { onViewUpdateClick(release) },
                                onDismissClick = { onDismissUpdateBanner(release) }
                            )
                        }
                    }

                    AnimatedVisibility(
                        visible = activeNotice != null,
                        enter = fadeIn() + expandVertically(),
                        exit = fadeOut() + shrinkVertically()
                    ) {
                        activeNotice?.let { notice ->
                            RemoteNoticeBannerCard(
                                notice = notice,
                                onActionClick = { onOpenNoticeAction(notice.actionUrl) },
                                onDismissClick = { onDismissNotice(notice) }
                            )
                        }
                    }
                }
            }

            item(key = "telegram_link_card") {
                TelegramLinkCard(
                    inputText = inputText,
                    inputError = inputError,
                    activeImports = activeImports,
                    onInputChange = onInputChange,
                    onPasteClick = onPasteClick,
                    onImportClick = onImportClick,
                    onPreviewClick = onPreviewInputClick,
                    onCancelImport = onCancelImport
                )
            }

            item(key = "create_from_device_card") {
                CreateFromDeviceCard(onClick = onCreateFromDeviceClick)
            }

            item(key = "whatsapp_vault_card") {
                WhatsAppVaultEntryCard(onClick = onOpenVaultClick)
            }

            if (savedTelegramPacks.isNotEmpty()) {
                item(key = "saved_tg_packs_header") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.History,
                                contentDescription = null,
                                tint = oceanic.cyan,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = stringResource(R.string.saved_tg_packs_header),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = oceanic.textPrimary
                            )
                        }
                        TextButton(
                            onClick = onClearSavedTelegramPacks,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.saved_tg_packs_clear),
                                color = oceanic.textMuted,
                                style = MaterialTheme.typography.labelLarge
                            )
                        }
                    }
                }

                items(savedTelegramPacks.take(6), key = { "saved_tg_${it.name}" }) { saved ->
                    SavedTelegramPackRow(
                        record = saved,
                        onOpenClick = { onOpenSavedTelegramPack(saved) },
                        onDeleteClick = { onRemoveSavedTelegramPack(saved.name) }
                    )
                }
            }

            if (recentPackGroups.isNotEmpty()) {
                item(key = "recent_packs_header") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = stringResource(R.string.recent_packs_header),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = oceanic.textPrimary
                        )
                        TextButton(
                            onClick = onSeeAllPacksClick,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.action_see_all),
                                color = oceanic.cyan,
                                style = MaterialTheme.typography.labelLarge
                            )
                        }
                    }
                }

                items(recentPackGroups.take(3), key = { it.groupKey }) { group ->
                    RecentPackRow(
                        group = group,
                        onRowClick = { onOpenGroupDetail(group) },
                        onActionClick = { onGroupPrimaryAction(group) }
                    )
                }
            } else {
                item(key = "import_empty_hint") {
                    OceanicCard {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.empty_state_title),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = oceanic.textPrimary
                            )
                            Text(
                                text = stringResource(R.string.empty_state_subtitle),
                                style = MaterialTheme.typography.bodySmall,
                                color = oceanic.textMuted
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun UpdateBannerCard(
    release: LatestReleaseInfo,
    onViewClick: () -> Unit,
    onDismissClick: () -> Unit
) {
    val oceanic = MaterialTheme.oceanicColors
    val versionLabel = release.resolvedVersion.ifBlank { release.resolvedTagName }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = oceanic.cyan.copy(alpha = 0.13f),
        border = BorderStroke(1.dp, oceanic.cyan.copy(alpha = 0.45f)),
        onClick = onViewClick,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, top = 8.dp, bottom = 8.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = Icons.Default.NewReleases,
                contentDescription = null,
                tint = oceanic.cyan,
                modifier = Modifier.size(20.dp)
            )
            Text(
                text = stringResource(R.string.banner_update_available, versionLabel),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color = oceanic.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            TextButton(
                onClick = onViewClick,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text(
                    text = stringResource(R.string.banner_action_view),
                    color = oceanic.cyan,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    softWrap = false
                )
            }
            IconButton(
                onClick = onDismissClick,
                modifier = Modifier.size(28.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = stringResource(R.string.banner_dismiss_desc),
                    tint = oceanic.textMuted,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

@Composable
private fun RemoteNoticeBannerCard(
    notice: RemoteNotice,
    onActionClick: () -> Unit,
    onDismissClick: () -> Unit
) {
    val oceanic = MaterialTheme.oceanicColors
    val lang = Locale.getDefault().language
    val title = notice.localizedTitle(lang)
    val body = notice.localizedBody(lang)
    val hasAction = notice.actionUrl.startsWith("https://", ignoreCase = true) ||
        notice.actionUrl.startsWith("http://", ignoreCase = true)

    val (accentColor, iconVector) = when (notice.type.lowercase(Locale.ROOT)) {
        "warning" -> Color(0xFFF59E0B) to Icons.Default.WarningAmber
        "success", "mint" -> oceanic.mint to Icons.Default.Info
        else -> oceanic.cyan to Icons.Default.Info
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = accentColor.copy(alpha = 0.13f),
        border = BorderStroke(1.dp, accentColor.copy(alpha = 0.45f)),
        onClick = { if (hasAction) onActionClick() },
        enabled = hasAction,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, top = 10.dp, bottom = 10.dp, end = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = iconVector,
                contentDescription = null,
                tint = accentColor,
                modifier = Modifier.size(20.dp)
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                if (title.isNotBlank()) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = oceanic.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (body.isNotBlank()) {
                    Text(
                        text = body,
                        style = MaterialTheme.typography.bodySmall,
                        color = oceanic.textMuted,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            if (hasAction) {
                TextButton(
                    onClick = onActionClick,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(
                        text = stringResource(R.string.banner_action_open),
                        color = accentColor,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
            IconButton(
                onClick = onDismissClick,
                modifier = Modifier.size(28.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = stringResource(R.string.banner_dismiss_desc),
                    tint = oceanic.textMuted,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

@Composable
private fun TelegramLinkCard(
    inputText: String,
    inputError: String?,
    activeImports: List<ConversionProgress>,
    onInputChange: (String) -> Unit,
    onPasteClick: () -> Unit,
    onImportClick: () -> Unit,
    onPreviewClick: () -> Unit,
    onCancelImport: (String?) -> Unit
) {
    val oceanic = MaterialTheme.oceanicColors

    OceanicCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(R.string.telegram_link_card_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = oceanic.textPrimary
            )

            OutlinedTextField(
                value = inputText,
                onValueChange = onInputChange,
                label = { Text(stringResource(R.string.telegram_url_label)) },
                placeholder = {
                    Text(
                        text = stringResource(R.string.telegram_url_placeholder),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                isError = !inputError.isNullOrBlank(),
                supportingText = inputError?.let { errorText ->
                    {
                        Text(
                            text = errorText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error
                        )
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = oceanic.surfaceInset,
                    unfocusedContainerColor = oceanic.surfaceInset,
                    errorContainerColor = oceanic.surfaceInset,
                    focusedBorderColor = oceanic.cyan,
                    unfocusedBorderColor = oceanic.border,
                    errorBorderColor = MaterialTheme.colorScheme.error,
                    focusedLabelColor = oceanic.cyan,
                    unfocusedLabelColor = oceanic.textMuted,
                    errorLabelColor = MaterialTheme.colorScheme.error
                ),
                trailingIcon = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (inputText.isNotEmpty()) {
                            IconButton(onClick = { onInputChange("") }) {
                                Icon(
                                    imageVector = Icons.Default.Clear,
                                    contentDescription = stringResource(R.string.action_clear),
                                    tint = oceanic.textMuted,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                        IconButton(onClick = onPasteClick) {
                            Icon(
                                imageVector = Icons.Default.ContentPaste,
                                contentDescription = stringResource(R.string.action_paste),
                                tint = oceanic.cyan,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { onImportClick() }),
                modifier = Modifier.fillMaxWidth()
            )

            val gradientBrush = Brush.horizontalGradient(listOf(oceanic.cyan, oceanic.mint))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = onImportClick,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color.Transparent,
                        contentColor = oceanic.onAccent
                    ),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                    shape = RoundedCornerShape(50),
                    modifier = Modifier
                        .weight(1f)
                        .height(46.dp)
                        .clip(RoundedCornerShape(50))
                        .background(gradientBrush)
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = null,
                        modifier = Modifier.size(17.dp)
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = stringResource(R.string.import_from_telegram_button),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                OutlinedButton(
                    onClick = onPreviewClick,
                    shape = RoundedCornerShape(50),
                    border = BorderStroke(1.dp, oceanic.cyan),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                    modifier = Modifier.height(46.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Visibility,
                        contentDescription = stringResource(R.string.action_preview_pack),
                        tint = oceanic.cyan,
                        modifier = Modifier.size(17.dp)
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = stringResource(R.string.action_preview_pack),
                        style = MaterialTheme.typography.labelLarge,
                        color = oceanic.cyan,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }

            if (activeImports.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (activeImports.size > 1) {
                        Text(
                            text = stringResource(R.string.active_imports_count, activeImports.size),
                            style = MaterialTheme.typography.labelMedium,
                            color = oceanic.cyan,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    activeImports.forEach { item ->
                        androidx.compose.runtime.key(item.workId ?: item.packName) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = oceanic.surfaceInset,
                                border = BorderStroke(1.dp, oceanic.border),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            val headerLabel = item.packTitle.ifBlank { item.packName }
                                            if (headerLabel.isNotBlank()) {
                                                Text(
                                                    text = headerLabel,
                                                    style = MaterialTheme.typography.labelMedium,
                                                    fontWeight = FontWeight.SemiBold,
                                                    color = oceanic.cyan,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                            Text(
                                                text = item.message.ifBlank {
                                                    stringResource(R.string.progress_preparing)
                                                },
                                                style = MaterialTheme.typography.bodySmall,
                                                color = oceanic.textPrimary,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        IconButton(
                                            onClick = { onCancelImport(item.workId) },
                                            modifier = Modifier.size(24.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Close,
                                                contentDescription = stringResource(R.string.action_cancel),
                                                tint = oceanic.textMuted,
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    }
                                    if (item.total > 0 &&
                                        (item.stage == ConversionStage.DOWNLOADING ||
                                            item.stage == ConversionStage.CONVERTING)
                                    ) {
                                        val ratio = (item.current.toFloat() / item.total)
                                            .coerceIn(0f, 1f)
                                        LinearProgressIndicator(
                                            progress = { ratio },
                                            color = oceanic.cyan,
                                            trackColor = oceanic.border,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(5.dp)
                                                .clip(RoundedCornerShape(50))
                                        )
                                    } else {
                                        LinearProgressIndicator(
                                            color = oceanic.cyan,
                                            trackColor = oceanic.border,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(5.dp)
                                                .clip(RoundedCornerShape(50))
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CreateFromDeviceCard(onClick: () -> Unit) {
    val oceanic = MaterialTheme.oceanicColors

    OceanicCard(onClick = onClick) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = oceanic.surfaceInset,
                border = BorderStroke(1.dp, oceanic.border),
                modifier = Modifier.size(44.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Default.PhotoLibrary,
                        contentDescription = null,
                        tint = oceanic.cyan,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = stringResource(R.string.create_from_device_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = oceanic.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    MediaTagPill(stringResource(R.string.tag_photos))
                    MediaTagPill(stringResource(R.string.tag_gif))
                    MediaTagPill(stringResource(R.string.tag_video))
                }
            }

            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = oceanic.textMuted,
                modifier = Modifier.size(22.dp)
            )
        }
    }
}

@Composable
private fun MediaTagPill(label: String) {
    val oceanic = MaterialTheme.oceanicColors
    Surface(
        shape = RoundedCornerShape(50),
        color = oceanic.surfaceInset,
        border = BorderStroke(1.dp, oceanic.border)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = oceanic.textMuted,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
        )
    }
}

@Composable
private fun WhatsAppVaultEntryCard(onClick: () -> Unit) {
    val oceanic = MaterialTheme.oceanicColors

    OceanicCard(onClick = onClick) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = oceanic.surfaceInset,
                border = BorderStroke(1.dp, oceanic.border),
                modifier = Modifier.size(44.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Default.FolderSpecial,
                        contentDescription = null,
                        tint = oceanic.mint,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = stringResource(R.string.whatsapp_vault_card_title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = oceanic.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Surface(
                    shape = RoundedCornerShape(50),
                    color = oceanic.mint.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, oceanic.mint.copy(alpha = 0.4f))
                ) {
                    Text(
                        text = stringResource(R.string.whatsapp_vault_badge),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = oceanic.mint,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                }
                Text(
                    text = stringResource(R.string.whatsapp_vault_card_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = oceanic.textMuted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = oceanic.textMuted,
                modifier = Modifier.size(22.dp)
            )
        }
    }
}

@Composable
private fun SavedTelegramPackRow(
    record: SavedTelegramPackRecord,
    onOpenClick: () -> Unit,
    onDeleteClick: () -> Unit
) {
    val oceanic = MaterialTheme.oceanicColors
    val dateText = DateFormat.getDateInstance(DateFormat.SHORT).format(Date(record.savedAt))

    OceanicCard(onClick = onOpenClick) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = record.title.ifBlank { record.name },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = oceanic.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${stringResource(R.string.saved_tg_pack_meta, record.stickerCount, record.name)} • $dateText",
                    style = MaterialTheme.typography.bodySmall,
                    color = oceanic.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            IconButton(
                onClick = onDeleteClick,
                modifier = Modifier.size(32.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.DeleteOutline,
                    contentDescription = stringResource(R.string.saved_tg_pack_remove_desc),
                    tint = oceanic.textMuted,
                    modifier = Modifier.size(18.dp)
                )
            }

            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = oceanic.cyan,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun RecentPackRow(
    group: PackGroupUiModel,
    onRowClick: () -> Unit,
    onActionClick: () -> Unit
) {
    val oceanic = MaterialTheme.oceanicColors

    OceanicCard(onClick = onRowClick) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(46.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(oceanic.surfaceInset),
                contentAlignment = Alignment.Center
            ) {
                AsyncImage(
                    model = File(group.primaryPart.trayImagePath),
                    contentDescription = group.baseTitle,
                    modifier = Modifier.size(38.dp),
                    contentScale = ContentScale.Fit
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = group.baseTitle,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = oceanic.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val statusText = when {
                    group.allAdded -> stringResource(
                        R.string.pack_card_meta_added,
                        group.totalSelectedStickers
                    )
                    group.isMultiPart && group.addedCount > 0 -> stringResource(
                        R.string.pack_group_progress_added,
                        group.addedCount,
                        group.parts.size
                    )
                    else -> stringResource(R.string.stickers_count_only, group.totalSelectedStickers)
                }
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (group.allAdded) oceanic.mint else oceanic.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            PackActionPill(
                actionMode = group.actionMode,
                isMultiPartPartial = group.isMultiPart && !group.allAdded && group.addedCount > 0,
                nextPartNumber = (group.addedCount + 1).coerceAtMost(group.parts.size),
                totalParts = group.parts.size,
                onClick = onActionClick
            )
        }
    }
}
