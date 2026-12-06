package com.tg2wa.stickers.ui.home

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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.tg2wa.stickers.R
import com.tg2wa.stickers.domain.model.PackActionMode
import com.tg2wa.stickers.domain.splitter.PackGroupUiModel
import com.tg2wa.stickers.ui.theme.oceanicColors
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PacksTab(
    packGroups: List<PackGroupUiModel>,
    totalPacksCount: Int,
    searchQuery: String,
    selectedFilter: PackFilter,
    onSearchQueryChange: (String) -> Unit,
    onClearSearch: () -> Unit,
    onFilterSelected: (PackFilter) -> Unit,
    onGroupPrimaryAction: (PackGroupUiModel) -> Unit,
    onOpenGroupDetail: (PackGroupUiModel) -> Unit,
    onExportGroupToWhatsApp: (PackGroupUiModel) -> Unit,
    onDeleteGroup: (PackGroupUiModel) -> Unit,
    onGoToImportClick: () -> Unit,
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
                    text = stringResource(R.string.nav_my_packs),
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
                        text = totalPacksCount.toString(),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = oceanic.cyan,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = oceanic.background,
                titleContentColor = oceanic.textPrimary
            )
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            OutlinedTextField(
                value = searchQuery,
                onValueChange = onSearchQueryChange,
                placeholder = {
                    Text(
                        text = stringResource(R.string.search_packs_short_placeholder),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = oceanic.textMuted
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.Search,
                        contentDescription = stringResource(R.string.search_packs_content_desc),
                        tint = oceanic.textMuted,
                        modifier = Modifier.size(18.dp)
                    )
                },
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(onClick = onClearSearch) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = stringResource(R.string.action_clear),
                                tint = oceanic.textMuted,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                },
                singleLine = true,
                shape = RoundedCornerShape(50),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = oceanic.surface,
                    unfocusedContainerColor = oceanic.surface,
                    focusedBorderColor = oceanic.cyan,
                    unfocusedBorderColor = oceanic.border
                ),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                modifier = Modifier.fillMaxWidth()
            )

            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(vertical = 2.dp)
            ) {
                items(PackFilter.entries) { filter ->
                    val labelRes = when (filter) {
                        PackFilter.ALL -> R.string.filter_all
                        PackFilter.ADDED -> R.string.filter_added
                        PackFilter.ANIMATED -> R.string.filter_animated
                        PackFilter.STATIC -> R.string.filter_static
                    }
                    val selected = filter == selectedFilter
                    FilterChip(
                        selected = selected,
                        onClick = { onFilterSelected(filter) },
                        label = {
                            Text(
                                text = stringResource(labelRes),
                                maxLines = 1,
                                softWrap = false
                            )
                        },
                        shape = RoundedCornerShape(50),
                        border = FilterChipDefaults.filterChipBorder(
                            enabled = true,
                            selected = selected,
                            borderColor = oceanic.border,
                            selectedBorderColor = oceanic.cyan
                        ),
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = oceanic.surface,
                            labelColor = oceanic.textMuted,
                            selectedContainerColor = oceanic.cyan,
                            selectedLabelColor = oceanic.onAccent
                        )
                    )
                }
            }
        }

        Spacer(Modifier.height(6.dp))

        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 4.dp,
                bottom = 16.dp + bottomPadding
            ),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (packGroups.isEmpty()) {
                item(span = { GridItemSpan(2) }) {
                    OceanicCard {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = if (totalPacksCount == 0) {
                                    stringResource(R.string.empty_state_title)
                                } else {
                                    stringResource(R.string.search_empty_title)
                                },
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = oceanic.textPrimary
                            )
                            Text(
                                text = if (totalPacksCount == 0) {
                                    stringResource(R.string.packs_empty_subtitle)
                                } else {
                                    stringResource(R.string.search_empty_subtitle)
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = oceanic.textMuted,
                                textAlign = TextAlign.Center
                            )
                            if (totalPacksCount == 0) {
                                Spacer(Modifier.height(4.dp))
                                Button(
                                    onClick = onGoToImportClick,
                                    shape = RoundedCornerShape(50),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = oceanic.cyan,
                                        contentColor = oceanic.onAccent
                                    ),
                                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 6.dp),
                                    modifier = Modifier.height(36.dp)
                                ) {
                                    Text(
                                        text = stringResource(R.string.action_go_to_import),
                                        style = MaterialTheme.typography.labelLarge,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                    }
                }
            } else {
                items(packGroups, key = { it.groupKey }) { group ->
                    PackGridCard(
                        group = group,
                        onCardClick = { onOpenGroupDetail(group) },
                        onPrimaryAction = { onGroupPrimaryAction(group) },
                        onOpenMenuEdit = { onOpenGroupDetail(group) },
                        onMenuExport = { onExportGroupToWhatsApp(group) },
                        onMenuDelete = { onDeleteGroup(group) }
                    )
                }
            }
        }
    }
}

@Composable
private fun PackGridCard(
    group: PackGroupUiModel,
    onCardClick: () -> Unit,
    onPrimaryAction: () -> Unit,
    onOpenMenuEdit: () -> Unit,
    onMenuExport: () -> Unit,
    onMenuDelete: () -> Unit
) {
    val oceanic = MaterialTheme.oceanicColors
    var menuExpanded by remember { mutableStateOf(false) }

    OceanicCard(onClick = onCardClick) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val previewStickers = remember(group.groupKey, group.parts) {
                group.parts
                    .flatMap { it.stickers }
                    .take(4)
                    .map { it.filePath }
            }
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(112.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(oceanic.surfaceInset)
                    .padding(6.dp)
            ) {
                if (previewStickers.isEmpty()) {
                    AsyncImage(
                        model = File(group.primaryPart.trayImagePath),
                        contentDescription = group.baseTitle,
                        modifier = Modifier
                            .size(56.dp)
                            .align(Alignment.Center),
                        contentScale = ContentScale.Fit
                    )
                } else {
                    Column(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        for (rowIndex in 0..1) {
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                for (colIndex in 0..1) {
                                    val path = previewStickers.getOrNull(rowIndex * 2 + colIndex)
                                    Box(
                                        modifier = Modifier
                                            .weight(1f)
                                            .fillMaxSize(),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        if (path != null) {
                                            AsyncImage(
                                                model = File(path),
                                                contentDescription = null,
                                                modifier = Modifier.fillMaxSize(),
                                                contentScale = ContentScale.Fit
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = group.baseTitle,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = oceanic.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                val metaText = when {
                    group.allAdded && group.hasPendingChanges -> stringResource(
                        R.string.pack_card_meta_pending,
                        group.totalSelectedStickers
                    )
                    group.allAdded -> stringResource(
                        R.string.pack_card_meta_added,
                        group.totalSelectedStickers
                    )
                    group.isMultiPart && group.addedCount > 0 -> stringResource(
                        R.string.pack_group_progress_added,
                        group.addedCount,
                        group.parts.size
                    )
                    group.isMultiPart -> stringResource(
                        R.string.pack_card_meta_parts,
                        group.totalSelectedStickers,
                        group.parts.size
                    )
                    group.hasAnimated -> stringResource(
                        R.string.pack_meta_animated,
                        group.totalSelectedStickers
                    )
                    else -> stringResource(
                        R.string.pack_meta_static,
                        group.totalSelectedStickers
                    )
                }
                val metaColor = when {
                    group.allAdded && !group.hasPendingChanges -> oceanic.mint
                    group.allAdded && group.hasPendingChanges -> oceanic.cyan
                    group.isMultiPart && group.addedCount > 0 -> oceanic.cyan
                    else -> oceanic.textMuted
                }
                Text(
                    text = metaText,
                    style = MaterialTheme.typography.bodySmall,
                    color = metaColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                PackActionPill(
                    actionMode = group.actionMode,
                    isMultiPartPartial = group.isMultiPart && !group.allAdded && group.addedCount > 0,
                    nextPartNumber = (group.addedCount + 1).coerceAtMost(group.parts.size),
                    totalParts = group.parts.size,
                    onClick = onPrimaryAction,
                    modifier = Modifier.weight(1f)
                )

                Box {
                    IconButton(
                        onClick = { menuExpanded = true },
                        modifier = Modifier.size(32.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.MoreVert,
                            contentDescription = stringResource(R.string.pack_more_options),
                            tint = oceanic.textMuted,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                        containerColor = oceanic.surface
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.action_open_short)) },
                            onClick = {
                                menuExpanded = false
                                onOpenMenuEdit()
                            }
                        )
                        if (group.actionMode != PackActionMode.OPEN) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        if (group.actionMode == PackActionMode.UPDATE) {
                                            stringResource(R.string.action_update_in_whatsapp)
                                        } else {
                                            stringResource(R.string.action_add_to_whatsapp)
                                        }
                                    )
                                },
                                onClick = {
                                    menuExpanded = false
                                    onMenuExport()
                                }
                            )
                        }
                        DropdownMenuItem(
                            text = {
                                Text(
                                    text = stringResource(R.string.action_delete),
                                    color = oceanic.error
                                )
                            },
                            onClick = {
                                menuExpanded = false
                                onMenuDelete()
                            }
                        )
                    }
                }
            }
        }
    }
}
