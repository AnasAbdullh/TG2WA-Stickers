package com.tg2wa.stickers.ui.preview

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.airbnb.lottie.LottieCompositionFactory
import com.airbnb.lottie.LottieDrawable
import com.tg2wa.stickers.R
import com.tg2wa.stickers.SavedTelegramPackRecord
import com.tg2wa.stickers.TG2WAApplication
import com.tg2wa.stickers.data.remote.DownloadedSticker
import com.tg2wa.stickers.data.remote.InvalidStickerPackException
import com.tg2wa.stickers.data.remote.dto.TelegramPackDto
import com.tg2wa.stickers.data.remote.dto.TelegramStickerDto
import com.tg2wa.stickers.data.repository.ReSignStickerInput
import com.tg2wa.stickers.domain.converter.FFmpegKitRunner
import com.tg2wa.stickers.domain.export.ExportableStickerSource
import com.tg2wa.stickers.domain.export.MediaExportFormat
import com.tg2wa.stickers.domain.export.StickerOutlineConfig
import com.tg2wa.stickers.domain.metadata.ExistingPackSummary
import com.tg2wa.stickers.domain.metadata.ResignDestinationMode
import com.tg2wa.stickers.domain.metadata.ResignInvalidReason
import com.tg2wa.stickers.domain.metadata.ResignValidationResult
import com.tg2wa.stickers.domain.metadata.StickerResignValidator
import com.tg2wa.stickers.domain.model.StickerFormat
import com.tg2wa.stickers.domain.model.StickerPack
import com.tg2wa.stickers.domain.splitter.PackSplitter
import com.tg2wa.stickers.util.isNetworkAvailable
import com.tg2wa.stickers.util.resolveFriendlyNetworkError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.zip.GZIPInputStream
import kotlin.math.min

data class TelegramPreviewStickerItem(
    val index: Int,
    val dto: TelegramStickerDto,
    val format: StickerFormat,
    val downloadedFile: File? = null,
    val previewThumbFile: File? = null,
    val isDownloading: Boolean = true,
    val failed: Boolean = false
) {
    val isAnimated: Boolean get() = format.isAnimated
}

class TelegramPackPreviewViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as TG2WAApplication
    private val repository = app.container.repository
    private val apiClient = app.container.apiClient
    private val proxySettings = app.container.proxySettings
    private val mediaExporter = app.container.mediaExporter
    private val ffmpegRunner = FFmpegKitRunner()

    private val _packDto = MutableStateFlow<TelegramPackDto?>(null)
    val packDto: StateFlow<TelegramPackDto?> = _packDto.asStateFlow()

    private val _items = MutableStateFlow<List<TelegramPreviewStickerItem>>(emptyList())
    val items: StateFlow<List<TelegramPreviewStickerItem>> = _items.asStateFlow()

    private val _selectedIndices = MutableStateFlow<Set<Int>>(emptySet())
    val selectedIndices: StateFlow<Set<Int>> = _selectedIndices.asStateFlow()

    val selectedItems: StateFlow<List<TelegramPreviewStickerItem>> = combine(_items, _selectedIndices) { list, sel ->
        list.filter { it.index in sel }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _isLoadingPack = MutableStateFlow(false)
    val isLoadingPack: StateFlow<Boolean> = _isLoadingPack.asStateFlow()

    private val _loadError = MutableStateFlow<String?>(null)
    val loadError: StateFlow<String?> = _loadError.asStateFlow()

    private val _isImportingSelected = MutableStateFlow(false)
    val isImportingSelected: StateFlow<Boolean> = _isImportingSelected.asStateFlow()

    private val _isExportingMedia = MutableStateFlow(false)
    val isExportingMedia: StateFlow<Boolean> = _isExportingMedia.asStateFlow()

    private val _exportProgress = MutableStateFlow(0 to 0)
    val exportProgress: StateFlow<Pair<Int, Int>> = _exportProgress.asStateFlow()

    private val _feedbackMessage = MutableStateFlow<String?>(null)
    val feedbackMessage: StateFlow<String?> = _feedbackMessage.asStateFlow()

    val defaultPublisher: StateFlow<String> = proxySettings.defaultPublisherFlow
        .map { it.ifBlank { app.getString(R.string.default_signature_fallback) } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, proxySettings.getEffectiveDefaultPublisher())

    val existingPacks: StateFlow<List<StickerPack>> = repository.observeAllPacks()
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private var activeLoadPackName: String = ""
    private var fetchJob: Job? = null

    fun loadPack(packNameOrUrl: String) {
        if (packNameOrUrl == activeLoadPackName && _packDto.value != null) return
        activeLoadPackName = packNameOrUrl
        fetchJob?.cancel()
        if (!isNetworkAvailable(app)) {
            _isLoadingPack.value = false
            _selectedIndices.value = emptySet()
            _items.value = emptyList()
            _packDto.value = null
            _loadError.value = app.getString(R.string.error_no_internet)
            return
        }
        fetchJob = viewModelScope.launch {
            _isLoadingPack.value = true
            _loadError.value = null
            _selectedIndices.value = emptySet()
            _items.value = emptyList()
            _packDto.value = null

            val baseUrl = proxySettings.getCustomProxyBaseUrl().orEmpty()
            val botToken = proxySettings.getCustomBotToken()
            val result = runCatching {
                repository.fetchTelegramPack(packNameOrUrl, baseUrl, botToken)
            }
            result.fold(
                onSuccess = { dto ->
                    _packDto.value = dto
                    val isEmoji = packNameOrUrl.contains("addemoji", ignoreCase = true) ||
                        dto.stickerType.equals("custom_emoji", ignoreCase = true)
                    val canonicalUrl = if (isEmoji) {
                        "https://t.me/addemoji/${dto.name}"
                    } else {
                        "https://t.me/addstickers/${dto.name}"
                    }
                    proxySettings.recordSavedTelegramPack(
                        SavedTelegramPackRecord(
                            name = dto.name,
                            title = dto.title.ifBlank { dto.name },
                            url = canonicalUrl,
                            stickerCount = dto.stickers.size,
                            savedAt = System.currentTimeMillis(),
                            isEmojiPack = isEmoji
                        )
                    )
                    val initialItems = dto.stickers.mapIndexed { idx, sticker ->
                        val fmt = StickerFormat.fromTelegramFlags(sticker.isAnimated, sticker.isVideo)
                        TelegramPreviewStickerItem(
                            index = idx,
                            dto = sticker,
                            format = fmt,
                            isDownloading = true
                        )
                    }
                    _items.value = initialItems
                    _isLoadingPack.value = false
                    downloadPreviews(dto, baseUrl, botToken)
                },
                onFailure = { err ->
                    _isLoadingPack.value = false
                    _loadError.value = when {
                        err is InvalidStickerPackException ->
                            app.getString(R.string.error_invalid_sticker_pack)
                        else ->
                            resolveFriendlyNetworkError(app, err)
                                ?: err.message
                                ?: app.getString(R.string.tg_preview_load_failed)
                    }
                }
            )
        }
    }

    private suspend fun downloadPreviews(
        dto: TelegramPackDto,
        baseUrl: String,
        botToken: String
    ) = withContext(Dispatchers.IO) {
        val packDir = File(app.cacheDir, "tg_preview/${dto.name}").apply { mkdirs() }
        val gate = Semaphore(6)
        coroutineScope {
            dto.stickers.mapIndexed { idx, sticker ->
                async {
                    gate.withPermit {
                        val fmt = StickerFormat.fromTelegramFlags(sticker.isAnimated, sticker.isVideo)
                        val destFile = File(packDir, "${idx}_${sticker.fileUniqueId}.${fmt.extension}")
                        val thumbFile = File(packDir, "${idx}_${sticker.fileUniqueId}_thumb.png")

                        val downloadedOk = if (destFile.exists() && destFile.length() > 0L) {
                            true
                        } else {
                            runCatching {
                                apiClient.downloadStickerFile(sticker.fileId, destFile, baseUrl, botToken = botToken)
                            }.isSuccess
                        }

                        val resolvedThumb = if (downloadedOk) {
                            when (fmt) {
                                StickerFormat.STATIC_WEBP -> destFile
                                StickerFormat.ANIMATED_TGS -> {
                                    if (!thumbFile.exists() || thumbFile.length() == 0L) {
                                        renderTgsThumbnail(destFile, thumbFile)
                                    }
                                    if (thumbFile.exists() && thumbFile.length() > 0L) thumbFile else null
                                }
                                StickerFormat.VIDEO_WEBM -> {
                                    if (!thumbFile.exists() || thumbFile.length() == 0L) {
                                        renderWebmThumbnail(destFile, thumbFile)
                                    }
                                    if (thumbFile.exists() && thumbFile.length() > 0L) thumbFile else null
                                }
                            }
                        } else {
                            null
                        }

                        updateItemAt(idx) { item ->
                            item.copy(
                                downloadedFile = if (downloadedOk) destFile else null,
                                previewThumbFile = resolvedThumb,
                                isDownloading = false,
                                failed = !downloadedOk
                            )
                        }
                    }
                }
            }.awaitAll()
        }
    }

    private fun updateItemAt(index: Int, transform: (TelegramPreviewStickerItem) -> TelegramPreviewStickerItem) {
        synchronized(this) {
            val current = _items.value.toMutableList()
            if (index in current.indices) {
                current[index] = transform(current[index])
                _items.value = current
            }
        }
    }

    fun toggleSelection(item: TelegramPreviewStickerItem) {
        if (item.downloadedFile == null) return
        val current = _selectedIndices.value
        if (item.index in current) {
            _selectedIndices.value = current - item.index
            return
        }
        val selectedList = _items.value.filter { it.index in current }
        if (selectedList.isNotEmpty() && selectedList.first().isAnimated != item.isAnimated) {
            _feedbackMessage.value = app.getString(R.string.vault_mixed_type_error)
            return
        }
        _selectedIndices.value = current + item.index
    }

    fun clearSelection() {
        _selectedIndices.value = emptySet()
    }

    fun createPackFromSelection(
        packTitle: String,
        publisher: String,
        onPackCreated: (String) -> Unit
    ) {
        val dto = _packDto.value ?: return
        val selected = selectedItems.value
        val picked = selected.filter { it.downloadedFile != null }
        if (selected.isNotEmpty() && picked.isEmpty()) {
            val stillDownloading = selected.any { it.isDownloading }
            _feedbackMessage.value = app.getString(
                if (stillDownloading) R.string.tg_preview_still_downloading
                else R.string.tg_preview_download_failed
            )
            return
        }
        val validation = StickerResignValidator.validateSelection(
            selectedIsAnimatedFlags = picked.map { it.isAnimated },
            mode = ResignDestinationMode.NEW_PACK
        )
        if (validation is ResignValidationResult.Invalid) {
            _feedbackMessage.value = when (validation.reason) {
                ResignInvalidReason.MIXED_TYPES -> app.getString(R.string.vault_mixed_type_error)
                ResignInvalidReason.TOO_FEW_FOR_NEW_PACK,
                ResignInvalidReason.EMPTY_SELECTION -> app.getString(R.string.vault_min_3_helper)
                else -> app.getString(R.string.tg_preview_download_failed)
            }
            return
        }
        if (_isImportingSelected.value) return

        viewModelScope.launch {
            _isImportingSelected.value = true
            try {
                val downloadedList = picked.map {
                    DownloadedSticker(dto = it.dto, format = it.format, file = it.downloadedFile!!)
                }
                val sourceKey = "tgprev_${dto.name}_${System.currentTimeMillis()}"
                val output = repository.importSelectedTelegramStickers(
                    sourceKey = sourceKey,
                    packTitle = packTitle.trim().ifEmpty { dto.title.ifBlank { dto.name } },
                    downloadedStickers = downloadedList,
                    publisher = publisher,
                    onConvertProgress = { _, _ -> },
                    onValidating = {}
                )
                _selectedIndices.value = emptySet()
                _feedbackMessage.value = app.getString(R.string.vault_resign_success, output.packs.size)
                output.packs.firstOrNull()?.pack?.identifier?.let(onPackCreated)
            } catch (t: Throwable) {
                _feedbackMessage.value = app.getString(R.string.resign_pack_failed, t.message ?: "")
            } finally {
                _isImportingSelected.value = false
            }
        }
    }

    fun appendSelectionToExistingPack(
        targetPack: StickerPack,
        onAppended: (String) -> Unit
    ) {
        val selected = selectedItems.value
        val picked = selected.filter { it.downloadedFile != null }
        if (selected.isNotEmpty() && picked.isEmpty()) {
            val stillDownloading = selected.any { it.isDownloading }
            _feedbackMessage.value = app.getString(
                if (stillDownloading) R.string.tg_preview_still_downloading
                else R.string.tg_preview_download_failed
            )
            return
        }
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
            _feedbackMessage.value = app.getString(R.string.vault_no_matching_packs)
            return
        }
        if (_isImportingSelected.value) return

        viewModelScope.launch {
            _isImportingSelected.value = true
            val tempDir = File(app.cacheDir, "tg_append_${UUID.randomUUID()}").apply { mkdirs() }
            try {
                val convertedInputs = mutableListOf<ReSignStickerInput>()
                picked.forEachIndexed { idx, item ->
                    val downloaded = DownloadedSticker(item.dto, item.format, item.downloadedFile!!)
                    val outWebp = File(tempDir, "conv_$idx.webp")
                    val conv = repository.convertTelegramStickerForAppend(
                        downloaded = downloaded,
                        targetAnimated = targetPack.animatedStickerPack,
                        outputFile = outWebp
                    )
                    if (conv.isSuccess && outWebp.exists()) {
                        convertedInputs += ReSignStickerInput(
                            file = outWebp,
                            isAnimated = targetPack.animatedStickerPack,
                            emoji = item.dto.emoji
                        )
                    }
                }
                if (convertedInputs.isEmpty()) {
                    _feedbackMessage.value = app.getString(R.string.worker_conversion_failed)
                    return@launch
                }
                val res = repository.appendStickersToExistingPack(
                    packIdentifier = targetPack.identifier,
                    inputs = convertedInputs
                )
                res.fold(
                    onSuccess = {
                        _selectedIndices.value = emptySet()
                        _feedbackMessage.value = app.getString(
                            R.string.vault_append_success,
                            convertedInputs.size,
                            targetPack.name
                        )
                        onAppended(targetPack.identifier)
                    },
                    onFailure = { err ->
                        _feedbackMessage.value = app.getString(R.string.resign_pack_failed, err.message ?: "")
                    }
                )
            } finally {
                tempDir.deleteRecursively()
                _isImportingSelected.value = false
            }
        }
    }

    fun exportSelectedMedia(
        format: MediaExportFormat,
        outlineConfig: StickerOutlineConfig = StickerOutlineConfig(),
        onFinished: () -> Unit
    ) {
        val dto = _packDto.value
        val picked = selectedItems.value.filter { it.downloadedFile != null }
        if (picked.isEmpty() || _isExportingMedia.value) return

        viewModelScope.launch {
            _isExportingMedia.value = true
            _exportProgress.value = 0 to picked.size
            try {
                val basePrefix = dto?.name?.take(32) ?: "tg_sticker"
                val sources = picked.map { item ->
                    ExportableStickerSource(
                        displayName = "${basePrefix}_${item.index + 1}",
                        file = item.downloadedFile!!,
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

    private fun renderTgsThumbnail(tgsFile: File, outPng: File) {
        runCatching {
            val json = GZIPInputStream(tgsFile.inputStream().buffered()).bufferedReader(Charsets.UTF_8).use {
                it.readText()
            }
            val comp = LottieCompositionFactory.fromJsonStringSync(json, null).value ?: return
            val size = 256
            val compW = comp.bounds.width().coerceAtLeast(1)
            val compH = comp.bounds.height().coerceAtLeast(1)
            val scale = min(size.toFloat() / compW, size.toFloat() / compH)
            val dx = (size - compW * scale) / 2f
            val dy = (size - compH * scale) / 2f
            val drawable = LottieDrawable().apply {
                composition = comp
                setBounds(0, 0, compW, compH)
                progress = 0.1f
            }
            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.TRANSPARENT)
            val canvas = Canvas(bmp)
            canvas.translate(dx, dy)
            canvas.scale(scale, scale)
            drawable.draw(canvas)
            try {
                outPng.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            } finally {
                bmp.recycle()
            }
        }
    }

    private fun renderWebmThumbnail(webmFile: File, outPng: File) {
        runCatching {
            val res = ffmpegRunner.execute(
                arrayOf(
                    "-y", "-c:v", "libvpx-vp9", "-i", webmFile.absolutePath,
                    "-frames:v", "1",
                    "-vf", "scale=256:256:force_original_aspect_ratio=decrease,pad=256:256:(ow-iw)/2:(oh-ih)/2:color=0x00000000,format=rgba",
                    outPng.absolutePath
                )
            )
            if (!res.isSuccess) {
                ffmpegRunner.execute(
                    arrayOf(
                        "-y", "-i", webmFile.absolutePath,
                        "-frames:v", "1",
                        "-vf", "scale=256:256:force_original_aspect_ratio=decrease,pad=256:256:(ow-iw)/2:(oh-ih)/2:color=0x00000000,format=rgba",
                        outPng.absolutePath
                    )
                )
            }
        }
    }

    fun showMessage(msg: String) {
        _feedbackMessage.value = msg
    }

    fun clearFeedback() {
        _feedbackMessage.value = null
    }
}
