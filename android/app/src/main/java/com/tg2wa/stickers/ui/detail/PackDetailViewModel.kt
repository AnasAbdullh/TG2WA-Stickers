package com.tg2wa.stickers.ui.detail

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.tg2wa.stickers.R
import com.tg2wa.stickers.TG2WAApplication
import com.tg2wa.stickers.domain.converter.LocalMediaClassifier
import com.tg2wa.stickers.domain.converter.MediaFileValidator
import com.tg2wa.stickers.domain.export.ExportableStickerSource
import com.tg2wa.stickers.domain.export.MediaExportFormat
import com.tg2wa.stickers.domain.export.StickerOutlineConfig
import com.tg2wa.stickers.domain.model.StickerItem
import com.tg2wa.stickers.domain.model.StickerPack
import com.tg2wa.stickers.domain.splitter.PackGroupHelper
import com.tg2wa.stickers.domain.splitter.StickerSelectionHelper
import com.tg2wa.stickers.reporting.CrashReportManager
import com.tg2wa.stickers.util.UriMediaCopier
import com.tg2wa.stickers.whatsapp.WhitelistCheck
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

class PackDetailViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as TG2WAApplication
    private val repository = app.container.repository
    private val proxySettings = app.container.proxySettings
    private val mediaExporter = app.container.mediaExporter

    private val _selectedPackId = MutableStateFlow("")
    private val _whitelistTick = MutableStateFlow(0)
    private val _optimisticAddedIds = MutableStateFlow<Set<String>>(emptySet())
    private val _newlyResignedIds = MutableStateFlow<Set<String>>(emptySet())
    private val _showDuplicateTip = MutableStateFlow(false)
    val showDuplicateTip: StateFlow<Boolean> = _showDuplicateTip.asStateFlow()

    private val _isResigning = MutableStateFlow(false)
    val isResigning: StateFlow<Boolean> = _isResigning.asStateFlow()

    private val _isExportingMedia = MutableStateFlow(false)
    val isExportingMedia: StateFlow<Boolean> = _isExportingMedia.asStateFlow()

    private val _exportProgress = MutableStateFlow(0 to 0)
    val exportProgress: StateFlow<Pair<Int, Int>> = _exportProgress.asStateFlow()

    private val _feedbackMessage = MutableStateFlow<String?>(null)
    val feedbackMessage: StateFlow<String?> = _feedbackMessage.asStateFlow()

    val defaultPublisher: StateFlow<String> = proxySettings.defaultPublisherFlow
        .map { it.ifBlank { app.getString(R.string.default_signature_fallback) } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, proxySettings.getEffectiveDefaultPublisher())

    val relatedPacks: StateFlow<List<StickerPack>> = combine(
        repository.observeAllPacks(),
        _selectedPackId,
        _whitelistTick,
        _optimisticAddedIds
    ) { allPacks, selectedId, _, optimisticIds ->
        val selected = allPacks.firstOrNull { it.identifier == selectedId } ?: return@combine emptyList()
        val siblings = PackGroupHelper.sortParts(
            allPacks.filter { it.sourceTelegramName == selected.sourceTelegramName }
        )
        withContext(Dispatchers.IO) {
            siblings.map { pack ->
                val whitelisted = (pack.identifier in optimisticIds) ||
                    WhitelistCheck.isWhitelisted(app, pack.identifier)
                pack.copy(isAddedToWhatsApp = whitelisted)
            }
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    fun selectPack(identifier: String) {
        _selectedPackId.value = identifier
    }

    fun updateMetadata(identifier: String, name: String, publisher: String) {
        viewModelScope.launch {
            repository.updatePackMetadata(identifier, name, publisher)
            _feedbackMessage.value = app.getString(R.string.pack_details_saved)
        }
    }

    suspend fun updateMetadataAndAwait(identifier: String, name: String, publisher: String) {
        repository.updatePackMetadata(identifier, name, publisher)
    }

    fun toggleStickerSelection(pack: StickerPack, stickerId: Long) {
        val currentSelectedIds = pack.stickers.filter { it.isSelected }.map { it.id }.toSet()
        when (val outcome = StickerSelectionHelper.toggle(currentSelectedIds, stickerId)) {
            is StickerSelectionHelper.ToggleOutcome.LimitReached -> {
                _feedbackMessage.value = app.getString(R.string.max_stickers_selected_hint)
            }
            is StickerSelectionHelper.ToggleOutcome.Updated -> {
                viewModelScope.launch {
                    repository.setSelectedStickers(pack.identifier, outcome.selectedIds)
                }
            }
        }
    }

    fun selectAllUpToLimit(pack: StickerPack) {
        val selectedIds = StickerSelectionHelper.selectAllUpToLimit(pack.stickers.map { it.id })
        viewModelScope.launch {
            repository.setSelectedStickers(pack.identifier, selectedIds)
        }
    }

    fun clearSelection(pack: StickerPack) {
        viewModelScope.launch {
            repository.setSelectedStickers(pack.identifier, emptySet())
        }
    }

    fun setTrayIconFromSticker(pack: StickerPack, sticker: StickerItem) {
        viewModelScope.launch {
            val result = repository.updateTrayIconFromFile(
                identifier = pack.identifier,
                sourceFile = File(sticker.filePath),
                isAnimatedSource = pack.animatedStickerPack
            )
            _feedbackMessage.value = if (result.isSuccess) {
                app.getString(R.string.tray_updated_toast)
            } else {
                app.getString(R.string.tray_update_failed)
            }
        }
    }

    fun setTrayIconFromUri(pack: StickerPack, uri: Uri) {
        viewModelScope.launch {
            val isValid = withContext(Dispatchers.IO) {
                MediaFileValidator.isValidImageOrSticker(app, uri)
            }
            if (!isValid) {
                _feedbackMessage.value = app.getString(R.string.error_invalid_or_corrupted_media)
                return@launch
            }
            val tempDir = File(app.cacheDir, "tray_pick_${UUID.randomUUID()}")
            try {
                val copied = withContext(Dispatchers.IO) {
                    UriMediaCopier.copySingleUri(app, uri, tempDir, prefix = "tray_src")
                }
                if (copied == null) {
                    _feedbackMessage.value = app.getString(R.string.tray_update_failed)
                    return@launch
                }
                val kind = withContext(Dispatchers.IO) { LocalMediaClassifier.classify(copied) }
                val result = repository.updateTrayIconFromFile(
                    identifier = pack.identifier,
                    sourceFile = copied,
                    isAnimatedSource = kind.isAnimated
                )
                _feedbackMessage.value = if (result.isSuccess) {
                    app.getString(R.string.tray_updated_toast)
                } else {
                    app.getString(R.string.tray_update_failed)
                }
            } finally {
                tempDir.deleteRecursively()
            }
        }
    }

    fun markPackAddedOptimistically(identifier: String) {
        _optimisticAddedIds.value = _optimisticAddedIds.value + identifier
        _whitelistTick.value += 1
        if (identifier in _newlyResignedIds.value) {
            _showDuplicateTip.value = true
        }
        viewModelScope.launch {
            repository.markPackSyncedWithWhatsApp(identifier)
        }
    }

    fun dismissDuplicateTip() {
        _showDuplicateTip.value = false
    }

    fun resignPack(
        currentPack: StickerPack,
        relatedPacks: List<StickerPack>,
        newName: String,
        newPublisher: String,
        replaceOldPack: Boolean,
        applyToAllParts: Boolean,
        onCompleted: (newFirstIdentifier: String) -> Unit
    ) {
        if (_isResigning.value) return
        val targetIds = if (applyToAllParts && relatedPacks.size > 1) {
            relatedPacks.map { it.identifier }
        } else {
            listOf(currentPack.identifier)
        }
        viewModelScope.launch {
            _isResigning.value = true
            try {
                val res = repository.resignExistingPacks(
                    packIdentifiers = targetIds,
                    newName = newName,
                    newPublisher = newPublisher,
                    replaceOldPack = replaceOldPack
                )
                res.fold(
                    onSuccess = { created ->
                        _newlyResignedIds.value = _newlyResignedIds.value + created.map { it.identifier }
                        val firstId = created.first().identifier
                        _selectedPackId.value = firstId
                        _feedbackMessage.value = app.getString(R.string.resign_pack_success, created.size)
                        onCompleted(firstId)
                    },
                    onFailure = { err ->
                        _feedbackMessage.value = app.getString(
                            R.string.resign_pack_failed,
                            err.message ?: ""
                        )
                    }
                )
            } finally {
                _isResigning.value = false
            }
        }
    }

    fun exportStickersToMedia(
        stickers: List<StickerItem>,
        packName: String,
        isAnimated: Boolean,
        format: MediaExportFormat,
        outlineConfig: StickerOutlineConfig = StickerOutlineConfig(),
        onFinished: () -> Unit
    ) {
        if (stickers.isEmpty() || _isExportingMedia.value) return
        viewModelScope.launch {
            _isExportingMedia.value = true
            _exportProgress.value = 0 to stickers.size
            try {
                val prefix = packName.take(32).ifBlank { "sticker" }
                val sources = stickers.mapIndexed { idx, s ->
                    ExportableStickerSource(
                        displayName = "${prefix}_${idx + 1}",
                        file = File(s.filePath),
                        isAnimated = isAnimated
                    )
                }
                val res = mediaExporter.exportBatch(
                    sources = sources,
                    format = format,
                    outlineConfig = outlineConfig
                ) { done, total ->
                    _exportProgress.value = done to total
                }
                res.fold(
                    onSuccess = { summary ->
                        _feedbackMessage.value = if (summary.skippedCount > 0) {
                            app.getString(
                                R.string.export_partial_toast,
                                summary.savedCount,
                                summary.destinationFolder,
                                summary.skippedCount
                            )
                        } else {
                            app.getString(
                                R.string.export_success_toast,
                                summary.savedCount,
                                summary.destinationFolder
                            )
                        }
                        onFinished()
                    },
                    onFailure = { err ->
                        _feedbackMessage.value = if (err is SecurityException) {
                            app.getString(R.string.export_storage_permission_needed)
                        } else {
                            app.getString(R.string.export_failed_toast)
                        }
                    }
                )
            } finally {
                _isExportingMedia.value = false
            }
        }
    }

    fun refreshWhitelistStatus() {
        _whitelistTick.value += 1
    }

    fun showFeedback(message: String) {
        _feedbackMessage.value = message
    }

    fun clearFeedback() {
        _feedbackMessage.value = null
    }
}
