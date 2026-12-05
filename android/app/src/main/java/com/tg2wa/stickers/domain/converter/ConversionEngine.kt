package com.tg2wa.stickers.domain.converter

import com.tg2wa.stickers.data.local.StickerEntity
import com.tg2wa.stickers.data.local.StickerPackEntity
import com.tg2wa.stickers.data.remote.DownloadedSticker
import com.tg2wa.stickers.domain.model.StickerFormat
import com.tg2wa.stickers.domain.splitter.PackSplitter
import com.tg2wa.stickers.domain.splitter.SplitCandidate
import com.tg2wa.stickers.domain.splitter.SplitRejectionReason
import com.tg2wa.stickers.util.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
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

data class ConversionOutput(
    val packs: List<ConvertedPackBundle>,
    val skippedCount: Int,
    val warningMessage: String?,
    val stagingRoot: File? = null
)

private data class ConvertedStickerItem(
    val originalIndex: Int,
    val source: DownloadedSticker,
    val convertedFile: File,
    val isAnimated: Boolean
)

class ConversionEngine(
    private val staticWebpConverter: StaticWebpConverter,
    private val webmVideoConverter: WebmVideoConverter,
    private val tgsVectorConverter: TgsVectorConverter,
    private val trayIconGenerator: TrayIconGenerator,
    private val permanentStickersRoot: File,
    private val conversionConcurrency: Int = defaultConversionConcurrency()
) {

    suspend fun convertAndPackage(
        tgName: String,
        tgTitle: String,
        downloadedStickers: List<DownloadedSticker>,
        downloadedFailedCount: Int = 0,
        publisher: String = DEFAULT_PUBLISHER,
        onConvertProgress: suspend (completed: Int, total: Int) -> Unit,
        onValidating: suspend () -> Unit
    ): ConversionOutput = withContext(Dispatchers.Default) {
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
            val semaphore = Semaphore(conversionConcurrency.coerceAtLeast(1))

            val convertedResults = coroutineScope {
                downloadedStickers.mapIndexed { index, downloaded ->
                    async {
                        semaphore.withPermit {
                            coroutineContext.ensureActive()
                            val stagedOutput = File(rawStagingDir, "$index.webp")
                            val promoteThis = promoteMinorStaticUpfront && downloaded.format == StickerFormat.STATIC_WEBP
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

                            val done = convertedCounter.incrementAndGet()
                            progressMutex.withLock {
                                onConvertProgress(done, totalToConvert)
                            }

                            val saved = result.getOrNull()
                            if (saved != null && isValidStickerOutput(saved, targetAnimated)) {
                                ConvertedStickerItem(
                                    originalIndex = index,
                                    source = downloaded,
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

            val validItems = convertedResults.filterNotNull().sortedBy { it.originalIndex }.toMutableList()
            var skippedCount = downloadedFailedCount + (downloadedStickers.size - validItems.size)

            // Rescue 1-2 surviving static stickers if animated stickers also survived conversion
            val survivingAnimCount = validItems.count { it.isAnimated }
            val survivingStaticIndices = validItems.indices.filter { !validItems[it].isAnimated }
            if (survivingAnimCount > 0 && survivingStaticIndices.size in 1..2) {
                for (idx in survivingStaticIndices) {
                    val item = validItems[idx]
                    val promotedFile = File(rawStagingDir, "${item.originalIndex}_anim.webp")
                    val promoted = staticWebpConverter
                        .convertToSingleFrameAnimatedWebp(item.source.file, promotedFile)
                        .getOrNull()
                    if (promoted != null && isValidStickerOutput(promoted, isAnimatedPack = true)) {
                        item.convertedFile.delete()
                        validItems[idx] = item.copy(convertedFile = promoted, isAnimated = true)
                    } else {
                        promotedFile.delete()
                    }
                }
            }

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
                    error("WhatsApp requires at least 3 valid stickers of the same type (static or animated) per pack.")
                } else {
                    error("Conversion failed: fewer than 3 valid WhatsApp-compliant stickers remained.")
                }
            }

            val safePublisher = publisher.trim().ifEmpty { DEFAULT_PUBLISHER }.take(PackSplitter.MAX_IDENTIFIER_LENGTH)
            val createdBundles = mutableListOf<ConvertedPackBundle>()

            for (chunk in splitResult.chunks) {
                coroutineContext.ensureActive()
                val packStageDir = File(packsStagingDir, chunk.identifier).apply { mkdirs() }
                val stickerEntities = mutableListOf<StickerEntity>()
                var firstStickerFile: File? = null

                chunk.items.forEachIndexed { outIndex, candidate ->
                    val convertedItem = candidate.payload
                    val outName = "$outIndex.webp"
                    val targetFile = File(packStageDir, outName)
                    if (!convertedItem.convertedFile.renameTo(targetFile)) {
                        convertedItem.convertedFile.copyTo(targetFile, overwrite = true)
                        convertedItem.convertedFile.delete()
                    }
                    if (firstStickerFile == null) {
                        firstStickerFile = targetFile
                    }
                    val webpInfo = WebpInspector.inspectWebp(targetFile)
                    val emojis = sanitizeEmojis(convertedItem.source.dto.emoji)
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
                        emojis = emojis
                    )
                }

                val trayFile = trayIconGenerator.generate(
                    firstStickerFile = firstStickerFile!!,
                    isAnimated = chunk.animatedStickerPack,
                    outputDir = packStageDir
                ).getOrThrow()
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

            val warnings = buildList {
                if (skippedCount > 0) {
                    add("$skippedCount sticker(s) skipped because they failed download, exceeded WhatsApp limits, or were invalid.")
                }
                if (splitResult.rejected.isNotEmpty()) {
                    val rejectedTotal = splitResult.rejected.sumOf { it.items.size }
                    add("$rejectedTotal sticker(s) excluded because WhatsApp requires at least 3 stickers per static/animated pack.")
                }
            }.takeIf { it.isNotEmpty() }?.joinToString(" ")

            rawStagingDir.deleteRecursively()
            ConversionOutput(
                packs = createdBundles,
                skippedCount = skippedCount,
                warningMessage = warnings,
                stagingRoot = stagingRoot
            )
        } catch (ce: CancellationException) {
            stagingRoot.deleteRecursively()
            throw ce
        } catch (t: Throwable) {
            stagingRoot.deleteRecursively()
            throw t
        }
    }

    private fun isValidStickerOutput(file: File, isAnimatedPack: Boolean): Boolean =
        if (isAnimatedPack) {
            WhatsAppValidationSpec.isValidAnimatedSticker(file)
        } else {
            WhatsAppValidationSpec.isValidStaticSticker(file)
        }

    companion object {
        const val DEFAULT_PUBLISHER = "TG2WA Converter"

        fun defaultConversionConcurrency(): Int =
            minOf(4, maxOf(2, Runtime.getRuntime().availableProcessors() / 2))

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
