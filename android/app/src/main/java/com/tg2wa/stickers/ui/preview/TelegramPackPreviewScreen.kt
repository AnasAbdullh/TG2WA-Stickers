package com.tg2wa.stickers.ui.preview

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.tg2wa.stickers.R
import com.tg2wa.stickers.domain.metadata.ResignDestinationMode
import com.tg2wa.stickers.domain.model.StickerPack
import com.tg2wa.stickers.domain.splitter.PackSplitter
import com.tg2wa.stickers.ui.common.MediaExportSheet
import com.tg2wa.stickers.ui.home.OceanicCard
import com.tg2wa.stickers.ui.theme.oceanicColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TelegramPackPreviewScreen(
    packNameOrUrl: String,
    viewModel: TelegramPackPreviewViewModel,
    onBack: () -> Unit,
    onImportFullPack: (String) -> Unit,
    onOpenPackDetail: (String) -> Unit
) {
    val context = LocalContext.current
    val oceanic = MaterialTheme.oceanicColors

    LaunchedEffect(packNameOrUrl) {
        viewModel.loadPack(packNameOrUrl)
    }

    val packDto by viewModel.packDto.collectAsStateWithLifecycle()
    val items by viewModel.items.collectAsStateWithLifecycle()
    val selectedIndices by viewModel.selectedIndices.collectAsStateWithLifecycle()
    val selectedItems by viewModel.selectedItems.collectAsStateWithLifecycle()
    val isLoadingPack by viewModel.isLoadingPack.collectAsStateWithLifecycle()
    val loadError by viewModel.loadError.collectAsStateWithLifecycle()
    val isImportingSelected by viewModel.isImportingSelected.collectAsStateWithLifecycle()
    val isExportingMedia by viewModel.isExportingMedia.collectAsStateWithLifecycle()
    val exportProgress by viewModel.exportProgress.collectAsStateWithLifecycle()
    val feedbackMessage by viewModel.feedbackMessage.collectAsStateWithLifecycle()
    val defaultPublisher by viewModel.defaultPublisher.collectAsStateWithLifecycle()
    val existingPacks by viewModel.existingPacks.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    var showCreatePackSheet by remember { mutableStateOf(false) }
    var showExportSheet by remember { mutableStateOf(false) }

    LaunchedEffect(feedbackMessage) {
        val msg = feedbackMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.clearFeedback()
    }

    Scaffold(
        containerColor = oceanic.background,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.action_back)
                        )
                    }
                },
                title = {
                    Text(
                        text = packDto?.title?.ifBlank { packDto?.name } ?: stringResource(R.string.tg_preview_title),
                        fontSize = 19.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                actions = {
                    val resolvedName = packDto?.name
                    if (!resolvedName.isNullOrBlank()) {
                        TextButton(onClick = { onImportFullPack(resolvedName) }) {
                            Icon(
                                imageVector = Icons.Default.Add,
                                contentDescription = null,
                                tint = oceanic.mint,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = stringResource(R.string.tg_preview_import_full),
                                color = oceanic.mint,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = oceanic.background,
                    titleContentColor = oceanic.textPrimary,
                    navigationIconContentColor = oceanic.textPrimary
                )
            )
        },
        bottomBar = {
            if (selectedItems.isNotEmpty()) {
                Surface(
                    color = oceanic.surface,
                    border = BorderStroke(1.dp, oceanic.border)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = stringResource(R.string.tg_preview_selected_count, selectedItems.size),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = oceanic.textPrimary
                            )
                            TextButton(
                                onClick = viewModel::clearSelection,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                            ) {
                                Text(stringResource(R.string.action_clear), color = oceanic.textMuted)
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            OutlinedButton(
                                onClick = { showExportSheet = true },
                                shape = RoundedCornerShape(50),
                                border = BorderStroke(1.dp, oceanic.cyan),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.SaveAlt,
                                    contentDescription = null,
                                    tint = oceanic.cyan,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.vault_action_export_media),
                                    color = oceanic.cyan,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }

                            Button(
                                onClick = { showCreatePackSheet = true },
                                shape = RoundedCornerShape(50),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = oceanic.mint,
                                    contentColor = oceanic.onAccent
                                ),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.CreateNewFolder,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.tg_preview_import_selected),
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }
                }
            }
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        contentWindowInsets = WindowInsets(0, 0, 0, 0)
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(oceanic.background)
                .padding(innerPadding)
        ) {
            when {
                isLoadingPack -> {
                    Column(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CircularProgressIndicator(color = oceanic.cyan)
                        Text(
                            text = stringResource(R.string.tg_preview_loading),
                            style = MaterialTheme.typography.bodyMedium,
                            color = oceanic.textMuted
                        )
                    }
                }
                loadError != null -> {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(16.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        OceanicCard {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(18.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Text(
                                    text = loadError ?: stringResource(R.string.tg_preview_load_failed),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = oceanic.error
                                )
                                Button(onClick = { viewModel.loadPack(packNameOrUrl) }) {
                                    Text(stringResource(R.string.tg_preview_retry))
                                }
                            }
                        }
                    }
                }
                else -> {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(3),
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(16.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        items(items, key = { "tg_${it.index}_${it.dto.fileUniqueId}" }) { item ->
                            val selected = item.index in selectedIndices
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = oceanic.surface,
                                border = if (selected) {
                                    BorderStroke(2.dp, oceanic.cyan)
                                } else {
                                    BorderStroke(1.dp, oceanic.border)
                                },
                                modifier = Modifier
                                    .aspectRatio(1f)
                                    .clip(RoundedCornerShape(14.dp))
                                    .clickable(enabled = item.downloadedFile != null) {
                                        viewModel.toggleSelection(item)
                                    }
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(6.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    when {
                                        item.isDownloading -> CircularProgressIndicator(
                                            modifier = Modifier.size(22.dp),
                                            strokeWidth = 2.dp,
                                            color = oceanic.cyan
                                        )
                                        item.previewThumbFile != null -> {
                                            val model = remember(item.previewThumbFile.absolutePath) {
                                                ImageRequest.Builder(context)
                                                    .data(item.previewThumbFile)
                                                    .size(256)
                                                    .build()
                                            }
                                            AsyncImage(
                                                model = model,
                                                contentDescription = item.dto.emoji,
                                                modifier = Modifier.fillMaxSize(),
                                                contentScale = ContentScale.Fit
                                            )
                                        }
                                        else -> {
                                            Text(
                                                text = item.dto.emoji.ifBlank { "😀" },
                                                fontSize = 28.sp
                                            )
                                        }
                                    }

                                    Surface(
                                        shape = RoundedCornerShape(50),
                                        color = oceanic.surface.copy(alpha = 0.85f),
                                        modifier = Modifier
                                            .align(Alignment.TopStart)
                                            .padding(2.dp)
                                    ) {
                                        Text(
                                            text = if (item.isAnimated) "ANIM" else "STATIC",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontSize = 9.sp,
                                            color = if (item.isAnimated) oceanic.cyan else oceanic.textMuted,
                                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                        )
                                    }

                                    if (selected) {
                                        Surface(
                                            shape = CircleShape,
                                            color = oceanic.surface,
                                            modifier = Modifier
                                                .align(Alignment.TopEnd)
                                                .size(20.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.CheckCircle,
                                                contentDescription = null,
                                                tint = oceanic.cyan,
                                                modifier = Modifier.fillMaxSize()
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

    if (showCreatePackSheet && selectedItems.isNotEmpty()) {
        TelegramSelectionSaveSheet(
            defaultPackTitle = packDto?.title.orEmpty(),
            defaultPublisher = defaultPublisher,
            selectedItems = selectedItems,
            existingPacks = existingPacks,
            isBusy = isImportingSelected,
            onConfirmNewPack = { title, pub ->
                viewModel.createPackFromSelection(title, pub) { packId ->
                    showCreatePackSheet = false
                    onOpenPackDetail(packId)
                }
            },
            onConfirmExistingPack = { destPack ->
                viewModel.appendSelectionToExistingPack(destPack) { packId ->
                    showCreatePackSheet = false
                    onOpenPackDetail(packId)
                }
            },
            onDismiss = { if (!isImportingSelected) showCreatePackSheet = false }
        )
    }

    MediaExportSheet(
        visible = showExportSheet && selectedItems.isNotEmpty(),
        selectedCount = selectedItems.size,
        hasAnimatedSelection = selectedItems.any { it.isAnimated },
        isExporting = isExportingMedia,
        exportCurrent = exportProgress.first,
        exportTotal = exportProgress.second,
        previewFile = selectedItems.firstOrNull()?.downloadedFile,
        onSelectFormat = { format, outlineConfig ->
            viewModel.exportSelectedMedia(format, outlineConfig) {
                showExportSheet = false
            }
        },
        onPermissionDenied = {
            viewModel.showMessage(context.getString(R.string.export_storage_permission_needed))
        },
        onDismiss = { showExportSheet = false }
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun TelegramSelectionSaveSheet(
    defaultPackTitle: String,
    defaultPublisher: String,
    selectedItems: List<TelegramPreviewStickerItem>,
    existingPacks: List<StickerPack>,
    isBusy: Boolean,
    onConfirmNewPack: (title: String, publisher: String) -> Unit,
    onConfirmExistingPack: (targetPack: StickerPack) -> Unit,
    onDismiss: () -> Unit
) {
    val oceanic = MaterialTheme.oceanicColors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var mode by remember { mutableStateOf(ResignDestinationMode.NEW_PACK) }
    var packTitle by remember(defaultPackTitle) { mutableStateOf(defaultPackTitle) }
    var publisher by remember(defaultPublisher) { mutableStateOf(defaultPublisher) }
    var selectedExistingId by remember { mutableStateOf<String?>(null) }

    val selectionIsAnimated = selectedItems.firstOrNull()?.isAnimated ?: false
    val compatibleExisting = remember(existingPacks, selectionIsAnimated, selectedItems.size) {
        existingPacks.filter { pack ->
            pack.animatedStickerPack == selectionIsAnimated &&
                pack.totalStickerCount + selectedItems.size <= PackSplitter.MAX_PACK_SIZE
        }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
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
                text = stringResource(R.string.vault_resign_sheet_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = oceanic.textPrimary
            )

            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                val modes = listOf(
                    ResignDestinationMode.NEW_PACK to R.string.vault_mode_new_pack,
                    ResignDestinationMode.EXISTING_PACK to R.string.vault_mode_existing_pack
                )
                modes.forEachIndexed { idx, (m, labelRes) ->
                    SegmentedButton(
                        selected = mode == m,
                        onClick = { if (!isBusy) mode = m },
                        shape = SegmentedButtonDefaults.itemShape(index = idx, count = modes.size),
                        icon = {}
                    ) {
                        Text(stringResource(labelRes), maxLines = 1, softWrap = false)
                    }
                }
            }

            if (mode == ResignDestinationMode.NEW_PACK) {
                OutlinedTextField(
                    value = packTitle,
                    onValueChange = { packTitle = it.take(128) },
                    label = { Text(stringResource(R.string.label_pack_name)) },
                    singleLine = true,
                    enabled = !isBusy,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = publisher,
                    onValueChange = { publisher = it.take(128) },
                    label = { Text(stringResource(R.string.label_publisher)) },
                    singleLine = true,
                    enabled = !isBusy,
                    modifier = Modifier.fillMaxWidth()
                )
                if (selectedItems.size < PackSplitter.MIN_PACK_SIZE) {
                    Text(
                        text = stringResource(R.string.vault_min_3_helper),
                        style = MaterialTheme.typography.bodySmall,
                        color = oceanic.error
                    )
                }
            } else {
                if (compatibleExisting.isEmpty()) {
                    Text(
                        text = stringResource(R.string.vault_no_matching_packs),
                        style = MaterialTheme.typography.bodySmall,
                        color = oceanic.textMuted
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 220.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(compatibleExisting, key = { it.identifier }) { pack ->
                            val isSelected = selectedExistingId == pack.identifier
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = if (isSelected) oceanic.cyan.copy(alpha = 0.14f) else oceanic.surfaceInset,
                                border = BorderStroke(1.dp, if (isSelected) oceanic.cyan else oceanic.border),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(enabled = !isBusy) { selectedExistingId = pack.identifier }
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = pack.name,
                                        style = MaterialTheme.typography.titleSmall,
                                        color = oceanic.textPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f)
                                    )
                                    val free = (PackSplitter.MAX_PACK_SIZE - pack.totalStickerCount).coerceAtLeast(0)
                                    Text(
                                        text = stringResource(R.string.vault_existing_pack_slots, pack.totalStickerCount, free),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = oceanic.textMuted
                                    )
                                }
                            }
                        }
                    }
                }
            }

            val canConfirm = if (mode == ResignDestinationMode.NEW_PACK) {
                !isBusy && selectedItems.size >= PackSplitter.MIN_PACK_SIZE
            } else {
                !isBusy && compatibleExisting.any { it.identifier == selectedExistingId }
            }

            Button(
                onClick = {
                    if (mode == ResignDestinationMode.NEW_PACK) {
                        onConfirmNewPack(packTitle, publisher.ifBlank { defaultPublisher })
                    } else {
                        val dest = compatibleExisting.firstOrNull { it.identifier == selectedExistingId }
                            ?: return@Button
                        onConfirmExistingPack(dest)
                    }
                },
                enabled = canConfirm,
                shape = RoundedCornerShape(50),
                modifier = Modifier.fillMaxWidth()
            ) {
                if (isBusy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = oceanic.onAccent
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Text(stringResource(R.string.vault_action_resign_save))
            }
            Spacer(Modifier.height(6.dp))
        }
    }
}
