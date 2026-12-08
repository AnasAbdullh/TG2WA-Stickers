package com.tg2wa.stickers.ui.home

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.tg2wa.stickers.R
import com.tg2wa.stickers.domain.model.ConversionStage
import com.tg2wa.stickers.domain.model.PackActionMode
import com.tg2wa.stickers.domain.splitter.PackGroupHelper
import com.tg2wa.stickers.domain.splitter.PackGroupUiModel
import com.tg2wa.stickers.domain.splitter.StickerSelectionHelper
import com.tg2wa.stickers.ui.common.UpdateAvailableDialog
import com.tg2wa.stickers.ui.common.rememberWhatsAppExportController
import com.tg2wa.stickers.ui.progress.ConversionProgressSheet
import com.tg2wa.stickers.ui.theme.oceanicColors
import com.tg2wa.stickers.ui.theme.oceanicSwitchColors
import com.tg2wa.stickers.update.RemoteNotice
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun OceanicCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val oceanic = MaterialTheme.oceanicColors
    val shape = RoundedCornerShape(18.dp)
    val border = BorderStroke(1.dp, oceanic.border)
    if (onClick != null) {
        Surface(
            onClick = onClick,
            shape = shape,
            color = oceanic.surface,
            border = border,
            modifier = modifier.fillMaxWidth()
        ) {
            androidx.compose.foundation.layout.Column(content = content)
        }
    } else {
        Surface(
            shape = shape,
            color = oceanic.surface,
            border = border,
            modifier = modifier.fillMaxWidth()
        ) {
            androidx.compose.foundation.layout.Column(content = content)
        }
    }
}

@Composable
fun PackActionPill(
    actionMode: PackActionMode,
    isMultiPartPartial: Boolean,
    nextPartNumber: Int,
    totalParts: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val oceanic = MaterialTheme.oceanicColors
    val label = when (actionMode) {
        PackActionMode.ADD -> if (isMultiPartPartial) {
            stringResource(R.string.action_add_part_short, nextPartNumber, totalParts)
        } else {
            stringResource(R.string.action_add_short)
        }
        PackActionMode.OPEN -> stringResource(R.string.action_added_pill)
        PackActionMode.UPDATE -> stringResource(R.string.action_update_short)
    }

    when (actionMode) {
        PackActionMode.ADD -> {
            Button(
                onClick = onClick,
                shape = RoundedCornerShape(50),
                colors = ButtonDefaults.buttonColors(
                    containerColor = oceanic.mint,
                    contentColor = if (oceanic.isDark) Color(0xFF042612) else Color.White
                ),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
                modifier = modifier.height(32.dp)
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
        PackActionMode.OPEN -> {
            OutlinedButton(
                onClick = onClick,
                shape = RoundedCornerShape(50),
                border = BorderStroke(1.dp, oceanic.mint.copy(alpha = 0.42f)),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = oceanic.mint.copy(alpha = 0.14f),
                    contentColor = oceanic.mint
                ),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                modifier = modifier.height(32.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Check,
                    contentDescription = null,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
        PackActionMode.UPDATE -> {
            OutlinedButton(
                onClick = onClick,
                shape = RoundedCornerShape(50),
                border = BorderStroke(1.dp, oceanic.cyan),
                colors = ButtonDefaults.outlinedButtonColors(
                    containerColor = oceanic.cyan.copy(alpha = 0.14f),
                    contentColor = oceanic.cyan
                ),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
                modifier = modifier.height(32.dp)
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }
}

@Composable
fun HomeScreen(
    viewModel: HomeViewModel,
    onRequestNotificationPermission: () -> Unit,
    onOpenPackDetail: (String) -> Unit,
    onOpenWhatsAppVault: () -> Unit,
    onOpenTelegramPreview: (String) -> Unit,
    onOpenAdvancedSettings: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val oceanic = MaterialTheme.oceanicColors

    val selectedTab by viewModel.selectedTab.collectAsStateWithLifecycle()
    val selectedFilter by viewModel.selectedFilter.collectAsStateWithLifecycle()
    val themeMode by viewModel.themeMode.collectAsStateWithLifecycle()
    val inputText by viewModel.inputText.collectAsStateWithLifecycle()
    val searchQuery by viewModel.searchQuery.collectAsStateWithLifecycle()
    val defaultPublisherName by viewModel.defaultPublisherName.collectAsStateWithLifecycle()
    val savedTelegramPacks by viewModel.savedTelegramPacks.collectAsStateWithLifecycle()
    val autoCrashReportingEnabled by viewModel.autoCrashReportingEnabled.collectAsStateWithLifecycle()
    val developerNoticesEnabled by viewModel.developerNoticesEnabled.collectAsStateWithLifecycle()
    val privacyOnboardingCompleted by viewModel.privacyOnboardingCompleted.collectAsStateWithLifecycle()
    val isSendingIssueReport by viewModel.isSendingIssueReport.collectAsStateWithLifecycle()
    val packs by viewModel.packs.collectAsStateWithLifecycle()
    val packGroups by viewModel.packGroups.collectAsStateWithLifecycle()
    val filteredPackGroups by viewModel.filteredPackGroups.collectAsStateWithLifecycle()
    val conversionProgress by viewModel.conversionProgress.collectAsStateWithLifecycle()
    val activeImports by viewModel.activeImports.collectAsStateWithLifecycle()
    val inputValidationError by viewModel.inputValidationError.collectAsStateWithLifecycle()
    val existingPackPrompt by viewModel.existingPackPrompt.collectAsStateWithLifecycle()
    val feedbackMessage by viewModel.feedbackMessage.collectAsStateWithLifecycle()
    val availableUpdate by viewModel.availableUpdate.collectAsStateWithLifecycle()
    val bannerUpdate by viewModel.bannerUpdate.collectAsStateWithLifecycle()
    val activeNotice by viewModel.activeNotice.collectAsStateWithLifecycle()
    val inlineUpdateState by viewModel.inlineUpdateState.collectAsStateWithLifecycle()
    val isBackupBusy by viewModel.isBackupBusy.collectAsStateWithLifecycle()

    val snackbarHostState = remember { SnackbarHostState() }
    var groupPendingDelete by remember { mutableStateOf<PackGroupUiModel?>(null) }
    var showReportIssueDialog by remember { mutableStateOf(false) }
    var showCreateFromDeviceSheet by remember { mutableStateOf(false) }

    BackHandler(enabled = selectedTab != MainTab.IMPORT) {
        if (selectedTab == MainTab.PACKS && searchQuery.isNotEmpty()) {
            viewModel.clearSearch()
        } else {
            viewModel.selectTab(MainTab.IMPORT)
        }
    }

    fun handlePickedLocalUris(uris: List<Uri>) {
        if (uris.isNotEmpty()) {
            onRequestNotificationPermission()
            val trimmedUris = if (uris.size > MAX_LOCAL_IMPORT_ITEMS) {
                viewModel.showFeedback(
                    context.getString(R.string.local_media_limit_reached, MAX_LOCAL_IMPORT_ITEMS)
                )
                uris.take(MAX_LOCAL_IMPORT_ITEMS)
            } else {
                uris
            }
            viewModel.startLocalMediaImport(trimmedUris)
        }
    }

    val galleryPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickMultipleVisualMedia(MAX_LOCAL_IMPORT_ITEMS)
    ) { uris ->
        handlePickedLocalUris(uris)
    }

    val fileManagerPickerLauncher = rememberLauncherForActivityResult(
        contract = remember { LocalFileManagerGetContentContract() }
    ) { uris ->
        handlePickedLocalUris(uris)
    }

    val exportBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        if (uri != null) {
            viewModel.exportBackupToUri(uri)
        }
    }

    val restoreBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            viewModel.restoreBackupFromUri(uri)
        }
    }

    LaunchedEffect(
        conversionProgress.stage,
        conversionProgress.openDetailImmediately,
        conversionProgress.createdPackIdentifiers
    ) {
        if (conversionProgress.stage == ConversionStage.COMPLETED &&
            conversionProgress.openDetailImmediately &&
            conversionProgress.createdPackIdentifiers.isNotEmpty()
        ) {
            val targetId = conversionProgress.createdPackIdentifiers.first()
            val warn = conversionProgress.warningMessage
            viewModel.dismissProgressSheet()
            if (!warn.isNullOrBlank()) {
                viewModel.showFeedback(warn)
            }
            onOpenPackDetail(targetId)
        }
    }

    val exportController = rememberWhatsAppExportController(
        onAdded = { exportedPack, _ ->
            viewModel.markPackSyncedWithWhatsApp(exportedPack.identifier)
            viewModel.showFeedback(context.getString(R.string.whatsapp_added_toast))
        },
        onCancelled = { viewModel.refreshWhitelistStatus() },
        onWhatsAppNotInstalled = {
            viewModel.showFeedback(context.getString(R.string.whatsapp_not_installed))
        }
    )

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshWhitelistStatus()
                viewModel.recordScreenChange(selectedTab.routeLabel)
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

    fun handlePrimaryAction(group: PackGroupUiModel) {
        when (group.actionMode) {
            PackActionMode.OPEN -> onOpenPackDetail(group.primaryPart.identifier)
            PackActionMode.ADD -> {
                if (group.isMultiPart) {
                    onOpenPackDetail(group.targetDetailPackId)
                } else {
                    val pack = group.primaryPart
                    val selected = pack.stickers.filter { it.isSelected }
                    if (!StickerSelectionHelper.isExportAllowed(selected.size)) {
                        viewModel.showFeedback(context.getString(R.string.min_stickers_selection_hint))
                    } else {
                        val exportName = PackGroupHelper.formatExportPackName(pack.name, 1, 1)
                        exportController.launchExport(pack.copy(name = exportName, stickers = selected))
                    }
                }
            }
            PackActionMode.UPDATE -> {
                val targetPart = group.parts.firstOrNull { it.isAddedToWhatsApp && it.hasPendingChanges }
                    ?: group.primaryPart
                if (group.isMultiPart) {
                    onOpenPackDetail(targetPart.identifier)
                } else {
                    val selected = targetPart.stickers.filter { it.isSelected }
                    if (!StickerSelectionHelper.isExportAllowed(selected.size)) {
                        viewModel.showFeedback(context.getString(R.string.min_stickers_selection_hint))
                    } else {
                        val exportName = PackGroupHelper.formatExportPackName(targetPart.name, 1, 1)
                        exportController.launchExport(targetPart.copy(name = exportName, stickers = selected))
                    }
                }
            }
        }
    }

    fun handleExplicitExport(group: PackGroupUiModel) {
        val targetPart = when {
            !group.allAdded -> group.firstUnaddedPart ?: group.primaryPart
            group.hasPendingChanges -> group.parts.firstOrNull { it.hasPendingChanges } ?: group.primaryPart
            else -> group.primaryPart
        }
        val selected = targetPart.stickers.filter { it.isSelected }
        if (!StickerSelectionHelper.isExportAllowed(selected.size)) {
            viewModel.showFeedback(context.getString(R.string.min_stickers_selection_hint))
        } else {
            val partIndex = group.parts.indexOfFirst { it.identifier == targetPart.identifier }
                .coerceAtLeast(0) + 1
            val exportName = PackGroupHelper.formatExportPackName(
                group.baseTitle,
                partIndex,
                group.parts.size
            )
            exportController.launchExport(targetPart.copy(name = exportName, stickers = selected))
        }
    }

    Scaffold(
        containerColor = oceanic.background,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        bottomBar = {
            androidx.compose.foundation.layout.Column {
                HorizontalDivider(color = oceanic.border, thickness = 1.dp)
                NavigationBar(
                    containerColor = oceanic.surface,
                    contentColor = oceanic.textPrimary,
                    tonalElevation = 0.dp
                ) {
                    val itemColors = NavigationBarItemDefaults.colors(
                        selectedIconColor = oceanic.cyan,
                        selectedTextColor = oceanic.cyan,
                        indicatorColor = oceanic.cyan.copy(alpha = 0.16f),
                        unselectedIconColor = oceanic.textMuted,
                        unselectedTextColor = oceanic.textMuted
                    )
                    NavigationBarItem(
                        selected = selectedTab == MainTab.IMPORT,
                        onClick = { viewModel.selectTab(MainTab.IMPORT) },
                        icon = {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.Send,
                                contentDescription = stringResource(R.string.nav_import)
                            )
                        },
                        label = {
                            Text(
                                text = stringResource(R.string.nav_import),
                                maxLines = 1,
                                softWrap = false
                            )
                        },
                        colors = itemColors
                    )
                    NavigationBarItem(
                        selected = selectedTab == MainTab.PACKS,
                        onClick = { viewModel.selectTab(MainTab.PACKS) },
                        icon = {
                            Icon(
                                imageVector = Icons.Default.GridView,
                                contentDescription = stringResource(R.string.nav_packs_tab)
                            )
                        },
                        label = {
                            Text(
                                text = stringResource(R.string.nav_packs_tab),
                                maxLines = 1,
                                softWrap = false
                            )
                        },
                        colors = itemColors
                    )
                    NavigationBarItem(
                        selected = selectedTab == MainTab.SETTINGS,
                        onClick = { viewModel.selectTab(MainTab.SETTINGS) },
                        icon = {
                            Icon(
                                imageVector = Icons.Default.Settings,
                                contentDescription = stringResource(R.string.nav_settings)
                            )
                        },
                        label = {
                            Text(
                                text = stringResource(R.string.nav_settings),
                                maxLines = 1,
                                softWrap = false
                            )
                        },
                        colors = itemColors
                    )
                }
            }
        },
        contentWindowInsets = WindowInsets(0, 0, 0, 0)
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = innerPadding.calculateTopPadding())
        ) {
            when (selectedTab) {
                MainTab.IMPORT -> {
                    ImportTab(
                        inputText = inputText,
                        inputError = inputValidationError,
                        activeImports = activeImports,
                        recentPackGroups = packGroups,
                        savedTelegramPacks = savedTelegramPacks,
                        bannerUpdate = bannerUpdate,
                        activeNotice = activeNotice,
                        onViewUpdateClick = viewModel::openAvailableUpdateDialog,
                        onDismissUpdateBanner = viewModel::dismissUpdateBanner,
                        onOpenNoticeAction = { url ->
                            if (RemoteNotice.isAllowedNoticeActionUrl(url)) {
                                runCatching {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url.trim())))
                                }
                            }
                        },
                        onDismissNotice = viewModel::dismissNotice,
                        onInputChange = viewModel::onInputChanged,
                        onPasteClick = {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            val clip = cm.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty()
                            if (clip.isNotBlank()) {
                                viewModel.onInputChanged(clip.trim())
                            } else {
                                viewModel.showFeedback(context.getString(R.string.clipboard_empty))
                            }
                        },
                        onImportClick = {
                            onRequestNotificationPermission()
                            viewModel.startImport()
                        },
                        onPreviewInputClick = {
                            val parsed = viewModel.prepareTelegramPreview()
                            if (parsed != null) {
                                onOpenTelegramPreview(parsed)
                            }
                        },
                        onCancelImport = viewModel::cancelConversionById,
                        onCreateFromDeviceClick = {
                            showCreateFromDeviceSheet = true
                        },
                        onOpenVaultClick = onOpenWhatsAppVault,
                        onOpenSavedTelegramPack = { saved ->
                            onOpenTelegramPreview(saved.name)
                        },
                        onRemoveSavedTelegramPack = viewModel::removeSavedTelegramPack,
                        onClearSavedTelegramPacks = viewModel::clearSavedTelegramPacks,
                        onSeeAllPacksClick = { viewModel.selectTab(MainTab.PACKS) },
                        onGroupPrimaryAction = ::handlePrimaryAction,
                        onOpenGroupDetail = { group -> onOpenPackDetail(group.targetDetailPackId) },
                        bottomPadding = innerPadding.calculateBottomPadding()
                    )
                }

                MainTab.PACKS -> {
                    PacksTab(
                        packGroups = filteredPackGroups,
                        totalPacksCount = packGroups.size,
                        searchQuery = searchQuery,
                        selectedFilter = selectedFilter,
                        onSearchQueryChange = viewModel::onSearchQueryChanged,
                        onClearSearch = viewModel::clearSearch,
                        onFilterSelected = viewModel::onFilterSelected,
                        onGroupPrimaryAction = ::handlePrimaryAction,
                        onOpenGroupDetail = { group -> onOpenPackDetail(group.targetDetailPackId) },
                        onExportGroupToWhatsApp = ::handleExplicitExport,
                        onDeleteGroup = { group -> groupPendingDelete = group },
                        onGoToImportClick = { viewModel.selectTab(MainTab.IMPORT) },
                        bottomPadding = innerPadding.calculateBottomPadding()
                    )
                }

                MainTab.SETTINGS -> {
                    SettingsTab(
                        inlineUpdateState = inlineUpdateState,
                        themeMode = themeMode,
                        defaultPublisherName = defaultPublisherName,
                        autoCrashReportingEnabled = autoCrashReportingEnabled,
                        developerNoticesEnabled = developerNoticesEnabled,
                        hasPacksToExport = packs.isNotEmpty(),
                        isBackupBusy = isBackupBusy,
                        onCheckForUpdates = { viewModel.checkForUpdatesManually() },
                        onOpenAvailableUpdate = { release ->
                            viewModel.openAvailableUpdateDialog(release)
                        },
                        onThemeModeChange = { mode -> viewModel.setThemeMode(mode) },
                        onDefaultPublisherChange = { name -> viewModel.setDefaultPublisherName(name) },
                        onExportBackupClick = {
                            val dateStamp = SimpleDateFormat("yyyyMMdd", Locale.US).format(Date())
                            exportBackupLauncher.launch("TG2WA-Backup-$dateStamp.zip")
                        },
                        onRestoreBackupClick = {
                            restoreBackupLauncher.launch(
                                arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")
                            )
                        },
                        onAutoCrashReportingChange = { enabled ->
                            viewModel.setAutoCrashReportingEnabled(enabled)
                        },
                        onDeveloperNoticesChange = { enabled ->
                            viewModel.setDeveloperNoticesEnabled(enabled)
                        },
                        onReportIssueClick = { showReportIssueDialog = true },
                        onOpenAdvancedSettings = onOpenAdvancedSettings,
                        bottomPadding = innerPadding.calculateBottomPadding()
                    )
                }
            }
        }
    }

    if (!conversionProgress.isRunning && conversionProgress.stage != ConversionStage.IDLE) {
        ConversionProgressSheet(
            progress = conversionProgress,
            onCancel = viewModel::cancelActiveConversion,
            onDismiss = viewModel::dismissProgressSheet,
            onViewPack = { packId ->
                viewModel.dismissProgressSheet()
                onOpenPackDetail(packId)
            }
        )
    }

    existingPackPrompt?.let { prompt ->
        AlertDialog(
            onDismissRequest = viewModel::dismissExistingPackPrompt,
            containerColor = oceanic.surfaceHigh,
            title = {
                Text(stringResource(R.string.existing_pack_dialog_title))
            },
            text = {
                Text(
                    stringResource(
                        R.string.existing_pack_dialog_message,
                        prompt.packTitle
                    )
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.dismissExistingPackPrompt()
                        onOpenPackDetail(prompt.targetPackIdentifier)
                    }
                ) {
                    Text(stringResource(R.string.action_open_existing))
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        onRequestNotificationPermission()
                        viewModel.confirmForceReimport()
                    }
                ) {
                    Text(stringResource(R.string.action_reimport_anyway))
                }
            }
        )
    }

    groupPendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { groupPendingDelete = null },
            containerColor = oceanic.surfaceHigh,
            title = {
                Text(
                    if (target.isMultiPart) {
                        stringResource(R.string.delete_group_dialog_title, target.parts.size)
                    } else {
                        stringResource(R.string.delete_dialog_title)
                    }
                )
            },
            text = {
                Text(
                    if (target.isMultiPart) {
                        stringResource(
                            R.string.delete_group_dialog_message,
                            target.baseTitle,
                            target.parts.size
                        )
                    } else {
                        stringResource(R.string.delete_dialog_message, target.primaryPart.name)
                    }
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (target.isMultiPart) {
                            viewModel.deletePackGroup(target.groupKey)
                        } else {
                            viewModel.deletePack(target.primaryPart.identifier)
                        }
                        groupPendingDelete = null
                    }
                ) {
                    Text(stringResource(R.string.action_delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { groupPendingDelete = null }) {
                    Text(stringResource(R.string.action_cancel))
                }
            }
        )
    }

    if (showReportIssueDialog) {
        ReportIssueDialog(
            isSending = isSendingIssueReport,
            onSubmit = { note, category, onFailed ->
                viewModel.submitIssueReport(note, category) { success, errMsg ->
                    if (success) {
                        showReportIssueDialog = false
                    } else {
                        onFailed(errMsg)
                    }
                }
            },
            onDismiss = { showReportIssueDialog = false }
        )
    }

    availableUpdate?.let { release ->
        UpdateAvailableDialog(
            release = release,
            onUpdateClick = { target ->
                val targetUrl = target.downloadTargetUrl
                if (targetUrl.startsWith("https://", ignoreCase = true) ||
                    targetUrl.startsWith("http://", ignoreCase = true)
                ) {
                    runCatching {
                        context.startActivity(
                            Intent(Intent.ACTION_VIEW, Uri.parse(targetUrl))
                        )
                    }.onFailure {
                        viewModel.showFeedback(context.getString(R.string.update_check_failed))
                    }
                }
                viewModel.dismissUpdateDialog()
            },
            onIgnoreClick = { target ->
                viewModel.ignoreAvailableUpdate(target)
            },
            onDismiss = {
                viewModel.dismissUpdateDialog()
            }
        )
    }

    if (showCreateFromDeviceSheet) {
        CreateFromDevicePickerSheet(
            onPickGallery = {
                showCreateFromDeviceSheet = false
                galleryPickerLauncher.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
                )
            },
            onPickFiles = {
                showCreateFromDeviceSheet = false
                fileManagerPickerLauncher.launch(Unit)
            },
            onDismiss = { showCreateFromDeviceSheet = false }
        )
    }

    if (!privacyOnboardingCompleted) {
        PrivacyOnboardingSheet(
            onContinue = { crashReportsOptIn, noticesOptIn ->
                viewModel.completePrivacyOnboarding(
                    crashReportsEnabled = crashReportsOptIn,
                    developerNoticesEnabled = noticesOptIn
                )
            },
            onDismiss = viewModel::dismissPrivacyOnboarding
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PrivacyOnboardingSheet(
    onContinue: (crashReportsEnabled: Boolean, developerNoticesEnabled: Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val oceanic = MaterialTheme.oceanicColors
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { true }
    )
    var crashReportsOptIn by remember { mutableStateOf(false) }
    var developerNoticesOptIn by remember { mutableStateOf(true) }

    val switchColors = oceanicSwitchColors()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        dragHandle = null,
        containerColor = oceanic.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = oceanic.mint.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, oceanic.mint.copy(alpha = 0.4f)),
                    modifier = Modifier.size(40.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Default.Shield,
                            contentDescription = null,
                            tint = oceanic.mint,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
                Text(
                    text = stringResource(R.string.privacy_onboarding_title),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = oceanic.textPrimary
                )
            }

            Text(
                text = stringResource(R.string.privacy_onboarding_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = oceanic.textMuted
            )

            Surface(
                shape = RoundedCornerShape(14.dp),
                color = oceanic.surfaceInset,
                border = BorderStroke(1.dp, oceanic.border),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.auto_crash_reports_title),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = oceanic.textPrimary
                            )
                            Text(
                                text = stringResource(R.string.privacy_crash_reports_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = oceanic.textMuted
                            )
                        }
                        Switch(
                            checked = crashReportsOptIn,
                            onCheckedChange = { crashReportsOptIn = it },
                            colors = switchColors
                        )
                    }

                    HorizontalDivider(color = oceanic.border, thickness = 1.dp)

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            Text(
                                text = stringResource(R.string.developer_notices_title),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = oceanic.textPrimary
                            )
                            Text(
                                text = stringResource(R.string.developer_notices_desc),
                                style = MaterialTheme.typography.bodySmall,
                                color = oceanic.textMuted
                            )
                        }
                        Switch(
                            checked = developerNoticesOptIn,
                            onCheckedChange = { developerNoticesOptIn = it },
                            colors = switchColors
                        )
                    }
                }
            }

            Text(
                text = stringResource(R.string.privacy_updates_note),
                style = MaterialTheme.typography.labelSmall,
                color = oceanic.textMuted
            )

            Button(
                onClick = { onContinue(crashReportsOptIn, developerNoticesOptIn) },
                shape = RoundedCornerShape(50),
                colors = ButtonDefaults.buttonColors(
                    containerColor = oceanic.mint,
                    contentColor = oceanic.onAccent
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
            ) {
                Text(
                    text = stringResource(R.string.privacy_onboarding_continue),
                    fontWeight = FontWeight.Bold
                )
            }
        }
    }
}

internal const val MAX_LOCAL_IMPORT_ITEMS = 120

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CreateFromDevicePickerSheet(
    onPickGallery: () -> Unit,
    onPickFiles: () -> Unit,
    onDismiss: () -> Unit
) {
    val oceanic = MaterialTheme.oceanicColors
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = oceanic.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = stringResource(R.string.create_from_device_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = oceanic.textPrimary
            )

            OceanicCard(onClick = onPickGallery) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = oceanic.cyan.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, oceanic.cyan.copy(alpha = 0.35f)),
                        modifier = Modifier.size(42.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.PhotoLibrary,
                                contentDescription = null,
                                tint = oceanic.cyan,
                                modifier = Modifier.size(21.dp)
                            )
                        }
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.picker_gallery_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = oceanic.textPrimary
                        )
                        Text(
                            text = stringResource(R.string.picker_gallery_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = oceanic.textMuted
                        )
                    }
                }
            }

            OceanicCard(onClick = onPickFiles) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(12.dp),
                        color = oceanic.mint.copy(alpha = 0.14f),
                        border = BorderStroke(1.dp, oceanic.mint.copy(alpha = 0.35f)),
                        modifier = Modifier.size(42.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                imageVector = Icons.Default.FolderOpen,
                                contentDescription = null,
                                tint = oceanic.mint,
                                modifier = Modifier.size(21.dp)
                            )
                        }
                    }
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.picker_files_title),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = oceanic.textPrimary
                        )
                        Text(
                            text = stringResource(R.string.picker_files_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = oceanic.textMuted
                        )
                    }
                }
            }

            Spacer(Modifier.height(4.dp))
        }
    }
}

internal class LocalFileManagerGetContentContract : ActivityResultContract<Unit, List<Uri>>() {
    override fun createIntent(context: Context, input: Unit): Intent {
        return Intent(Intent.ACTION_GET_CONTENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
            putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            putExtra(Intent.EXTRA_LOCAL_ONLY, false)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                putExtra(
                    DocumentsContract.EXTRA_INITIAL_URI,
                    DocumentsContract.buildRootUri(
                        "com.android.providers.downloads.documents",
                        "downloads"
                    )
                )
            }
        }
    }

    override fun parseResult(resultCode: Int, intent: Intent?): List<Uri> {
        if (resultCode != Activity.RESULT_OK || intent == null) return emptyList()
        val uris = LinkedHashSet<Uri>()
        intent.clipData?.let { clip ->
            for (i in 0 until clip.itemCount) {
                clip.getItemAt(i).uri?.let { uris.add(it) }
            }
        }
        intent.data?.let { uris.add(it) }
        return uris.toList()
    }
}
