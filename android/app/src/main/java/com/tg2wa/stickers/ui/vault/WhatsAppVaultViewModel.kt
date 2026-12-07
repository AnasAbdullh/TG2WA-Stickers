package com.tg2wa.stickers.ui.vault

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.tg2wa.stickers.R
import com.tg2wa.stickers.TG2WAApplication
import com.tg2wa.stickers.data.repository.ReSignStickerInput
import com.tg2wa.stickers.domain.converter.MediaFileValidator
import com.tg2wa.stickers.domain.export.ExportableStickerSource
import com.tg2wa.stickers.domain.export.MediaExportFormat
import com.tg2wa.stickers.domain.export.StickerOutlineConfig
import com.tg2wa.stickers.domain.metadata.ExistingPackSummary
import com.tg2wa.stickers.domain.metadata.ResignDestinationMode
import com.tg2wa.stickers.domain.metadata.ResignInvalidReason
import com.tg2wa.stickers.domain.metadata.ResignValidationResult
import com.tg2wa.stickers.domain.metadata.StickerResignValidator
import com.tg2wa.stickers.domain.model.StickerPack
import com.tg2wa.stickers.domain.vault.VaultSortOrder
import com.tg2wa.stickers.domain.vault.VaultStickerItem
import com.tg2wa.stickers.domain.vault.VaultStickerScanner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

enum class VaultTypeFilter {
    ALL,
    ANIMATED,
    STATIC
}

data class VaultSelectionState(
    val isSelectionMode: Boolean = false,
    val selectedIds: Set<String> = emptySet(),
    val singleActionItemId: String? = null
) {
    fun enterSelectionMode(initialItemId: String? = null): VaultSelectionState = copy(
        isSelectionMode = true,
        selectedIds = initialItemId?.let { setOf(it) } ?: emptySet(),
        singleActionItemId = null
    )

    fun exitSelectionMode(): VaultSelectionState = VaultSelectionState()

    fun clearSelectionOnly(): VaultSelectionState = copy(
        selectedIds = emptySet(),
        singleActionItemId = null
    )

    fun startSingleAction(itemId: String): VaultSelectionState = copy(
        singleActionItemId = itemId
    )

    fun clearSingleAction(): VaultSelectionState = copy(
        singleActionItemId = null
    )
}

class WhatsAppVaultViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as TG2WAApplication
    private val proxySettings = app.container.proxySettings
    private val repository = app.container.repository
    private val mediaExporter = app.container.mediaExporter

    private val vaultCacheDir: File
        get() = File(app.cacheDir, "vault_scan_cache").apply { mkdirs() }

    private val _linkedTreeUri = MutableStateFlow(proxySettings.getWhatsappVaultTreeUri())
    val linkedTreeUri: StateFlow<String> = _linkedTreeUri.asStateFlow()

    private val _allItems = MutableStateFlow<List<VaultStickerItem>>(emptyList())
    private val _filter = MutableStateFlow(VaultTypeFilter.ALL)
    val filter: StateFlow<VaultTypeFilter> = _filter.asStateFlow()

    private val _sortOrder = MutableStateFlow(VaultSortOrder.NEWEST)
    val sortOrder: StateFlow<VaultSortOrder> = _sortOrder.asStateFlow()

    val filteredItems: StateFlow<List<VaultStickerItem>> = combine(
        _allItems,
        _filter,
        _sortOrder
    ) { items, f, sort ->
        val filtered = when (f) {
            VaultTypeFilter.ALL -> items
            VaultTypeFilter.ANIMATED -> items.filter { it.isAnimated }
            VaultTypeFilter.STATIC -> items.filter { !it.isAnimated }
        }
        VaultStickerScanner.sortItems(filtered, sort)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val hasAnyItems: StateFlow<Boolean> = _allItems.map { it.isNotEmpty() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    private val _selectionState = MutableStateFlow(VaultSelectionState())
    val isSelectionMode: StateFlow<Boolean> = _selectionState.map { it.isSelectionMode }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val selectedIds: StateFlow<Set<String>> = _selectionState.map { it.selectedIds }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    val selectedItems: StateFlow<List<VaultStickerItem>> = combine(_allItems, _selectionState) { items, state ->
        items.filter { it.id in state.selectedIds }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val activeActionItems: StateFlow<List<VaultStickerItem>> = combine(_allItems, _selectionState) { items, state ->
        val singleId = state.singleActionItemId
        if (singleId != null) {
            items.filter { it.id == singleId }
        } else {
            items.filter { it.id in state.selectedIds }
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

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
        .stateIn(
            viewModelScope,
            SharingStarted.Eagerly,
            proxySettings.getEffectiveDefaultPublisher()
        )

    val existingPacks: StateFlow<List<StickerPack>> = repository.observeAllPacks()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    init {
        val savedUri = _linkedTreeUri.value
        if (savedUri.isNotBlank()) {
            scanTreeUri(Uri.parse(savedUri))
        }
    }

    fun onTreeUriPicked(uri: Uri) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching {
            app.contentResolver.takePersistableUriPermission(uri, flags)
        }.onFailure {
            runCatching {
                app.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        val previous = proxySettings.getWhatsappVaultTreeUri()
        if (previous.isNotBlank() && previous != uri.toString()) {
            runCatching {
                app.contentResolver.releasePersistableUriPermission(Uri.parse(previous), flags)
            }
        }
        proxySettings.setWhatsappVaultTreeUri(uri.toString())
        _linkedTreeUri.value = uri.toString()
        scanTreeUri(uri)
    }

    fun refreshLinkedFolder() {
        val raw = _linkedTreeUri.value
        if (raw.isNotBlank()) {
            scanTreeUri(Uri.parse(raw))
        }
    }

    private fun scanTreeUri(uri: Uri) {
        if (_isScanning.value) return
        viewModelScope.launch {
            _isScanning.value = true
            _selectionState.value = VaultSelectionState()
            try {
                vaultCacheDir.deleteRecursively()
                val res = VaultStickerScanner.scanSafTree(app, uri, vaultCacheDir)
                res.fold(
                    onSuccess = { items ->
                        _allItems.value = items
                    },
                    onFailure = {
                        _allItems.value = emptyList()
                        _feedbackMessage.value = app.getString(R.string.vault_saf_read_error)
                    }
                )
            } finally {
                _isScanning.value = false
            }
        }
    }

    fun onDirectFilesPicked(uris: List<Uri>) {
        if (uris.isEmpty() || _isScanning.value) return
        viewModelScope.launch {
            _isScanning.value = true
            try {
                val validUris = kotlinx.coroutines.withContext(Dispatchers.IO) {
                    uris.filter { MediaFileValidator.isValidImageOrSticker(app, it) }
                }
                if (validUris.isEmpty()) {
                    _feedbackMessage.value = app.getString(R.string.error_invalid_or_corrupted_media)
                    return@launch
                }
                if (validUris.size < uris.size) {
                    _feedbackMessage.value = app.getString(R.string.error_invalid_or_corrupted_media)
                }

                _selectionState.value = VaultSelectionState()
                vaultCacheDir.deleteRecursively()
                val items = VaultStickerScanner.scanPickedUris(app, validUris, vaultCacheDir)
                _allItems.value = items
                if (items.isEmpty()) {
                    _feedbackMessage.value = app.getString(R.string.vault_empty_folder)
                }
            } finally {
                _isScanning.value = false
            }
        }
    }

    fun setFilter(filter: VaultTypeFilter) {
        _filter.value = filter
    }

    fun setSortOrder(order: VaultSortOrder) {
        _sortOrder.value = order
    }

    fun enterSelectionMode(initialItem: VaultStickerItem? = null) {
        _selectionState.update { it.enterSelectionMode(initialItem?.id) }
    }

    fun exitSelectionMode() {
        _selectionState.value = VaultSelectionState()
    }

    fun toggleSelection(item: VaultStickerItem) {
        var mixedTypeRejected = false
        _selectionState.update { state ->
            val currentIds = state.selectedIds
            if (item.id in currentIds) {
                state.copy(
                    isSelectionMode = true,
                    selectedIds = currentIds - item.id,
                    singleActionItemId = null
                )
            } else {
                val currentSelected = _allItems.value.filter { it.id in currentIds }
                if (currentSelected.isNotEmpty() && currentSelected.first().isAnimated != item.isAnimated) {
                    mixedTypeRejected = true
                    state
                } else {
                    state.copy(
                        isSelectionMode = true,
                        selectedIds = currentIds + item.id,
                        singleActionItemId = null
                    )
                }
            }
        }
        if (mixedTypeRejected) {
            _feedbackMessage.value = app.getString(R.string.vault_mixed_type_error)
        }
    }

    fun clearSelection() {
        _selectionState.update { it.clearSelectionOnly() }
    }

    fun startSingleAction(item: VaultStickerItem) {
        _selectionState.update { it.startSingleAction(item.id) }
    }

    fun clearSingleAction() {
        _selectionState.update { it.clearSingleAction() }
    }

    fun resignToNewPack(
        packTitle: String,
        publisher: String,
        deleteOriginals: Boolean,
        outlineConfig: StickerOutlineConfig = StickerOutlineConfig(),
        onPackCreated: (String) -> Unit
    ) {
        val picked = activeActionItems.value
        val validation = StickerResignValidator.validateSelection(
            selectedIsAnimatedFlags = picked.map { it.isAnimated },
            mode = ResignDestinationMode.NEW_PACK
        )
        if (validation is ResignValidationResult.Invalid) {
            _feedbackMessage.value = validationErrorMessage(validation.reason)
            return
        }
        if (_isResigning.value) return

        viewModelScope.launch {
            _isResigning.value = true
            try {
                val inputs = picked.map { item ->
                    ReSignStickerInput(file = item.cachedFile, isAnimated = item.isAnimated)
                }
                val result = repository.createReSignedPacksFromWebpFiles(
                    packTitle = packTitle,
                    publisher = publisher,
                    inputs = inputs,
                    outlineConfig = outlineConfig
                )
                result.fold(
                    onSuccess = { created ->
                        var msg = app.getString(R.string.vault_resign_success, created.size)
                        if (deleteOriginals) {
                            val uris = picked.mapNotNull { it.sourceUri }
                            if (uris.isNotEmpty()) {
                                val delOutcome = kotlinx.coroutines.withContext(Dispatchers.IO) {
                                    VaultStickerScanner.deleteSafDocumentsSafely(app, uris)
                                }
                                if (delOutcome.failedCount > 0) {
                                    msg = app.getString(R.string.vault_saf_delete_partial_warn)
                                }
                                if (delOutcome.deletedUris.isNotEmpty()) {
                                    _allItems.value = _allItems.value.filterNot { it.sourceUri in delOutcome.deletedUris }
                                }
                            }
                        }
                        _selectionState.value = VaultSelectionState()
                        _feedbackMessage.value = msg
                        created.firstOrNull()?.let { onPackCreated(it.identifier) }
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

    fun appendToExistingPack(
        targetPack: StickerPack,
        deleteOriginals: Boolean,
        outlineConfig: StickerOutlineConfig = StickerOutlineConfig(),
        onAppended: (String) -> Unit
    ) {
        val picked = activeActionItems.value
        val summary = ExistingPackSummary(
            identifier = targetPack.identifier,
            name = targetPack.name,
            animatedStickerPack = targetPack.animatedStickerPack,
            totalStickerCount = targetPack.totalStickerCount,
            selectedStickerCount = targetPack.selectedStickerCount
        )
        val validation = StickerResignValidator.validateSelection(
            selectedIsAnimatedFlags = picked.map { it.isAnimated },
            mode = ResignDestinationMode.EXISTING_PACK,
            targetPack = summary
        )
        if (validation is ResignValidationResult.Invalid) {
            _feedbackMessage.value = validationErrorMessage(validation.reason)
            return
        }
        if (_isResigning.value) return

        viewModelScope.launch {
            _isResigning.value = true
            try {
                val inputs = picked.map { item ->
                    ReSignStickerInput(file = item.cachedFile, isAnimated = item.isAnimated)
                }
                val result = repository.appendStickersToExistingPack(
                    packIdentifier = targetPack.identifier,
                    inputs = inputs,
                    outlineConfig = outlineConfig
                )
                result.fold(
                    onSuccess = {
                        var msg = app.getString(R.string.vault_append_success, picked.size, targetPack.name)
                        if (deleteOriginals) {
                            val uris = picked.mapNotNull { it.sourceUri }
                            if (uris.isNotEmpty()) {
                                val delOutcome = kotlinx.coroutines.withContext(Dispatchers.IO) {
                                    VaultStickerScanner.deleteSafDocumentsSafely(app, uris)
                                }
                                if (delOutcome.failedCount > 0) {
                                    msg = app.getString(R.string.vault_saf_delete_partial_warn)
                                }
                                if (delOutcome.deletedUris.isNotEmpty()) {
                                    _allItems.value = _allItems.value.filterNot { it.sourceUri in delOutcome.deletedUris }
                                }
                            }
                        }
                        _selectionState.value = VaultSelectionState()
                        _feedbackMessage.value = msg
                        onAppended(targetPack.identifier)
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

    fun exportSelectedMedia(
        format: MediaExportFormat,
        outlineConfig: StickerOutlineConfig = StickerOutlineConfig(),
        onFinished: () -> Unit
    ) {
        val picked = activeActionItems.value
        if (picked.isEmpty() || _isExportingMedia.value) return
        viewModelScope.launch {
            _isExportingMedia.value = true
            _exportProgress.value = 0 to picked.size
            try {
                val sources = picked.mapIndexed { idx, item ->
                    val baseName = item.displayName.substringBeforeLast('.').ifBlank { "sticker_${idx + 1}" }
                    ExportableStickerSource(
                        displayName = baseName,
                        file = item.cachedFile,
                        isAnimated = item.isAnimated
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
                        _selectionState.update { state ->
                            if (state.singleActionItemId != null) state.clearSingleAction()
                            else state.exitSelectionMode()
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

    private fun validationErrorMessage(reason: ResignInvalidReason): String = when (reason) {
        ResignInvalidReason.MIXED_TYPES -> app.getString(R.string.vault_mixed_type_error)
        ResignInvalidReason.TOO_FEW_FOR_NEW_PACK -> app.getString(R.string.vault_min_3_helper)
        ResignInvalidReason.EMPTY_SELECTION -> app.getString(R.string.vault_empty_folder)
        ResignInvalidReason.TYPE_MISMATCH_EXISTING_PACK,
        ResignInvalidReason.EXISTING_PACK_CAPACITY_EXCEEDED -> app.getString(R.string.vault_no_matching_packs)
    }

    fun showMessage(message: String) {
        _feedbackMessage.value = message
    }

    fun clearFeedback() {
        _feedbackMessage.value = null
    }
}
