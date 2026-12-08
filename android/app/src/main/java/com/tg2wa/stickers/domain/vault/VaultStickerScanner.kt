package com.tg2wa.stickers.domain.vault

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.documentfile.provider.DocumentFile
import com.tg2wa.stickers.domain.converter.WebpInspector
import com.tg2wa.stickers.domain.metadata.WebpMetadataEditor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import kotlin.coroutines.coroutineContext

data class VaultInspectedWebp(
    val isAnimated: Boolean,
    val publisher: String?,
    val packName: String?,
    val packId: String?
)

enum class VaultSortOrder {
    NEWEST,
    OLDEST,
    SIGNATURE
}

data class VaultStickerItem(
    val id: String,
    val displayName: String,
    val cachedFile: File,
    val sourceUri: Uri?,
    val isAnimated: Boolean,
    val publisher: String?,
    val packName: String?,
    val packId: String?,
    val sizeBytes: Long,
    val lastModified: Long = 0L
)

data class SafDeleteOutcome(
    val deletedCount: Int,
    val failedCount: Int,
    val deletedUris: Set<Uri> = emptySet()
)

@Serializable
internal data class CachedVaultEntry(
    val id: String,
    val displayName: String,
    val cachedFileName: String,
    val sourceUri: String? = null,
    val isAnimated: Boolean,
    val publisher: String? = null,
    val packName: String? = null,
    val packId: String? = null,
    val sizeBytes: Long,
    val lastModified: Long = 0L
)

@Serializable
internal data class CachedVaultManifest(
    val treeUri: String = "",
    val entries: List<CachedVaultEntry> = emptyList()
)

object VaultStickerScanner {

    fun sortItems(items: List<VaultStickerItem>, sortOrder: VaultSortOrder): List<VaultStickerItem> {
        return when (sortOrder) {
            VaultSortOrder.NEWEST -> items.sortedByDescending { it.lastModified }
            VaultSortOrder.OLDEST -> items.sortedBy { it.lastModified }
            VaultSortOrder.SIGNATURE -> items.sortedWith(
                compareBy<VaultStickerItem> { item ->
                    val sig = sanitizeSignatureLabel(item.publisher)
                        ?: sanitizeSignatureLabel(item.packName)
                    sig == null
                }.thenBy { item ->
                    (sanitizeSignatureLabel(item.publisher)
                        ?: sanitizeSignatureLabel(item.packName))
                        ?.lowercase(Locale.ROOT)
                        .orEmpty()
                }.thenByDescending { it.lastModified }
            )
        }
    }

    fun sanitizeSignatureLabel(raw: String?): String? {
        return raw
            ?.replace(Regex("\\s+"), " ")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }

    fun buildWhatsAppStickersDocumentPath(isBusiness: Boolean = false): String {
        return if (isBusiness) {
            "primary:Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Stickers"
        } else {
            "primary:Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Stickers"
        }
    }

    fun buildWhatsAppStickersInitialUri(isBusiness: Boolean = false): Uri {
        return DocumentsContract.buildDocumentUri(
            "com.android.externalstorage.documents",
            buildWhatsAppStickersDocumentPath(isBusiness)
        )
    }

    fun inspectWebpFile(file: File): VaultInspectedWebp? {
        if (!file.exists() || !file.isFile || file.length() < 12L) return null
        if (file.name.equals(".nomedia", ignoreCase = true)) return null
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
        return inspectWebpBytes(bytes)
    }

    fun inspectWebpBytes(bytes: ByteArray): VaultInspectedWebp? {
        if (!WebpMetadataEditor.isWebp(bytes)) return null
        val info = WebpInspector.inspectWebpBytes(bytes) ?: return null
        if (info.width <= 0 || info.height <= 0) return null
        val isAnim = runCatching { WebpMetadataEditor.isAnimated(bytes) }.getOrDefault(false) || info.isAnimated
        val md = runCatching { WebpMetadataEditor.readMetadata(bytes) }.getOrNull()
        return VaultInspectedWebp(
            isAnimated = isAnim,
            publisher = sanitizeSignatureLabel(md?.publisher),
            packName = sanitizeSignatureLabel(md?.packName),
            packId = md?.packId?.trim()?.takeIf { it.isNotEmpty() }
        )
    }

    suspend fun scanDirectory(
        directory: File,
        maxConcurrency: Int = 4
    ): List<VaultStickerItem> = withContext(Dispatchers.IO) {
        if (!directory.exists() || !directory.isDirectory) return@withContext emptyList()
        val files = directory.listFiles()?.filter { it.isFile }?.sortedBy { it.name.lowercase() }.orEmpty()
        val gate = Semaphore(maxConcurrency.coerceIn(1, 6))
        coroutineScope {
            files.map { file ->
                async {
                    gate.withPermit {
                        coroutineContext.ensureActive()
                        val inspected = inspectWebpFile(file) ?: return@withPermit null
                        VaultStickerItem(
                            id = file.absolutePath,
                            displayName = file.name,
                            cachedFile = file,
                            sourceUri = null,
                            isAnimated = inspected.isAnimated,
                            publisher = inspected.publisher,
                            packName = inspected.packName,
                            packId = inspected.packId,
                            sizeBytes = file.length(),
                            lastModified = file.lastModified()
                        )
                    }
                }
            }.awaitAll().filterNotNull()
        }
    }

    private const val CACHE_MANIFEST_FILE = "vault_index.json"
    private val cacheJson = Json { ignoreUnknownKeys = true }
    private val inMemoryCacheLock = Any()
    private var cachedTreeUri: String? = null
    private var cachedItems: List<VaultStickerItem> = emptyList()

    fun getInMemoryCachedItems(expectedTreeUri: String): List<VaultStickerItem> {
        if (expectedTreeUri.isBlank()) return emptyList()
        return synchronized(inMemoryCacheLock) {
            if (cachedTreeUri == expectedTreeUri) cachedItems else emptyList()
        }
    }

    fun putInMemoryCachedItems(treeUri: String, items: List<VaultStickerItem>) {
        if (treeUri.isBlank()) return
        synchronized(inMemoryCacheLock) {
            cachedTreeUri = treeUri
            cachedItems = items.toList()
        }
    }

    fun clearInMemoryCache() {
        synchronized(inMemoryCacheLock) {
            cachedTreeUri = null
            cachedItems = emptyList()
        }
    }

    fun loadCachedItems(cacheDir: File, expectedTreeUri: String): List<VaultStickerItem> {
        val manifestFile = File(cacheDir, CACHE_MANIFEST_FILE)
        if (!manifestFile.exists() || !manifestFile.isFile) return emptyList()
        val manifest = runCatching {
            cacheJson.decodeFromString<CachedVaultManifest>(manifestFile.readText(Charsets.UTF_8))
        }.getOrNull() ?: return emptyList()
        if (manifest.treeUri != expectedTreeUri) return emptyList()

        return manifest.entries.mapNotNull { entry ->
            val file = File(cacheDir, entry.cachedFileName)
            if (!file.exists() || !file.isFile || file.length() <= 0L) return@mapNotNull null
            VaultStickerItem(
                id = entry.id,
                displayName = entry.displayName,
                cachedFile = file,
                sourceUri = entry.sourceUri?.let { Uri.parse(it) },
                isAnimated = entry.isAnimated,
                publisher = entry.publisher,
                packName = entry.packName,
                packId = entry.packId,
                sizeBytes = entry.sizeBytes,
                lastModified = entry.lastModified
            )
        }.also { items ->
            if (items.isNotEmpty()) {
                putInMemoryCachedItems(expectedTreeUri, items)
            }
        }
    }

    fun saveCachedItems(cacheDir: File, treeUri: String, items: List<VaultStickerItem>) {
        putInMemoryCachedItems(treeUri, items)
        runCatching {
            cacheDir.mkdirs()
            val manifest = CachedVaultManifest(
                treeUri = treeUri,
                entries = items.map { item ->
                    CachedVaultEntry(
                        id = item.id,
                        displayName = item.displayName,
                        cachedFileName = item.cachedFile.name,
                        sourceUri = item.sourceUri?.toString(),
                        isAnimated = item.isAnimated,
                        publisher = item.publisher,
                        packName = item.packName,
                        packId = item.packId,
                        sizeBytes = item.sizeBytes,
                        lastModified = item.lastModified
                    )
                }
            )
            val tmp = File(cacheDir, "$CACHE_MANIFEST_FILE.tmp")
            val dest = File(cacheDir, CACHE_MANIFEST_FILE)
            tmp.writeText(cacheJson.encodeToString(manifest), Charsets.UTF_8)
            if (!tmp.renameTo(dest)) {
                dest.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8)
                tmp.delete()
            }
        }
    }

    fun hasItemsChanged(previous: List<VaultStickerItem>, updated: List<VaultStickerItem>): Boolean {
        if (previous.size != updated.size) return true
        val prevMap = previous.associateBy { it.id }
        for (item in updated) {
            val old = prevMap[item.id] ?: return true
            if (old.displayName != item.displayName ||
                old.isAnimated != item.isAnimated ||
                old.publisher != item.publisher ||
                old.packName != item.packName ||
                old.packId != item.packId ||
                old.sizeBytes != item.sizeBytes ||
                old.lastModified != item.lastModified ||
                old.cachedFile.absolutePath != item.cachedFile.absolutePath
            ) {
                return true
            }
        }
        return false
    }

    suspend fun scanSafTree(
        context: Context,
        treeUri: Uri,
        cacheDir: File,
        maxConcurrency: Int = 4,
        existingItems: List<VaultStickerItem> = emptyList()
    ): Result<List<VaultStickerItem>> = withContext(Dispatchers.IO) {
        runCatching {
            val rootDoc = DocumentFile.fromTreeUri(context, treeUri)
                ?: error("Unable to open selected folder URI")
            if (!rootDoc.exists() || !rootDoc.canRead()) {
                error("Selected folder is unreadable")
            }
            val entries = rootDoc.listFiles()
                .filter { it.isFile && !it.name.equals(".nomedia", ignoreCase = true) }
                .sortedBy { (it.name ?: "").lowercase() }

            val lastModifiedByDocId = queryTreeLastModifiedMap(context, treeUri)
            val scanned = scanDocumentFiles(
                context = context,
                docs = entries,
                cacheDir = cacheDir,
                maxConcurrency = maxConcurrency,
                lastModifiedByDocId = lastModifiedByDocId,
                existingById = existingItems.associateBy { it.id }
            )
            val keepNames = scanned.mapTo(HashSet()) { it.cachedFile.name }
            cacheDir.listFiles()?.forEach { file ->
                if (file.isFile &&
                    file.name.endsWith(".webp", ignoreCase = true) &&
                    file.name !in keepNames
                ) {
                    file.delete()
                }
            }
            scanned
        }
    }

    suspend fun scanPickedUris(
        context: Context,
        uris: List<Uri>,
        cacheDir: File,
        maxConcurrency: Int = 4
    ): List<VaultStickerItem> = withContext(Dispatchers.IO) {
        if (uris.isEmpty()) return@withContext emptyList()
        val gate = Semaphore(maxConcurrency.coerceIn(1, 6))
        cacheDir.mkdirs()

        coroutineScope {
            uris.mapIndexed { index, uri ->
                async {
                    gate.withPermit {
                        coroutineContext.ensureActive()
                        val name = resolveDisplayName(context, uri) ?: "sticker_$index.webp"
                        if (name.equals(".nomedia", ignoreCase = true)) return@withPermit null
                        val lastMod = resolveLastModified(context, uri)
                        copyAndInspectUri(context, uri, name, cacheDir, lastMod)
                    }
                }
            }.awaitAll().filterNotNull()
        }
    }

    private suspend fun scanDocumentFiles(
        context: Context,
        docs: List<DocumentFile>,
        cacheDir: File,
        maxConcurrency: Int,
        lastModifiedByDocId: Map<String, Long> = emptyMap(),
        existingById: Map<String, VaultStickerItem> = emptyMap()
    ): List<VaultStickerItem> {
        cacheDir.mkdirs()
        val gate = Semaphore(maxConcurrency.coerceIn(1, 6))
        return coroutineScope {
            docs.mapNotNull { doc ->
                val name = doc.name ?: "sticker.webp"
                val ext = name.substringAfterLast('.', "").lowercase()
                val mime = doc.type?.lowercase().orEmpty()
                if (ext.isNotEmpty() && ext != "webp" && mime != "image/webp") {
                    // Still allow files without extension, skip obvious non-webp like .txt/.jpg/.nomedia
                    if (ext in NON_WEBP_EXTENSIONS) return@mapNotNull null
                }
                val docId = runCatching { DocumentsContract.getDocumentId(doc.uri) }.getOrNull()
                val lastMod = (docId?.let { lastModifiedByDocId[it] } ?: 0L)
                    .takeIf { it > 0L }
                    ?: doc.lastModified()
                val existing = existingById[doc.uri.toString()]
                if (existing != null &&
                    existing.cachedFile.exists() &&
                    existing.cachedFile.length() > 0L &&
                    (lastMod == 0L || existing.lastModified == lastMod)
                ) {
                    return@mapNotNull async {
                        if (existing.displayName == name) existing else existing.copy(displayName = name)
                    }
                }
                async {
                    gate.withPermit {
                        coroutineContext.ensureActive()
                        copyAndInspectUri(context, doc.uri, name, cacheDir, lastMod)
                    }
                }
            }.awaitAll().filterNotNull()
        }
    }

    private fun copyAndInspectUri(
        context: Context,
        uri: Uri,
        displayName: String,
        cacheDir: File,
        lastModified: Long = 0L
    ): VaultStickerItem? {
        val header = ByteArray(12)
        val headerRead = runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                input.read(header)
            }
        }.getOrNull() ?: return null
        if (headerRead < 12 || !WebpMetadataEditor.isWebp(header)) return null

        val key = sha1Short(uri.toString())
        val cachedFile = File(cacheDir, "${key}.webp")
        val copied = runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                cachedFile.outputStream().use { out ->
                    input.copyTo(out)
                }
            } != null
        }.getOrDefault(false)
        if (!copied) {
            cachedFile.delete()
            return null
        }

        val inspected = inspectWebpFile(cachedFile)
        if (inspected == null) {
            cachedFile.delete()
            return null
        }

        return VaultStickerItem(
            id = uri.toString(),
            displayName = displayName,
            cachedFile = cachedFile,
            sourceUri = uri,
            isAnimated = inspected.isAnimated,
            publisher = inspected.publisher,
            packName = inspected.packName,
            packId = inspected.packId,
            sizeBytes = cachedFile.length(),
            lastModified = lastModified.takeIf { it > 0L } ?: cachedFile.lastModified()
        )
    }

    private fun queryTreeLastModifiedMap(context: Context, treeUri: Uri): Map<String, Long> {
        return runCatching {
            val docId = DocumentsContract.getTreeDocumentId(treeUri)
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
            val result = HashMap<String, Long>()
            context.contentResolver.query(
                childrenUri,
                arrayOf(
                    DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    DocumentsContract.Document.COLUMN_LAST_MODIFIED
                ),
                null,
                null,
                null
            )?.use { cursor ->
                val idIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val modIdx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                if (idIdx >= 0 && modIdx >= 0) {
                    while (cursor.moveToNext()) {
                        val childId = cursor.getString(idIdx) ?: continue
                        val mod = cursor.getLong(modIdx)
                        if (mod > 0L) result[childId] = mod
                    }
                }
            }
            result
        }.getOrDefault(emptyMap())
    }

    private fun resolveLastModified(context: Context, uri: Uri): Long {
        return runCatching {
            context.contentResolver.query(
                uri,
                arrayOf(DocumentsContract.Document.COLUMN_LAST_MODIFIED),
                null,
                null,
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val idx = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
                    if (idx >= 0) cursor.getLong(idx) else 0L
                } else {
                    0L
                }
            } ?: 0L
        }.getOrDefault(0L)
    }

    fun deleteSafDocumentsSafely(
        context: Context,
        uris: List<Uri>,
        deleteDocumentFn: (Context, Uri) -> Boolean = ::defaultDeleteDocument
    ): SafDeleteOutcome {
        val deletedUris = LinkedHashSet<Uri>()
        var failed = 0
        for (uri in uris) {
            val ok = runCatching { deleteDocumentFn(context, uri) }.getOrDefault(false)
            if (ok) {
                deletedUris += uri
            } else {
                failed++
            }
        }
        return SafDeleteOutcome(
            deletedCount = deletedUris.size,
            failedCount = failed,
            deletedUris = deletedUris
        )
    }

    private fun defaultDeleteDocument(context: Context, uri: Uri): Boolean {
        val docDeleted = runCatching {
            DocumentFile.fromSingleUri(context, uri)?.delete() == true
        }.getOrDefault(false)
        if (docDeleted) return true
        return runCatching {
            DocumentsContract.deleteDocument(context.contentResolver, uri)
        }.getOrDefault(false)
    }

    private fun resolveDisplayName(context: Context, uri: Uri): String? =
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/')

    private fun sha1Short(input: String): String {
        val digest = MessageDigest.getInstance("SHA-1").digest(input.toByteArray(Charsets.UTF_8))
        return digest.take(10).joinToString("") { "%02x".format(it) }
    }

    private val NON_WEBP_EXTENSIONS = setOf(
        "nomedia", "jpg", "jpeg", "png", "gif", "mp4", "webm", "tgs", "txt", "json", "zip", "db", "tmp"
    )
}
