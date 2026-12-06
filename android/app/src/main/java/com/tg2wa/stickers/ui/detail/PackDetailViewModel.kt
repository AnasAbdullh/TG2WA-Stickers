package com.tg2wa.stickers.ui.detail

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.tg2wa.stickers.R
import com.tg2wa.stickers.TG2WAApplication
import com.tg2wa.stickers.domain.converter.LocalMediaClassifier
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
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

class PackDetailViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as TG2WAApplication
    private val repository = app.container.repository

    private val _selectedPackId = MutableStateFlow("")
    private val _whitelistTick = MutableStateFlow(0)
    private val _optimisticAddedIds = MutableStateFlow<Set<String>>(emptySet())
    private val _feedbackMessage = MutableStateFlow<String?>(null)
    val feedbackMessage: StateFlow<String?> = _feedbackMessage.asStateFlow()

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
        viewModelScope.launch {
            repository.markPackSyncedWithWhatsApp(identifier)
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
