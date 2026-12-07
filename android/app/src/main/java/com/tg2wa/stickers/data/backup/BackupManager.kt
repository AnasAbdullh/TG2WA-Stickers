package com.tg2wa.stickers.data.backup

import android.content.Context
import com.tg2wa.stickers.data.local.StickerEntity
import com.tg2wa.stickers.data.local.StickerPackDao
import com.tg2wa.stickers.data.local.StickerPackEntity
import com.tg2wa.stickers.domain.converter.WhatsAppValidationSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

@Serializable
data class BackupManifest(
    val schemaVersion: Int = 1,
    val exportedAt: Long = System.currentTimeMillis(),
    val packs: List<BackupPackRecord> = emptyList()
)

@Serializable
data class BackupPackRecord(
    val identifier: String,
    val name: String,
    val publisher: String,
    val trayImageFile: String,
    val imageDataVersion: String = "1",
    val avoidCache: Boolean = false,
    val animatedStickerPack: Boolean = false,
    val sourceTelegramName: String,
    val createdAt: Long = System.currentTimeMillis(),
    val stickers: List<BackupStickerRecord> = emptyList()
)

@Serializable
data class BackupStickerRecord(
    val imageFileName: String,
    val emojis: String,
    val isSelected: Boolean = true
)

class BackupManager(
    private val context: Context,
    private val dao: StickerPackDao,
    private val json: Json = Json {
        ignoreUnknownKeys = true
        prettyPrint = true
    }
) {
    private val permanentStickersDir: File
        get() = File(context.filesDir, "stickers").apply { mkdirs() }

    suspend fun exportBackup(outputStream: OutputStream): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val allPacks = dao.getAllPacksWithStickers()
            val packRecords = allPacks.map { item ->
                val p = item.pack
                BackupPackRecord(
                    identifier = p.identifier,
                    name = p.name,
                    publisher = p.publisher,
                    trayImageFile = p.trayImageFile,
                    imageDataVersion = p.imageDataVersion,
                    avoidCache = p.avoidCache,
                    animatedStickerPack = p.animatedStickerPack,
                    sourceTelegramName = p.sourceTelegramName,
                    createdAt = p.createdAt,
                    stickers = item.stickers.sortedBy { it.id }.map { s ->
                        BackupStickerRecord(
                            imageFileName = s.imageFileName,
                            emojis = s.emojis,
                            isSelected = s.isSelected
                        )
                    }
                )
            }

            val manifest = BackupManifest(packs = packRecords)
            val addedEntries = HashSet<String>()

            ZipOutputStream(outputStream.buffered()).use { zos ->
                val manifestBytes = json.encodeToString(manifest).toByteArray(Charsets.UTF_8)
                zos.putNextEntry(ZipEntry(MANIFEST_FILE_NAME))
                zos.write(manifestBytes)
                zos.closeEntry()
                addedEntries += MANIFEST_FILE_NAME

                for (record in packRecords) {
                    val packDir = File(permanentStickersDir, record.identifier)
                    if (!packDir.exists()) continue

                    val filesToCopy = buildList {
                        add(record.trayImageFile)
                        addAll(record.stickers.map { it.imageFileName })
                    }.distinct()

                    for (fileName in filesToCopy) {
                        if (!isSafeSingleName(fileName)) continue
                        val file = File(packDir, fileName)
                        if (!file.exists() || !file.isFile) continue
                        val entryName = "files/${record.identifier}/$fileName"
                        if (!addedEntries.add(entryName)) continue
                        zos.putNextEntry(ZipEntry(entryName))
                        file.inputStream().use { input -> input.copyTo(zos) }
                        zos.closeEntry()
                    }
                }
            }

            packRecords.size
        }
    }

    suspend fun restoreBackup(inputStream: InputStream): Result<Int> = withContext(Dispatchers.IO) {
        val stagingDir = File(context.cacheDir, "restore_tmp_${UUID.randomUUID()}").apply { mkdirs() }
        try {
            runCatching {
                val canonicalRoot = stagingDir.canonicalFile
                val canonicalPrefix = canonicalRoot.path + File.separator

                var totalUncompressedBytes = 0L
                var entryCount = 0
                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)

                ZipInputStream(inputStream.buffered()).use { zis ->
                    var entry = zis.nextEntry
                    while (entry != null) {
                        entryCount++
                        if (entryCount > MAX_RESTORE_ENTRIES) {
                            throw SecurityException("Backup archive exceeds maximum entry limit ($MAX_RESTORE_ENTRIES)")
                        }
                        if (!entry.isDirectory) {
                            val entryName = entry.name.replace('\\', '/').trimStart('/')
                            if (entryName.isNotEmpty() && !entryName.contains("..")) {
                                val target = File(canonicalRoot, entryName).canonicalFile
                                if (!target.path.startsWith(canonicalPrefix)) {
                                    throw SecurityException("Blocked unsafe zip entry: ${entry.name}")
                                }
                                target.parentFile?.mkdirs()
                                val isManifestEntry = entryName == MANIFEST_FILE_NAME
                                var entryBytes = 0L
                                target.outputStream().use { out ->
                                    while (true) {
                                        val read = zis.read(buffer)
                                        if (read < 0) break
                                        entryBytes += read
                                        totalUncompressedBytes += read
                                        if (isManifestEntry && entryBytes > MAX_MANIFEST_BYTES) {
                                            throw SecurityException("Backup manifest exceeds size limit")
                                        }
                                        if (totalUncompressedBytes > MAX_RESTORE_TOTAL_BYTES) {
                                            throw SecurityException("Backup archive exceeds maximum uncompressed size ($MAX_RESTORE_TOTAL_BYTES bytes)")
                                        }
                                        out.write(buffer, 0, read)
                                    }
                                }
                            }
                        }
                        zis.closeEntry()
                        entry = zis.nextEntry
                    }
                }

                val manifestFile = File(canonicalRoot, MANIFEST_FILE_NAME)
                if (!manifestFile.exists() || !manifestFile.isFile) {
                    error("Invalid backup archive: missing $MANIFEST_FILE_NAME")
                }

                val manifest = json.decodeFromString<BackupManifest>(
                    manifestFile.readText(Charsets.UTF_8)
                )
                if (manifest.schemaVersion !in MIN_SCHEMA_VERSION..MAX_SCHEMA_VERSION) {
                    error("Unsupported backup schemaVersion: ${manifest.schemaVersion}")
                }

                var restoredCount = 0
                for (record in manifest.packs) {
                    if (!isSafePackIdentifier(record.identifier) || !isSafeSingleName(record.trayImageFile)) {
                        continue
                    }

                    val sourcePackDir = File(File(canonicalRoot, "files"), record.identifier)
                    if (!sourcePackDir.exists() || !sourcePackDir.isDirectory) continue

                    val traySource = File(sourcePackDir, record.trayImageFile)
                    if (!traySource.exists() || !traySource.isFile) continue

                    val validStickers = record.stickers.filter { sticker ->
                        isSafeSingleName(sticker.imageFileName) &&
                            File(sourcePackDir, sticker.imageFileName).let { it.exists() && it.isFile }
                    }
                    if (validStickers.isEmpty()) continue

                    val targetPackDir = File(permanentStickersDir, record.identifier).apply { mkdirs() }
                    traySource.copyTo(File(targetPackDir, record.trayImageFile), overwrite = true)
                    for (sticker in validStickers) {
                        File(sourcePackDir, sticker.imageFileName)
                            .copyTo(File(targetPackDir, sticker.imageFileName), overwrite = true)
                    }

                    val existingVersion = dao.getPackWithStickers(record.identifier)?.pack
                        ?.imageDataVersion?.toIntOrNull()
                    val resolvedVersion = if (existingVersion != null) {
                        maxOf(existingVersion + 1, record.imageDataVersion.toIntOrNull() ?: 1).toString()
                    } else {
                        record.imageDataVersion.ifBlank { "1" }
                    }

                    val packEntity = StickerPackEntity(
                        identifier = record.identifier,
                        name = record.name,
                        publisher = record.publisher,
                        trayImageFile = record.trayImageFile,
                        imageDataVersion = resolvedVersion,
                        avoidCache = record.avoidCache,
                        animatedStickerPack = record.animatedStickerPack,
                        sourceTelegramName = record.sourceTelegramName,
                        createdAt = record.createdAt
                    )
                    val stickerEntities = validStickers.map { s ->
                        StickerEntity(
                            packIdentifier = record.identifier,
                            imageFileName = s.imageFileName,
                            emojis = s.emojis,
                            isSelected = s.isSelected
                        )
                    }
                    dao.insertPackWithStickers(packEntity, stickerEntities)
                    restoredCount++
                }

                if (restoredCount == 0 && manifest.packs.isNotEmpty()) {
                    error("No valid sticker packs found inside backup archive.")
                }
                restoredCount
            }
        } finally {
            stagingDir.deleteRecursively()
        }
    }

    private fun isSafePackIdentifier(id: String): Boolean =
        id.isNotBlank() &&
            !id.contains("..") &&
            !id.contains('/') &&
            !id.contains('\\') &&
            WhatsAppValidationSpec.IDENTIFIER_REGEX.matches(id)

    private fun isSafeSingleName(name: String): Boolean =
        name.isNotBlank() &&
            !name.contains("..") &&
            !name.contains('/') &&
            !name.contains('\\')

    companion object {
        const val MANIFEST_FILE_NAME = "packs_manifest.json"
        const val MIN_SCHEMA_VERSION = 1
        const val MAX_SCHEMA_VERSION = 1
        const val MAX_RESTORE_ENTRIES = 2_000
        const val MAX_RESTORE_TOTAL_BYTES = 256L * 1024L * 1024L
        const val MAX_MANIFEST_BYTES = 5L * 1024L * 1024L
    }
}
