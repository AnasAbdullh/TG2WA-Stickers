package com.tg2wa.stickers.data.repository

import android.content.Context
import com.tg2wa.stickers.data.local.StickerPackDao
import com.tg2wa.stickers.data.local.StickerPackWithStickers
import com.tg2wa.stickers.data.remote.ProxyApiClient
import com.tg2wa.stickers.data.remote.dto.TelegramPackDto
import com.tg2wa.stickers.domain.converter.ConversionEngine
import com.tg2wa.stickers.domain.converter.ConversionOutput
import com.tg2wa.stickers.domain.model.StickerItem
import com.tg2wa.stickers.domain.model.StickerPack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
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
        dao.observeAllPacksWithStickers().map { list ->
            list.map { it.toDomainModel() }
        }

    fun observePack(identifier: String): Flow<StickerPack?> =
        dao.observePackWithStickers(identifier).map { it?.toDomainModel() }

    suspend fun fetchTelegramPack(packNameOrUrl: String, baseUrl: String): TelegramPackDto =
        apiClient.fetchStickerSet(packNameOrUrl, baseUrl)

    suspend fun importAndConvertPack(
        packDto: TelegramPackDto,
        baseUrl: String,
        tempDir: File,
        onDownloadProgress: suspend (completed: Int, total: Int) -> Unit,
        onConvertProgress: suspend (completed: Int, total: Int) -> Unit,
        onValidating: suspend () -> Unit
    ): ConversionOutput {
        val downloadResult = apiClient.downloadPackFilesParallel(
            stickers = packDto.stickers,
            tempDir = tempDir,
            baseUrl = baseUrl,
            concurrency = ProxyApiClient.DEFAULT_DOWNLOAD_CONCURRENCY,
            onProgress = onDownloadProgress
        )

        val output = conversionEngine.convertAndPackage(
            tgName = packDto.name,
            tgTitle = packDto.title,
            downloadedStickers = downloadResult.downloaded,
            downloadedFailedCount = downloadResult.failedCount,
            onConvertProgress = onConvertProgress,
            onValidating = onValidating
        )

        withContext(Dispatchers.IO) {
            val previousIds = dao.getIdentifiersBySourceTelegramName(packDto.name)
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

            // Atomically replace Room records for this Telegram source pack
            dao.replacePacksForSource(
                sourceTelegramName = packDto.name,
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
        return output
    }

    suspend fun updatePackMetadata(identifier: String, newName: String, newPublisher: String) {
        withContext(Dispatchers.IO) {
            val existing = dao.getPackWithStickers(identifier)?.pack ?: return@withContext
            val nextVersion = ((existing.imageDataVersion.toIntOrNull() ?: 1) + 1).toString()
            dao.updatePackMetadata(
                identifier = identifier,
                name = newName.trim().ifEmpty { existing.name }.take(128),
                publisher = newPublisher.trim().ifEmpty { existing.publisher }.take(128),
                imageDataVersion = nextVersion
            )
        }
    }

    suspend fun deletePack(identifier: String) {
        withContext(Dispatchers.IO) {
            dao.deletePackByIdentifier(identifier)
            File(permanentStickersDir, identifier).deleteRecursively()
        }
    }

    private fun StickerPackWithStickers.toDomainModel(): StickerPack {
        val packDir = File(permanentStickersDir, pack.identifier)
        val sortedStickers = stickers.sortedBy { it.id }.map { entity ->
            StickerItem(
                id = entity.id,
                imageFileName = entity.imageFileName,
                emojis = entity.emojis.split(",").map { it.trim() }.filter { it.isNotEmpty() },
                filePath = File(packDir, entity.imageFileName).absolutePath
            )
        }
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
            isAddedToWhatsApp = false
        )
    }
}
