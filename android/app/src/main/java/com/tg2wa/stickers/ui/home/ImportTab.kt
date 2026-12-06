package com.tg2wa.stickers.ui.home

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.tg2wa.stickers.R
import com.tg2wa.stickers.domain.model.ConversionProgress
import com.tg2wa.stickers.domain.model.ConversionStage
import com.tg2wa.stickers.domain.model.PackActionMode
import com.tg2wa.stickers.domain.splitter.PackGroupUiModel
import com.tg2wa.stickers.ui.theme.OceanicBackground
import com.tg2wa.stickers.ui.theme.OceanicBorder
import com.tg2wa.stickers.ui.theme.OceanicCyan
import com.tg2wa.stickers.ui.theme.OceanicMint
import com.tg2wa.stickers.ui.theme.OceanicSurface
import com.tg2wa.stickers.ui.theme.OceanicSurfaceInset
import com.tg2wa.stickers.ui.theme.OceanicTextMuted
import com.tg2wa.stickers.ui.theme.OceanicTextPrimary
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImportTab(
    inputText: String,
    conversionProgress: ConversionProgress,
    recentPackGroups: List<PackGroupUiModel>,
    onInputChange: (String) -> Unit,
    onPasteClick: () -> Unit,
    onImportClick: () -> Unit,
    onCancelConversion: () -> Unit,
    onCreateFromDeviceClick: () -> Unit,
    onSeeAllPacksClick: () -> Unit,
    onGroupPrimaryAction: (PackGroupUiModel) -> Unit,
    onOpenGroupDetail: (PackGroupUiModel) -> Unit,
    bottomPadding: androidx.compose.ui.unit.Dp
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(OceanicBackground)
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
                    color = OceanicSurface,
                    border = BorderStroke(1.dp, OceanicBorder),
                    modifier = Modifier.padding(end = 14.dp)
                ) {
                    Text(
                        text = buildAnnotatedString {
                            withStyle(SpanStyle(color = OceanicCyan, fontWeight = FontWeight.Bold)) {
                                append("TG")
                            }
                            withStyle(SpanStyle(color = OceanicTextMuted)) {
                                append(" → ")
                            }
                            withStyle(SpanStyle(color = OceanicMint, fontWeight = FontWeight.Bold)) {
                                append("WA")
                            }
                        },
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                }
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
                bottom = 16.dp + bottomPadding
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "telegram_link_card") {
                TelegramLinkCard(
                    inputText = inputText,
                    conversionProgress = conversionProgress,
                    onInputChange = onInputChange,
                    onPasteClick = onPasteClick,
                    onImportClick = onImportClick,
                    onCancelConversion = onCancelConversion
                )
            }

            item(key = "create_from_device_card") {
                CreateFromDeviceCard(onClick = onCreateFromDeviceClick)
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
                            color = OceanicTextPrimary
                        )
                        TextButton(
                            onClick = onSeeAllPacksClick,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.action_see_all),
                                color = OceanicCyan,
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
                                color = OceanicTextPrimary
                            )
                            Text(
                                text = stringResource(R.string.empty_state_subtitle),
                                style = MaterialTheme.typography.bodySmall,
                                color = OceanicTextMuted
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TelegramLinkCard(
    inputText: String,
    conversionProgress: ConversionProgress,
    onInputChange: (String) -> Unit,
    onPasteClick: () -> Unit,
    onImportClick: () -> Unit,
    onCancelConversion: () -> Unit
) {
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
                color = OceanicTextPrimary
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
                singleLine = true,
                shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = OceanicSurfaceInset,
                    unfocusedContainerColor = OceanicSurfaceInset,
                    focusedBorderColor = OceanicCyan,
                    unfocusedBorderColor = OceanicBorder,
                    focusedLabelColor = OceanicCyan,
                    unfocusedLabelColor = OceanicTextMuted
                ),
                trailingIcon = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (inputText.isNotEmpty()) {
                            IconButton(onClick = { onInputChange("") }) {
                                Icon(
                                    imageVector = Icons.Default.Clear,
                                    contentDescription = stringResource(R.string.action_clear),
                                    tint = OceanicTextMuted,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                        IconButton(onClick = onPasteClick) {
                            Icon(
                                imageVector = Icons.Default.ContentPaste,
                                contentDescription = stringResource(R.string.action_paste),
                                tint = OceanicCyan,
                                modifier = Modifier.size(19.dp)
                            )
                        }
                    }
                },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { onImportClick() }),
                modifier = Modifier.fillMaxWidth()
            )

            val gradientBrush = Brush.horizontalGradient(listOf(OceanicCyan, OceanicMint))
            Button(
                onClick = onImportClick,
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color.Transparent,
                    contentColor = Color(0xFF042230)
                ),
                contentPadding = PaddingValues(0.dp),
                shape = RoundedCornerShape(50),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp)
                    .clip(RoundedCornerShape(50))
                    .background(gradientBrush)
            ) {
                Icon(
                    imageVector = Icons.Default.Add,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.import_from_telegram_button),
                    fontWeight = FontWeight.Bold,
                    maxLines = 1
                )
            }

            if (conversionProgress.isRunning) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = OceanicSurfaceInset,
                    border = BorderStroke(1.dp, OceanicBorder),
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
                            Text(
                                text = conversionProgress.message.ifBlank {
                                    stringResource(R.string.progress_preparing)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = OceanicTextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(
                                onClick = onCancelConversion,
                                modifier = Modifier.size(24.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = stringResource(R.string.action_cancel),
                                    tint = OceanicTextMuted,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                        if (conversionProgress.total > 0 &&
                            (conversionProgress.stage == ConversionStage.DOWNLOADING ||
                                conversionProgress.stage == ConversionStage.CONVERTING)
                        ) {
                            val ratio = (conversionProgress.current.toFloat() / conversionProgress.total)
                                .coerceIn(0f, 1f)
                            LinearProgressIndicator(
                                progress = { ratio },
                                color = OceanicCyan,
                                trackColor = OceanicBorder,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(5.dp)
                                    .clip(RoundedCornerShape(50))
                            )
                        } else {
                            LinearProgressIndicator(
                                color = OceanicCyan,
                                trackColor = OceanicBorder,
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

@Composable
private fun CreateFromDeviceCard(onClick: () -> Unit) {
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
                color = OceanicSurfaceInset,
                border = BorderStroke(1.dp, OceanicBorder),
                modifier = Modifier.size(44.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Default.PhotoLibrary,
                        contentDescription = null,
                        tint = OceanicCyan,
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
                    color = OceanicTextPrimary,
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
                tint = OceanicTextMuted,
                modifier = Modifier.size(22.dp)
            )
        }
    }
}

@Composable
private fun MediaTagPill(label: String) {
    Surface(
        shape = RoundedCornerShape(50),
        color = OceanicSurfaceInset,
        border = BorderStroke(1.dp, OceanicBorder)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = OceanicTextMuted,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
        )
    }
}

@Composable
private fun RecentPackRow(
    group: PackGroupUiModel,
    onRowClick: () -> Unit,
    onActionClick: () -> Unit
) {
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
                    .background(OceanicSurfaceInset),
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
                    color = OceanicTextPrimary,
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
                    color = if (group.allAdded) OceanicMint else OceanicTextMuted,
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
