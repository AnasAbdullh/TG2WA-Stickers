package com.tg2wa.stickers.ui.vault

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.SwapVert
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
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
import com.tg2wa.stickers.domain.export.AnimatedWebpFrameDecoder
import com.tg2wa.stickers.domain.export.StickerOutlineColor
import com.tg2wa.stickers.domain.export.StickerOutlineConfig
import com.tg2wa.stickers.domain.export.StickerOutlinePreset
import com.tg2wa.stickers.domain.export.StickerOutlineProcessor
import com.tg2wa.stickers.domain.metadata.ResignDestinationMode
import com.tg2wa.stickers.domain.model.StickerPack
import com.tg2wa.stickers.domain.splitter.PackSplitter
import com.tg2wa.stickers.domain.vault.VaultSortOrder
import com.tg2wa.stickers.domain.vault.VaultStickerItem
import com.tg2wa.stickers.domain.vault.VaultStickerScanner
import com.tg2wa.stickers.ui.common.CheckerboardBackground
import com.tg2wa.stickers.ui.common.MediaExportSheet
import com.tg2wa.stickers.ui.common.StickerOutlineSelector
import com.tg2wa.stickers.ui.home.OceanicCard
import com.tg2wa.stickers.ui.theme.oceanicColors
import com.tg2wa.stickers.ui.theme.oceanicSwitchColors
import com.tg2wa.stickers.whatsapp.WhitelistCheck
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WhatsAppVaultScreen(
    viewModel: WhatsAppVaultViewModel,
    onBack: () -> Unit,
    onOpenPackDetail: (String) -> Unit
) {
    val context = LocalContext.current
    val oceanic = MaterialTheme.oceanicColors

    val linkedTreeUri by viewModel.linkedTreeUri.collectAsStateWithLifecycle()
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val filteredItems = uiState.items
    val hasAnyItems by viewModel.hasAnyItems.collectAsStateWithLifecycle()
    val filter by viewModel.filter.collectAsStateWithLifecycle()
    val sortOrder by viewModel.sortOrder.collectAsStateWithLifecycle()
    val isSelectionMode by viewModel.isSelectionMode.collectAsStateWithLifecycle()
    val selectedIds by viewModel.selectedIds.collectAsStateWithLifecycle()
    val selectedItems by viewModel.selectedItems.collectAsStateWithLifecycle()
    val activeActionItems by viewModel.activeActionItems.collectAsStateWithLifecycle()
    val isScanning by viewModel.isScanning.collectAsStateWithLifecycle()
    val isRefreshing by viewModel.isRefreshing.collectAsStateWithLifecycle()
    val isResigning by viewModel.isResigning.collectAsStateWithLifecycle()
    val isExportingMedia by viewModel.isExportingMedia.collectAsStateWithLifecycle()
    val exportProgress by viewModel.exportProgress.collectAsStateWithLifecycle()
    val feedbackMessage by viewModel.feedbackMessage.collectAsStateWithLifecycle()
    val defaultPublisher by viewModel.defaultPublisher.collectAsStateWithLifecycle()
    val existingPacks by viewModel.existingPacks.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    var showResignSheet by remember { mutableStateOf(false) }
    var showExportSheet by remember { mutableStateOf(false) }
    var previewItem by remember { mutableStateOf<VaultStickerItem?>(null) }
    var folderMenuExpanded by remember { mutableStateOf(false) }
    var sortMenuExpanded by remember { mutableStateOf(false) }
    val gridState = rememberLazyGridState()
    var lastScrolledSortOrder by remember { mutableStateOf(sortOrder) }

    LaunchedEffect(sortOrder) {
        if (sortOrder != lastScrolledSortOrder) {
            lastScrolledSortOrder = sortOrder
            gridState.scrollToItem(0)
        }
    }

    val isConsumerInstalled = remember(context) {
        WhitelistCheck.isPackageInstalled(context, WhitelistCheck.CONSUMER_WHATSAPP_PACKAGE_NAME)
    }
    val isBusinessInstalled = remember(context) {
        WhitelistCheck.isPackageInstalled(context, WhitelistCheck.SMB_WHATSAPP_PACKAGE_NAME)
    }
    val defaultUseBusiness = !isConsumerInstalled && isBusinessInstalled

    val folderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            previewItem = null
            viewModel.onTreeUriPicked(uri)
        }
    }

    val directWebpPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris ->
        if (uris.isNotEmpty()) {
            previewItem = null
            viewModel.onDirectFilesPicked(uris)
        }
    }

    fun launchFolderPicker(forceBusiness: Boolean? = null) {
        val initialUri = when (forceBusiness) {
            true -> VaultStickerScanner.buildWhatsAppStickersInitialUri(isBusiness = true)
            false -> VaultStickerScanner.buildWhatsAppStickersInitialUri(isBusiness = false)
            null -> {
                val saved = runCatching { Uri.parse(linkedTreeUri) }.getOrNull()
                if (linkedTreeUri.isNotBlank() && saved != null) {
                    saved
                } else {
                    VaultStickerScanner.buildWhatsAppStickersInitialUri(isBusiness = defaultUseBusiness)
                }
            }
        }
        folderPickerLauncher.launch(initialUri)
    }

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
                        text = stringResource(R.string.vault_title),
                        fontSize = 20.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1
                    )
                },
                actions = {
                    if (filteredItems.isNotEmpty() || isSelectionMode) {
                        TextButton(
                            onClick = {
                                if (isSelectionMode) {
                                    viewModel.exitSelectionMode()
                                } else {
                                    viewModel.enterSelectionMode()
                                }
                            }
                        ) {
                            Text(
                                text = stringResource(
                                    if (isSelectionMode) R.string.action_done else R.string.action_select_for_export
                                ),
                                color = oceanic.cyan,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }

                    if (linkedTreeUri.isNotBlank() || hasAnyItems) {
                        Box {
                            TextButton(onClick = { folderMenuExpanded = true }) {
                                Icon(
                                    imageVector = Icons.Default.FolderOpen,
                                    contentDescription = null,
                                    tint = oceanic.cyan,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text(
                                    text = stringResource(R.string.vault_folder_menu),
                                    color = oceanic.cyan,
                                    maxLines = 1,
                                    softWrap = false
                                )
                                Icon(
                                    imageVector = Icons.Default.ArrowDropDown,
                                    contentDescription = null,
                                    tint = oceanic.cyan,
                                    modifier = Modifier.size(18.dp)
                                )
                            }

                            DropdownMenu(
                                expanded = folderMenuExpanded,
                                onDismissRequest = { folderMenuExpanded = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.vault_change_folder)) },
                                    leadingIcon = {
                                        Icon(Icons.Default.FolderOpen, contentDescription = null)
                                    },
                                    onClick = {
                                        folderMenuExpanded = false
                                        launchFolderPicker()
                                    }
                                )
                                if (isBusinessInstalled) {
                                    DropdownMenuItem(
                                        text = { Text(stringResource(R.string.vault_open_business_folder)) },
                                        leadingIcon = {
                                            Icon(Icons.Default.FolderOpen, contentDescription = null)
                                        },
                                        onClick = {
                                            folderMenuExpanded = false
                                            launchFolderPicker(forceBusiness = true)
                                        }
                                    )
                                }
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.vault_pick_files)) },
                                    leadingIcon = {
                                        Icon(Icons.Default.FileOpen, contentDescription = null)
                                    },
                                    onClick = {
                                        folderMenuExpanded = false
                                        directWebpPickerLauncher.launch(arrayOf("image/webp", "*/*"))
                                    }
                                )
                            }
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
            if (isSelectionMode && previewItem == null) {
                val hasSelection = selectedItems.isNotEmpty()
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
                                text = if (hasSelection) {
                                    stringResource(R.string.vault_selected_count, selectedItems.size)
                                } else {
                                    stringResource(R.string.vault_tap_to_select)
                                },
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = if (hasSelection) oceanic.textPrimary else oceanic.textMuted
                            )
                            if (hasSelection) {
                                TextButton(
                                    onClick = viewModel::clearSelection,
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                ) {
                                    Text(stringResource(R.string.action_clear), color = oceanic.textMuted)
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            OutlinedButton(
                                onClick = { showExportSheet = true },
                                enabled = hasSelection,
                                shape = RoundedCornerShape(50),
                                border = BorderStroke(
                                    1.dp,
                                    if (hasSelection) oceanic.cyan else oceanic.border
                                ),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.SaveAlt,
                                    contentDescription = null,
                                    tint = if (hasSelection) oceanic.cyan else oceanic.textMuted,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.vault_action_export_media),
                                    color = if (hasSelection) oceanic.cyan else oceanic.textMuted,
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }

                            Button(
                                onClick = { showResignSheet = true },
                                enabled = hasSelection,
                                shape = RoundedCornerShape(50),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = oceanic.mint,
                                    contentColor = oceanic.onAccent
                                ),
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.DriveFileRenameOutline,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = stringResource(R.string.vault_action_resign_save),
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
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(oceanic.background)
                .padding(innerPadding)
        ) {
            if (linkedTreeUri.isBlank() && uiState.isCacheLoaded && !hasAnyItems && !isScanning) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    VaultSetupGuideCard(
                        showBusinessShortcut = isConsumerInstalled && isBusinessInstalled,
                        onLinkFolderClick = { launchFolderPicker() },
                        onBusinessFolderClick = { launchFolderPicker(forceBusiness = true) },
                        onPickFilesClick = {
                            directWebpPickerLauncher.launch(arrayOf("image/webp", "*/*"))
                        }
                    )
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    LazyRow(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        items(VaultTypeFilter.entries) { entry ->
                            val labelRes = when (entry) {
                                VaultTypeFilter.ALL -> R.string.filter_all
                                VaultTypeFilter.ANIMATED -> R.string.filter_animated
                                VaultTypeFilter.STATIC -> R.string.filter_static
                            }
                            val selected = entry == filter
                            FilterChip(
                                selected = selected,
                                onClick = { viewModel.setFilter(entry) },
                                label = { Text(stringResource(labelRes), maxLines = 1, softWrap = false) },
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

                    Box {
                        val sortShortLabel = when (sortOrder) {
                            VaultSortOrder.NEWEST -> R.string.vault_sort_newest_short
                            VaultSortOrder.OLDEST -> R.string.vault_sort_oldest_short
                            VaultSortOrder.SIGNATURE -> R.string.vault_sort_signature_short
                        }
                        FilterChip(
                            selected = sortOrder != VaultSortOrder.NEWEST,
                            onClick = { sortMenuExpanded = true },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.SwapVert,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            },
                            label = {
                                Text(
                                    text = stringResource(sortShortLabel),
                                    maxLines = 1,
                                    softWrap = false
                                )
                            },
                            shape = RoundedCornerShape(50),
                            border = FilterChipDefaults.filterChipBorder(
                                enabled = true,
                                selected = sortOrder != VaultSortOrder.NEWEST,
                                borderColor = oceanic.border,
                                selectedBorderColor = oceanic.cyan
                            ),
                            colors = FilterChipDefaults.filterChipColors(
                                containerColor = oceanic.surface,
                                labelColor = oceanic.textPrimary,
                                iconColor = oceanic.cyan,
                                selectedContainerColor = oceanic.cyan.copy(alpha = 0.16f),
                                selectedLabelColor = oceanic.cyan,
                                selectedLeadingIconColor = oceanic.cyan
                            )
                        )

                        DropdownMenu(
                            expanded = sortMenuExpanded,
                            onDismissRequest = { sortMenuExpanded = false }
                        ) {
                            val sortOptions = listOf(
                                VaultSortOrder.NEWEST to R.string.vault_sort_newest,
                                VaultSortOrder.OLDEST to R.string.vault_sort_oldest,
                                VaultSortOrder.SIGNATURE to R.string.vault_sort_signature
                            )
                            sortOptions.forEach { (option, labelRes) ->
                                DropdownMenuItem(
                                    text = { Text(stringResource(labelRes)) },
                                    trailingIcon = if (sortOrder == option) {
                                        {
                                            Icon(
                                                imageVector = Icons.Default.CheckCircle,
                                                contentDescription = null,
                                                tint = oceanic.cyan,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    } else null,
                                    onClick = {
                                        sortMenuExpanded = false
                                        viewModel.setSortOrder(option)
                                    }
                                )
                            }
                        }
                    }
                }

                if (isRefreshing && !isScanning) {
                    LinearProgressIndicator(
                        color = oceanic.cyan,
                        trackColor = oceanic.border,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(2.dp)
                    )
                }

                when {
                    !uiState.isCacheLoaded || isScanning -> {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                CircularProgressIndicator(color = oceanic.cyan)
                                Text(
                                    text = stringResource(R.string.vault_scanning),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = oceanic.textMuted
                                )
                            }
                        }
                    }
                    uiState.items.isEmpty() -> {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(16.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            VaultSetupGuideCard(
                                emptyNotice = stringResource(R.string.vault_empty_folder),
                                showBusinessShortcut = isConsumerInstalled && isBusinessInstalled,
                                onLinkFolderClick = { launchFolderPicker() },
                                onBusinessFolderClick = { launchFolderPicker(forceBusiness = true) },
                                onPickFilesClick = {
                                    directWebpPickerLauncher.launch(arrayOf("image/webp", "*/*"))
                                }
                            )
                        }
                    }
                    else -> {
                        LazyVerticalGrid(
                            columns = GridCells.Fixed(3),
                            state = gridState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(16.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            items(filteredItems, key = { it.id }) { item ->
                                VaultStickerGridCard(
                                    item = item,
                                    selected = isSelectionMode && (item.id in selectedIds),
                                    onClick = {
                                        if (isSelectionMode) {
                                            viewModel.toggleSelection(item)
                                        } else {
                                            previewItem = item
                                        }
                                    },
                                    onLongClick = {
                                        viewModel.enterSelectionMode(item)
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    val activePreview = previewItem
    if (activePreview != null) {
        val hasCompatibleExisting = remember(existingPacks, activePreview) {
            existingPacks.any { pack ->
                pack.animatedStickerPack == activePreview.isAnimated &&
                    pack.totalStickerCount + 1 <= PackSplitter.MAX_PACK_SIZE
            }
        }
        VaultQuickPreviewSheet(
            item = activePreview,
            hasCompatibleExisting = hasCompatibleExisting,
            onResignAndAdd = {
                viewModel.startSingleAction(activePreview)
                previewItem = null
                showResignSheet = true
            },
            onSaveToGallery = {
                viewModel.startSingleAction(activePreview)
                previewItem = null
                showExportSheet = true
            },
            onDismiss = { previewItem = null }
        )
    }

    if (showResignSheet && activeActionItems.isNotEmpty()) {
        VaultResignBottomSheet(
            selectedItems = activeActionItems,
            defaultPublisher = defaultPublisher,
            existingPacks = existingPacks,
            isBusy = isResigning,
            hasSafSources = activeActionItems.any { it.sourceUri != null },
            onConfirmNewPack = { title, pub, deleteOriginals, outlineConfig ->
                viewModel.resignToNewPack(title, pub, deleteOriginals, outlineConfig) { newPackId ->
                    showResignSheet = false
                    onOpenPackDetail(newPackId)
                }
            },
            onConfirmExistingPack = { targetPack, deleteOriginals, outlineConfig ->
                viewModel.appendToExistingPack(targetPack, deleteOriginals, outlineConfig) { targetId ->
                    showResignSheet = false
                    onOpenPackDetail(targetId)
                }
            },
            onDismiss = {
                if (!isResigning) {
                    showResignSheet = false
                    viewModel.clearSingleAction()
                }
            }
        )
    }

    MediaExportSheet(
        visible = showExportSheet && activeActionItems.isNotEmpty(),
        selectedCount = activeActionItems.size,
        hasAnimatedSelection = activeActionItems.any { it.isAnimated },
        isExporting = isExportingMedia,
        exportCurrent = exportProgress.first,
        exportTotal = exportProgress.second,
        previewFile = activeActionItems.firstOrNull()?.cachedFile,
        onSelectFormat = { format, outlineConfig ->
            viewModel.exportSelectedMedia(format, outlineConfig) {
                showExportSheet = false
            }
        },
        onPermissionDenied = {
            viewModel.showMessage(context.getString(R.string.export_storage_permission_needed))
        },
        onDismiss = {
            showExportSheet = false
            viewModel.clearSingleAction()
        }
    )
}

@Composable
private fun VaultSetupGuideCard(
    emptyNotice: String? = null,
    showBusinessShortcut: Boolean = false,
    onLinkFolderClick: () -> Unit,
    onBusinessFolderClick: () -> Unit = {},
    onPickFilesClick: () -> Unit
) {
    val oceanic = MaterialTheme.oceanicColors
    OceanicCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (!emptyNotice.isNullOrBlank()) {
                Text(
                    text = emptyNotice,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = oceanic.cyan
                )
            }
            Text(
                text = stringResource(R.string.vault_guide_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = oceanic.textPrimary
            )
            Text(
                text = stringResource(R.string.vault_guide_steps),
                style = MaterialTheme.typography.bodySmall,
                color = oceanic.textMuted
            )
            Button(
                onClick = onLinkFolderClick,
                shape = RoundedCornerShape(50),
                colors = ButtonDefaults.buttonColors(
                    containerColor = oceanic.cyan,
                    contentColor = oceanic.onAccent
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.vault_link_folder))
            }
            if (showBusinessShortcut) {
                OutlinedButton(
                    onClick = onBusinessFolderClick,
                    shape = RoundedCornerShape(50),
                    border = BorderStroke(1.dp, oceanic.cyan.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.FolderOpen, contentDescription = null, tint = oceanic.cyan, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.vault_link_business_folder), color = oceanic.cyan)
                }
            }
            OutlinedButton(
                onClick = onPickFilesClick,
                shape = RoundedCornerShape(50),
                border = BorderStroke(1.dp, oceanic.border),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.FileOpen, contentDescription = null, tint = oceanic.textPrimary, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.vault_pick_files), color = oceanic.textPrimary)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun VaultStickerGridCard(
    item: VaultStickerItem,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val context = LocalContext.current
    val oceanic = MaterialTheme.oceanicColors
    val sanitizedPublisher = remember(item.publisher) {
        VaultStickerScanner.sanitizeSignatureLabel(item.publisher)
    }
    val imageModel = remember(item.cachedFile.absolutePath) {
        ImageRequest.Builder(context)
            .data(item.cachedFile)
            .size(256)
            .build()
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = oceanic.surface,
        border = if (selected) BorderStroke(2.dp, oceanic.cyan) else BorderStroke(1.dp, oceanic.border),
        modifier = Modifier
            .aspectRatio(0.88f)
            .clip(RoundedCornerShape(14.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(6.dp),
            verticalArrangement = Arrangement.SpaceBetween
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(oceanic.surfaceInset)
                    .padding(4.dp),
                contentAlignment = Alignment.Center
            ) {
                AsyncImage(
                    model = imageModel,
                    contentDescription = item.displayName,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Fit
                )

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

            Spacer(Modifier.height(4.dp))

            val sigLabel = sanitizedPublisher ?: stringResource(R.string.vault_no_signature)
            Surface(
                shape = RoundedCornerShape(50),
                color = if (sanitizedPublisher != null) oceanic.cyan.copy(alpha = 0.12f) else oceanic.surfaceInset,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = sigLabel,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (sanitizedPublisher != null) oceanic.cyan else oceanic.textMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VaultQuickPreviewSheet(
    item: VaultStickerItem,
    hasCompatibleExisting: Boolean,
    onResignAndAdd: () -> Unit,
    onSaveToGallery: () -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val oceanic = MaterialTheme.oceanicColors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val sanitizedPublisher = remember(item.publisher) {
        VaultStickerScanner.sanitizeSignatureLabel(item.publisher)
    }
    val sanitizedPackName = remember(item.packName) {
        VaultStickerScanner.sanitizeSignatureLabel(item.packName)
    }
    val previewModel = remember(item.cachedFile.absolutePath) {
        ImageRequest.Builder(context)
            .data(item.cachedFile)
            .size(512)
            .build()
    }
    val sizeKb = ((item.sizeBytes + 512L) / 1024L).coerceAtLeast(1L)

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
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            CheckerboardBackground(
                modifier = Modifier
                    .size(180.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .padding(0.dp)
            ) {
                AsyncImage(
                    model = previewModel,
                    contentDescription = item.displayName,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(14.dp),
                    contentScale = ContentScale.Fit
                )
            }

            if (!sanitizedPackName.isNullOrBlank()) {
                Text(
                    text = sanitizedPackName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = oceanic.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    shape = RoundedCornerShape(50),
                    color = oceanic.surfaceInset,
                    border = BorderStroke(1.dp, oceanic.border)
                ) {
                    Text(
                        text = stringResource(
                            if (item.isAnimated) R.string.badge_animated else R.string.badge_static
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (item.isAnimated) oceanic.cyan else oceanic.textMuted,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }

                Surface(
                    shape = RoundedCornerShape(50),
                    color = if (sanitizedPublisher != null) oceanic.cyan.copy(alpha = 0.12f) else oceanic.surfaceInset,
                    border = BorderStroke(1.dp, oceanic.border)
                ) {
                    Text(
                        text = sanitizedPublisher ?: stringResource(R.string.vault_no_signature),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (sanitizedPublisher != null) oceanic.cyan else oceanic.textMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }

                Text(
                    text = "${sizeKb} KB",
                    style = MaterialTheme.typography.labelSmall,
                    color = oceanic.textMuted
                )
            }

            Button(
                onClick = onResignAndAdd,
                shape = RoundedCornerShape(50),
                colors = ButtonDefaults.buttonColors(
                    containerColor = oceanic.mint,
                    contentColor = oceanic.onAccent
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.DriveFileRenameOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.vault_quick_preview_resign),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            OutlinedButton(
                onClick = onSaveToGallery,
                shape = RoundedCornerShape(50),
                border = BorderStroke(1.dp, oceanic.cyan),
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.SaveAlt, contentDescription = null, tint = oceanic.cyan, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.vault_quick_preview_export),
                    color = oceanic.cyan,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (!hasCompatibleExisting) {
                Text(
                    text = stringResource(R.string.vault_quick_preview_multi_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = oceanic.textMuted
                )
            }

            Spacer(Modifier.height(4.dp))
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VaultResignBottomSheet(
    selectedItems: List<VaultStickerItem>,
    defaultPublisher: String,
    existingPacks: List<StickerPack>,
    isBusy: Boolean,
    hasSafSources: Boolean,
    onConfirmNewPack: (title: String, publisher: String, deleteOriginals: Boolean, outlineConfig: StickerOutlineConfig) -> Unit,
    onConfirmExistingPack: (targetPack: StickerPack, deleteOriginals: Boolean, outlineConfig: StickerOutlineConfig) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val oceanic = MaterialTheme.oceanicColors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val selectionIsAnimated = selectedItems.firstOrNull()?.isAnimated ?: false
    var outlineConfig by remember { mutableStateOf(StickerOutlineConfig()) }
    val compatibleExisting = remember(existingPacks, selectionIsAnimated, selectedItems.size) {
        existingPacks.filter { pack ->
            pack.animatedStickerPack == selectionIsAnimated &&
                pack.totalStickerCount + selectedItems.size <= PackSplitter.MAX_PACK_SIZE
        }
    }
    var mode by remember {
        mutableStateOf(
            if (selectedItems.size < PackSplitter.MIN_PACK_SIZE && compatibleExisting.isNotEmpty()) {
                ResignDestinationMode.EXISTING_PACK
            } else {
                ResignDestinationMode.NEW_PACK
            }
        )
    }
    var packTitle by remember { mutableStateOf("") }
    var publisher by remember(defaultPublisher) { mutableStateOf(defaultPublisher) }
    var deleteOriginals by remember { mutableStateOf(false) }
    var selectedExistingId by remember {
        mutableStateOf(compatibleExisting.firstOrNull()?.identifier)
    }

    LaunchedEffect(mode, compatibleExisting) {
        if (mode == ResignDestinationMode.EXISTING_PACK) {
            val stillValid = compatibleExisting.any { it.identifier == selectedExistingId }
            if (!stillValid) {
                selectedExistingId = compatibleExisting.firstOrNull()?.identifier
            }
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
                    placeholder = { Text(stringResource(R.string.default_pack_title)) },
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

                if (selectedItems.size in 1 until PackSplitter.MIN_PACK_SIZE) {
                    val fillerCount = PackSplitter.MIN_PACK_SIZE - selectedItems.size
                    Text(
                        text = stringResource(R.string.vault_auto_pad_hint, fillerCount),
                        style = MaterialTheme.typography.bodySmall,
                        color = oceanic.cyan
                    )
                } else if (selectedItems.size > PackSplitter.MAX_PACK_SIZE) {
                    val splitParts = PackSplitter.chunkList(
                        selectedItems.map { com.tg2wa.stickers.domain.splitter.SplitCandidate(it.isAnimated, it) }
                    ).size
                    Text(
                        text = stringResource(R.string.vault_split_notice, selectedItems.size, splitParts),
                        style = MaterialTheme.typography.bodySmall,
                        color = oceanic.cyan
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
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = if (isSelected) {
                                            Icons.Default.RadioButtonChecked
                                        } else {
                                            Icons.Default.RadioButtonUnchecked
                                        },
                                        contentDescription = null,
                                        tint = if (isSelected) oceanic.cyan else oceanic.textMuted,
                                        modifier = Modifier.size(18.dp)
                                    )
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

            if (!selectionIsAnimated) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    val sampleItem = selectedItems.firstOrNull()
                    val sampleFile = sampleItem?.cachedFile
                    if (sampleFile != null) {
                        val sampleCacheKey = sampleItem.sourceUri?.toString() ?: sampleFile.absolutePath
                        val previewCache = remember(sampleCacheKey) {
                            mutableMapOf<Pair<StickerOutlinePreset, StickerOutlineColor>, ImageBitmap>()
                        }
                        var livePreviewBitmap by remember(sampleCacheKey) {
                            mutableStateOf<ImageBitmap?>(null)
                        }

                        LaunchedEffect(sampleCacheKey, outlineConfig) {
                            if (!outlineConfig.isEnabled) {
                                livePreviewBitmap = null
                                return@LaunchedEffect
                            }
                            val key = outlineConfig.preset to outlineConfig.color
                            val cached = previewCache[key]
                            if (cached != null) {
                                livePreviewBitmap = cached
                                return@LaunchedEffect
                            }
                            val generated = withContext(Dispatchers.IO) {
                                runCatching {
                                    val decoded = AnimatedWebpFrameDecoder.decodeFirstFrame(sampleFile)
                                        ?: BitmapFactory.decodeFile(sampleFile.absolutePath)
                                        ?: return@runCatching null
                                    val previewSize = 256
                                    val scaledStroke = outlineConfig.preset.strokeWidthPx *
                                        (previewSize.toFloat() / StickerOutlineProcessor.TARGET_SIZE)
                                    val outlined = try {
                                        StickerOutlineProcessor.applyStickerOutline(
                                            source = decoded,
                                            strokeWidthPx = scaledStroke,
                                            strokeColor = outlineConfig.color.argb,
                                            targetSize = previewSize
                                        )
                                    } finally {
                                        decoded.recycle()
                                    }
                                    outlined.asImageBitmap()
                                }.getOrNull()
                            }
                            if (generated != null) {
                                previewCache[key] = generated
                                livePreviewBitmap = generated
                            }
                        }

                        CheckerboardBackground(
                            modifier = Modifier
                                .size(64.dp)
                                .clip(RoundedCornerShape(12.dp))
                        ) {
                            val activeBitmap = if (outlineConfig.isEnabled) livePreviewBitmap else null
                            if (activeBitmap != null) {
                                Image(
                                    bitmap = activeBitmap,
                                    contentDescription = null,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(6.dp),
                                    contentScale = ContentScale.Fit
                                )
                            } else {
                                AsyncImage(
                                    model = ImageRequest.Builder(context)
                                        .data(sampleFile)
                                        .size(192)
                                        .build(),
                                    contentDescription = null,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(6.dp),
                                    contentScale = ContentScale.Fit
                                )
                            }
                        }
                    }
                    Box(modifier = Modifier.weight(1f)) {
                        StickerOutlineSelector(
                            config = outlineConfig,
                            enabled = !isBusy,
                            onConfigChange = { outlineConfig = it }
                        )
                    }
                }
            }

            if (hasSafSources) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.vault_delete_originals_toggle),
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Medium,
                            color = oceanic.textPrimary
                        )
                        Text(
                            text = stringResource(R.string.vault_delete_originals_note),
                            style = MaterialTheme.typography.labelSmall,
                            color = oceanic.textMuted
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Switch(
                        checked = deleteOriginals,
                        onCheckedChange = { if (!isBusy) deleteOriginals = it },
                        colors = oceanicSwitchColors()
                    )
                }
            }

            val canConfirm = if (mode == ResignDestinationMode.NEW_PACK) {
                !isBusy && selectedItems.isNotEmpty()
            } else {
                !isBusy && compatibleExisting.any { it.identifier == selectedExistingId }
            }

            Button(
                onClick = {
                    if (mode == ResignDestinationMode.NEW_PACK) {
                        val resolvedTitle = packTitle.trim().ifEmpty { "WhatsApp Vault" }
                        val resolvedPub = publisher.trim().ifEmpty { defaultPublisher }
                        onConfirmNewPack(resolvedTitle, resolvedPub, deleteOriginals, outlineConfig)
                    } else {
                        val dest = compatibleExisting.firstOrNull { it.identifier == selectedExistingId }
                            ?: return@Button
                        onConfirmExistingPack(dest, deleteOriginals, outlineConfig)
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
                Icon(Icons.Default.CreateNewFolder, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(stringResource(R.string.vault_action_resign_save))
            }

            Spacer(Modifier.height(6.dp))
        }
    }
}
