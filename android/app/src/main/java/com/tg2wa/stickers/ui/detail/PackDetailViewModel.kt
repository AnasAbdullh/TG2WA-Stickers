package com.tg2wa.stickers.ui.detail

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.tg2wa.stickers.R
import com.tg2wa.stickers.TG2WAApplication
import com.tg2wa.stickers.domain.model.StickerPack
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

class PackDetailViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as TG2WAApplication
    private val repository = app.container.repository

    private val _selectedPackId = MutableStateFlow("")
    private val _whitelistTick = MutableStateFlow(0)
    private val _feedbackMessage = MutableStateFlow<String?>(null)
    val feedbackMessage: StateFlow<String?> = _feedbackMessage.asStateFlow()

    val relatedPacks: StateFlow<List<StickerPack>> = combine(
        repository.observeAllPacks(),
        _selectedPackId,
        _whitelistTick
    ) { allPacks, selectedId, _ ->
        val selected = allPacks.firstOrNull { it.identifier == selectedId } ?: return@combine emptyList()
        val siblings = allPacks.filter { it.sourceTelegramName == selected.sourceTelegramName }
            .sortedBy { it.identifier }
        withContext(Dispatchers.IO) {
            siblings.map { pack ->
                pack.copy(isAddedToWhatsApp = WhitelistCheck.isWhitelisted(app, pack.identifier))
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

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
