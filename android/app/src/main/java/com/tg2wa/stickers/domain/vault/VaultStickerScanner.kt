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
import java.io.File
import java.security.MessageDigest
import kotlin.coroutines.coroutineContext

data class VaultInspectedWebp(
    val isAnimated: Boolean,
    val publisher: String?,
    val packName: String?,
    val packId: String?
)

data class VaultStickerItem(
    val id: String,
    val displayName: String,
    val cachedFile: File,
    val sourceUri: Uri?,
    val isAnimated: Boolean,
    val publisher: String?,
    val packName: String?,
    val packId: String?,
    val sizeBytes: Long
)

data class SafDeleteOutcome(
    val deletedCount: Int,
    val failedCount: Int
)

object VaultStickerScanner {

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
                            sizeBytes = file.length()
                        )
                    }
                }
            }.awaitAll().filterNotNull()
        }
    }

    suspend fun scanSafTree(
        context: Context,
        treeUri: Uri,
        cacheDir: File,
        maxConcurrency: Int = 4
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

            scanDocumentFiles(context, entries, cacheDir, maxConcurrency)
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
                        copyAndInspectUri(context, uri, name, cacheDir)
                    }
                }
            }.awaitAll().filterNotNull()
        }
    }

    private suspend fun scanDocumentFiles(
        context: Context,
        docs: List<DocumentFile>,
        cacheDir: File,
        maxConcurrency: Int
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
                async {
                    gate.withPermit {
                        coroutineContext.ensureActive()
                        copyAndInspectUri(context, doc.uri, name, cacheDir)
                    }
                }
            }.awaitAll().filterNotNull()
        }
    }

    private fun copyAndInspectUri(
        context: Context,
        uri: Uri,
        displayName: String,
        cacheDir: File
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
            sizeBytes = cachedFile.length()
        )
    }

    fun deleteSafDocumentsSafely(
        context: Context,
        uris: List<Uri>,
        deleteDocumentFn: (Context, Uri) -> Boolean = ::defaultDeleteDocument
    ): SafDeleteOutcome {
        var deleted = 0
        var failed = 0
        for (uri in uris) {
            val ok = runCatching { deleteDocumentFn(context, uri) }.getOrDefault(false)
            if (ok) deleted++ else failed++
        }
        return SafDeleteOutcome(deletedCount = deleted, failedCount = failed)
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
