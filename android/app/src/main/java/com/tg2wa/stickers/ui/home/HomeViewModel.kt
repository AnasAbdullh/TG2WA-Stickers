package com.tg2wa.stickers.ui.home

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.tg2wa.stickers.BuildConfig
import com.tg2wa.stickers.R
import com.tg2wa.stickers.TG2WAApplication
import com.tg2wa.stickers.data.remote.ProxyApiClient
import com.tg2wa.stickers.domain.model.ConversionProgress
import com.tg2wa.stickers.domain.model.ConversionStage
import com.tg2wa.stickers.domain.model.StickerPack
import com.tg2wa.stickers.update.LatestReleaseInfo
import com.tg2wa.stickers.update.UpdateCheckOutcome
import com.tg2wa.stickers.whatsapp.WhitelistCheck
import com.tg2wa.stickers.worker.PackConversionWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

class HomeViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as TG2WAApplication
    private val repository = app.container.repository
    private val proxySettings = app.container.proxySettings
    private val updateChecker = app.container.updateChecker
    private val workManager = WorkManager.getInstance(application)

    private val _inputText = MutableStateFlow("")
    val inputText: StateFlow<String> = _inputText.asStateFlow()

    private val _proxyBaseUrl = MutableStateFlow(proxySettings.getProxyBaseUrl())
    val proxyBaseUrl: StateFlow<String> = _proxyBaseUrl.asStateFlow()

    private val _conversionProgress = MutableStateFlow(ConversionProgress())
    val conversionProgress: StateFlow<ConversionProgress> = _conversionProgress.asStateFlow()

    private val _whitelistRefreshTick = MutableStateFlow(0)
    private val _feedbackMessage = MutableStateFlow<String?>(null)
    val feedbackMessage: StateFlow<String?> = _feedbackMessage.asStateFlow()

    private val _navigateHomeEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val navigateHomeEvents: SharedFlow<Unit> = _navigateHomeEvents.asSharedFlow()

    private val _availableUpdate = MutableStateFlow<LatestReleaseInfo?>(null)
    val availableUpdate: StateFlow<LatestReleaseInfo?> = _availableUpdate.asStateFlow()

    private val _isCheckingForUpdates = MutableStateFlow(false)
    val isCheckingForUpdates: StateFlow<Boolean> = _isCheckingForUpdates.asStateFlow()

    val packs: StateFlow<List<StickerPack>> = combine(
        repository.observeAllPacks(),
        _whitelistRefreshTick
    ) { list, _ ->
        withContext(Dispatchers.IO) {
            list.map { pack ->
                pack.copy(isAddedToWhatsApp = WhitelistCheck.isWhitelisted(app, pack.identifier))
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private var activeWorkId: UUID? = null
    private var observeJob: Job? = null

    init {
        restoreActiveConversionIfRunning()
        checkForUpdatesInBackground()
    }

    private fun restoreActiveConversionIfRunning() {
        viewModelScope.launch {
            val runningInfo = workManager
                .getWorkInfosByTagFlow(PackConversionWorker.TAG_CONVERSION)
                .firstOrNull()
                ?.firstOrNull { !it.state.isFinished }
                ?: return@launch

            if (activeWorkId == null) {
                activeWorkId = runningInfo.id
                applyWorkInfo(runningInfo)
                observeWork(runningInfo.id)
            }
        }
    }

    fun onInputChanged(value: String) {
        _inputText.value = value
    }

    fun updateProxyBaseUrl(newUrl: String): Boolean {
        val cleaned = newUrl.trim().trimEnd('/')
        if (cleaned.isNotEmpty() && !ProxyApiClient.isValidProxyBaseUrl(cleaned)) {
            _feedbackMessage.value = app.getString(R.string.proxy_invalid_url)
            return false
        }
        proxySettings.setProxyBaseUrl(cleaned)
        _proxyBaseUrl.value = proxySettings.getProxyBaseUrl()
        _feedbackMessage.value = app.getString(R.string.proxy_updated)
        return true
    }

    fun startImport(rawInput: String = _inputText.value, fromExternalIntent: Boolean = false) {
        val parsed = ProxyApiClient.parsePackName(rawInput)
        if (parsed == null) {
            _feedbackMessage.value = app.getString(R.string.invalid_pack_input)
            return
        }
        if (fromExternalIntent) {
            _navigateHomeEvents.tryEmit(Unit)
        }
        _inputText.value = rawInput.trim()

        val request = OneTimeWorkRequestBuilder<PackConversionWorker>()
            .addTag(PackConversionWorker.TAG_CONVERSION)
            .setInputData(
                workDataOf(
                    PackConversionWorker.KEY_PACK_INPUT to parsed,
                    PackConversionWorker.KEY_PROXY_URL to proxySettings.getProxyBaseUrl()
                )
            )
            .build()

        activeWorkId = request.id
        _conversionProgress.value = ConversionProgress(
            workId = request.id.toString(),
            packName = parsed,
            packTitle = parsed,
            stage = ConversionStage.FETCHING_METADATA,
            message = app.getString(R.string.import_starting, parsed)
        )

        workManager.enqueueUniqueWork(
            "tg2wa_import_$parsed",
            ExistingWorkPolicy.REPLACE,
            request
        )

        observeWork(request.id)
    }

    private fun observeWork(workId: UUID) {
        observeJob?.cancel()
        observeJob = viewModelScope.launch {
            workManager.getWorkInfoByIdFlow(workId).collect { info ->
                if (info == null || activeWorkId != workId) return@collect
                applyWorkInfo(info)
                if (info.state.isFinished) {
                    observeJob?.cancel()
                }
            }
        }
    }

    private fun applyWorkInfo(info: WorkInfo) {
        val workId = info.id
        when (info.state) {
            WorkInfo.State.ENQUEUED, WorkInfo.State.RUNNING, WorkInfo.State.BLOCKED -> {
                val p = info.progress
                val stageName = p.getString(PackConversionWorker.KEY_STAGE)
                val stage = runCatching {
                    if (stageName != null) ConversionStage.valueOf(stageName)
                    else ConversionStage.FETCHING_METADATA
                }.getOrDefault(ConversionStage.FETCHING_METADATA)

                _conversionProgress.value = _conversionProgress.value.copy(
                    workId = workId.toString(),
                    packName = p.getString(PackConversionWorker.KEY_PACK_NAME)
                        ?: _conversionProgress.value.packName,
                    packTitle = p.getString(PackConversionWorker.KEY_PACK_TITLE)
                        ?: _conversionProgress.value.packTitle,
                    stage = stage,
                    current = p.getInt(PackConversionWorker.KEY_CURRENT, 0),
                    total = p.getInt(PackConversionWorker.KEY_TOTAL, 0),
                    message = p.getString(PackConversionWorker.KEY_MESSAGE)
                        ?: _conversionProgress.value.message
                )
            }

            WorkInfo.State.SUCCEEDED -> {
                val out = info.outputData
                val ids = out.getStringArray(PackConversionWorker.KEY_CREATED_PACK_IDS)?.toList()
                    ?: emptyList()
                _conversionProgress.value = ConversionProgress(
                    workId = workId.toString(),
                    packName = out.getString(PackConversionWorker.KEY_PACK_NAME).orEmpty(),
                    packTitle = out.getString(PackConversionWorker.KEY_PACK_TITLE).orEmpty(),
                    stage = ConversionStage.COMPLETED,
                    current = 1,
                    total = 1,
                    message = app.getString(R.string.worker_conversion_complete),
                    createdPackIdentifiers = ids,
                    warningMessage = out.getString(PackConversionWorker.KEY_WARNING)
                )
                _inputText.value = ""
                refreshWhitelistStatus()
            }

            WorkInfo.State.FAILED -> {
                val err = info.outputData.getString(PackConversionWorker.KEY_ERROR)
                    ?: app.getString(R.string.worker_conversion_failed)
                _conversionProgress.value = _conversionProgress.value.copy(
                    stage = ConversionStage.FAILED,
                    errorMessage = err
                )
            }

            WorkInfo.State.CANCELLED -> {
                _conversionProgress.value = ConversionProgress(stage = ConversionStage.IDLE)
                _feedbackMessage.value = app.getString(R.string.import_cancelled)
            }
        }
    }

    fun cancelActiveConversion() {
        activeWorkId?.let { workManager.cancelWorkById(it) }
        observeJob?.cancel()
        activeWorkId = null
        _conversionProgress.value = ConversionProgress(stage = ConversionStage.IDLE)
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
            }
        }
    }

    fun checkForUpdatesManually() {
        if (_isCheckingForUpdates.value) return
        viewModelScope.launch {
            _isCheckingForUpdates.value = true
            try {
                when (val outcome = updateChecker.checkForUpdates(ignoreIgnoredPreference = true)) {
                    is UpdateCheckOutcome.UpdateAvailable -> {
                        _availableUpdate.value = outcome.release
                    }
                    UpdateCheckOutcome.UpToDate -> {
                        _feedbackMessage.value = app.getString(
                            R.string.update_up_to_date,
                            BuildConfig.VERSION_NAME
                        )
                    }
                    UpdateCheckOutcome.Ignored, UpdateCheckOutcome.Failed -> {
                        _feedbackMessage.value = app.getString(R.string.update_check_failed)
                    }
                }
            } finally {
                _isCheckingForUpdates.value = false
            }
        }
    }

    fun ignoreAvailableUpdate(release: LatestReleaseInfo) {
        updateChecker.ignoreVersion(release.resolvedVersion)
        _availableUpdate.value = null
    }

    fun dismissUpdateDialog() {
        _availableUpdate.value = null
    }
}
