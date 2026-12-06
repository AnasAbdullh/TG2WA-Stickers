package com.tg2wa.stickers.data.repository

import android.content.Context
import com.tg2wa.stickers.data.local.StickerPackDao
import com.tg2wa.stickers.data.local.StickerPackSummaryRow
import com.tg2wa.stickers.data.local.StickerPackWithStickers
import com.tg2wa.stickers.data.remote.ProxyApiClient
import com.tg2wa.stickers.data.remote.StreamedDownloadItem
import com.tg2wa.stickers.data.remote.dto.TelegramPackDto
import com.tg2wa.stickers.domain.converter.ConversionEngine
import com.tg2wa.stickers.domain.converter.ConversionOutput
import com.tg2wa.stickers.domain.converter.LocalMediaInput
import com.tg2wa.stickers.domain.converter.WhatsAppValidationSpec
import com.tg2wa.stickers.domain.model.StickerFormat
import com.tg2wa.stickers.domain.model.StickerItem
import com.tg2wa.stickers.domain.model.StickerPack
import com.tg2wa.stickers.domain.splitter.PackGroupHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File

class StickerPackRepository(
    private val context: Context,
    private val dao: StickerPackDao,
    private val apiClient: ProxyApiClient,
    private val conversionEngine: ConversionEngine
) {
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

    suspend fun fetchTelegramPack(
        packNameOrUrl: String,
        baseUrl: String,
        botToken: String = ""
    ): TelegramPackDto =
        apiClient.fetchStickerSet(packNameOrUrl, baseUrl, botToken)

    suspend fun importAndConvertPack(
        packDto: TelegramPackDto,
        baseUrl: String,
        tempDir: File,
        botToken: String = "",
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
                conversionEngine.convertAndPackageStreaming(
                    tgName = packDto.name,
                    tgTitle = packDto.title,
                    totalStickerCount = packDto.stickers.size,
                    promoteMinorStaticUpfront = promoteMinorStaticUpfront,
                    incomingChannel = channel,
                    onConvertProgress = onConvertProgress,
                    onValidating = onValidating
                )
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
        onConvertProgress: suspend (completed: Int, total: Int) -> Unit,
        onValidating: suspend () -> Unit
    ): ConversionOutput {
        val output = conversionEngine.convertAndPackageLocal(
            sourceKey = sourceKey,
            packTitle = packTitle,
            localInputs = localInputs,
            onConvertProgress = onConvertProgress,
            onValidating = onValidating
        )
        persistPackBundles(sourceKey = sourceKey, output = output)
        return output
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

            val allPacks = dao.getAllPacksWithStickers()
            val siblings = allPacks.map { it.pack }.filter {
                it.sourceTelegramName == existing.sourceTelegramName && existing.sourceTelegramName.isNotBlank()
            }

            if (siblings.size > 1) {
                for (sibling in siblings) {
                    val nextVersion = ((sibling.imageDataVersion.toIntOrNull() ?: 1) + 1).toString()
                    dao.updatePackMetadata(
                        identifier = sibling.identifier,
                        name = cleanBaseName,
                        publisher = cleanPublisher,
                        imageDataVersion = nextVersion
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
            }
        }
    }

    suspend fun setSelectedStickers(identifier: String, selectedIds: Set<Long>) {
        withContext(Dispatchers.IO) {
            val existing = dao.getPackWithStickers(identifier)?.pack ?: return@withContext
            if (selectedIds.isEmpty()) {
                dao.clearPackStickerSelection(identifier)
            } else {
                dao.setSelectedStickersForPack(identifier, selectedIds.toList())
            }
            val nextVersion = ((existing.imageDataVersion.toIntOrNull() ?: 1) + 1).toString()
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
                val siblings = dao.getAllPacksWithStickers()
                    .map { it.pack }
                    .filter { it.sourceTelegramName == existing.sourceTelegramName && it.identifier != identifier }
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
