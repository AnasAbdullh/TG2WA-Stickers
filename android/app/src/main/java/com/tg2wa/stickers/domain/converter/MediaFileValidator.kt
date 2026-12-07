package com.tg2wa.stickers.domain.converter

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.File
import java.io.InputStream

object MediaFileValidator {

    /**
     * Checks magic bytes for genuine WebP (RIFF+WEBP), PNG (89 50 4E 47),
     * JPEG (FF D8 FF), or GIF (GIF87a / GIF89a).
     */
    fun isValidImageOrStickerBytes(header: ByteArray, length: Int = header.size): Boolean {
        val n = length.coerceAtMost(header.size)
        if (n < 3) return false

        // JPEG: FF D8 FF
        if ((header[0].toInt() and 0xFF) == 0xFF &&
            (header[1].toInt() and 0xFF) == 0xD8 &&
            (header[2].toInt() and 0xFF) == 0xFF
        ) {
            return true
        }

        // PNG: 89 50 4E 47
        if (n >= 4 &&
            (header[0].toInt() and 0xFF) == 0x89 &&
            (header[1].toInt() and 0xFF) == 0x50 &&
            (header[2].toInt() and 0xFF) == 0x4E &&
            (header[3].toInt() and 0xFF) == 0x47
        ) {
            return true
        }

        // GIF: GIF87a or GIF89a
        if (n >= 6) {
            val sig6 = String(header, 0, 6, Charsets.US_ASCII)
            if (sig6 == "GIF87a" || sig6 == "GIF89a") {
                return true
            }
        }

        // WebP: RIFF....WEBP
        if (n >= 12) {
            val riff = String(header, 0, 4, Charsets.US_ASCII)
            val webp = String(header, 8, 4, Charsets.US_ASCII)
            if (riff == "RIFF" && webp == "WEBP") {
                return true
            }
        }

        return false
    }

    /**
     * Checks GZIP magic bytes (1F 8B) used by Telegram `.tgs` animated vector stickers.
     */
    fun isValidTgsBytes(header: ByteArray, length: Int = header.size): Boolean {
        val n = length.coerceAtMost(header.size)
        return n >= 2 &&
            (header[0].toInt() and 0xFF) == 0x1F &&
            (header[1].toInt() and 0xFF) == 0x8B
    }

    /**
     * Checks EBML magic bytes (1A 45 DF A3) used by Telegram `.webm` video stickers.
     */
    fun isValidWebmBytes(header: ByteArray, length: Int = header.size): Boolean {
        val n = length.coerceAtMost(header.size)
        return n >= 4 &&
            (header[0].toInt() and 0xFF) == 0x1A &&
            (header[1].toInt() and 0xFF) == 0x45 &&
            (header[2].toInt() and 0xFF) == 0xDF &&
            (header[3].toInt() and 0xFF) == 0xA3
    }

    /**
     * Accepts any valid image/sticker header (WebP, PNG, JPEG, GIF) as well as Telegram `.tgs`
     * (GZIP `1F 8B`) and `.webm` (EBML `1A 45 DF A3`) sticker streams.
     */
    fun isValidTelegramOrStickerBytes(header: ByteArray, length: Int = header.size): Boolean =
        isValidImageOrStickerBytes(header, length) ||
            isValidTgsBytes(header, length) ||
            isValidWebmBytes(header, length)

    fun isValidTelegramOrStickerFile(file: File): Boolean {
        if (!file.exists() || !file.isFile || file.length() == 0L) return false
        return runCatching {
            val buf = ByteArray(12)
            val read = file.inputStream().use { input ->
                readHeaderBytes(input, buf)
            }
            isValidTelegramOrStickerBytes(buf, read)
        }.getOrDefault(false)
    }

    fun isValidImageOrSticker(context: Context, uri: Uri): Boolean {
        return runCatching {
            val buf = ByteArray(12)
            val read = context.contentResolver.openInputStream(uri)?.use { input ->
                readHeaderBytes(input, buf)
            } ?: return@runCatching false
            isValidImageOrStickerBytes(buf, read)
        }.getOrDefault(false)
    }

    fun isValidImageOrStickerFile(file: File): Boolean {
        if (!file.exists() || !file.isFile || file.length() == 0L) return false
        return runCatching {
            val buf = ByteArray(12)
            val read = file.inputStream().use { input ->
                readHeaderBytes(input, buf)
            }
            isValidImageOrStickerBytes(buf, read)
        }.getOrDefault(false)
    }

    fun isValidVideoWithTrack(context: Context, uri: Uri): Boolean {
        var extractor: MediaExtractor? = null
        return runCatching {
            extractor = MediaExtractor()
            extractor!!.setDataSource(context, uri, null)
            hasValidVideoTrack(extractor!!)
        }.getOrDefault(false).also {
            runCatching { extractor?.release() }
        }
    }

    fun isValidVideoFileWithTrack(file: File): Boolean {
        if (!file.exists() || !file.isFile || file.length() == 0L) return false
        var extractor: MediaExtractor? = null
        return runCatching {
            extractor = MediaExtractor()
            extractor!!.setDataSource(file.absolutePath)
            hasValidVideoTrack(extractor!!)
        }.getOrDefault(false).also {
            runCatching { extractor?.release() }
        }
    }

    fun isValidSupportedMedia(context: Context, uri: Uri): Boolean {
        if (isValidImageOrSticker(context, uri) || isValidVideoWithTrack(context, uri)) {
            return true
        }
        return runCatching {
            val buf = ByteArray(12)
            val read = context.contentResolver.openInputStream(uri)?.use { input ->
                readHeaderBytes(input, buf)
            } ?: return@runCatching false
            isValidWebmBytes(buf, read) || isValidTgsBytes(buf, read)
        }.getOrDefault(false)
    }

    private fun hasValidVideoTrack(extractor: MediaExtractor): Boolean {
        val count = extractor.trackCount
        for (i in 0 until count) {
            val format = extractor.getTrackFormat(i)
            val mime = format.getString(MediaFormat.KEY_MIME).orEmpty()
            if (mime.startsWith("video/", ignoreCase = true)) {
                val width = if (format.containsKey(MediaFormat.KEY_WIDTH)) {
                    format.getInteger(MediaFormat.KEY_WIDTH)
                } else {
                    0
                }
                val height = if (format.containsKey(MediaFormat.KEY_HEIGHT)) {
                    format.getInteger(MediaFormat.KEY_HEIGHT)
                } else {
                    0
                }
                if (width > 0 && height > 0) {
                    return true
                }
            }
        }
        return false
    }

    private fun readHeaderBytes(input: InputStream, buf: ByteArray): Int {
        var total = 0
        while (total < buf.size) {
            val n = input.read(buf, total, buf.size - total)
            if (n <= 0) break
            total += n
        }
        return total
    }
}
