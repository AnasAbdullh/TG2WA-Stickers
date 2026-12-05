package com.tg2wa.stickers.util

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import java.io.File

object UriMediaCopier {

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
        prefix: String = "media"
    ): File? {
        destDir.mkdirs()
        val resolver = context.contentResolver
        val ext = resolveExtension(context, uri)
        val outName = if (ext.isNotEmpty()) "$prefix.$ext" else prefix
        val destFile = File(destDir, outName)

        return runCatching {
            resolver.openInputStream(uri)?.use { input ->
                destFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            } ?: return null
            destFile.takeIf { it.exists() && it.length() > 0L }
        }.getOrNull()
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
