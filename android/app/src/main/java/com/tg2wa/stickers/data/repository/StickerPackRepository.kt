package com.tg2wa.stickers.data.repository

import android.content.Context
import com.tg2wa.stickers.data.local.StickerEntity
import com.tg2wa.stickers.data.local.StickerPackDao
import com.tg2wa.stickers.data.local.StickerPackEntity
import com.tg2wa.stickers.data.local.StickerPackSummaryRow
import com.tg2wa.stickers.data.local.StickerPackWithStickers
import com.tg2wa.stickers.data.remote.DownloadedSticker
import com.tg2wa.stickers.data.remote.ProxyApiClient
import com.tg2wa.stickers.data.remote.StreamedDownloadItem
import com.tg2wa.stickers.data.remote.dto.TelegramPackDto
import com.tg2wa.stickers.domain.converter.ConversionEngine
import com.tg2wa.stickers.domain.converter.ConversionException
import com.tg2wa.stickers.domain.converter.ConversionFailureReason
import com.tg2wa.stickers.domain.converter.ConversionOutput
import com.tg2wa.stickers.domain.converter.ConversionSemaphore
import com.tg2wa.stickers.domain.converter.FFmpegKitRunner
import com.tg2wa.stickers.domain.converter.LocalMediaInput
import com.tg2wa.stickers.domain.converter.StaticWebpConverter
import com.tg2wa.stickers.domain.converter.TgsVectorConverter
import com.tg2wa.stickers.domain.converter.WebmVideoConverter
import com.tg2wa.stickers.domain.converter.WhatsAppValidationSpec
import com.tg2wa.stickers.domain.export.StickerOutlineConfig
import com.tg2wa.stickers.domain.metadata.ExistingPackSummary
import com.tg2wa.stickers.domain.metadata.ResignDestinationMode
import com.tg2wa.stickers.domain.metadata.ResignValidationResult
import com.tg2wa.stickers.domain.metadata.StickerMetadata
import com.tg2wa.stickers.domain.metadata.StickerResignProcessor
import com.tg2wa.stickers.domain.metadata.StickerResignValidator
import com.tg2wa.stickers.domain.metadata.WebpMetadataEditor
import com.tg2wa.stickers.domain.model.StickerFormat
import com.tg2wa.stickers.domain.model.StickerItem
import com.tg2wa.stickers.domain.model.StickerPack
import com.tg2wa.stickers.domain.splitter.PackGroupHelper
import com.tg2wa.stickers.domain.splitter.PackSplitter
import com.tg2wa.stickers.domain.splitter.SplitCandidate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

data class ReSignStickerInput(
    val file: File,
    val isAnimated: Boolean,
    val emoji: String = "😀"
)

class StickerPackRepository(
    private val context: Context,
    private val dao: StickerPackDao,
    private val apiClient: ProxyApiClient,
    private val conversionEngine: ConversionEngine,
    private val resignProcessor: StickerResignProcessor? = null,
    private val staticWebpConverter: StaticWebpConverter? = null,
    private val webmVideoConverter: WebmVideoConverter? = null,
    private val tgsVectorConverter: TgsVectorConverter? = null
) {
    private val sharedTempRootDir: File by lazy {
        File(context.cacheDir, "converter_tmp").apply { mkdirs() }
    }
    private val sharedFfmpegRunner: FFmpegKitRunner by lazy { FFmpegKitRunner() }
    private val effectiveStaticWebpConverter: StaticWebpConverter by lazy {
        staticWebpConverter ?: StaticWebpConverter(sharedFfmpegRunner, sharedTempRootDir)
    }
    private val effectiveWebmVideoConverter: WebmVideoConverter by lazy {
        webmVideoConverter ?: WebmVideoConverter(sharedFfmpegRunner, sharedTempRootDir)
    }
    private val effectiveTgsVectorConverter: TgsVectorConverter by lazy {
        tgsVectorConverter ?: TgsVectorConverter(sharedTempRootDir, sharedFfmpegRunner)
    }

    private val effectiveResignProcessor: StickerResignProcessor by lazy {
        resignProcessor ?: StickerResignProcessor(
            staticWebpConverter = effectiveStaticWebpConverter,
            webmVideoConverter = effectiveWebmVideoConverter,
            ffmpegRunner = sharedFfmpegRunner,
            tempRootDir = sharedTempRootDir
        )
    }

    val permanentStickersDir: File
        get() = File(context.filesDir, "stickers").apply { mkdirs() }

    fun observeAllPacks(): Flow<List<StickerPack>> =
        combine(
            dao.observeAllPacksWithStickers(),
            dao.observeAllPackSummaries()
        ) { list, summaries ->
            val summaryById = summaries.associateBy { it.pack.identifier }
            list.map { it.toDomainModel(summaryById[it.pack.identifier]) }
        }

    fun observePack(identifier: String): Flow<StickerPack?> =
        dao.observePackWithStickers(identifier).map { it?.toDomainModel() }

    suspend fun findExistingPacksBySourceTelegramName(sourceTelegramName: String): List<StickerPackEntity> =
        withContext(Dispatchers.IO) {
            dao.getPackEntitiesBySourceTelegramName(sourceTelegramName.trim())
        }

    suspend fun fetchTelegramPack(
        packNameOrUrl: String,
        baseUrl: String = ProxyApiClient.AUTO_PROXY_URL,
        botToken: String = ""
    ): TelegramPackDto =
        apiClient.fetchStickerSet(packNameOrUrl, baseUrl, botToken)

    suspend fun importAndConvertPack(
        packDto: TelegramPackDto,
        baseUrl: String = ProxyApiClient.AUTO_PROXY_URL,
        tempDir: File,
        botToken: String = "",
        publisher: String = ConversionEngine.DEFAULT_PUBLISHER,
        injectExifMetadata: Boolean = false,
        ownerId: String = "repo_${UUID.randomUUID()}",
        onDownloadProgress: suspend (completed: Int, total: Int) -> Unit,
        onConvertProgress: suspend (completed: Int, total: Int) -> Unit,
        onValidating: suspend () -> Unit
    ): ConversionOutput {
        val animatedInputCount = packDto.stickers.count {
            StickerFormat.fromTelegramFlags(isAnimated = it.isAnimated, isVideo = it.isVideo).isAnimated
        }
        val staticInputCount = packDto.stickers.size - animatedInputCount
        val promoteMinorStaticUpfront = animatedInputCount > 0 && staticInputCount in 1..2

        val channel = Channel<StreamedDownloadItem>(Channel.UNLIMITED)
        val output = coroutineScope {
            val downloadJob = async {
                try {
                    apiClient.streamPackDownloads(
                        stickers = packDto.stickers,
                        tempDir = tempDir,
                        baseUrl = baseUrl,
                        concurrency = ProxyApiClient.DEFAULT_DOWNLOAD_CONCURRENCY,
                        botToken = botToken,
                        channel = channel,
                        onProgress = onDownloadProgress
                    )
                } finally {
                    channel.close()
                }
            }

            val conversionResult = try {
                ConversionSemaphore.withPermit(ownerId) {
                    conversionEngine.convertAndPackageStreaming(
                        tgName = packDto.name,
                        tgTitle = packDto.title,
                        totalStickerCount = packDto.stickers.size,
                        promoteMinorStaticUpfront = promoteMinorStaticUpfront,
                        incomingChannel = channel,
                        publisher = publisher,
                        injectExifMetadata = injectExifMetadata,
                        onConvertProgress = onConvertProgress,
                        onValidating = onValidating
                    )
                }
            } catch (t: Throwable) {
                if (downloadJob.isCompleted) {
                    runCatching { downloadJob.await() }.exceptionOrNull()?.let { throw it }
                }
                downloadJob.cancel()
                throw t
            }

            downloadJob.await()
            conversionResult
        }

        persistPackBundles(sourceKey = packDto.name, output = output)
        return output
    }

    suspend fun importAndConvertLocalFiles(
        sourceKey: String,
        packTitle: String,
        localInputs: List<LocalMediaInput>,
        publisher: String = ConversionEngine.DEFAULT_PUBLISHER,
        injectExifMetadata: Boolean = false,
        ownerId: String = "repo_${UUID.randomUUID()}",
        onConvertProgress: suspend (completed: Int, total: Int) -> Unit,
        onValidating: suspend () -> Unit
    ): ConversionOutput {
        val output = ConversionSemaphore.withPermit(ownerId) {
            conversionEngine.convertAndPackageLocal(
                sourceKey = sourceKey,
                packTitle = packTitle,
                localInputs = localInputs,
                publisher = publisher,
                injectExifMetadata = injectExifMetadata,
                onConvertProgress = onConvertProgress,
                onValidating = onValidating
            )
        }
        persistPackBundles(sourceKey = sourceKey, output = output)
        return output
    }

    suspend fun importSelectedTelegramStickers(
        sourceKey: String,
        packTitle: String,
        downloadedStickers: List<DownloadedSticker>,
        publisher: String,
        ownerId: String = "repo_${UUID.randomUUID()}",
        onConvertProgress: suspend (completed: Int, total: Int) -> Unit,
        onValidating: suspend () -> Unit
    ): ConversionOutput {
        val output = ConversionSemaphore.withPermit(ownerId) {
            conversionEngine.convertAndPackage(
                tgName = sourceKey,
                tgTitle = packTitle,
                downloadedStickers = downloadedStickers,
                publisher = publisher,
                injectExifMetadata = true,
                onConvertProgress = onConvertProgress,
                onValidating = onValidating
            )
        }
        persistPackBundles(sourceKey = sourceKey, output = output)
        return output
    }

    /**
     * Converts a single downloaded Telegram sticker to a WhatsApp-compliant WebP file for
     * appending to an existing pack.
     */
    suspend fun convertTelegramStickerForAppend(
        downloaded: DownloadedSticker,
        targetAnimated: Boolean,
        outputFile: File
    ): Result<File> = withContext(Dispatchers.IO) {
        when {
            !downloaded.format.isAnimated && targetAnimated ->
                effectiveStaticWebpConverter.convertToSingleFrameAnimatedWebp(downloaded.file, outputFile)
            downloaded.format == StickerFormat.STATIC_WEBP ->
                effectiveStaticWebpConverter.convert(downloaded.file, outputFile)
            downloaded.format == StickerFormat.VIDEO_WEBM ->
                effectiveWebmVideoConverter.convert(downloaded.file, outputFile)
            downloaded.format == StickerFormat.ANIMATED_TGS ->
                effectiveTgsVectorConverter.convert(downloaded.file, outputFile)
            else -> Result.failure(IllegalStateException("Unsupported format"))
        }
    }

    suspend fun createReSignedPacksFromWebpFiles(
        packTitle: String,
        publisher: String,
        inputs: List<ReSignStickerInput>,
        outlineConfig: StickerOutlineConfig = StickerOutlineConfig(),
        allowUnderMinWithPadding: Boolean = true,
        onProgress: suspend (completed: Int, total: Int) -> Unit = { _, _ -> }
    ): Result<List<StickerPackEntity>> = withContext(Dispatchers.IO) {
        runCatching {
            val validation = StickerResignValidator.validateSelection(
                selectedIsAnimatedFlags = inputs.map { it.isAnimated },
                mode = ResignDestinationMode.NEW_PACK,
                allowUnderMinWithPadding = allowUnderMinWithPadding
            )
            if (validation is ResignValidationResult.Invalid) {
                error("Invalid sticker selection for new pack: ${validation.reason}")
            }

            val cleanTitle = PackGroupHelper.extractBaseTitle(packTitle.trim())
                .ifEmpty { "Re-Signed Stickers" }
                .take(PackSplitter.MAX_IDENTIFIER_LENGTH)
            val cleanPublisher = publisher.trim().ifEmpty { "TG2WA Stickers" }
                .take(PackSplitter.MAX_IDENTIFIER_LENGTH)
            val sourceKey = "vault_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}"

            val stagingRoot = File(permanentStickersDir, ".staging_vault_${UUID.randomUUID()}").apply { mkdirs() }
            val movedDirs = mutableListOf<File>()
            try {
                val effectiveInputs = if (allowUnderMinWithPadding && inputs.size in 1 until PackSplitter.MIN_PACK_SIZE) {
                    val isAnimatedPack = inputs.first().isAnimated
                    val missing = PackSplitter.MIN_PACK_SIZE - inputs.size
                    val placeholder = createTransparentPlaceholderWebp(
                        stagingDir = stagingRoot,
                        isAnimated = isAnimatedPack
                    )
                    inputs + List(missing) {
                        ReSignStickerInput(
                            file = placeholder,
                            isAnimated = isAnimatedPack,
                            emoji = inputs.first().emoji
                        )
                    }
                } else {
                    inputs
                }

                val splitResult = StickerResignValidator.splitForNewPacks(
                    baseIdentifier = sourceKey,
                    packTitle = cleanTitle,
                    items = effectiveInputs.map { SplitCandidate(isAnimated = it.isAnimated, payload = it) }
                )
                if (splitResult.chunks.isEmpty()) {
                    throw ConversionException(
                        ConversionFailureReason.MIN_STICKERS_SAME_TYPE,
                        "WhatsApp requires at least 3 stickers per pack."
                    )
                }

                val bundles = mutableListOf<Pair<StickerPackEntity, List<StickerEntity>>>()
                val stagedPairs = mutableListOf<Pair<File, File>>()
                val totalCount = effectiveInputs.size
                var processed = 0
                val totalChunks = splitResult.chunks.size
                var primaryTraySource: File? = null

                splitResult.chunks.forEachIndexed { chunkIdx, chunk ->
                    coroutineContext.ensureActive()
                    val packStageDir = File(stagingRoot, chunk.identifier).apply { mkdirs() }
                    val exportName = PackGroupHelper.formatExportPackName(chunk.name, chunkIdx + 1, totalChunks)
                    val stickerEntities = mutableListOf<StickerEntity>()
                    var firstStickerFile: File? = null

                    chunk.items.forEachIndexed { outIdx, candidate ->
                        coroutineContext.ensureActive()
                        val item = candidate.payload
                        val fileName = "$outIdx.webp"
                        val outFile = File(packStageDir, fileName)
                        effectiveResignProcessor.writeMetadataWithGuard(
                            sourceFile = item.file,
                            outputFile = outFile,
                            meta = StickerMetadata(
                                packName = exportName,
                                publisher = cleanPublisher,
                                packId = chunk.identifier
                            ),
                            isAnimated = chunk.animatedStickerPack,
                            outlineConfig = outlineConfig
                        ).getOrThrow()

                        if (firstStickerFile == null) firstStickerFile = outFile
                        stickerEntities += StickerEntity(
                            packIdentifier = chunk.identifier,
                            imageFileName = fileName,
                            emojis = ConversionEngine.sanitizeEmojis(item.emoji),
                            isSelected = true
                        )
                        processed++
                        onProgress(processed, totalCount)
                    }

                    val trayFile = File(packStageDir, "tray.png")
                    val cachedPrimaryTray = primaryTraySource
                    if (cachedPrimaryTray != null && cachedPrimaryTray.exists()) {
                        cachedPrimaryTray.copyTo(trayFile, overwrite = true)
                    } else {
                        conversionEngine.generateTrayIconFile(
                            sourceFile = firstStickerFile!!,
                            isAnimated = chunk.animatedStickerPack,
                            outputFile = trayFile
                        ).getOrThrow()
                        primaryTraySource = trayFile
                    }
                    if (!WhatsAppValidationSpec.isValidTrayIcon(trayFile)) {
                        error("Generated tray icon failed WhatsApp 96x96 PNG validation.")
                    }

                    val packEntity = StickerPackEntity(
                        identifier = chunk.identifier,
                        name = chunk.name,
                        publisher = cleanPublisher,
                        trayImageFile = trayFile.name,
                        imageDataVersion = "1",
                        avoidCache = false,
                        animatedStickerPack = chunk.animatedStickerPack,
                        sourceTelegramName = sourceKey
                    )
                    bundles += packEntity to stickerEntities
                    stagedPairs += packStageDir to File(permanentStickersDir, chunk.identifier)
                }

                for ((stagedDir, finalDir) in stagedPairs) {
                    if (finalDir.exists()) finalDir.deleteRecursively()
                    if (!stagedDir.renameTo(finalDir)) {
                        stagedDir.copyRecursively(finalDir, overwrite = true)
                    }
                    movedDirs += finalDir
                }

                dao.insertPackBundles(bundles)
                bundles.map { it.first }
            } catch (t: Throwable) {
                movedDirs.forEach { it.deleteRecursively() }
                throw t
            } finally {
                stagingRoot.deleteRecursively()
            }
        }
    }

    private suspend fun createTransparentPlaceholderWebp(
        stagingDir: File,
        isAnimated: Boolean
    ): File {
        val dim = WhatsAppValidationSpec.STICKER_DIMENSION
        val pngFile = File(stagingDir, "placeholder_src_${UUID.randomUUID()}.png")
        val bmp = android.graphics.Bitmap.createBitmap(dim, dim, android.graphics.Bitmap.Config.ARGB_8888)
        try {
            bmp.eraseColor(android.graphics.Color.TRANSPARENT)
            pngFile.outputStream().use { out ->
                bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
            }
        } finally {
            bmp.recycle()
        }

        val outWebp = File(stagingDir, "placeholder_${if (isAnimated) "anim" else "static"}.webp")
        return try {
            if (isAnimated) {
                effectiveStaticWebpConverter.convertToSingleFrameAnimatedWebp(pngFile, outWebp).getOrThrow()
            } else {
                effectiveStaticWebpConverter.convert(
                    inputFile = pngFile,
                    outputFile = outWebp,
                    maxOutputBytes = WhatsAppValidationSpec.STATIC_SAFETY_MAX_BYTES,
                    allowPassthrough = false
                ).getOrThrow()
            }
        } finally {
            pngFile.delete()
        }
    }

    suspend fun appendStickersToExistingPack(
        packIdentifier: String,
        inputs: List<ReSignStickerInput>,
        outlineConfig: StickerOutlineConfig = StickerOutlineConfig(),
        onProgress: suspend (completed: Int, total: Int) -> Unit = { _, _ -> }
    ): Result<StickerPackEntity> = withContext(Dispatchers.IO) {
        runCatching {
            val existingWithStickers = dao.getPackWithStickers(packIdentifier)
                ?: error("Destination pack not found: $packIdentifier")
            val existingPack = existingWithStickers.pack
            val existingSummary = ExistingPackSummary(
                identifier = existingPack.identifier,
                name = existingPack.name,
                animatedStickerPack = existingPack.animatedStickerPack,
                totalStickerCount = existingWithStickers.stickers.size,
                selectedStickerCount = existingWithStickers.stickers.count { it.isSelected }
            )
            val validation = StickerResignValidator.validateSelection(
                selectedIsAnimatedFlags = inputs.map { it.isAnimated },
                mode = ResignDestinationMode.EXISTING_PACK,
                targetPack = existingSummary
            )
            if (validation is ResignValidationResult.Invalid) {
                error("Cannot add stickers to pack: ${validation.reason}")
            }

            val packDir = File(permanentStickersDir, existingPack.identifier).apply { mkdirs() }
            val existingNames = existingWithStickers.stickers.map { it.imageFileName }.toMutableSet()
            val stagingDir = File(permanentStickersDir, ".staging_append_${UUID.randomUUID()}").apply { mkdirs() }
            val writtenFiles = mutableListOf<File>()

            try {
                val newEntities = mutableListOf<StickerEntity>()
                val stamp = System.currentTimeMillis()
                inputs.forEachIndexed { idx, item ->
                    coroutineContext.ensureActive()
                    var candidateName = "add_${stamp}_$idx.webp"
                    var suffix = 0
                    while (candidateName in existingNames) {
                        suffix++
                        candidateName = "add_${stamp}_${idx}_$suffix.webp"
                    }
                    existingNames += candidateName

                    val stagedOut = File(stagingDir, candidateName)
                    effectiveResignProcessor.writeMetadataWithGuard(
                        sourceFile = item.file,
                        outputFile = stagedOut,
                        meta = StickerMetadata(
                            packName = existingPack.name,
                            publisher = existingPack.publisher,
                            packId = existingPack.identifier
                        ),
                        isAnimated = existingPack.animatedStickerPack,
                        outlineConfig = outlineConfig
                    ).getOrThrow()

                    val finalFile = File(packDir, candidateName)
                    if (!stagedOut.renameTo(finalFile)) {
                        stagedOut.copyTo(finalFile, overwrite = true)
                    }
                    writtenFiles += finalFile
                    newEntities += StickerEntity(
                        packIdentifier = existingPack.identifier,
                        imageFileName = candidateName,
                        emojis = ConversionEngine.sanitizeEmojis(item.emoji),
                        isSelected = true
                    )
                    onProgress(idx + 1, inputs.size)
                }

                val nextVersion = ((existingPack.imageDataVersion.toIntOrNull() ?: 1) + 1).toString()
                dao.appendStickersToPack(
                    identifier = existingPack.identifier,
                    newStickers = newEntities,
                    newImageDataVersion = nextVersion
                )
                existingPack.copy(imageDataVersion = nextVersion, hasPendingChanges = true)
            } catch (t: Throwable) {
                writtenFiles.forEach { it.delete() }
                throw t
            } finally {
                stagingDir.deleteRecursively()
            }
        }
    }

    /**
     * Atomically creates newly re-signed pack(s) with fresh identifiers and verifies all written
     * files and Room database records BEFORE optionally deleting the old pack(s).
     */
    suspend fun resignExistingPacks(
        packIdentifiers: List<String>,
        newName: String,
        newPublisher: String,
        replaceOldPack: Boolean,
        onProgress: suspend (completed: Int, total: Int) -> Unit = { _, _ -> }
    ): Result<List<StickerPackEntity>> = withContext(Dispatchers.IO) {
        runCatching {
            val orderedIds = packIdentifiers.distinct()
            require(orderedIds.isNotEmpty()) { "No packs specified to re-sign." }

            val oldBundles = orderedIds.map { id ->
                dao.getPackWithStickers(id) ?: error("Sticker pack not found: $id")
            }
            val sortedOld = PackGroupHelper.sortPackEntities(oldBundles.map { it.pack })
                .map { entity -> oldBundles.first { it.pack.identifier == entity.identifier } }

            val firstOld = sortedOld.first().pack
            val cleanBaseName = PackGroupHelper.extractBaseTitle(newName.trim().ifEmpty { firstOld.name })
                .ifEmpty { firstOld.name }
                .take(PackSplitter.MAX_IDENTIFIER_LENGTH)
            val cleanPublisher = newPublisher.trim().ifEmpty { firstOld.publisher }
                .take(PackSplitter.MAX_IDENTIFIER_LENGTH)

            val newSourceKey = "resign_${UUID.randomUUID().toString().replace("-", "").take(12)}"
            val totalParts = sortedOld.size
            val totalStickers = sortedOld.sumOf { it.stickers.size }.coerceAtLeast(1)
            var processed = 0

            val stagingRoot = File(permanentStickersDir, ".staging_resign_${UUID.randomUUID()}").apply { mkdirs() }
            val createdFinalDirs = mutableListOf<File>()
            val insertedIds = mutableListOf<String>()

            try {
                val stagedBundles = mutableListOf<Pair<StickerPackEntity, List<StickerEntity>>>()
                val dirMoves = mutableListOf<Pair<File, File>>()

                sortedOld.forEachIndexed { partIdx, oldBundle ->
                    coroutineContext.ensureActive()
                    val oldPack = oldBundle.pack
                    val newIdentifier = if (totalParts == 1) {
                        newSourceKey
                    } else {
                        "${newSourceKey}_p${partIdx + 1}"
                    }.take(PackSplitter.MAX_IDENTIFIER_LENGTH)

                    val exportPackName = PackGroupHelper.formatExportPackName(cleanBaseName, partIdx + 1, totalParts)
                    val oldPackDir = File(permanentStickersDir, oldPack.identifier)
                    val newStageDir = File(stagingRoot, newIdentifier).apply { mkdirs() }

                    val newStickers = mutableListOf<StickerEntity>()
                    var firstNewStickerFile: File? = null

                    oldBundle.stickers.sortedBy { it.id }.forEach { oldSticker ->
                        coroutineContext.ensureActive()
                        val oldFile = File(oldPackDir, oldSticker.imageFileName)
                        if (!oldFile.exists() || !oldFile.isFile) {
                            error("Missing sticker file ${oldSticker.imageFileName} in ${oldPack.identifier}")
                        }
                        val newFile = File(newStageDir, oldSticker.imageFileName)
                        effectiveResignProcessor.writeMetadataWithGuard(
                            sourceFile = oldFile,
                            outputFile = newFile,
                            meta = StickerMetadata(
                                packName = exportPackName,
                                publisher = cleanPublisher,
                                packId = newIdentifier
                            ),
                            isAnimated = oldPack.animatedStickerPack
                        ).getOrThrow()

                        if (firstNewStickerFile == null) firstNewStickerFile = newFile
                        newStickers += StickerEntity(
                            packIdentifier = newIdentifier,
                            imageFileName = oldSticker.imageFileName,
                            emojis = oldSticker.emojis,
                            isSelected = oldSticker.isSelected
                        )
                        processed++
                        onProgress(processed, totalStickers)
                    }

                    if (newStickers.isEmpty()) {
                        error("Pack ${oldPack.identifier} has no stickers to re-sign.")
                    }

                    val oldTrayFile = File(oldPackDir, oldPack.trayImageFile)
                    val newTrayFile = File(newStageDir, oldPack.trayImageFile.ifBlank { "tray.png" })
                    if (oldTrayFile.exists() && WhatsAppValidationSpec.isValidTrayIcon(oldTrayFile)) {
                        oldTrayFile.copyTo(newTrayFile, overwrite = true)
                    } else {
                        conversionEngine.generateTrayIconFile(
                            sourceFile = firstNewStickerFile!!,
                            isAnimated = oldPack.animatedStickerPack,
                            outputFile = newTrayFile
                        ).getOrThrow()
                    }
                    if (!WhatsAppValidationSpec.isValidTrayIcon(newTrayFile)) {
                        error("Re-signed tray icon failed WhatsApp validation.")
                    }

                    val newPackEntity = StickerPackEntity(
                        identifier = newIdentifier,
                        name = cleanBaseName,
                        publisher = cleanPublisher,
                        trayImageFile = newTrayFile.name,
                        imageDataVersion = "1",
                        avoidCache = oldPack.avoidCache,
                        animatedStickerPack = oldPack.animatedStickerPack,
                        sourceTelegramName = newSourceKey
                    )
                    stagedBundles += newPackEntity to newStickers
                    dirMoves += newStageDir to File(permanentStickersDir, newIdentifier)
                }

                // Move new staged directories into permanent storage first
                for ((stageDir, finalDir) in dirMoves) {
                    if (finalDir.exists()) finalDir.deleteRecursively()
                    if (!stageDir.renameTo(finalDir)) {
                        stageDir.copyRecursively(finalDir, overwrite = true)
                    }
                    createdFinalDirs += finalDir
                }

                // Verify all new files exist on disk before committing DB
                for ((pack, stickers) in stagedBundles) {
                    val dir = File(permanentStickersDir, pack.identifier)
                    val tray = File(dir, pack.trayImageFile)
                    if (!tray.exists() || tray.length() == 0L) {
                        error("Verification failed: missing tray file for ${pack.identifier}")
                    }
                    for (s in stickers) {
                        val f = File(dir, s.imageFileName)
                        if (!f.exists() || f.length() == 0L) {
                            error("Verification failed: missing sticker ${s.imageFileName} for ${pack.identifier}")
                        }
                    }
                }

                // Commit new bundles to Room and verify DB records exist
                dao.insertPackBundles(stagedBundles)
                for ((pack, expectedStickers) in stagedBundles) {
                    insertedIds += pack.identifier
                    val verified = dao.getPackWithStickers(pack.identifier)
                    if (verified == null || verified.stickers.size != expectedStickers.size) {
                        error("Verification failed: Room record incomplete for ${pack.identifier}")
                    }
                }

                // ONLY delete old packs AFTER new packs are completely written and verified
                if (replaceOldPack) {
                    for (oldId in orderedIds) {
                        dao.deletePackByIdentifier(oldId)
                        File(permanentStickersDir, oldId).deleteRecursively()
                    }
                }

                stagedBundles.map { it.first }
            } catch (t: Throwable) {
                // Roll back only newly created artifacts; old packs remain completely intact
                insertedIds.forEach { newId -> runCatching { dao.deletePackByIdentifier(newId) } }
                createdFinalDirs.forEach { it.deleteRecursively() }
                throw t
            } finally {
                stagingRoot.deleteRecursively()
            }
        }
    }

    private suspend fun persistPackBundles(sourceKey: String, output: ConversionOutput) {
        withContext(Dispatchers.IO) {
            val previousIds = dao.getIdentifiersBySourceTelegramName(sourceKey)
            val newIds = output.packs.map { it.pack.identifier }.toSet()

            // Move newly staged packs into permanent storage
            for (bundle in output.packs) {
                val targetDir = File(permanentStickersDir, bundle.pack.identifier)
                if (targetDir.exists()) targetDir.deleteRecursively()
                if (!bundle.stagedDir.renameTo(targetDir)) {
                    bundle.stagedDir.copyRecursively(targetDir, overwrite = true)
                    bundle.stagedDir.deleteRecursively()
                }
            }

            // Atomically replace Room records for this source key
            dao.replacePacksForSource(
                sourceTelegramName = sourceKey,
                bundles = output.packs.map { it.pack to it.stickers }
            )

            // Clean staging root and obsolete part folders from previous imports
            output.stagingRoot?.deleteRecursively()
            for (oldId in previousIds) {
                if (oldId !in newIds) {
                    File(permanentStickersDir, oldId).deleteRecursively()
                }
            }
        }
    }

    suspend fun updatePackMetadata(identifier: String, newName: String, newPublisher: String) {
        withContext(Dispatchers.IO) {
            val existing = dao.getPackWithStickers(identifier)?.pack ?: return@withContext
            val cleanPublisher = newPublisher.trim().ifEmpty { existing.publisher }.take(128)
            val rawName = newName.trim().ifEmpty { existing.name }.take(128)
            val cleanBaseName = PackGroupHelper.extractBaseTitle(rawName).ifEmpty { rawName }.take(128)

            val siblings = if (existing.sourceTelegramName.isNotBlank()) {
                PackGroupHelper.sortPackEntities(
                    dao.getPackEntitiesBySourceTelegramName(existing.sourceTelegramName)
                )
            } else {
                listOf(existing)
            }

            val targets = if (siblings.size > 1) siblings else listOf(existing)
            val hasAnyChange = targets.any { pack ->
                pack.name != cleanBaseName || pack.publisher != cleanPublisher
            }
            if (!hasAnyChange) return@withContext

            if (siblings.size > 1) {
                siblings.forEachIndexed { index, sibling ->
                    val nextVersion = ((sibling.imageDataVersion.toIntOrNull() ?: 1) + 1).toString()
                    dao.updatePackMetadata(
                        identifier = sibling.identifier,
                        name = cleanBaseName,
                        publisher = cleanPublisher,
                        imageDataVersion = nextVersion
                    )
                    resignExistingPackFilesBestEffort(
                        identifier = sibling.identifier,
                        exportName = PackGroupHelper.formatExportPackName(cleanBaseName, index + 1, siblings.size),
                        publisher = cleanPublisher,
                        isAnimated = sibling.animatedStickerPack
                    )
                }
            } else {
                val nextVersion = ((existing.imageDataVersion.toIntOrNull() ?: 1) + 1).toString()
                dao.updatePackMetadata(
                    identifier = identifier,
                    name = cleanBaseName,
                    publisher = cleanPublisher,
                    imageDataVersion = nextVersion
                )
                resignExistingPackFilesBestEffort(
                    identifier = identifier,
                    exportName = PackGroupHelper.formatExportPackName(cleanBaseName, 1, 1),
                    publisher = cleanPublisher,
                    isAnimated = existing.animatedStickerPack
                )
            }
        }
    }

    private suspend fun resignExistingPackFilesBestEffort(
        identifier: String,
        exportName: String,
        publisher: String,
        isAnimated: Boolean
    ) {
        val packDir = File(permanentStickersDir, identifier)
        if (!packDir.exists()) return
        val stickers = dao.getStickersForPack(identifier)
        for (sticker in stickers) {
            val file = File(packDir, sticker.imageFileName)
            if (!file.exists() || !file.isFile) continue
            runCatching {
                val bytes = file.readBytes()
                if (!WebpMetadataEditor.isWebp(bytes)) return@runCatching
                val tempOut = File(packDir, "${sticker.imageFileName}.meta_tmp")
                val res = effectiveResignProcessor.writeMetadataWithGuard(
                    sourceFile = file,
                    outputFile = tempOut,
                    meta = StickerMetadata(
                        packName = exportName,
                        publisher = publisher,
                        packId = identifier
                    ),
                    isAnimated = isAnimated
                )
                if (res.isSuccess && tempOut.exists() && tempOut.length() > 0L) {
                    if (!tempOut.renameTo(file)) {
                        tempOut.copyTo(file, overwrite = true)
                        tempOut.delete()
                    }
                } else {
                    tempOut.delete()
                }
            }
        }
    }

    suspend fun setSelectedStickers(identifier: String, selectedIds: Set<Long>) {
        withContext(Dispatchers.IO) {
            val existingBundle = dao.getPackWithStickers(identifier) ?: return@withContext
            val currentSelectedIds = existingBundle.stickers
                .filter { it.isSelected }
                .map { it.id }
                .toSet()
            if (currentSelectedIds == selectedIds) return@withContext

            if (selectedIds.isEmpty()) {
                dao.clearPackStickerSelection(identifier)
            } else {
                dao.setSelectedStickersForPack(identifier, selectedIds.toList())
            }
            val nextVersion = ((existingBundle.pack.imageDataVersion.toIntOrNull() ?: 1) + 1).toString()
            dao.updatePackVersion(identifier, nextVersion)
        }
    }

    suspend fun updateTrayIconFromFile(
        identifier: String,
        sourceFile: File,
        isAnimatedSource: Boolean
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val existing = dao.getPackWithStickers(identifier)?.pack
                ?: error("Sticker pack not found: $identifier")
            val packDir = File(permanentStickersDir, identifier).apply { mkdirs() }
            val newFileName = "tray_${System.currentTimeMillis()}.png"
            val outputFile = File(packDir, newFileName)

            val generated = conversionEngine.generateTrayIconFile(
                sourceFile = sourceFile,
                isAnimated = isAnimatedSource,
                outputFile = outputFile
            ).getOrThrow()

            if (!WhatsAppValidationSpec.isValidTrayIcon(generated)) {
                generated.delete()
                error("Tray icon failed WhatsApp 96x96 PNG (< 50 KB) validation.")
            }

            val nextVersion = ((existing.imageDataVersion.toIntOrNull() ?: 1) + 1).toString()
            dao.updatePackTrayIcon(
                identifier = identifier,
                trayImageFile = newFileName,
                imageDataVersion = nextVersion
            )

            if (existing.trayImageFile != newFileName) {
                File(packDir, existing.trayImageFile).delete()
            }

            // Apply updated tray icon uniformly across sibling parts in multi-part groups
            if (existing.sourceTelegramName.isNotBlank()) {
                val siblings = dao.getPackEntitiesBySourceTelegramName(existing.sourceTelegramName)
                    .filter { it.identifier != identifier }
                for (sibling in siblings) {
                    val siblingDir = File(permanentStickersDir, sibling.identifier).apply { mkdirs() }
                    val siblingTrayFile = File(siblingDir, newFileName)
                    generated.copyTo(siblingTrayFile, overwrite = true)
                    val siblingNextVer = ((sibling.imageDataVersion.toIntOrNull() ?: 1) + 1).toString()
                    dao.updatePackTrayIcon(
                        identifier = sibling.identifier,
                        trayImageFile = newFileName,
                        imageDataVersion = siblingNextVer
                    )
                    if (sibling.trayImageFile != newFileName) {
                        File(siblingDir, sibling.trayImageFile).delete()
                    }
                }
            }
            generated
        }
    }

    suspend fun markPackSyncedWithWhatsApp(identifier: String) {
        withContext(Dispatchers.IO) {
            dao.markPackSynced(identifier)
        }
    }

    suspend fun deletePack(identifier: String) {
        withContext(Dispatchers.IO) {
            dao.deletePackByIdentifier(identifier)
            File(permanentStickersDir, identifier).deleteRecursively()
        }
    }

    suspend fun deletePackGroup(sourceKey: String) {
        withContext(Dispatchers.IO) {
            val ids = dao.getIdentifiersBySourceTelegramName(sourceKey)
            dao.deletePacksBySourceTelegramName(sourceKey)
            for (id in ids) {
                File(permanentStickersDir, id).deleteRecursively()
            }
        }
    }

    private fun StickerPackWithStickers.toDomainModel(
        summary: StickerPackSummaryRow? = null
    ): StickerPack {
        val packDir = File(permanentStickersDir, pack.identifier)
        val sortedStickers = stickers.sortedBy { it.id }.map { entity ->
            StickerItem(
                id = entity.id,
                imageFileName = entity.imageFileName,
                emojis = entity.emojis.split(",").map { it.trim() }.filter { it.isNotEmpty() },
                filePath = File(packDir, entity.imageFileName).absolutePath,
                isSelected = entity.isSelected
            )
        }
        val selectedFromEntities = sortedStickers.count { it.isSelected }
        val resolvedSelectedCount = when {
            summary != null && summary.selectedStickerCount > 0 -> summary.selectedStickerCount
            selectedFromEntities > 0 -> selectedFromEntities
            summary != null && summary.totalStickerCount > 0 && sortedStickers.isEmpty() -> summary.totalStickerCount
            else -> selectedFromEntities
        }
        val resolvedTotalCount = maxOf(sortedStickers.size, summary?.totalStickerCount ?: 0)

        return StickerPack(
            identifier = pack.identifier,
            name = pack.name,
            publisher = pack.publisher,
            trayImageFile = pack.trayImageFile,
            trayImagePath = File(packDir, pack.trayImageFile).absolutePath,
            imageDataVersion = pack.imageDataVersion,
            avoidCache = pack.avoidCache,
            animatedStickerPack = pack.animatedStickerPack,
            sourceTelegramName = pack.sourceTelegramName,
            createdAt = pack.createdAt,
            stickers = sortedStickers,
            isAddedToWhatsApp = false,
            hasPendingChanges = pack.hasPendingChanges,
            selectedStickerCount = resolvedSelectedCount,
            totalStickerCount = resolvedTotalCount
        )
    }
}
