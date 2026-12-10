package com.tg2wa.stickers.domain.converter

import android.app.ActivityManager
import android.content.Context
import com.tg2wa.stickers.data.local.StickerEntity
import com.tg2wa.stickers.data.local.StickerPackEntity
import com.tg2wa.stickers.data.remote.DownloadedSticker
import com.tg2wa.stickers.data.remote.StreamedDownloadItem
import com.tg2wa.stickers.domain.model.StickerFormat
import com.tg2wa.stickers.domain.metadata.StickerMetadata
import com.tg2wa.stickers.domain.metadata.StickerResignProcessor
import com.tg2wa.stickers.domain.splitter.PackGroupHelper
import com.tg2wa.stickers.domain.splitter.PackSplitter
import com.tg2wa.stickers.domain.splitter.SplitCandidate
import com.tg2wa.stickers.domain.splitter.SplitRejectionReason
import com.tg2wa.stickers.util.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.text.BreakIterator
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

data class ConvertedPackBundle(
    val pack: StickerPackEntity,
    val stickers: List<StickerEntity>,
    val stagedDir: File
)

enum class ConversionFailureReason {
    NO_CONVERTIBLE_TELEGRAM_STICKERS,
    NO_CONVERTIBLE_LOCAL_FILES,
    MIN_STICKERS_SAME_TYPE,
    FEWER_THAN_THREE_COMPLIANT
}

class ConversionException(
    val reason: ConversionFailureReason,
    message: String
) : IllegalStateException(message)

data class ConversionOutput(
    val packs: List<ConvertedPackBundle>,
    val skippedCount: Int,
    val warningMessage: String?,
    val stagingRoot: File? = null,
    val rejectedByTypeCount: Int = 0
)

private data class ConvertedStickerItem(
    val originalIndex: Int,
    val emoji: String?,
    val sourceFile: File,
    val convertedFile: File,
    val isAnimated: Boolean
)

class ConversionEngine(
    private val staticWebpConverter: StaticWebpConverter,
    private val webmVideoConverter: WebmVideoConverter,
    private val tgsVectorConverter: TgsVectorConverter,
    private val trayIconGenerator: TrayIconGenerator,
    private val permanentStickersRoot: File,
    private val conversionConcurrency: Int = defaultConversionConcurrency(),
    private val staticConcurrency: Int = defaultStaticConcurrency(),
    private val animatedConcurrency: Int = minOf(3, maxOf(2, conversionConcurrency)),
    private val resignProcessor: StickerResignProcessor? = null
) {

    suspend fun convertAndPackage(
        tgName: String,
        tgTitle: String,
        downloadedStickers: List<DownloadedSticker>,
        downloadedFailedCount: Int = 0,
        publisher: String = DEFAULT_PUBLISHER,
        injectExifMetadata: Boolean = false,
        onConvertProgress: suspend (completed: Int, total: Int) -> Unit,
        onValidating: suspend () -> Unit
    ): ConversionOutput = withContext(Dispatchers.IO) {
        if (downloadedStickers.isEmpty()) {
            error("No convertible stickers found in this Telegram pack.")
        }

        val animatedInputCount = downloadedStickers.count { it.format.isAnimated }
        val staticInputCount = downloadedStickers.size - animatedInputCount
        val promoteMinorStaticUpfront = animatedInputCount > 0 && staticInputCount in 1..2

        val stagingRoot = File(permanentStickersRoot, ".staging_${UUID.randomUUID()}").apply {
            mkdirs()
        }
        val rawStagingDir = File(stagingRoot, "raw").apply { mkdirs() }
        val packsStagingDir = File(stagingRoot, "packs").apply { mkdirs() }

        try {
            val totalToConvert = downloadedStickers.size
            val convertedCounter = AtomicInteger(0)
            val progressMutex = Mutex()
            val staticSemaphore = Semaphore(staticConcurrency.coerceIn(1, 6))
            val animatedSemaphore = Semaphore(animatedConcurrency.coerceIn(1, 3))

            val convertedResults = coroutineScope {
                downloadedStickers.mapIndexed { index, downloaded ->
                    async {
                        val promoteThis = promoteMinorStaticUpfront && downloaded.format == StickerFormat.STATIC_WEBP
                        val targetAnimated = downloaded.format.isAnimated || promoteThis
                        val gate = if (targetAnimated) animatedSemaphore else staticSemaphore
                        gate.withPermit {
                            coroutineContext.ensureActive()
                            val item = convertDownloadedSticker(
                                index = index,
                                downloaded = downloaded,
                                rawStagingDir = rawStagingDir,
                                promoteThis = promoteThis
                            )
                            val done = convertedCounter.incrementAndGet()
                            progressMutex.withLock {
                                onConvertProgress(done, totalToConvert)
                            }
                            item
                        }
                    }
                }.awaitAll()
            }

            onValidating()

            val validItems = convertedResults.filterNotNull().sortedBy { it.originalIndex }.toMutableList()
            val skippedCount = downloadedFailedCount + (downloadedStickers.size - validItems.size)

            rescueMinorStaticItems(validItems, rawStagingDir)

            packageValidatedItems(
                tgName = tgName,
                tgTitle = tgTitle,
                validItems = validItems,
                skippedCount = skippedCount,
                publisher = publisher,
                injectExifMetadata = injectExifMetadata,
                stagingRoot = stagingRoot,
                rawStagingDir = rawStagingDir,
                packsStagingDir = packsStagingDir
            )
        } catch (ce: CancellationException) {
            stagingRoot.deleteRecursively()
            throw ce
        } catch (t: Throwable) {
            stagingRoot.deleteRecursively()
            throw t
        }
    }

    suspend fun convertAndPackageStreaming(
        tgName: String,
        tgTitle: String,
        totalStickerCount: Int,
        promoteMinorStaticUpfront: Boolean,
        incomingChannel: ReceiveChannel<StreamedDownloadItem>,
        publisher: String = DEFAULT_PUBLISHER,
        injectExifMetadata: Boolean = false,
        onConvertProgress: suspend (completed: Int, total: Int) -> Unit,
        onValidating: suspend () -> Unit
    ): ConversionOutput = withContext(Dispatchers.IO) {
        val stagingRoot = File(permanentStickersRoot, ".staging_${UUID.randomUUID()}").apply {
            mkdirs()
        }
        val rawStagingDir = File(stagingRoot, "raw").apply { mkdirs() }
        val packsStagingDir = File(stagingRoot, "packs").apply { mkdirs() }

        try {
            val convertedCounter = AtomicInteger(0)
            val downloadedCount = AtomicInteger(0)
            val downloadFailedCount = AtomicInteger(0)
            val progressMutex = Mutex()
            val staticSemaphore = Semaphore(staticConcurrency.coerceIn(1, 6))
            val animatedSemaphore = Semaphore(animatedConcurrency.coerceIn(1, 3))

            val convertedResults = coroutineScope {
                val tasks = mutableListOf<Deferred<ConvertedStickerItem?>>()
                for (event in incomingChannel) {
                    val downloaded = event.downloaded
                    if (downloaded == null) {
                        downloadFailedCount.incrementAndGet()
                        continue
                    }
                    downloadedCount.incrementAndGet()
                    tasks += async {
                        val promoteThis =
                            promoteMinorStaticUpfront && downloaded.format == StickerFormat.STATIC_WEBP
                        val targetAnimated = downloaded.format.isAnimated || promoteThis
                        val gate = if (targetAnimated) animatedSemaphore else staticSemaphore
                        gate.withPermit {
                            coroutineContext.ensureActive()
                            val item = convertDownloadedSticker(
                                index = event.index,
                                downloaded = downloaded,
                                rawStagingDir = rawStagingDir,
                                promoteThis = promoteThis
                            )
                            val done = convertedCounter.incrementAndGet()
                            val totalTarget = totalStickerCount.coerceAtLeast(done)
                            progressMutex.withLock {
                                onConvertProgress(done, totalTarget)
                            }
                            item
                        }
                    }
                }
                tasks.awaitAll()
            }

            if (downloadedCount.get() == 0) {
                throw ConversionException(
                    ConversionFailureReason.NO_CONVERTIBLE_TELEGRAM_STICKERS,
                    "No convertible stickers found in this Telegram pack."
                )
            }

            onValidating()

            val validItems = convertedResults.filterNotNull().sortedBy { it.originalIndex }.toMutableList()
            val skippedCount = downloadFailedCount.get() + (downloadedCount.get() - validItems.size)

            rescueMinorStaticItems(validItems, rawStagingDir)

            packageValidatedItems(
                tgName = tgName,
                tgTitle = tgTitle,
                validItems = validItems,
                skippedCount = skippedCount,
                publisher = publisher,
                injectExifMetadata = injectExifMetadata,
                stagingRoot = stagingRoot,
                rawStagingDir = rawStagingDir,
                packsStagingDir = packsStagingDir
            )
        } catch (ce: CancellationException) {
            stagingRoot.deleteRecursively()
            throw ce
        } catch (t: Throwable) {
            stagingRoot.deleteRecursively()
            throw t
        }
    }

    private suspend fun convertDownloadedSticker(
        index: Int,
        downloaded: DownloadedSticker,
        rawStagingDir: File,
        promoteThis: Boolean
    ): ConvertedStickerItem? {
        val stagedOutput = File(rawStagingDir, "$index.webp")
        val targetAnimated = downloaded.format.isAnimated || promoteThis

        val result = when {
            promoteThis ->
                staticWebpConverter.convertToSingleFrameAnimatedWebp(downloaded.file, stagedOutput)
            downloaded.format == StickerFormat.STATIC_WEBP ->
                staticWebpConverter.convert(downloaded.file, stagedOutput)
            downloaded.format == StickerFormat.VIDEO_WEBM ->
                webmVideoConverter.convert(downloaded.file, stagedOutput)
            downloaded.format == StickerFormat.ANIMATED_TGS ->
                tgsVectorConverter.convert(downloaded.file, stagedOutput)
            else -> Result.failure(IllegalStateException("Unsupported format"))
        }

        val saved = result.getOrNull()
        return if (saved != null && isValidStickerOutput(saved, targetAnimated)) {
            ConvertedStickerItem(
                originalIndex = index,
                emoji = downloaded.dto.emoji,
                sourceFile = downloaded.file,
                convertedFile = saved,
                isAnimated = targetAnimated
            )
        } else {
            stagedOutput.delete()
            null
        }
    }

    private suspend fun rescueMinorStaticItems(
        validItems: MutableList<ConvertedStickerItem>,
        rawStagingDir: File
    ) {
        val survivingAnimCount = validItems.count { it.isAnimated }
        val survivingStaticIndices = validItems.indices.filter { !validItems[it].isAnimated }
        if (survivingAnimCount > 0 && survivingStaticIndices.size in 1..2) {
            for (idx in survivingStaticIndices) {
                val item = validItems[idx]
                val promotedFile = File(rawStagingDir, "${item.originalIndex}_anim.webp")
                val promoted = staticWebpConverter
                    .convertToSingleFrameAnimatedWebp(item.sourceFile, promotedFile)
                    .getOrNull()
                if (promoted != null && isValidStickerOutput(promoted, isAnimatedPack = true)) {
                    item.convertedFile.delete()
                    validItems[idx] = item.copy(convertedFile = promoted, isAnimated = true)
                } else {
                    promotedFile.delete()
                }
            }
        }
    }

    suspend fun convertAndPackageLocal(
        sourceKey: String,
        packTitle: String,
        localInputs: List<LocalMediaInput>,
        publisher: String = DEFAULT_PUBLISHER,
        injectExifMetadata: Boolean = false,
        onConvertProgress: suspend (completed: Int, total: Int) -> Unit,
        onValidating: suspend () -> Unit
    ): ConversionOutput = withContext(Dispatchers.IO) {
        if (localInputs.isEmpty()) {
            throw ConversionException(
                ConversionFailureReason.NO_CONVERTIBLE_LOCAL_FILES,
                "No convertible local media files selected."
            )
        }

        val stagingRoot = File(permanentStickersRoot, ".staging_${UUID.randomUUID()}").apply {
            mkdirs()
        }
        val rawStagingDir = File(stagingRoot, "raw").apply { mkdirs() }
        val packsStagingDir = File(stagingRoot, "packs").apply { mkdirs() }

        try {
            val totalToConvert = localInputs.size
            val convertedCounter = AtomicInteger(0)
            val progressMutex = Mutex()
            val staticSemaphore = Semaphore(staticConcurrency.coerceIn(1, 6))
            val animatedSemaphore = Semaphore(animatedConcurrency.coerceIn(1, 3))

            val convertedResults = coroutineScope {
                localInputs.mapIndexed { index, input ->
                    async {
                        val targetAnimated = input.kind.isAnimated
                        val gate = if (targetAnimated) animatedSemaphore else staticSemaphore
                        gate.withPermit {
                            coroutineContext.ensureActive()
                            val stagedOutput = File(rawStagingDir, "$index.webp")

                            val result = when (input.kind) {
                                LocalMediaKind.STATIC_IMAGE ->
                                    staticWebpConverter.convert(input.file, stagedOutput)

                                LocalMediaKind.ANIMATED_WEBP -> {
                                    if (WhatsAppValidationSpec.isValidAnimatedSticker(input.file)) {
                                        runCatching {
                                            input.file.copyTo(stagedOutput, overwrite = true)
                                            stagedOutput
                                        }
                                    } else {
                                        webmVideoConverter.convert(input.file, stagedOutput, forceVp9Decoder = false)
                                    }
                                }

                                LocalMediaKind.ANIMATED_GIF, LocalMediaKind.VIDEO_MP4 ->
                                    webmVideoConverter.convert(input.file, stagedOutput, forceVp9Decoder = false)

                                LocalMediaKind.VIDEO_WEBM -> {
                                    val vp9 = webmVideoConverter.convert(input.file, stagedOutput, forceVp9Decoder = true)
                                    if (vp9.isSuccess) vp9 else webmVideoConverter.convert(input.file, stagedOutput, forceVp9Decoder = false)
                                }

                                LocalMediaKind.UNSUPPORTED ->
                                    Result.failure(IllegalStateException("Unsupported file: ${input.file.name}"))
                            }

                            val done = convertedCounter.incrementAndGet()
                            progressMutex.withLock {
                                onConvertProgress(done, totalToConvert)
                            }

                            val saved = result.getOrNull()
                            if (saved != null && isValidStickerOutput(saved, targetAnimated)) {
                                ConvertedStickerItem(
                                    originalIndex = index,
                                    emoji = input.emoji,
                                    sourceFile = input.file,
                                    convertedFile = saved,
                                    isAnimated = targetAnimated
                                )
                            } else {
                                stagedOutput.delete()
                                null
                            }
                        }
                    }
                }.awaitAll()
            }

            onValidating()

            val validItems = convertedResults.filterNotNull().sortedBy { it.originalIndex }
            val skippedCount = localInputs.size - validItems.size

            packageValidatedItems(
                tgName = sourceKey,
                tgTitle = packTitle,
                validItems = validItems,
                skippedCount = skippedCount,
                publisher = publisher,
                injectExifMetadata = injectExifMetadata,
                stagingRoot = stagingRoot,
                rawStagingDir = rawStagingDir,
                packsStagingDir = packsStagingDir
            )
        } catch (ce: CancellationException) {
            stagingRoot.deleteRecursively()
            throw ce
        } catch (t: Throwable) {
            stagingRoot.deleteRecursively()
            throw t
        }
    }

    suspend fun generateTrayIconFile(
        sourceFile: File,
        isAnimated: Boolean,
        outputFile: File
    ): Result<File> = trayIconGenerator.generateToFile(
        sourceFile = sourceFile,
        isAnimated = isAnimated,
        outputFile = outputFile
    )

    private suspend fun packageValidatedItems(
        tgName: String,
        tgTitle: String,
        validItems: List<ConvertedStickerItem>,
        skippedCount: Int,
        publisher: String,
        injectExifMetadata: Boolean,
        stagingRoot: File,
        rawStagingDir: File,
        packsStagingDir: File
    ): ConversionOutput {
        val candidates = validItems.map { item ->
            SplitCandidate(
                isAnimated = item.isAnimated,
                payload = item
            )
        }

        val splitResult = PackSplitter.split(
            tgName = tgName,
            tgTitle = tgTitle,
            items = candidates,
            promoteMinorStaticToAnimated = false
        )

        if (splitResult.chunks.isEmpty()) {
            val tooFew = splitResult.rejected.any { it.reason == SplitRejectionReason.TOO_FEW_STICKERS }
            if (tooFew) {
                throw ConversionException(
                    ConversionFailureReason.MIN_STICKERS_SAME_TYPE,
                    "WhatsApp requires at least 3 valid stickers of the same type (static or animated) per pack."
                )
            } else {
                throw ConversionException(
                    ConversionFailureReason.FEWER_THAN_THREE_COMPLIANT,
                    "Conversion failed: fewer than 3 valid WhatsApp-compliant stickers remained."
                )
            }
        }

        val safePublisher = publisher.trim().ifEmpty { DEFAULT_PUBLISHER }.take(PackSplitter.MAX_IDENTIFIER_LENGTH)
        val createdBundles = mutableListOf<ConvertedPackBundle>()
        val activeResignProcessor = if (injectExifMetadata) {
            resignProcessor ?: StickerResignProcessor(
                staticWebpConverter = staticWebpConverter,
                webmVideoConverter = webmVideoConverter,
                tempRootDir = rawStagingDir
            )
        } else {
            null
        }

        val totalChunks = splitResult.chunks.size
        splitResult.chunks.forEachIndexed { chunkIndex, chunk ->
            kotlin.coroutines.coroutineContext.ensureActive()
            val packStageDir = File(packsStagingDir, chunk.identifier).apply { mkdirs() }
            val stickerEntities = mutableListOf<StickerEntity>()
            var firstStickerFile: File? = null
            val exportPackName = PackGroupHelper.formatExportPackName(
                chunk.name,
                chunkIndex + 1,
                totalChunks
            )

            chunk.items.forEachIndexed { outIndex, candidate ->
                val convertedItem = candidate.payload
                val outName = "$outIndex.webp"
                val targetFile = File(packStageDir, outName)
                if (!convertedItem.convertedFile.renameTo(targetFile)) {
                    convertedItem.convertedFile.copyTo(targetFile, overwrite = true)
                    convertedItem.convertedFile.delete()
                }
                if (activeResignProcessor != null) {
                    val signedTemp = File(packStageDir, "${outName}.signed")
                    val signedRes = activeResignProcessor.writeMetadataWithGuard(
                        sourceFile = targetFile,
                        outputFile = signedTemp,
                        meta = StickerMetadata(
                            packName = exportPackName,
                            publisher = safePublisher,
                            packId = chunk.identifier
                        ),
                        isAnimated = chunk.animatedStickerPack
                    )
                    if (signedRes.isSuccess && signedTemp.exists() && signedTemp.length() > 0L) {
                        if (!signedTemp.renameTo(targetFile)) {
                            signedTemp.copyTo(targetFile, overwrite = true)
                            signedTemp.delete()
                        }
                    } else {
                        signedTemp.delete()
                    }
                }
                if (firstStickerFile == null) {
                    firstStickerFile = targetFile
                }
                val webpInfo = WebpInspector.inspectWebp(targetFile)
                val emojis = sanitizeEmojis(convertedItem.emoji)
                AppLog.d(
                    "TG2WA_WA",
                    "Pack ${chunk.identifier} sticker $outName: size=${targetFile.length()}B " +
                        "dim=${webpInfo?.width}x${webpInfo?.height} anim=${webpInfo?.isAnimated} " +
                        "hasAnim=${webpInfo?.hasAnimChunk} frames=${webpInfo?.frameCount} " +
                        "minDur=${webpInfo?.minFrameDurationMs}ms totalDur=${webpInfo?.totalDurationMs}ms " +
                        "loop=${webpInfo?.loopCount} emojis=$emojis"
                )
                stickerEntities += StickerEntity(
                    packIdentifier = chunk.identifier,
                    imageFileName = outName,
                    emojis = emojis,
                    isSelected = outIndex < PackSplitter.MAX_PACK_SIZE
                )
            }

            val trayFile = if (createdBundles.isEmpty()) {
                trayIconGenerator.generate(
                    firstStickerFile = firstStickerFile!!,
                    isAnimated = chunk.animatedStickerPack,
                    outputDir = packStageDir
                ).getOrThrow()
            } else {
                val primaryBundle = createdBundles.first()
                val sourceTray = File(primaryBundle.stagedDir, primaryBundle.pack.trayImageFile)
                val siblingTray = File(packStageDir, primaryBundle.pack.trayImageFile)
                if (sourceTray.exists()) {
                    sourceTray.copyTo(siblingTray, overwrite = true)
                    siblingTray
                } else {
                    trayIconGenerator.generate(
                        firstStickerFile = firstStickerFile!!,
                        isAnimated = chunk.animatedStickerPack,
                        outputDir = packStageDir
                    ).getOrThrow()
                }
            }
            val trayPng = WebpInspector.inspectPng(trayFile)
            AppLog.d(
                "TG2WA_WA",
                "Pack ${chunk.identifier} tray=${trayFile.name} size=${trayFile.length()}B " +
                    "dim=${trayPng?.width}x${trayPng?.height}"
            )

            val packEntity = StickerPackEntity(
                identifier = chunk.identifier,
                name = chunk.name.take(PackSplitter.MAX_IDENTIFIER_LENGTH),
                publisher = safePublisher,
                trayImageFile = trayFile.name,
                imageDataVersion = "1",
                avoidCache = false,
                animatedStickerPack = chunk.animatedStickerPack,
                sourceTelegramName = tgName
            )
            createdBundles += ConvertedPackBundle(
                pack = packEntity,
                stickers = stickerEntities,
                stagedDir = packStageDir
            )
        }

        val rejectedTotal = splitResult.rejected.sumOf { it.items.size }
        val warnings = buildList {
            if (skippedCount > 0) {
                add("$skippedCount item(s) skipped because they failed conversion, exceeded WhatsApp limits, or were unsupported.")
            }
            if (rejectedTotal > 0) {
                add("$rejectedTotal item(s) excluded because WhatsApp requires at least 3 stickers per static/animated pack.")
            }
        }.takeIf { it.isNotEmpty() }?.joinToString(" ")

        rawStagingDir.deleteRecursively()
        return ConversionOutput(
            packs = createdBundles,
            skippedCount = skippedCount,
            warningMessage = warnings,
            stagingRoot = stagingRoot,
            rejectedByTypeCount = rejectedTotal
        )
    }

    private fun isValidStickerOutput(file: File, isAnimatedPack: Boolean): Boolean =
        if (isAnimatedPack) {
            WhatsAppValidationSpec.isValidAnimatedSticker(file)
        } else {
            WhatsAppValidationSpec.isValidStaticSticker(file)
        }

    companion object {
        const val DEFAULT_PUBLISHER = "TG2WA Converter"
        private const val LOW_RAM_THRESHOLD_BYTES = 3L * 1024L * 1024L * 1024L

        fun isLowMemoryDevice(context: Context): Boolean {
            val am = runCatching {
                context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            }.getOrNull() ?: return false
            if (am.isLowRamDevice) return true
            val memInfo = ActivityManager.MemoryInfo()
            am.getMemoryInfo(memInfo)
            return memInfo.totalMem in 1L..LOW_RAM_THRESHOLD_BYTES
        }

        fun defaultConversionConcurrency(isLowRam: Boolean = false): Int =
            if (isLowRam) 1 else minOf(3, maxOf(2, Runtime.getRuntime().availableProcessors() / 2))

        fun defaultStaticConcurrency(isLowRam: Boolean = false): Int =
            if (isLowRam) 2 else minOf(6, maxOf(4, Runtime.getRuntime().availableProcessors()))

        fun defaultAnimatedConcurrency(
            isLowRam: Boolean = false,
            conversionConcurrency: Int = defaultConversionConcurrency(isLowRam)
        ): Int = if (isLowRam) 1 else minOf(3, maxOf(2, conversionConcurrency))

        fun sanitizeEmojis(rawEmoji: String?): String {
            val cleaned = rawEmoji?.trim().orEmpty()
            if (cleaned.isEmpty()) return "😀"

            val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
            iterator.setText(cleaned)
            val clusters = mutableListOf<String>()
            var start = iterator.first()
            var end = iterator.next()
            while (end != BreakIterator.DONE) {
                val cluster = cleaned.substring(start, end).trim()
                if (cluster.isNotEmpty() && cluster != ",") {
                    clusters += cluster
                    if (clusters.size >= 3) break
                }
                start = end
                end = iterator.next()
            }

            return if (clusters.isEmpty()) "😀" else clusters.joinToString(",")
        }
    }
}
