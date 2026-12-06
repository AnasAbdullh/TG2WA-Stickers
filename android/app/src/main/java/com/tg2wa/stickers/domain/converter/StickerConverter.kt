package com.tg2wa.stickers.domain.converter

import java.io.File

interface StickerConverter {
    suspend fun convert(inputFile: File, outputFile: File): Result<File>
}

object WhatsAppValidationSpec {
    const val STICKER_DIMENSION = 512
    const val TRAY_DIMENSION = 96

    const val STATIC_SAFETY_MAX_BYTES = 98_000L
    const val STATIC_HARD_MAX_BYTES = 102_400L

    const val ANIMATED_SAFETY_MAX_BYTES = 490_000L
    const val ANIMATED_HARD_MAX_BYTES = 512_000L
    const val ANIMATED_MAX_DURATION_MS = 10_000L
    const val ANIMATED_MIN_FRAME_DURATION_MS = 8
    const val ANIMATED_MIN_FRAMES = 2

    const val TRAY_SAFETY_MAX_BYTES = 48_000L
    const val TRAY_HARD_MAX_BYTES = 51_200L

    val IDENTIFIER_REGEX = Regex("^[a-zA-Z0-9_.-]{1,128}$")

    fun isValidStaticSticker(file: File): Boolean = validateStaticSticker(file) == null

    fun isValidAnimatedSticker(file: File): Boolean = validateAnimatedSticker(file) == null

    fun isValidStaticStickerPostExif(file: File): Boolean = validateStaticStickerPostExif(file) == null

    fun isValidAnimatedStickerPostExif(file: File): Boolean = validateAnimatedStickerPostExif(file) == null

    fun isValidTrayIcon(file: File): Boolean = validateTrayIcon(file) == null

    fun validateStaticSticker(file: File): String? {
        if (!file.exists()) return "file does not exist"
        val size = file.length()
        if (size !in 1..STATIC_HARD_MAX_BYTES) return "size=$size exceeds $STATIC_HARD_MAX_BYTES"
        val info = WebpInspector.inspectWebp(file) ?: return "invalid RIFF/WEBP header"
        if (info.width != STICKER_DIMENSION || info.height != STICKER_DIMENSION) {
            return "dimensions=${info.width}x${info.height} != ${STICKER_DIMENSION}x$STICKER_DIMENSION"
        }
        if (info.isAnimated) return "static sticker contains animation chunks"
        return null
    }

    fun validateStaticStickerPostExif(file: File): String? = validateStaticSticker(file)

    fun validateAnimatedSticker(file: File): String? =
        validateAnimatedStickerWithLimit(file, ANIMATED_SAFETY_MAX_BYTES)

    fun validateAnimatedStickerPostExif(file: File): String? =
        validateAnimatedStickerWithLimit(file, ANIMATED_HARD_MAX_BYTES)

    private fun validateAnimatedStickerWithLimit(file: File, maxBytes: Long): String? {
        if (!file.exists()) return "file does not exist"
        val size = file.length()
        if (size !in 1..maxBytes) return "size=$size exceeds $maxBytes"
        val info = WebpInspector.inspectWebp(file) ?: return "invalid RIFF/WEBP header"
        if (info.width != STICKER_DIMENSION || info.height != STICKER_DIMENSION) {
            return "dimensions=${info.width}x${info.height} != ${STICKER_DIMENSION}x$STICKER_DIMENSION"
        }
        if (!info.isAnimated || !info.hasAnimChunk) return "missing VP8X/ANIM animation chunks"
        if (info.loopCount != 0) return "loopCount=${info.loopCount} != 0"
        if (info.frameCount < ANIMATED_MIN_FRAMES) return "frameCount=${info.frameCount} < $ANIMATED_MIN_FRAMES"
        if (info.minFrameDurationMs < ANIMATED_MIN_FRAME_DURATION_MS) {
            return "minFrameDurationMs=${info.minFrameDurationMs} < $ANIMATED_MIN_FRAME_DURATION_MS"
        }
        val minTotal = (ANIMATED_MIN_FRAME_DURATION_MS * ANIMATED_MIN_FRAMES).toLong()
        if (info.totalDurationMs !in minTotal..ANIMATED_MAX_DURATION_MS) {
            return "totalDurationMs=${info.totalDurationMs} outside $minTotal..$ANIMATED_MAX_DURATION_MS"
        }
        return null
    }

    fun validateTrayIcon(file: File): String? {
        if (!file.exists()) return "file does not exist"
        val size = file.length()
        if (size !in 1..TRAY_HARD_MAX_BYTES) return "size=$size exceeds $TRAY_HARD_MAX_BYTES"
        val png = WebpInspector.inspectPng(file) ?: return "invalid PNG signature or IHDR"
        if (png.width != TRAY_DIMENSION || png.height != TRAY_DIMENSION) {
            return "dimensions=${png.width}x${png.height} != ${TRAY_DIMENSION}x$TRAY_DIMENSION"
        }
        return null
    }
}
