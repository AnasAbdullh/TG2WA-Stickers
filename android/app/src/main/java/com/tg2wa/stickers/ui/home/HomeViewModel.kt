package com.tg2wa.stickers.ui.home

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.tg2wa.stickers.BuildConfig
import com.tg2wa.stickers.R
import com.tg2wa.stickers.SavedTelegramPackRecord
import com.tg2wa.stickers.TG2WAApplication
import com.tg2wa.stickers.data.remote.ProxyApiClient
import com.tg2wa.stickers.domain.converter.MediaFileValidator
import com.tg2wa.stickers.domain.model.ConversionProgress
import com.tg2wa.stickers.domain.model.ConversionStage
import com.tg2wa.stickers.domain.model.StickerPack
import com.tg2wa.stickers.domain.splitter.PackGroupHelper
import com.tg2wa.stickers.domain.splitter.PackGroupUiModel
import com.tg2wa.stickers.reporting.CrashReportManager
import com.tg2wa.stickers.reporting.ReportSendException
import com.tg2wa.stickers.reporting.UserIssueDiagnosticContext
import com.tg2wa.stickers.ui.theme.ThemeMode
import com.tg2wa.stickers.update.LatestReleaseInfo
import com.tg2wa.stickers.update.RemoteNotice
import com.tg2wa.stickers.update.UpdateCheckOutcome
import com.tg2wa.stickers.util.UriMediaCopier
import com.tg2wa.stickers.util.isNetworkAvailable
import com.tg2wa.stickers.whatsapp.WhitelistCheck
import com.tg2wa.stickers.worker.PackConversionWorker
import java.io.File
import java.util.Collections
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.UUID

enum class MainTab(val routeLabel: String) {
    IMPORT("Import"),
    PACKS("Packs"),
    SETTINGS("Settings")
}

enum class PackFilter {
    ALL,
    ADDED,
    ANIMATED,
    STATIC
}

enum class IssueCategory(val label: String) {
    CONVERSION("Conversion"),
    WHATSAPP_ADD("WhatsApp Add"),
    UI_DISPLAY("UI / Display"),
    SUGGESTION("Suggestion")
}

sealed interface InlineUpdateState {
    data object Idle : InlineUpdateState
    data object Checking : InlineUpdateState
    data class UpToDate(val version: String) : InlineUpdateState
    data class UpdateAvailable(val release: LatestReleaseInfo) : InlineUpdateState
    data object Error : InlineUpdateState
}

enum class TelegramImportDecision {
    ALREADY_IMPORTING,
    EXISTS_IN_DB,
    PROCEED
}

data class ExistingPackPrompt(
    val packName: String,
    val packTitle: String,
    val targetPackIdentifier: String
)

class HomeViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as TG2WAApplication
    private val repository = app.container.repository
    private val proxySettings = app.container.proxySettings
    private val backupManager = app.container.backupManager
    private val updateChecker = app.container.updateChecker
    private val remoteNoticeFetcher = app.container.remoteNoticeFetcher
    private val crashReportManager = app.container.crashReportManager
    private val workManager = WorkManager.getInstance(application)

    private val _selectedTab = MutableStateFlow(MainTab.IMPORT)
    val selectedTab: StateFlow<MainTab> = _selectedTab.asStateFlow()

    private val _selectedFilter = MutableStateFlow(PackFilter.ALL)
    val selectedFilter: StateFlow<PackFilter> = _selectedFilter.asStateFlow()

    private val _inputText = MutableStateFlow("")
    val inputText: StateFlow<String> = _inputText.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _proxyBaseUrl = MutableStateFlow(proxySettings.getProxyBaseUrl())
    val proxyBaseUrl: StateFlow<String> = _proxyBaseUrl.asStateFlow()

    private val _customBotToken = MutableStateFlow(proxySettings.getCustomBotToken())
    val customBotToken: StateFlow<String> = _customBotToken.asStateFlow()

    private val _autoCrashReportingEnabled = MutableStateFlow(proxySettings.isAutoCrashReportingEnabled())
    val autoCrashReportingEnabled: StateFlow<Boolean> = _autoCrashReportingEnabled.asStateFlow()

    val developerNoticesEnabled: StateFlow<Boolean> = proxySettings.developerNoticesEnabledFlow
    val privacyOnboardingCompleted: StateFlow<Boolean> = proxySettings.privacyOnboardingCompletedFlow

    private val _themeMode = MutableStateFlow(proxySettings.getThemeMode())
    val themeMode: StateFlow<ThemeMode> = _themeMode.asStateFlow()

    val defaultPublisherName: StateFlow<String> = proxySettings.defaultPublisherFlow
    val savedTelegramPacks: StateFlow<List<SavedTelegramPackRecord>> = proxySettings.savedTelegramPacksFlow

    private val _isSendingIssueReport = MutableStateFlow(false)
    val isSendingIssueReport: StateFlow<Boolean> = _isSendingIssueReport.asStateFlow()

    private val _isBackupBusy = MutableStateFlow(false)
    val isBackupBusy: StateFlow<Boolean> = _isBackupBusy.asStateFlow()

    private val _conversionProgress = MutableStateFlow(ConversionProgress())
    val conversionProgress: StateFlow<ConversionProgress> = _conversionProgress.asStateFlow()

    private val _inputValidationError = MutableStateFlow<String?>(null)
    val inputValidationError: StateFlow<String?> = _inputValidationError.asStateFlow()

    private val _existingPackPrompt = MutableStateFlow<ExistingPackPrompt?>(null)
    val existingPackPrompt: StateFlow<ExistingPackPrompt?> = _existingPackPrompt.asStateFlow()

    private val _pendingImportSeeds = MutableStateFlow<Map<UUID, ConversionProgress>>(emptyMap())
    private val cancelledStagingIds = Collections.synchronizedSet(HashSet<UUID>())
    private val handledTerminalWorkIds = HashSet<UUID>()
    private var initialWorkSnapshotSeen = false
    private val conversionWorkInfosFlow =
        workManager.getWorkInfosByTagFlow(PackConversionWorker.TAG_CONVERSION)

    val activeImports: StateFlow<List<ConversionProgress>> = combine(
        conversionWorkInfosFlow,
        _pendingImportSeeds
    ) { infos, seeds ->
        val byId = infos.associateBy { it.id }
        val activeFromWork = infos
            .filter { !it.state.isFinished }
            .sortedWith(compareBy<WorkInfo> { it.state != WorkInfo.State.RUNNING })
            .map { info -> mapActiveWorkInfo(info, seeds[info.id]) }

        val pendingOnly = seeds.entries
            .filter { (id, _) -> id !in byId }
            .map { (_, seed) -> seed }

        (activeFromWork + pendingOnly).distinctBy { it.workId }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _whitelistRefreshTick = MutableStateFlow(0)
    private val _whitelistCache = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    private var lastForcedWhitelistTick = 0
    private val _feedbackMessage = MutableStateFlow<String?>(null)
    val feedbackMessage: StateFlow<String?> = _feedbackMessage.asStateFlow()

    private val _navigateHomeEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val navigateHomeEvents: SharedFlow<Unit> = _navigateHomeEvents.asSharedFlow()

    private val _availableUpdate = MutableStateFlow<LatestReleaseInfo?>(null)
    val availableUpdate: StateFlow<LatestReleaseInfo?> = _availableUpdate.asStateFlow()

    private val _bannerUpdate = MutableStateFlow<LatestReleaseInfo?>(null)
    val bannerUpdate: StateFlow<LatestReleaseInfo?> = _bannerUpdate.asStateFlow()

    private val _activeNotice = MutableStateFlow<RemoteNotice?>(null)
    val activeNotice: StateFlow<RemoteNotice?> = _activeNotice.asStateFlow()

    private val _isCheckingForUpdates = MutableStateFlow(false)
    val isCheckingForUpdates: StateFlow<Boolean> = _isCheckingForUpdates.asStateFlow()

    private val _inlineUpdateState = MutableStateFlow<InlineUpdateState>(InlineUpdateState.Idle)
    val inlineUpdateState: StateFlow<InlineUpdateState> = _inlineUpdateState.asStateFlow()

    private var currentActiveScreen: String = MainTab.IMPORT.routeLabel

    val packs: StateFlow<List<StickerPack>> = combine(
        repository.observeAllPacks(),
        _whitelistCache
    ) { list, cache ->
        list.map { pack ->
            pack.copy(isAddedToWhatsApp = cache[pack.identifier] ?: false)
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val packGroups: StateFlow<List<PackGroupUiModel>> = packs
        .map { PackGroupHelper.groupPacks(it) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val filteredPackGroups: StateFlow<List<PackGroupUiModel>> = combine(
        packGroups,
        _searchQuery,
        _selectedFilter
    ) { groups, query, filter ->
        filterGroupsByQueryAndChip(groups, query, filter)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val filteredPacks: StateFlow<List<StickerPack>> = combine(
        packs,
        _searchQuery
    ) { allPacks, query ->
        filterPacks(allPacks, query)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    init {
        observeWhitelistStatuses()
        observeAllConversionWork()
        checkForUpdatesInBackground()
        if (proxySettings.isDeveloperNoticesEnabled()) {
            fetchRemoteNoticeInBackground()
        }
    }

    private fun observeWhitelistStatuses() {
        viewModelScope.launch {
            combine(repository.observeAllPacks(), _whitelistRefreshTick) { list, tick ->
                list to tick
            }.collectLatest { (list, tick) ->
                val forceRefresh = tick != lastForcedWhitelistTick
                lastForcedWhitelistTick = tick
                val currentIds = list.map { it.identifier }.toSet()
                val currentCache = _whitelistCache.value
                val pruned = currentCache.filterKeys { it in currentIds }
                if (pruned.size != currentCache.size) {
                    _whitelistCache.value = pruned
                }
                val idsToCheck = if (forceRefresh) {
                    list.map { it.identifier }
                } else {
                    list.map { it.identifier }.filter { it !in pruned }
                }
                if (idsToCheck.isEmpty()) return@collectLatest

                val resolved = withContext(Dispatchers.IO) {
                    coroutineScope {
                        val semaphore = Semaphore(4)
                        idsToCheck.map { id ->
                            async {
                                semaphore.withPermit {
                                    id to WhitelistCheck.isWhitelisted(app, id)
                                }
                            }
                        }.awaitAll().toMap()
                    }
                }
                val updated = _whitelistCache.value.toMutableMap().apply {
                    putAll(resolved)
                }.filterKeys { it in currentIds }
                if (updated != _whitelistCache.value) {
                    _whitelistCache.value = updated
                }
            }
        }
    }

    private fun observeAllConversionWork() {
        viewModelScope.launch {
            conversionWorkInfosFlow.collect { infos ->
                if (!initialWorkSnapshotSeen) {
                    initialWorkSnapshotSeen = true
                    infos.filter { it.state.isFinished }.forEach { handledTerminalWorkIds.add(it.id) }
                    return@collect
                }

                for (info in infos) {
                    if (!info.state.isFinished) continue
                    val seed = _pendingImportSeeds.value[info.id]
                    if (seed != null) {
                        _pendingImportSeeds.value = _pendingImportSeeds.value - info.id
                    }
                    if (!handledTerminalWorkIds.add(info.id)) continue

                    when (info.state) {
                        WorkInfo.State.SUCCEEDED -> {
                            val out = info.outputData
                            val ids = out.getStringArray(PackConversionWorker.KEY_CREATED_PACK_IDS)
                                ?.toList()
                                ?: emptyList()
                            val isLocalImport =
                                out.getString(PackConversionWorker.KEY_IMPORT_MODE) == PackConversionWorker.MODE_LOCAL
                            _conversionProgress.value = ConversionProgress(
                                workId = info.id.toString(),
                                packName = out.getString(PackConversionWorker.KEY_PACK_NAME).orEmpty(),
                                packTitle = out.getString(PackConversionWorker.KEY_PACK_TITLE).orEmpty(),
                                stage = ConversionStage.COMPLETED,
                                current = 1,
                                total = 1,
                                message = app.getString(R.string.worker_conversion_complete),
                                createdPackIdentifiers = ids,
                                warningMessage = out.getString(PackConversionWorker.KEY_WARNING),
                                openDetailImmediately = isLocalImport
                            )
                            refreshWhitelistStatus()
                        }

                        WorkInfo.State.FAILED -> {
                            val err = info.outputData.getString(PackConversionWorker.KEY_ERROR)
                                ?: app.getString(R.string.worker_conversion_failed)
                            _conversionProgress.value = ConversionProgress(
                                workId = info.id.toString(),
                                packName = seed?.packName.orEmpty(),
                                packTitle = seed?.packTitle.orEmpty(),
                                stage = ConversionStage.FAILED,
                                errorMessage = err
                            )
                        }

                        WorkInfo.State.CANCELLED -> {
                            if (_conversionProgress.value.workId == info.id.toString()) {
                                _conversionProgress.value = ConversionProgress(stage = ConversionStage.IDLE)
                            }
                            _feedbackMessage.value = app.getString(R.string.import_cancelled)
                        }

                        else -> Unit
                    }
                }
            }
        }
    }

    private fun mapActiveWorkInfo(info: WorkInfo, seed: ConversionProgress?): ConversionProgress {
        val p = info.progress
        val stageName = p.getString(PackConversionWorker.KEY_STAGE)
        val stage = runCatching {
            if (stageName != null) ConversionStage.valueOf(stageName)
            else seed?.stage ?: ConversionStage.FETCHING_METADATA
        }.getOrDefault(seed?.stage ?: ConversionStage.FETCHING_METADATA)

        return ConversionProgress(
            workId = info.id.toString(),
            packName = p.getString(PackConversionWorker.KEY_PACK_NAME).orEmpty().ifBlank {
                seed?.packName.orEmpty()
            },
            packTitle = p.getString(PackConversionWorker.KEY_PACK_TITLE).orEmpty().ifBlank {
                seed?.packTitle.orEmpty()
            },
            stage = stage,
            current = p.getInt(PackConversionWorker.KEY_CURRENT, seed?.current ?: 0),
            total = p.getInt(PackConversionWorker.KEY_TOTAL, seed?.total ?: 0),
            message = p.getString(PackConversionWorker.KEY_MESSAGE).orEmpty().ifBlank {
                seed?.message ?: app.getString(R.string.progress_preparing)
            }
        )
    }

    fun selectTab(tab: MainTab) {
        if (_selectedTab.value != tab) {
            _selectedTab.value = tab
            recordScreenChange(tab.routeLabel)
        }
    }

    fun recordScreenChange(screenName: String) {
        currentActiveScreen = screenName
        CrashReportManager.recordDiagnostic("nav: $screenName")
    }

    fun onFilterSelected(filter: PackFilter) {
        _selectedFilter.value = filter
    }

    fun onInputChanged(value: String) {
        _inputText.value = value
        if (_inputValidationError.value != null) {
            _inputValidationError.value = null
        }
    }

    fun onSearchQueryChanged(value: String) {
        _searchQuery.value = value
    }

    fun clearSearch() {
        _searchQuery.value = ""
    }

    companion object {
        fun filterGroupsByQueryAndChip(
            groups: List<PackGroupUiModel>,
            query: String,
            filter: PackFilter
        ): List<PackGroupUiModel> {
            val searched = PackGroupHelper.filterGroups(groups, query)
            return when (filter) {
                PackFilter.ALL -> searched
                PackFilter.ADDED -> searched.filter { it.addedCount > 0 }
                PackFilter.ANIMATED -> searched.filter { it.hasAnimated }
                PackFilter.STATIC -> searched.filter { it.hasStatic && !it.hasAnimated }
            }
        }

        fun resolveInlineUpdateState(
            outcome: UpdateCheckOutcome,
            currentVersion: String = BuildConfig.VERSION_NAME
        ): InlineUpdateState = when (outcome) {
            is UpdateCheckOutcome.UpdateAvailable -> InlineUpdateState.UpdateAvailable(outcome.release)
            UpdateCheckOutcome.UpToDate -> InlineUpdateState.UpToDate(currentVersion)
            UpdateCheckOutcome.Ignored, UpdateCheckOutcome.Failed -> InlineUpdateState.Error
        }

        fun filterPacks(packs: List<StickerPack>, query: String): List<StickerPack> {
            val trimmed = query.trim()
            if (trimmed.isEmpty()) return packs
            return packs.filter { pack ->
                pack.name.contains(trimmed, ignoreCase = true) ||
                    pack.publisher.contains(trimmed, ignoreCase = true)
            }
        }

        internal fun evaluateTelegramImportDecision(
            isAlreadyImporting: Boolean,
            existsInDatabase: Boolean,
            forceReimport: Boolean
        ): TelegramImportDecision = when {
            isAlreadyImporting -> TelegramImportDecision.ALREADY_IMPORTING
            existsInDatabase && !forceReimport -> TelegramImportDecision.EXISTS_IN_DB
            else -> TelegramImportDecision.PROCEED
        }
    }

    fun updateProxyAndToken(newUrl: String, newBotToken: String): Boolean {
        val cleanedUrl = newUrl.trim().trimEnd('/')
        if (cleanedUrl.isNotEmpty() && !ProxyApiClient.isValidProxyBaseUrl(cleanedUrl)) {
            _feedbackMessage.value = app.getString(R.string.proxy_invalid_url)
            return false
        }
        proxySettings.setProxyBaseUrl(cleanedUrl)
        proxySettings.setCustomBotToken(newBotToken)
        app.container.proxyRouter.resetCooldown()
        _proxyBaseUrl.value = proxySettings.getProxyBaseUrl()
        _customBotToken.value = proxySettings.getCustomBotToken()
        _feedbackMessage.value = app.getString(R.string.settings_saved)
        return true
    }

    fun resetProxyBaseUrl(): String {
        val defaultUrl = proxySettings.resetProxyBaseUrl()
        app.container.proxyRouter.resetCooldown()
        _proxyBaseUrl.value = defaultUrl
        _feedbackMessage.value = app.getString(R.string.proxy_reset_done)
        return defaultUrl
    }

    fun setAutoCrashReportingEnabled(enabled: Boolean) {
        proxySettings.setAutoCrashReportingEnabled(enabled)
        _autoCrashReportingEnabled.value = enabled
    }

    fun setThemeMode(mode: ThemeMode) {
        proxySettings.setThemeMode(mode)
        _themeMode.value = mode
        CrashReportManager.recordDiagnostic("theme: ${mode.storageValue}")
    }

    fun setDefaultPublisherName(name: String) {
        proxySettings.setDefaultPublisherName(name)
        _feedbackMessage.value = app.getString(R.string.settings_saved)
    }

    fun removeSavedTelegramPack(name: String) {
        proxySettings.removeSavedTelegramPack(name)
    }

    fun clearSavedTelegramPacks() {
        proxySettings.clearSavedTelegramPacks()
    }

    fun parsePackNameOrShowError(rawInput: String = _inputText.value): String? {
        val parsed = ProxyApiClient.parseStrictPackLink(rawInput)
        if (parsed == null) {
            _inputValidationError.value = app.getString(R.string.invalid_pack_link_inline)
        } else {
            _inputValidationError.value = null
        }
        return parsed
    }

    fun prepareTelegramPreview(rawInput: String = _inputText.value): String? {
        val parsed = parsePackNameOrShowError(rawInput) ?: return null
        if (!isNetworkAvailable(app)) {
            _feedbackMessage.value = app.getString(R.string.error_no_internet)
            return null
        }
        return parsed
    }

    fun submitIssueReport(
        userNote: String,
        category: IssueCategory? = null,
        onResult: (success: Boolean, errorMessage: String?) -> Unit
    ) {
        val trimmed = userNote.trim()
        if (trimmed.isEmpty() || _isSendingIssueReport.value) return
        viewModelScope.launch {
            _isSendingIssueReport.value = true
            try {
                val whatsappVariants = withContext(Dispatchers.IO) {
                    buildList {
                        if (WhitelistCheck.isPackageInstalled(app, WhitelistCheck.CONSUMER_WHATSAPP_PACKAGE_NAME)) {
                            add("WhatsApp")
                        }
                        if (WhitelistCheck.isPackageInstalled(app, WhitelistCheck.SMB_WHATSAPP_PACKAGE_NAME)) {
                            add("WhatsApp Business")
                        }
                    }
                }
                val connectionMode = if (proxySettings.getCustomBotToken().isNotBlank()) {
                    "Custom Bot Token"
                } else {
                    "Default Proxy"
                }
                val diagnosticContext = UserIssueDiagnosticContext(
                    category = category?.label,
                    activeScreen = currentActiveScreen,
                    savedPacksCount = packs.value.size,
                    connectionMode = connectionMode,
                    whatsappVariants = whatsappVariants
                )
                crashReportManager.submitUserIssue(trimmed, diagnosticContext).fold(
                    onSuccess = {
                        _feedbackMessage.value = app.getString(R.string.report_issue_sent_toast)
                        onResult(true, null)
                    },
                    onFailure = { err ->
                        val msgRes = if ((err as? ReportSendException)?.isRateLimited == true) {
                            R.string.report_issue_rate_limited_toast
                        } else {
                            R.string.report_issue_failed_toast
                        }
                        val errMsg = app.getString(msgRes)
                        _feedbackMessage.value = errMsg
                        onResult(false, errMsg)
                    }
                )
            } finally {
                _isSendingIssueReport.value = false
            }
        }
    }

    fun exportBackupToUri(uri: Uri) {
        if (_isBackupBusy.value) return
        viewModelScope.launch {
            _isBackupBusy.value = true
            try {
                val result = withContext(Dispatchers.IO) {
                    app.contentResolver.openOutputStream(uri)?.use { out ->
                        backupManager.exportBackup(out)
                    } ?: Result.failure(IllegalStateException("Could not open backup destination"))
                }
                _feedbackMessage.value = result.fold(
                    onSuccess = { count -> app.getString(R.string.backup_export_success, count) },
                    onFailure = { app.getString(R.string.backup_export_failed) }
                )
            } finally {
                _isBackupBusy.value = false
            }
        }
    }

    fun restoreBackupFromUri(uri: Uri) {
        if (_isBackupBusy.value) return
        viewModelScope.launch {
            _isBackupBusy.value = true
            try {
                val result = withContext(Dispatchers.IO) {
                    app.contentResolver.openInputStream(uri)?.use { input ->
                        backupManager.restoreBackup(input)
                    } ?: Result.failure(IllegalStateException("Could not open backup file"))
                }
                result.fold(
                    onSuccess = { count ->
                        refreshWhitelistStatus()
                        _feedbackMessage.value = app.getString(R.string.backup_restore_success, count)
                    },
                    onFailure = {
                        _feedbackMessage.value = app.getString(R.string.backup_restore_failed)
                    }
                )
            } finally {
                _isBackupBusy.value = false
            }
        }
    }

    fun startLocalMediaImport(uris: List<Uri>, fromExternalIntent: Boolean = false) {
        if (uris.isEmpty()) return
        if (fromExternalIntent) {
            _selectedTab.value = MainTab.IMPORT
            _navigateHomeEvents.tryEmit(Unit)
        }
        CrashReportManager.recordDiagnostic("import: start (mode=LOCAL, count=${uris.size})")

        val packTitle = app.getString(R.string.local_pack_default_title)
        val sourceKey = "custom_${System.currentTimeMillis()}"
        val stagingId = UUID.randomUUID()
        _pendingImportSeeds.value = _pendingImportSeeds.value + (
            stagingId to ConversionProgress(
                workId = stagingId.toString(),
                packName = sourceKey,
                packTitle = packTitle,
                stage = ConversionStage.CONVERTING,
                current = 0,
                total = uris.size,
                message = app.getString(R.string.local_importing_files)
            )
        )

        viewModelScope.launch {
            val validUris = withContext(Dispatchers.IO) {
                uris.filter { MediaFileValidator.isValidSupportedMedia(app, it) }
            }
            if (stagingId in cancelledStagingIds) {
                cancelledStagingIds.remove(stagingId)
                _pendingImportSeeds.value = _pendingImportSeeds.value - stagingId
                return@launch
            }
            if (validUris.isEmpty()) {
                _pendingImportSeeds.value = _pendingImportSeeds.value - stagingId
                _feedbackMessage.value = app.getString(R.string.error_invalid_or_corrupted_media)
                return@launch
            }
            if (validUris.size < uris.size) {
                _feedbackMessage.value = app.getString(R.string.error_invalid_or_corrupted_media)
            }

            val stagedDir = File(app.cacheDir, "local_import_${UUID.randomUUID()}")
            val copiedFiles = withContext(Dispatchers.IO) {
                UriMediaCopier.copyUrisToDirectory(app, validUris, stagedDir)
            }
            if (stagingId in cancelledStagingIds) {
                cancelledStagingIds.remove(stagingId)
                _pendingImportSeeds.value = _pendingImportSeeds.value - stagingId
                stagedDir.deleteRecursively()
                return@launch
            }
            if (copiedFiles.isEmpty()) {
                stagedDir.deleteRecursively()
                _pendingImportSeeds.value = _pendingImportSeeds.value - stagingId
                _feedbackMessage.value = app.getString(R.string.error_invalid_or_corrupted_media)
                return@launch
            }

            val request = OneTimeWorkRequestBuilder<PackConversionWorker>()
                .addTag(PackConversionWorker.TAG_CONVERSION)
                .addTag(PackConversionWorker.TAG_LOCAL_IMPORT_ACTIVE)
                .setInputData(
                    workDataOf(
                        PackConversionWorker.KEY_IMPORT_MODE to PackConversionWorker.MODE_LOCAL,
                        PackConversionWorker.KEY_LOCAL_INPUT_DIR to stagedDir.absolutePath,
                        PackConversionWorker.KEY_PACK_INPUT to sourceKey,
                        PackConversionWorker.KEY_PACK_TITLE to packTitle
                    )
                )
                .build()

            val remaining = _pendingImportSeeds.value - stagingId
            _pendingImportSeeds.value = remaining + (
                request.id to ConversionProgress(
                    workId = request.id.toString(),
                    packName = sourceKey,
                    packTitle = packTitle,
                    stage = ConversionStage.CONVERTING,
                    current = 0,
                    total = copiedFiles.size,
                    message = app.getString(R.string.worker_converting, 0, copiedFiles.size)
                )
            )

            workManager.enqueueUniqueWork(
                PackConversionWorker.UNIQUE_LOCAL_CONVERSION_WORK_NAME,
                ExistingWorkPolicy.APPEND_OR_REPLACE,
                request
            )
        }
    }

    fun startImport(
        rawInput: String = _inputText.value,
        fromExternalIntent: Boolean = false,
        forceReimport: Boolean = false
    ) {
        val parsed = if (fromExternalIntent || forceReimport) {
            ProxyApiClient.parsePackName(rawInput, allowRawSetName = true)
        } else {
            ProxyApiClient.parseStrictPackLink(rawInput)
        }
        if (parsed == null) {
            if (fromExternalIntent) {
                _feedbackMessage.value = app.getString(R.string.invalid_pack_link_inline)
            } else {
                _inputValidationError.value = app.getString(R.string.invalid_pack_link_inline)
            }
            return
        }
        _inputValidationError.value = null
        if (fromExternalIntent) {
            _selectedTab.value = MainTab.IMPORT
            _navigateHomeEvents.tryEmit(Unit)
        }
        if (!isNetworkAvailable(app)) {
            _feedbackMessage.value = app.getString(R.string.error_no_internet)
            return
        }

        viewModelScope.launch {
            val workName = PackConversionWorker.telegramWorkName(parsed)
            val existingWorkInfos = workManager
                .getWorkInfosForUniqueWorkFlow(workName)
                .firstOrNull()
                .orEmpty()
            val alreadyInFlight = existingWorkInfos.any { !it.state.isFinished }

            val existingPacks = if (!alreadyInFlight && !forceReimport) {
                repository.findExistingPacksBySourceTelegramName(parsed)
            } else {
                emptyList()
            }

            when (evaluateTelegramImportDecision(alreadyInFlight, existingPacks.isNotEmpty(), forceReimport)) {
                TelegramImportDecision.ALREADY_IMPORTING -> {
                    _feedbackMessage.value = app.getString(R.string.import_already_in_progress)
                    return@launch
                }

                TelegramImportDecision.EXISTS_IN_DB -> {
                    val primary = existingPacks.first()
                    _existingPackPrompt.value = ExistingPackPrompt(
                        packName = parsed,
                        packTitle = primary.name.ifBlank { parsed },
                        targetPackIdentifier = primary.identifier
                    )
                    return@launch
                }

                TelegramImportDecision.PROCEED -> Unit
            }

            CrashReportManager.recordDiagnostic("import: start (mode=TELEGRAM, force=$forceReimport)")
            val request = OneTimeWorkRequestBuilder<PackConversionWorker>()
                .addTag(PackConversionWorker.TAG_CONVERSION)
                .addTag(PackConversionWorker.TAG_TELEGRAM_IMPORT_ACTIVE)
                .setInputData(
                    workDataOf(
                        PackConversionWorker.KEY_PACK_INPUT to parsed,
                        PackConversionWorker.KEY_PROXY_URL to proxySettings.getCustomProxyBaseUrl().orEmpty()
                    )
                )
                .build()

            val seed = ConversionProgress(
                workId = request.id.toString(),
                packName = parsed,
                packTitle = parsed,
                stage = ConversionStage.FETCHING_METADATA,
                message = app.getString(R.string.import_starting, parsed)
            )
            _pendingImportSeeds.value = _pendingImportSeeds.value + (request.id to seed)
            if (!forceReimport && !fromExternalIntent) {
                _inputText.value = ""
            }

            val policy = if (forceReimport) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP
            workManager.enqueueUniqueWork(workName, policy, request)
        }
    }

    fun dismissExistingPackPrompt() {
        _existingPackPrompt.value = null
    }

    fun confirmForceReimport() {
        val prompt = _existingPackPrompt.value ?: return
        _existingPackPrompt.value = null
        startImport(
            rawInput = prompt.packName,
            fromExternalIntent = false,
            forceReimport = true
        )
    }

    fun cancelConversionById(workId: String?) {
        val uuid = runCatching { workId?.let(UUID::fromString) }.getOrNull() ?: return
        cancelledStagingIds.add(uuid)
        _pendingImportSeeds.value = _pendingImportSeeds.value - uuid
        workManager.cancelWorkById(uuid)
        if (_conversionProgress.value.workId == workId) {
            _conversionProgress.value = ConversionProgress(stage = ConversionStage.IDLE)
        }
    }

    fun cancelActiveConversion() {
        val currentWorkId = _conversionProgress.value.workId
        if (!currentWorkId.isNullOrBlank()) {
            cancelConversionById(currentWorkId)
            return
        }
        activeImports.value.forEach { item ->
            item.workId?.let { cancelConversionById(it) }
        }
    }

    fun dismissProgressSheet() {
        _conversionProgress.value = ConversionProgress(stage = ConversionStage.IDLE)
    }

    fun deletePack(identifier: String) {
        viewModelScope.launch {
            repository.deletePack(identifier)
            _feedbackMessage.value = app.getString(R.string.pack_deleted_toast)
        }
    }

    fun deletePackGroup(groupKey: String) {
        viewModelScope.launch {
            repository.deletePackGroup(groupKey)
            _feedbackMessage.value = app.getString(R.string.pack_deleted_toast)
        }
    }

    fun markPackSyncedWithWhatsApp(identifier: String) {
        viewModelScope.launch {
            repository.markPackSyncedWithWhatsApp(identifier)
            refreshWhitelistStatus()
        }
    }

    fun refreshWhitelistStatus() {
        _whitelistRefreshTick.value += 1
    }

    fun showFeedback(message: String) {
        _feedbackMessage.value = message
    }

    fun clearFeedback() {
        _feedbackMessage.value = null
    }

    private fun checkForUpdatesInBackground() {
        viewModelScope.launch {
            val outcome = updateChecker.checkForUpdates(ignoreIgnoredPreference = false)
            if (outcome is UpdateCheckOutcome.UpdateAvailable) {
                _availableUpdate.value = outcome.release
                if (!updateChecker.isBannerDismissed(outcome.release.resolvedTagName)) {
                    _bannerUpdate.value = outcome.release
                }
                _inlineUpdateState.value = InlineUpdateState.UpdateAvailable(outcome.release)
                CrashReportManager.recordDiagnostic("update: available v${outcome.release.resolvedVersion}")
            } else if (outcome is UpdateCheckOutcome.UpToDate) {
                _inlineUpdateState.value = InlineUpdateState.UpToDate(BuildConfig.VERSION_NAME)
            }
        }
    }

    private fun fetchRemoteNoticeInBackground() {
        if (!proxySettings.isDeveloperNoticesEnabled()) {
            _activeNotice.value = null
            return
        }
        viewModelScope.launch {
            val notice = remoteNoticeFetcher.fetchActiveNotice()
            if (notice != null && proxySettings.isDeveloperNoticesEnabled()) {
                _activeNotice.value = notice
            }
        }
    }

    fun setDeveloperNoticesEnabled(enabled: Boolean) {
        proxySettings.setDeveloperNoticesEnabled(enabled)
        if (enabled) {
            fetchRemoteNoticeInBackground()
        } else {
            _activeNotice.value = null
        }
    }

    fun completePrivacyOnboarding(
        crashReportsEnabled: Boolean,
        developerNoticesEnabled: Boolean
    ) {
        proxySettings.setAutoCrashReportingEnabled(crashReportsEnabled)
        _autoCrashReportingEnabled.value = crashReportsEnabled
        proxySettings.setDeveloperNoticesEnabled(developerNoticesEnabled)
        proxySettings.setPrivacyOnboardingCompleted(true)
        if (developerNoticesEnabled) {
            fetchRemoteNoticeInBackground()
        } else {
            _activeNotice.value = null
        }
    }

    fun dismissPrivacyOnboarding() {
        completePrivacyOnboarding(
            crashReportsEnabled = false,
            developerNoticesEnabled = true
        )
    }

    fun checkForUpdatesManually() {
        if (_isCheckingForUpdates.value) return
        viewModelScope.launch {
            _isCheckingForUpdates.value = true
            _inlineUpdateState.value = InlineUpdateState.Checking
            CrashReportManager.recordDiagnostic("update: manual check started")
            try {
                val outcome = updateChecker.checkForUpdates(ignoreIgnoredPreference = true)
                val resolved = resolveInlineUpdateState(outcome, BuildConfig.VERSION_NAME)
                _inlineUpdateState.value = resolved
                when (resolved) {
                    is InlineUpdateState.UpdateAvailable -> {
                        CrashReportManager.recordDiagnostic("update: available v${resolved.release.resolvedVersion}")
                    }
                    is InlineUpdateState.UpToDate -> {
                        CrashReportManager.recordDiagnostic("update: up_to_date v${resolved.version}")
                    }
                    InlineUpdateState.Error -> {
                        CrashReportManager.recordDiagnostic("update: failed")
                    }
                    else -> Unit
                }
            } finally {
                _isCheckingForUpdates.value = false
            }
        }
    }

    fun openAvailableUpdateDialog(release: LatestReleaseInfo) {
        _availableUpdate.value = release
    }

    fun ignoreAvailableUpdate(release: LatestReleaseInfo) {
        updateChecker.ignoreVersion(release.resolvedVersion)
        updateChecker.dismissBanner(release.resolvedTagName)
        _availableUpdate.value = null
        _bannerUpdate.value = null
    }

    fun dismissUpdateBanner(release: LatestReleaseInfo) {
        updateChecker.dismissBanner(release.resolvedTagName)
        _bannerUpdate.value = null
    }

    fun dismissNotice(notice: RemoteNotice) {
        remoteNoticeFetcher.dismissNotice(notice.id)
        _activeNotice.value = null
    }

    fun dismissUpdateDialog() {
        _availableUpdate.value = null
    }
}
