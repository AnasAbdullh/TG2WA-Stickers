package com.tg2wa.stickers.ui.detail

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Collections
import androidx.compose.material.icons.filled.DriveFileRenameOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SecondaryScrollableTabRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.tg2wa.stickers.R
import com.tg2wa.stickers.domain.model.StickerItem
import com.tg2wa.stickers.domain.splitter.PackGroupHelper
import com.tg2wa.stickers.domain.splitter.StickerSelectionHelper
import com.tg2wa.stickers.ui.common.MediaExportSheet
import com.tg2wa.stickers.ui.common.WhatsAppExportController
import com.tg2wa.stickers.ui.common.rememberWhatsAppExportController
import com.tg2wa.stickers.ui.theme.oceanicColors
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun PackDetailScreen(
    initialPackIdentifier: String,
    viewModel: PackDetailViewModel,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val oceanic = MaterialTheme.oceanicColors

    LaunchedEffect(initialPackIdentifier) {
        viewModel.selectPack(initialPackIdentifier)
    }

    val relatedPacks by viewModel.relatedPacks.collectAsStateWithLifecycle()
    val feedbackMessage by viewModel.feedbackMessage.collectAsStateWithLifecycle()
    val defaultPublisher by viewModel.defaultPublisher.collectAsStateWithLifecycle()
    val isResigning by viewModel.isResigning.collectAsStateWithLifecycle()
    val isExportingMedia by viewModel.isExportingMedia.collectAsStateWithLifecycle()
    val exportProgress by viewModel.exportProgress.collectAsStateWithLifecycle()
    val showDuplicateTip by viewModel.showDuplicateTip.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }

    var selectedTabIndex by remember(initialPackIdentifier, relatedPacks.size) {
        val idx = relatedPacks.indexOfFirst { it.identifier == initialPackIdentifier }.coerceAtLeast(0)
        mutableIntStateOf(idx)
    }
    val currentPack = relatedPacks.getOrNull(selectedTabIndex) ?: relatedPacks.firstOrNull()

    val cleanCurrentName = remember(currentPack?.name) {
        currentPack?.name?.let { PackGroupHelper.extractBaseTitle(it) }.orEmpty()
    }
    var draftName by remember(currentPack?.identifier, cleanCurrentName) {
        mutableStateOf(cleanCurrentName)
    }
    var draftPublisher by remember(currentPack?.identifier, currentPack?.publisher) {
        mutableStateOf(currentPack?.publisher.orEmpty())
    }

    var showTrayOptionsSheet by remember { mutableStateOf(false) }
    var showPickFromPackDialog by remember { mutableStateOf(false) }
    var showResignDialog by remember { mutableStateOf(false) }
    var exportTargets by remember { mutableStateOf<List<StickerItem>>(emptyList()) }
    var isSequentialAdding by remember { mutableStateOf(false) }
    var sequentialJob by remember { mutableStateOf<Job?>(null) }
    var locallyAddedIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var preferredTargetPackage by remember { mutableStateOf<String?>(null) }

    val currentRelatedPacks by rememberUpdatedState(relatedPacks)
    val currentSequentialAdding by rememberUpdatedState(isSequentialAdding)
    val currentSelectedTabIndex by rememberUpdatedState(selectedTabIndex)
    val exportControllerRef = remember { arrayOfNulls<WhatsAppExportController>(1) }

    val galleryTrayLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        val pack = currentPack ?: return@rememberLauncherForActivityResult
        if (uri != null) {
            viewModel.setTrayIconFromUri(pack, uri)
        }
    }

    val exportController = rememberWhatsAppExportController(
        onAdded = { exportedPack, chosenTargetPackage ->
            viewModel.markPackAddedOptimistically(exportedPack.identifier)
            if (chosenTargetPackage != null) {
                preferredTargetPackage = chosenTargetPackage
            }
            val updatedAdded = locallyAddedIds + exportedPack.identifier
            locallyAddedIds = updatedAdded

            val step = SequentialAddCoordinator.resolveNextStep(
                parts = currentRelatedPacks,
                currentIdentifier = exportedPack.identifier,
                verifiedAdded = true,
                sequentialActive = currentSequentialAdding,
                locallyAddedIds = updatedAdded
            )
            when (step) {
                is SequentialNextStep.AdvanceToNext -> {
                    sequentialJob?.cancel()
                    sequentialJob = scope.launch {
                        selectedTabIndex = step.nextPartIndex
                        val nextSelected = step.nextPack.stickers.filter { it.isSelected }
                        if (!StickerSelectionHelper.isExportAllowed(nextSelected.size)) {
                            isSequentialAdding = false
                            viewModel.showFeedback(
                                context.getString(R.string.sequential_part_below_min, step.nextPartNumber)
                            )
                            return@launch
                        }
                        viewModel.showFeedback(
                            context.getString(
                                R.string.sequential_part_advancing,
                                step.addedPartNumber,
                                step.nextPartNumber,
                                step.totalParts
                            )
                        )
                        delay(450)
                        if (!currentSequentialAdding) return@launch
                        val nextExportName = PackGroupHelper.formatExportPackName(
                            step.nextPack.name,
                            step.nextPartNumber,
                            step.totalParts
                        )
                        exportControllerRef[0]?.launchExport(
                            step.nextPack.copy(name = nextExportName, stickers = nextSelected),
                            preferredTargetPackage = preferredTargetPackage
                        )
                    }
                }
                is SequentialNextStep.AllCompleted -> {
                    isSequentialAdding = false
                    viewModel.showFeedback(
                        context.getString(R.string.sequential_all_added, step.totalParts)
                    )
                }
                SequentialNextStep.SingleAdded -> {
                    isSequentialAdding = false
                    viewModel.showFeedback(
                        context.getString(R.string.whatsapp_added_named_toast, exportedPack.name)
                    )
                }
                SequentialNextStep.StoppedOrCancelled -> {
                    isSequentialAdding = false
                }
            }
        },
        onCancelled = {
            sequentialJob?.cancel()
            if (currentSequentialAdding) {
                isSequentialAdding = false
                viewModel.showFeedback(
                    context.getString(R.string.sequential_stopped_cancelled, currentSelectedTabIndex + 1)
                )
            }
            viewModel.refreshWhitelistStatus()
        },
        onWhatsAppNotInstalled = {
            sequentialJob?.cancel()
            isSequentialAdding = false
            viewModel.showFeedback(context.getString(R.string.whatsapp_not_installed))
        }
    )
    exportControllerRef[0] = exportController

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshWhitelistStatus()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(feedbackMessage) {
        val msg = feedbackMessage ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.clearFeedback()
    }

    val selectedCount = currentPack?.stickers?.count { it.isSelected } ?: 0
    val exportEnabled = StickerSelectionHelper.isExportAllowed(selectedCount)

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = cleanCurrentName.ifEmpty { stringResource(R.string.default_pack_title) },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.action_back)
                        )
                    }
                },
                actions = {
                    if (currentPack != null) {
                        IconButton(
                            onClick = {
                                val selected = currentPack.stickers.filter { it.isSelected }
                                if (selected.isEmpty()) {
                                    viewModel.showFeedback(context.getString(R.string.local_no_supported_files))
                                } else {
                                    exportTargets = selected
                                }
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Default.SaveAlt,
                                contentDescription = stringResource(R.string.action_export_gallery),
                                tint = oceanic.cyan
                            )
                        }
                        IconButton(onClick = { showResignDialog = true }) {
                            Icon(
                                imageVector = Icons.Default.DriveFileRenameOutline,
                                contentDescription = stringResource(R.string.action_resign_pack),
                                tint = oceanic.mint
                            )
                        }
                    }
                }
            )
        },
        bottomBar = {
            if (currentPack != null) {
                Surface(tonalElevation = 3.dp) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (isSequentialAdding && relatedPacks.size > 1) {
                            Surface(
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = stringResource(
                                            R.string.sequential_banner_status,
                                            selectedTabIndex + 1,
                                            relatedPacks.size
                                        ),
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer
                                    )
                                    TextButton(
                                        onClick = {
                                            sequentialJob?.cancel()
                                            isSequentialAdding = false
                                        }
                                    ) {
                                        Text(stringResource(R.string.action_stop))
                                    }
                                }
                            }
                        }

                        if (showDuplicateTip) {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = oceanic.cyan.copy(alpha = 0.12f),
                                border = BorderStroke(1.dp, oceanic.cyan.copy(alpha = 0.4f)),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Info,
                                        contentDescription = null,
                                        tint = oceanic.cyan,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Text(
                                        text = stringResource(R.string.resign_whatsapp_duplicate_tip),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = oceanic.textPrimary,
                                        modifier = Modifier.weight(1f)
                                    )
                                    IconButton(
                                        onClick = viewModel::dismissDuplicateTip,
                                        modifier = Modifier.size(22.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Close,
                                            contentDescription = stringResource(R.string.action_close),
                                            tint = oceanic.textMuted,
                                            modifier = Modifier.size(15.dp)
                                        )
                                    }
                                }
                            }
                        }

                        if (selectedCount < StickerSelectionHelper.MIN_SELECTED) {
                            Text(
                                text = stringResource(R.string.min_stickers_selection_hint),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                        val remainingUnaddedCount = relatedPacks.count { !it.isAddedToWhatsApp }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.stickers_count_only, selectedCount),
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    text = stringResource(
                                        if (currentPack.animatedStickerPack) {
                                            R.string.badge_animated_webp
                                        } else {
                                            R.string.badge_static_webp
                                        }
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            if (relatedPacks.size > 1 && remainingUnaddedCount >= 2 && !isSequentialAdding) {
                                OutlinedButton(
                                    onClick = {
                                        scope.launch {
                                            val cleanName = draftName.trim().ifEmpty { cleanCurrentName }
                                            val cleanPublisher = draftPublisher.trim().ifEmpty { currentPack.publisher }
                                            if (cleanName != cleanCurrentName || cleanPublisher != currentPack.publisher) {
                                                viewModel.updateMetadataAndAwait(
                                                    currentPack.identifier,
                                                    cleanName,
                                                    cleanPublisher
                                                )
                                            }
                                            val firstUnaddedIdx = relatedPacks.indexOfFirst { !it.isAddedToWhatsApp }
                                            if (firstUnaddedIdx < 0) return@launch
                                            selectedTabIndex = firstUnaddedIdx
                                            val targetPack = relatedPacks[firstUnaddedIdx]
                                            val targetStickers = targetPack.stickers.filter { it.isSelected }
                                            if (!StickerSelectionHelper.isExportAllowed(targetStickers.size)) {
                                                viewModel.showFeedback(
                                                    context.getString(
                                                        R.string.sequential_part_below_min,
                                                        firstUnaddedIdx + 1
                                                    )
                                                )
                                                return@launch
                                            }
                                            val resolvedName = PackGroupHelper.formatExportPackName(
                                                cleanName,
                                                firstUnaddedIdx + 1,
                                                relatedPacks.size
                                            )
                                            isSequentialAdding = true
                                            exportController.launchExport(
                                                targetPack.copy(
                                                    name = resolvedName,
                                                    publisher = cleanPublisher,
                                                    stickers = targetStickers
                                                ),
                                                preferredTargetPackage = preferredTargetPackage
                                            )
                                        }
                                    }
                                ) {
                                    Text(
                                        text = stringResource(
                                            R.string.action_add_all_remaining,
                                            remainingUnaddedCount
                                        ),
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }

                            val hasUnsavedMetadataChanges =
                                draftName.trim().ifEmpty { cleanCurrentName } != cleanCurrentName ||
                                    draftPublisher.trim().ifEmpty { currentPack.publisher } != currentPack.publisher
                            val hasPendingOrDraftChanges =
                                currentPack.hasPendingChanges || hasUnsavedMetadataChanges
                            val showUpdateButton = currentPack.isAddedToWhatsApp && hasPendingOrDraftChanges
                            val showAlreadySyncedButton = currentPack.isAddedToWhatsApp && !hasPendingOrDraftChanges

                            if (showAlreadySyncedButton) {
                                OutlinedButton(
                                    enabled = false,
                                    onClick = {}
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.CheckCircle,
                                        contentDescription = null,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = stringResource(R.string.added_to_whatsapp),
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            } else {
                                Button(
                                    enabled = exportEnabled,
                                    onClick = {
                                        scope.launch {
                                            val cleanName = draftName.trim().ifEmpty { cleanCurrentName }
                                            val cleanPublisher = draftPublisher.trim().ifEmpty { currentPack.publisher }
                                            if (cleanName != cleanCurrentName || cleanPublisher != currentPack.publisher) {
                                                viewModel.updateMetadataAndAwait(
                                                    currentPack.identifier,
                                                    cleanName,
                                                    cleanPublisher
                                                )
                                            }
                                            isSequentialAdding =
                                                relatedPacks.size > 1 && !currentPack.isAddedToWhatsApp
                                            val partIndex = relatedPacks
                                                .indexOfFirst { it.identifier == currentPack.identifier }
                                                .coerceAtLeast(0) + 1
                                            val exportName = PackGroupHelper.formatExportPackName(
                                                cleanName,
                                                partIndex,
                                                relatedPacks.size
                                            )
                                            val exportPack = currentPack.copy(
                                                name = exportName,
                                                publisher = cleanPublisher,
                                                stickers = currentPack.stickers.filter { it.isSelected }
                                            )
                                            exportController.launchExport(
                                                exportPack,
                                                preferredTargetPackage = preferredTargetPackage
                                            )
                                        }
                                    }
                                ) {
                                    if (showUpdateButton) {
                                        Icon(
                                            imageVector = Icons.Default.CheckCircle,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(
                                            text = stringResource(R.string.action_update_in_whatsapp),
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    } else {
                                        Text(
                                            text = stringResource(R.string.action_add_to_whatsapp),
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        contentWindowInsets = WindowInsets(0, 0, 0, 0)
    ) { innerPadding ->
        if (currentPack == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentAlignment = Alignment.Center
            ) {
                Text(stringResource(R.string.pack_not_found))
            }
            return@Scaffold
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .imePadding()
        ) {
            if (relatedPacks.size > 1) {
                val hasMixedTypes =
                    relatedPacks.any { it.animatedStickerPack } && relatedPacks.any { !it.animatedStickerPack }
                SecondaryScrollableTabRow(selectedTabIndex = selectedTabIndex.coerceIn(0, relatedPacks.lastIndex)) {
                    relatedPacks.forEachIndexed { index, part ->
                        Tab(
                            selected = index == selectedTabIndex,
                            onClick = { selectedTabIndex = index },
                            text = {
                                val label = when {
                                    hasMixedTypes && part.animatedStickerPack ->
                                        stringResource(R.string.tab_part_animated, index + 1)
                                    hasMixedTypes ->
                                        stringResource(R.string.tab_part_static, index + 1)
                                    else ->
                                        stringResource(R.string.pack_tab_part, index + 1)
                                }
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(label, maxLines = 1, softWrap = false)
                                    if (part.isAddedToWhatsApp) {
                                        Icon(
                                            imageVector = Icons.Default.CheckCircle,
                                            contentDescription = stringResource(R.string.added_compact),
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(14.dp)
                                        )
                                    }
                                }
                            }
                        )
                    }
                }
            }

            LazyVerticalGrid(
                columns = GridCells.Fixed(4),
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                item(span = { GridItemSpan(4) }, key = "metadata_editor") {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainer
                        )
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    val trayModel = remember(currentPack.trayImagePath, currentPack.imageDataVersion) {
                                        ImageRequest.Builder(context)
                                            .data(File(currentPack.trayImagePath))
                                            .size(192)
                                            .build()
                                    }
                                    Box(
                                        modifier = Modifier
                                            .size(72.dp)
                                            .clip(RoundedCornerShape(14.dp))
                                            .background(MaterialTheme.colorScheme.surface)
                                            .border(
                                                width = 1.dp,
                                                color = MaterialTheme.colorScheme.outlineVariant,
                                                shape = RoundedCornerShape(14.dp)
                                            )
                                            .clickable { showTrayOptionsSheet = true },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        AsyncImage(
                                            model = trayModel,
                                            contentDescription = stringResource(R.string.tray_icon_label),
                                            modifier = Modifier
                                                .fillMaxSize()
                                                .padding(8.dp),
                                            contentScale = ContentScale.Fit
                                        )
                                        Surface(
                                            shape = CircleShape,
                                            color = MaterialTheme.colorScheme.primaryContainer,
                                            modifier = Modifier
                                                .align(Alignment.BottomEnd)
                                                .padding(4.dp)
                                                .size(22.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Edit,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                                modifier = Modifier.padding(4.dp)
                                            )
                                        }
                                    }
                                    Text(
                                        text = stringResource(R.string.tray_icon_change_hint),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }

                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    OutlinedTextField(
                                        value = draftName,
                                        onValueChange = { draftName = it },
                                        label = { Text(stringResource(R.string.label_pack_name)) },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    OutlinedTextField(
                                        value = draftPublisher,
                                        onValueChange = { draftPublisher = it },
                                        label = { Text(stringResource(R.string.label_publisher)) },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }

                            val isDirty = draftName.trim() != cleanCurrentName ||
                                draftPublisher.trim() != currentPack.publisher
                            if (isDirty) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End
                                ) {
                                    OutlinedButton(
                                        onClick = {
                                            viewModel.updateMetadata(
                                                currentPack.identifier,
                                                draftName,
                                                draftPublisher
                                            )
                                        }
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Save,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Text(stringResource(R.string.action_save_changes))
                                    }
                                }
                            }
                        }
                    }
                }

                item(span = { GridItemSpan(4) }, key = "selection_bar") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = stringResource(
                                R.string.selected_stickers_count,
                                selectedCount,
                                StickerSelectionHelper.MAX_SELECTED
                            ),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            TextButton(onClick = { viewModel.selectAllUpToLimit(currentPack) }) {
                                Text(stringResource(R.string.select_all_up_to_30))
                            }
                            TextButton(
                                enabled = selectedCount > 0,
                                onClick = { viewModel.clearSelection(currentPack) }
                            ) {
                                Text(stringResource(R.string.action_clear))
                            }
                        }
                    }
                }

                items(currentPack.stickers, key = { "${currentPack.identifier}_${it.imageFileName}" }) { sticker ->
                    val imageModel = remember(sticker.filePath) {
                        ImageRequest.Builder(context)
                            .data(File(sticker.filePath))
                            .size(256)
                            .build()
                    }
                    val borderStroke = if (sticker.isSelected) {
                        BorderStroke(2.dp, MaterialTheme.colorScheme.primary)
                    } else {
                        BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    }

                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        border = borderStroke,
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier
                            .aspectRatio(1f)
                            .clip(RoundedCornerShape(12.dp))
                            .combinedClickable(
                                onClick = {
                                    viewModel.toggleStickerSelection(currentPack, sticker.id)
                                },
                                onLongClick = {
                                    exportTargets = listOf(sticker)
                                }
                            )
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(6.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            AsyncImage(
                                model = imageModel,
                                contentDescription = sticker.emojis.joinToString(" "),
                                modifier = Modifier
                                    .fillMaxSize()
                                    .alpha(if (sticker.isSelected) 1f else 0.35f),
                                contentScale = ContentScale.Fit
                            )
                            if (sticker.emojis.isNotEmpty()) {
                                Text(
                                    text = sticker.emojis.first(),
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier
                                        .align(Alignment.BottomEnd)
                                        .alpha(if (sticker.isSelected) 1f else 0.45f)
                                )
                            }
                            if (sticker.isSelected) {
                                Surface(
                                    shape = CircleShape,
                                    color = MaterialTheme.colorScheme.surface,
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .size(20.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.CheckCircle,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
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

    if (showTrayOptionsSheet && currentPack != null) {
        ModalBottomSheet(onDismissRequest = { showTrayOptionsSheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(bottom = 16.dp)
            ) {
                Text(
                    text = stringResource(R.string.tray_picker_title),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp)
                )
                ListItem(
                    headlineContent = { Text(stringResource(R.string.tray_option_from_pack)) },
                    leadingContent = {
                        Icon(imageVector = Icons.Default.GridView, contentDescription = null)
                    },
                    modifier = Modifier.clickable {
                        showTrayOptionsSheet = false
                        showPickFromPackDialog = true
                    }
                )
                ListItem(
                    headlineContent = { Text(stringResource(R.string.tray_option_from_gallery)) },
                    leadingContent = {
                        Icon(imageVector = Icons.Default.Collections, contentDescription = null)
                    },
                    modifier = Modifier.clickable {
                        showTrayOptionsSheet = false
                        galleryTrayLauncher.launch(
                            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                        )
                    }
                )
            }
        }
    }

    if (showPickFromPackDialog && currentPack != null) {
        AlertDialog(
            onDismissRequest = { showPickFromPackDialog = false },
            title = { Text(stringResource(R.string.tray_pick_from_pack_title)) },
            text = {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(4),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(currentPack.stickers, key = { "tray_${it.id}_${it.imageFileName}" }) { sticker ->
                        val stickerModel = remember(sticker.filePath) {
                            ImageRequest.Builder(context)
                                .data(File(sticker.filePath))
                                .size(192)
                                .build()
                        }
                        Box(
                            modifier = Modifier
                                .aspectRatio(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.surfaceContainer)
                                .clickable {
                                    viewModel.setTrayIconFromSticker(currentPack, sticker)
                                    showPickFromPackDialog = false
                                }
                                .padding(4.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            AsyncImage(
                                model = stickerModel,
                                contentDescription = null,
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Fit
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showPickFromPackDialog = false }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    if (showResignDialog && currentPack != null) {
        var resignName by remember(currentPack.identifier, cleanCurrentName) {
            mutableStateOf(draftName.ifBlank { cleanCurrentName })
        }
        var resignPublisher by remember(currentPack.identifier, defaultPublisher) {
            mutableStateOf(
                draftPublisher.ifBlank { currentPack.publisher }.ifBlank { defaultPublisher }
            )
        }
        var replaceOldPack by remember { mutableStateOf(true) }
        var applyToAllParts by remember { mutableStateOf(false) }

        AlertDialog(
            onDismissRequest = { if (!isResigning) showResignDialog = false },
            containerColor = oceanic.surface,
            title = { Text(stringResource(R.string.resign_dialog_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = stringResource(R.string.resign_dialog_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = oceanic.textMuted
                    )
                    OutlinedTextField(
                        value = resignName,
                        onValueChange = { resignName = it.take(128) },
                        label = { Text(stringResource(R.string.label_pack_name)) },
                        singleLine = true,
                        enabled = !isResigning,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = resignPublisher,
                        onValueChange = { resignPublisher = it.take(128) },
                        label = { Text(stringResource(R.string.label_publisher)) },
                        singleLine = true,
                        enabled = !isResigning,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = stringResource(R.string.resign_replace_old_toggle),
                            style = MaterialTheme.typography.bodySmall,
                            color = oceanic.textPrimary,
                            modifier = Modifier.weight(1f)
                        )
                        val resignSwitchColors = if (oceanic.isDark) {
                            SwitchDefaults.colors(
                                checkedThumbColor = Color(0xFF07131C),
                                checkedTrackColor = oceanic.mint,
                                checkedBorderColor = oceanic.mint,
                                uncheckedThumbColor = Color(0xFFE2EEF8),
                                uncheckedTrackColor = Color(0xFF1E3244),
                                uncheckedBorderColor = Color(0xFF5682A3)
                            )
                        } else {
                            SwitchDefaults.colors(
                                checkedTrackColor = oceanic.mint,
                                checkedBorderColor = oceanic.mint
                            )
                        }
                        Switch(
                            checked = replaceOldPack,
                            onCheckedChange = { if (!isResigning) replaceOldPack = it },
                            colors = resignSwitchColors
                        )
                    }
                    if (relatedPacks.size > 1) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = stringResource(R.string.resign_all_parts_toggle, relatedPacks.size),
                                style = MaterialTheme.typography.bodySmall,
                                color = oceanic.textPrimary,
                                modifier = Modifier.weight(1f)
                            )
                            Switch(
                                checked = applyToAllParts,
                                onCheckedChange = { if (!isResigning) applyToAllParts = it },
                                colors = if (oceanic.isDark) {
                                    SwitchDefaults.colors(
                                        checkedThumbColor = Color(0xFF07131C),
                                        checkedTrackColor = oceanic.mint,
                                        checkedBorderColor = oceanic.mint,
                                        uncheckedThumbColor = Color(0xFFE2EEF8),
                                        uncheckedTrackColor = Color(0xFF1E3244),
                                        uncheckedBorderColor = Color(0xFF5682A3)
                                    )
                                } else {
                                    SwitchDefaults.colors(
                                        checkedTrackColor = oceanic.mint,
                                        checkedBorderColor = oceanic.mint
                                    )
                                }
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = !isResigning && resignName.isNotBlank() && resignPublisher.isNotBlank(),
                    onClick = {
                        viewModel.resignPack(
                            currentPack = currentPack,
                            relatedPacks = relatedPacks,
                            newName = resignName,
                            newPublisher = resignPublisher,
                            replaceOldPack = replaceOldPack,
                            applyToAllParts = applyToAllParts
                        ) {
                            selectedTabIndex = 0
                            showResignDialog = false
                        }
                    }
                ) {
                    if (isResigning) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.onPrimary
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(stringResource(R.string.action_resign_pack))
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isResigning,
                    onClick = { showResignDialog = false }
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    if (currentPack != null) {
        MediaExportSheet(
            visible = exportTargets.isNotEmpty(),
            selectedCount = exportTargets.size,
            hasAnimatedSelection = currentPack.animatedStickerPack,
            isExporting = isExportingMedia,
            exportCurrent = exportProgress.first,
            exportTotal = exportProgress.second,
            previewFile = exportTargets.firstOrNull()?.let { java.io.File(it.filePath) },
            onSelectFormat = { format, outlineConfig ->
                viewModel.exportStickersToMedia(
                    stickers = exportTargets,
                    packName = cleanCurrentName,
                    isAnimated = currentPack.animatedStickerPack,
                    format = format,
                    outlineConfig = outlineConfig
                ) {
                    exportTargets = emptyList()
                }
            },
            onPermissionDenied = {
                viewModel.showFeedback(context.getString(R.string.export_storage_permission_needed))
            },
            onDismiss = { exportTargets = emptyList() }
        )
    }
}
