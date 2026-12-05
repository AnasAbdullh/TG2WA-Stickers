package com.tg2wa.stickers.domain.converter

import java.io.File

enum class LocalMediaKind(val isAnimated: Boolean) {
    STATIC_IMAGE(isAnimated = false),
    ANIMATED_WEBP(isAnimated = true),
    ANIMATED_GIF(isAnimated = true),
    VIDEO_WEBM(isAnimated = true),
    VIDEO_MP4(isAnimated = true),
    UNSUPPORTED(isAnimated = false)
}

data class LocalMediaInput(
    val file: File,
    val kind: LocalMediaKind,
    val emoji: String = "😀"
)

object LocalMediaClassifier {

    fun classify(file: File, mimeType: String? = null): LocalMediaKind {
        if (!file.exists() || file.length() == 0L) return LocalMediaKind.UNSUPPORTED

        val header = ByteArray(16)
        val read = runCatching {
            file.inputStream().use { it.read(header) }
        }.getOrDefault(0)

        if (read >= 6) {
            val sig6 = String(header, 0, 6, Charsets.US_ASCII)
            if (sig6 == "GIF87a" || sig6 == "GIF89a") {
                return LocalMediaKind.ANIMATED_GIF
            }
        }

        if (read >= 12) {
            val riff = String(header, 0, 4, Charsets.US_ASCII)
            val webp = String(header, 8, 4, Charsets.US_ASCII)
            if (riff == "RIFF" && webp == "WEBP") {
                val info = WebpInspector.inspectWebp(file)
                return if (info?.isAnimated == true) {
                    LocalMediaKind.ANIMATED_WEBP
                } else {
                    LocalMediaKind.STATIC_IMAGE
                }
            }
            // ISO BMFF / MP4 ("....ftyp")
            if (String(header, 4, 4, Charsets.US_ASCII) == "ftyp") {
                return LocalMediaKind.VIDEO_MP4
            }
        }

        if (read >= 4) {
            // EBML header (WebM / Matroska): 1A 45 DF A3
            if ((header[0].toInt() and 0xFF) == 0x1A &&
                (header[1].toInt() and 0xFF) == 0x45 &&
                (header[2].toInt() and 0xFF) == 0xDF &&
                (header[3].toInt() and 0xFF) == 0xA3
            ) {
                return LocalMediaKind.VIDEO_WEBM
            }
            // PNG: 89 50 4E 47
            if ((header[0].toInt() and 0xFF) == 0x89 &&
                header[1].toInt() == 0x50 &&
                header[2].toInt() == 0x4E &&
                header[3].toInt() == 0x47
            ) {
                return LocalMediaKind.STATIC_IMAGE
            }
            // JPEG: FF D8 FF
            if ((header[0].toInt() and 0xFF) == 0xFF &&
                (header[1].toInt() and 0xFF) == 0xD8 &&
                (header[2].toInt() and 0xFF) == 0xFF
            ) {
                return LocalMediaKind.STATIC_IMAGE
            }
        }

        val cleanMime = mimeType?.lowercase().orEmpty()
        val ext = file.extension.lowercase()
        return when {
            cleanMime == "image/gif" || ext == "gif" -> LocalMediaKind.ANIMATED_GIF
            cleanMime == "video/webm" || ext == "webm" -> LocalMediaKind.VIDEO_WEBM
            cleanMime == "video/mp4" || ext == "mp4" || ext == "m4v" -> LocalMediaKind.VIDEO_MP4
            cleanMime == "image/webp" || ext == "webp" -> {
                val info = WebpInspector.inspectWebp(file)
                if (info?.isAnimated == true) LocalMediaKind.ANIMATED_WEBP else LocalMediaKind.STATIC_IMAGE
            }
            cleanMime.startsWith("image/") || ext in setOf("png", "jpg", "jpeg", "bmp", "heic", "heif") ->
                LocalMediaKind.STATIC_IMAGE
            else -> LocalMediaKind.UNSUPPORTED
        }
    }
}
