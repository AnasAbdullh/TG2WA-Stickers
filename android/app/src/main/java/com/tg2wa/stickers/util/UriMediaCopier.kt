package com.tg2wa.stickers.util

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import kotlinx.coroutines.CancellationException
import java.io.File

object UriMediaCopier {

    const val MAX_LOCAL_FILE_BYTES = 50L * 1024L * 1024L

    fun copyUrisToDirectory(
        context: Context,
        uris: List<Uri>,
        targetDir: File
    ): List<File> {
        targetDir.mkdirs()
        val copied = mutableListOf<File>()
        uris.forEachIndexed { index, uri ->
            val file = copySingleUri(
                context = context,
                uri = uri,
                destDir = targetDir,
                prefix = String.format(java.util.Locale.US, "%03d_media", index)
            )
            if (file != null && file.length() > 0L) {
                copied += file
            }
        }
        return copied
    }

    fun copySingleUri(
        context: Context,
        uri: Uri,
        destDir: File,
        prefix: String = "media",
        maxBytes: Long = MAX_LOCAL_FILE_BYTES
    ): File? {
        destDir.mkdirs()
        val resolver = context.contentResolver
        val ext = resolveExtension(context, uri)
        val outName = if (ext.isNotEmpty()) "$prefix.$ext" else prefix
        val destFile = File(destDir, outName)

        return try {
            val inputStream = resolver.openInputStream(uri) ?: return null
            inputStream.use { input ->
                destFile.outputStream().use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var totalCopied = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        totalCopied += read
                        if (totalCopied > maxBytes) {
                            throw IllegalStateException("File exceeds maximum allowed size ($maxBytes bytes)")
                        }
                        output.write(buffer, 0, read)
                    }
                }
            }
            if (destFile.exists() && destFile.length() > 0L) {
                destFile
            } else {
                destFile.delete()
                null
            }
        } catch (ce: CancellationException) {
            destFile.delete()
            throw ce
        } catch (_: Throwable) {
            destFile.delete()
            null
        }
    }

    private fun resolveExtension(context: Context, uri: Uri): String {
        val resolver = context.contentResolver
        val mime = resolver.getType(uri)
        val fromMime = mime?.let { MimeTypeMap.getSingleton().getExtensionFromMimeType(it) }
            ?.takeIf { it.isNotBlank() }
        if (fromMime != null) return fromMime.lowercase()

        val displayName = runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
        val fromName = displayName?.substringAfterLast('.', "")
            ?.takeIf { it.isNotBlank() && it.length <= 6 && it.all(Char::isLetterOrDigit) }
        return fromName?.lowercase() ?: ""
    }
}
