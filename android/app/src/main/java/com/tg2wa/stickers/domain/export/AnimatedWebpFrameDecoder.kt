package com.tg2wa.stickers.domain.export

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.os.Build
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import kotlin.math.min

data class DecodedWebpFrame(
    val file: File,
    val durationMs: Int
)

/**
 * Decodes static and animated RIFF/WEBP containers into full-resolution [Bitmap]s and ordered
 * PNG frame sequences with an `ffconcat` timing manifest.
 *
 * FFmpeg 6.0 (`libavcodec/webp.c`) does not decode `ANIM`/`ANMF` multi-frame WebP chunks directly,
 * so extracting individual `ANMF` payloads into standalone WebP images and decoding them via
 * Android's native `BitmapFactory` preserves exact frames, transparency, offsets, and timings.
 */
object AnimatedWebpFrameDecoder {

    private class RiffChunk(val id: String, val payload: ByteArray)

    private const val FLAG_ALPHA = 0x10
    private const val MIN_FRAME_DURATION_MS = 16

    fun decodeFirstFrame(
        webpFile: File,
        backgroundColor: Int? = null
    ): Bitmap? {
        if (!webpFile.exists() || !webpFile.isFile || webpFile.length() == 0L) return null
        val bytes = runCatching { webpFile.readBytes() }.getOrNull() ?: return null
        return decodeFirstFrameBytes(bytes, webpFile, backgroundColor)
    }

    internal fun decodeFirstFrameBytes(
        bytes: ByteArray,
        sourceFile: File? = null,
        backgroundColor: Int? = null
    ): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && sourceFile != null) {
            val decoded = runCatching {
                val source = ImageDecoder.createSource(sourceFile)
                ImageDecoder.decodeBitmap(source) { decoder, _, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
            }.getOrNull()
            if (decoded != null) {
                return if (backgroundColor != null) {
                    compositeOverBackground(decoded, backgroundColor).also {
                        if (it !== decoded) decoded.recycle()
                    }
                } else {
                    decoded
                }
            }
        }

        val chunks = parseChunks(bytes) ?: return null
        val animFrames = chunks.filter { it.id == "ANMF" }
        val rawBitmap = if (animFrames.isEmpty()) {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } else {
            val firstAnmf = animFrames.first().payload
            if (firstAnmf.size < 16) null else {
                val frameW = u24(firstAnmf, 6) + 1
                val frameH = u24(firstAnmf, 9) + 1
                val standalone = wrapAnmfPayloadAsStaticWebp(firstAnmf, frameW, frameH)
                standalone?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
            }
        } ?: return null

        return if (backgroundColor != null) {
            compositeOverBackground(rawBitmap, backgroundColor).also {
                if (it !== rawBitmap) rawBitmap.recycle()
            }
        } else {
            rawBitmap
        }
    }

    fun extractFramesToDirectory(
        webpFile: File,
        framesDir: File,
        targetSize: Int = 512,
        backgroundColor: Int? = null,
        frameDecoder: (ByteArray) -> Bitmap? = { b -> BitmapFactory.decodeByteArray(b, 0, b.size) }
    ): List<DecodedWebpFrame> {
        if (!webpFile.exists() || !webpFile.isFile || webpFile.length() == 0L) return emptyList()
        val bytes = runCatching { webpFile.readBytes() }.getOrNull() ?: return emptyList()
        return extractFramesFromBytes(bytes, framesDir, targetSize, backgroundColor, webpFile, frameDecoder)
    }

    internal fun extractFramesFromBytes(
        bytes: ByteArray,
        framesDir: File,
        targetSize: Int = 512,
        backgroundColor: Int? = null,
        fallbackFile: File? = null,
        frameDecoder: (ByteArray) -> Bitmap? = { b -> BitmapFactory.decodeByteArray(b, 0, b.size) }
    ): List<DecodedWebpFrame> {
        framesDir.mkdirs()
        val chunks = parseChunks(bytes) ?: return emptyList()

        val vp8x = chunks.firstOrNull { it.id == "VP8X" }?.payload
        val anim = chunks.firstOrNull { it.id == "ANIM" }?.payload
        val anmfChunks = chunks.filter { it.id == "ANMF" }

        if (anmfChunks.isEmpty()) {
            val single = decodeFirstFrameBytes(bytes, fallbackFile, backgroundColor) ?: return emptyList()
            return try {
                val outBmp = renderScaledToCanvas(single, targetSize, backgroundColor)
                try {
                    val frameFile = File(framesDir, "frame_0000.png")
                    frameFile.outputStream().use { outBmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    listOf(DecodedWebpFrame(frameFile, 100))
                } finally {
                    if (outBmp !== single) outBmp.recycle()
                }
            } finally {
                single.recycle()
            }
        }

        val (canvasW, canvasH) = if (vp8x != null && vp8x.size >= 10) {
            (u24(vp8x, 4) + 1).coerceAtLeast(1) to (u24(vp8x, 7) + 1).coerceAtLeast(1)
        } else {
            targetSize to targetSize
        }

        val animBgColor = if (anim != null && anim.size >= 4) {
            val b = anim[0].toInt() and 0xFF
            val g = anim[1].toInt() and 0xFF
            val r = anim[2].toInt() and 0xFF
            val a = anim[3].toInt() and 0xFF
            Color.argb(a, r, g, b)
        } else {
            Color.TRANSPARENT
        }
        val disposeFillColor = backgroundColor ?: animBgColor

        val canvasPixels = IntArray(canvasW * canvasH) { backgroundColor ?: Color.TRANSPARENT }
        val workCanvasBmp = Bitmap.createBitmap(canvasW, canvasH, Bitmap.Config.ARGB_8888)

        val results = mutableListOf<DecodedWebpFrame>()
        try {
            anmfChunks.forEachIndexed { _, chunk ->
                val p = chunk.payload
                if (p.size < 16) return@forEachIndexed

                val frameX = u24(p, 0) * 2
                val frameY = u24(p, 3) * 2
                val frameW = (u24(p, 6) + 1).coerceAtLeast(1)
                val frameH = (u24(p, 9) + 1).coerceAtLeast(1)
                val durationMs = maxOf(u24(p, 12), MIN_FRAME_DURATION_MS)
                val flags = p[15].toInt() and 0xFF
                val disposeToBg = (flags and 0x01) != 0
                val doNotBlend = (flags and 0x02) != 0

                val staticBytes = wrapAnmfPayloadAsStaticWebp(p, frameW, frameH) ?: return@forEachIndexed
                val frameBmp = frameDecoder(staticBytes)
                    ?: return@forEachIndexed

                val bmpW = frameBmp.width
                val bmpH = frameBmp.height
                val srcPixels = IntArray(bmpW * bmpH)
                try {
                    frameBmp.getPixels(srcPixels, 0, bmpW, 0, 0, bmpW, bmpH)
                } finally {
                    frameBmp.recycle()
                }

                compositeFramePixels(
                    canvasPixels = canvasPixels,
                    canvasW = canvasW,
                    canvasH = canvasH,
                    srcPixels = srcPixels,
                    srcW = bmpW,
                    srcH = bmpH,
                    dstX = frameX,
                    dstY = frameY,
                    dstW = frameW,
                    dstH = frameH,
                    doNotBlend = doNotBlend
                )
                workCanvasBmp.setPixels(canvasPixels, 0, canvasW, 0, 0, canvasW, canvasH)

                val scaledOut = if (canvasW == targetSize && canvasH == targetSize) {
                    workCanvasBmp
                } else {
                    renderScaledToCanvas(workCanvasBmp, targetSize, backgroundColor)
                }
                try {
                    val frameFile = File(framesDir, String.format(Locale.US, "frame_%04d.png", results.size))
                    frameFile.outputStream().use { scaledOut.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    results += DecodedWebpFrame(file = frameFile, durationMs = durationMs)
                } finally {
                    if (scaledOut !== workCanvasBmp) scaledOut.recycle()
                }

                if (disposeToBg) {
                    fillRectPixels(
                        canvasPixels = canvasPixels,
                        canvasW = canvasW,
                        canvasH = canvasH,
                        rectX = frameX,
                        rectY = frameY,
                        rectW = frameW,
                        rectH = frameH,
                        color = disposeFillColor
                    )
                }
            }
        } finally {
            workCanvasBmp.recycle()
        }

        return results
    }

    fun writeFfconcatFile(frames: List<DecodedWebpFrame>, concatFile: File): File {
        require(frames.isNotEmpty()) { "Cannot write ffconcat with zero frames" }
        val text = buildString {
            appendLine("ffconcat version 1.0")
            for (frame in frames) {
                val safeMs = maxOf(frame.durationMs, MIN_FRAME_DURATION_MS)
                append("file '").append(escapeFfconcatPath(frame.file.absolutePath)).appendLine("'")
                append("duration ").appendLine(String.format(Locale.US, "%.3f", safeMs / 1000.0))
            }
            // FFmpeg concat demuxer requires repeating the final file so its duration is honoured.
            append("file '").append(escapeFfconcatPath(frames.last().file.absolutePath)).appendLine("'")
        }
        concatFile.parentFile?.mkdirs()
        concatFile.writeText(text, Charsets.UTF_8)
        return concatFile
    }

    internal fun escapeFfconcatPath(path: String): String =
        path.replace("\\", "/").replace("'", "'\\''")

    internal fun wrapAnmfPayloadAsStaticWebp(anmfPayload: ByteArray, frameW: Int, frameH: Int): ByteArray? {
        if (anmfPayload.size <= 16) return null
        val subChunks = parseSubChunks(anmfPayload, 16)
        if (subChunks.isEmpty()) return null

        val hasAlph = subChunks.any { it.id == "ALPH" }
        val hasBitstream = subChunks.any { it.id == "VP8 " || it.id == "VP8L" }
        if (!hasBitstream) return null

        val body = ByteArrayOutputStream()
        if (hasAlph) {
            val vp8x = ByteArray(10)
            vp8x[0] = FLAG_ALPHA.toByte()
            put24(vp8x, 4, (frameW - 1).coerceAtLeast(0))
            put24(vp8x, 7, (frameH - 1).coerceAtLeast(0))
            writeChunk(body, "VP8X", vp8x)
        }

        for (c in subChunks) {
            if (c.id == "ALPH" || c.id == "VP8 " || c.id == "VP8L") {
                writeChunk(body, c.id, c.payload)
            }
        }

        val out = ByteArrayOutputStream(12 + body.size())
        out.write("RIFF".toByteArray(Charsets.US_ASCII))
        out.write(le32(body.size() + 4))
        out.write("WEBP".toByteArray(Charsets.US_ASCII))
        out.write(body.toByteArray())
        return out.toByteArray()
    }

    private fun parseChunks(bytes: ByteArray): List<RiffChunk>? {
        if (bytes.size < 12) return null
        if (String(bytes, 0, 4, Charsets.US_ASCII) != "RIFF" ||
            String(bytes, 8, 4, Charsets.US_ASCII) != "WEBP"
        ) {
            return null
        }
        val end = minOf(bytes.size.toLong(), 8L + u32(bytes, 4)).toInt()
        return parseSubChunks(bytes, 12, end)
    }

    private fun parseSubChunks(bytes: ByteArray, startOffset: Int, endOffset: Int = bytes.size): List<RiffChunk> {
        val list = ArrayList<RiffChunk>()
        var p = startOffset
        val limit = minOf(endOffset, bytes.size)
        while (p + 8 <= limit) {
            val id = String(bytes, p, 4, Charsets.US_ASCII)
            val sizeLong = u32(bytes, p + 4)
            if (sizeLong < 0 || sizeLong > Int.MAX_VALUE) break
            val size = sizeLong.toInt()
            val s = p + 8
            if (s + size > bytes.size) break
            list.add(RiffChunk(id, bytes.copyOfRange(s, s + size)))
            val step = s + size + (size and 1)
            if (step <= p) break
            p = step
        }
        return list
    }

    private fun compositeFramePixels(
        canvasPixels: IntArray,
        canvasW: Int,
        canvasH: Int,
        srcPixels: IntArray,
        srcW: Int,
        srcH: Int,
        dstX: Int,
        dstY: Int,
        dstW: Int,
        dstH: Int,
        doNotBlend: Boolean
    ) {
        val xStart = dstX.coerceAtLeast(0)
        val yStart = dstY.coerceAtLeast(0)
        val xEnd = (dstX + dstW).coerceAtMost(canvasW)
        val yEnd = (dstY + dstH).coerceAtMost(canvasH)
        if (xStart >= xEnd || yStart >= yEnd || srcW <= 0 || srcH <= 0) return

        for (y in yStart until yEnd) {
            val sy = (((y - dstY).toLong() * srcH) / dstH).toInt().coerceIn(0, srcH - 1)
            val canvasRow = y * canvasW
            val srcRow = sy * srcW
            for (x in xStart until xEnd) {
                val sx = (((x - dstX).toLong() * srcW) / dstW).toInt().coerceIn(0, srcW - 1)
                val src = srcPixels[srcRow + sx]
                if (doNotBlend) {
                    canvasPixels[canvasRow + x] = src
                } else {
                    canvasPixels[canvasRow + x] = blendSrcOver(src, canvasPixels[canvasRow + x])
                }
            }
        }
    }

    private fun fillRectPixels(
        canvasPixels: IntArray,
        canvasW: Int,
        canvasH: Int,
        rectX: Int,
        rectY: Int,
        rectW: Int,
        rectH: Int,
        color: Int
    ) {
        val xStart = rectX.coerceAtLeast(0)
        val yStart = rectY.coerceAtLeast(0)
        val xEnd = (rectX + rectW).coerceAtMost(canvasW)
        val yEnd = (rectY + rectH).coerceAtMost(canvasH)
        for (y in yStart until yEnd) {
            val row = y * canvasW
            for (x in xStart until xEnd) {
                canvasPixels[row + x] = color
            }
        }
    }

    private fun blendSrcOver(src: Int, dst: Int): Int {
        val sa = (src ushr 24) and 0xFF
        if (sa == 0) return dst
        if (sa == 255) return src
        val da = (dst ushr 24) and 0xFF
        if (da == 0) return src

        val sr = (src ushr 16) and 0xFF
        val sg = (src ushr 8) and 0xFF
        val sb = src and 0xFF
        val dr = (dst ushr 16) and 0xFF
        val dg = (dst ushr 8) and 0xFF
        val db = dst and 0xFF

        val invSa = 255 - sa
        val outA = sa + (da * invSa + 127) / 255
        if (outA == 0) return 0
        val outR = ((sr * sa * 255 + dr * da * invSa) / (255 * outA)).coerceIn(0, 255)
        val outG = ((sg * sa * 255 + dg * da * invSa) / (255 * outA)).coerceIn(0, 255)
        val outB = ((sb * sa * 255 + db * da * invSa) / (255 * outA)).coerceIn(0, 255)
        return (outA shl 24) or (outR shl 16) or (outG shl 8) or outB
    }

    private fun renderScaledToCanvas(source: Bitmap, targetSize: Int, backgroundColor: Int?): Bitmap {
        val output = Bitmap.createBitmap(targetSize, targetSize, Bitmap.Config.ARGB_8888)
        output.eraseColor(backgroundColor ?: Color.TRANSPARENT)
        val scale = min(
            targetSize.toFloat() / source.width.coerceAtLeast(1),
            targetSize.toFloat() / source.height.coerceAtLeast(1)
        )
        val drawnW = source.width * scale
        val drawnH = source.height * scale
        val left = (targetSize - drawnW) / 2f
        val top = (targetSize - drawnH) / 2f
        val canvas = Canvas(output)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(source, null, RectF(left, top, left + drawnW, top + drawnH), paint)
        return output
    }

    private fun compositeOverBackground(source: Bitmap, backgroundColor: Int): Bitmap {
        val out = Bitmap.createBitmap(source.width.coerceAtLeast(1), source.height.coerceAtLeast(1), Bitmap.Config.ARGB_8888)
        out.eraseColor(backgroundColor)
        val canvas = Canvas(out)
        canvas.drawBitmap(source, 0f, 0f, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        return out
    }

    private fun writeChunk(out: ByteArrayOutputStream, id: String, payload: ByteArray) {
        out.write(id.toByteArray(Charsets.US_ASCII))
        out.write(le32(payload.size))
        out.write(payload)
        if ((payload.size and 1) == 1) out.write(0)
    }

    private fun u24(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8) or ((b[o + 2].toInt() and 0xFF) shl 16)

    private fun u32(b: ByteArray, o: Int): Long =
        (b[o].toLong() and 0xFF) or ((b[o + 1].toLong() and 0xFF) shl 8) or
            ((b[o + 2].toLong() and 0xFF) shl 16) or ((b[o + 3].toLong() and 0xFF) shl 24)

    private fun le32(v: Int): ByteArray =
        byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())

    private fun put24(a: ByteArray, o: Int, v: Int) {
        a[o] = v.toByte(); a[o + 1] = (v shr 8).toByte(); a[o + 2] = (v shr 16).toByte()
    }
}
