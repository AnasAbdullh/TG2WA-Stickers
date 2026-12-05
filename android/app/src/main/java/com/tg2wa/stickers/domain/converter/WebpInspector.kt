package com.tg2wa.stickers.domain.converter

import java.io.File

data class WebpInfo(
    val width: Int,
    val height: Int,
    val isAnimated: Boolean,
    val hasAnimChunk: Boolean,
    val frameCount: Int,
    val totalDurationMs: Long,
    val minFrameDurationMs: Int,
    val loopCount: Int
)

data class PngInfo(
    val width: Int,
    val height: Int
)

object WebpInspector {

    fun inspectWebp(file: File): WebpInfo? {
        if (!file.exists() || !file.isFile) return null
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
        return inspectWebpBytes(bytes)
    }

    fun inspectWebpBytes(bytes: ByteArray): WebpInfo? {
        if (bytes.size < 12) return null
        if (!matchesAscii(bytes, 0, "RIFF") || !matchesAscii(bytes, 8, "WEBP")) {
            return null
        }

        var width = 0
        var height = 0
        var hasVp8xAnimFlag = false
        var hasAnimChunk = false
        var frameCount = 0
        var totalDurationMs = 0L
        var minFrameDurationMs = Int.MAX_VALUE
        var loopCount = -1

        var offset = 12
        while (offset + 8 <= bytes.size) {
            val fourCc = String(bytes, offset, 4, Charsets.US_ASCII)
            val chunkSizeLong = readU32LE(bytes, offset + 4)
            if (chunkSizeLong < 0 || chunkSizeLong > Int.MAX_VALUE) return null
            val chunkSize = chunkSizeLong.toInt()
            val payloadStart = offset + 8
            if (payloadStart + chunkSize > bytes.size) return null

            when (fourCc) {
                "VP8X" -> {
                    if (chunkSize < 10) return null
                    val flags = bytes[payloadStart].toInt() and 0xFF
                    hasVp8xAnimFlag = (flags and 0x02) != 0
                    width = readU24LE(bytes, payloadStart + 4) + 1
                    height = readU24LE(bytes, payloadStart + 7) + 1
                }
                "VP8 " -> {
                    if (width == 0 && chunkSize >= 10 &&
                        (bytes[payloadStart + 3].toInt() and 0xFF) == 0x9D &&
                        (bytes[payloadStart + 4].toInt() and 0xFF) == 0x01 &&
                        (bytes[payloadStart + 5].toInt() and 0xFF) == 0x2A
                    ) {
                        width = readU16LE(bytes, payloadStart + 6) and 0x3FFF
                        height = readU16LE(bytes, payloadStart + 8) and 0x3FFF
                    }
                }
                "VP8L" -> {
                    if (width == 0 && chunkSize >= 5 && (bytes[payloadStart].toInt() and 0xFF) == 0x2F) {
                        val b1 = bytes[payloadStart + 1].toInt() and 0xFF
                        val b2 = bytes[payloadStart + 2].toInt() and 0xFF
                        val b3 = bytes[payloadStart + 3].toInt() and 0xFF
                        val b4 = bytes[payloadStart + 4].toInt() and 0xFF
                        val bits = b1 or (b2 shl 8) or (b3 shl 16) or (b4 shl 24)
                        width = (bits and 0x3FFF) + 1
                        height = ((bits ushr 14) and 0x3FFF) + 1
                    }
                }
                "ANIM" -> {
                    if (chunkSize < 6) return null
                    hasAnimChunk = true
                    loopCount = readU16LE(bytes, payloadStart + 4)
                }
                "ANMF" -> {
                    if (chunkSize < 16) return null
                    val frameDuration = readU24LE(bytes, payloadStart + 12)
                    frameCount++
                    totalDurationMs += frameDuration.toLong()
                    if (frameDuration < minFrameDurationMs) {
                        minFrameDurationMs = frameDuration
                    }
                }
            }

            val paddedSize = chunkSize + (chunkSize and 1)
            val nextOffset = payloadStart + paddedSize
            if (nextOffset <= offset) return null
            offset = nextOffset
        }

        if (width <= 0 || height <= 0) return null
        val isAnimated = hasVp8xAnimFlag || hasAnimChunk || frameCount > 0
        return WebpInfo(
            width = width,
            height = height,
            isAnimated = isAnimated,
            hasAnimChunk = hasAnimChunk,
            frameCount = frameCount,
            totalDurationMs = totalDurationMs,
            minFrameDurationMs = if (frameCount > 0) minFrameDurationMs else 0,
            loopCount = loopCount
        )
    }

    fun inspectPng(file: File): PngInfo? {
        if (!file.exists() || !file.isFile) return null
        val bytes = runCatching { file.readBytes() }.getOrNull() ?: return null
        return inspectPngBytes(bytes)
    }

    fun inspectPngBytes(bytes: ByteArray): PngInfo? {
        if (bytes.size < 24) return null
        val pngSig = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        for (i in pngSig.indices) {
            if (bytes[i] != pngSig[i]) return null
        }
        if (!matchesAscii(bytes, 12, "IHDR")) return null
        val width = readU32BE(bytes, 16)
        val height = readU32BE(bytes, 20)
        if (width <= 0 || height <= 0) return null
        return PngInfo(width = width, height = height)
    }

    private fun matchesAscii(bytes: ByteArray, offset: Int, text: String): Boolean {
        if (offset + text.length > bytes.size) return false
        for (i in text.indices) {
            if (bytes[offset + i] != text[i].code.toByte()) return false
        }
        return true
    }

    private fun readU16LE(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or ((bytes[offset + 1].toInt() and 0xFF) shl 8)

    private fun readU24LE(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16)

    private fun readU32LE(bytes: ByteArray, offset: Int): Long =
        (bytes[offset].toLong() and 0xFFL) or
            ((bytes[offset + 1].toLong() and 0xFFL) shl 8) or
            ((bytes[offset + 2].toLong() and 0xFFL) shl 16) or
            ((bytes[offset + 3].toLong() and 0xFFL) shl 24)

    private fun readU32BE(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xFF) shl 24) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 8) or
            (bytes[offset + 3].toInt() and 0xFF)
}
