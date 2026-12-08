package com.tg2wa.stickers.domain.export

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.Rect
import com.tg2wa.stickers.domain.converter.StaticWebpConverter
import com.tg2wa.stickers.domain.converter.WhatsAppValidationSpec
import java.io.File
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

enum class StickerOutlinePreset(val strokeWidthPx: Float) {
    NONE(0f),
    THIN(6f),
    MEDIUM(12f),
    THICK(20f)
}

enum class StickerOutlineColor(val argb: Int) {
    WHITE(0xFFFFFFFF.toInt()),
    BLACK(0xFF111827.toInt()),
    OCEANIC_CYAN(0xFF06B6D4.toInt())
}

data class StickerOutlineConfig(
    val preset: StickerOutlinePreset = StickerOutlinePreset.NONE,
    val color: StickerOutlineColor = StickerOutlineColor.WHITE
) {
    val isEnabled: Boolean
        get() = preset != StickerOutlinePreset.NONE && preset.strokeWidthPx > 0f
}

object StickerOutlineProcessor {

    const val TARGET_SIZE = WhatsAppValidationSpec.STICKER_DIMENSION

    /**
     * Renders [source] onto a transparent 512x512 [Bitmap.Config.ARGB_8888] canvas, optionally
     * adding a smooth anti-aliased dilated silhouette stroke of [strokeWidthPx] in [strokeColor]
     * with safe padding so outer edges are never clipped.
     */
    fun applyStickerOutline(
        source: Bitmap,
        strokeWidthPx: Float,
        strokeColor: Int,
        targetSize: Int = TARGET_SIZE
    ): Bitmap {
        val argbSource = if (source.config == Bitmap.Config.ARGB_8888) {
            source
        } else {
            source.copy(Bitmap.Config.ARGB_8888, false)
        }

        val safeStroke = strokeWidthPx.coerceAtLeast(0f)
        if (safeStroke <= 0f && argbSource.width == targetSize && argbSource.height == targetSize) {
            val copy = argbSource.copy(Bitmap.Config.ARGB_8888, true)
            if (argbSource !== source) argbSource.recycle()
            return copy
        }

        val hasOpaqueEdges = safeStroke > 0f && hasOpaqueEdgePixels(argbSource)
        val pad = if (safeStroke > 0f) {
            if (hasOpaqueEdges) {
                ceil(safeStroke * 1.15f).toInt() + 4
            } else {
                ceil(safeStroke).toInt() + 2
            }
        } else {
            0
        }
        val availableSize = (targetSize - pad * 2).coerceAtLeast(targetSize / 2)

        val paddedSource = Bitmap.createBitmap(targetSize, targetSize, Bitmap.Config.ARGB_8888)
        paddedSource.eraseColor(Color.TRANSPARENT)

        val srcW = argbSource.width.coerceAtLeast(1)
        val srcH = argbSource.height.coerceAtLeast(1)
        val scale = min(availableSize.toFloat() / srcW.toFloat(), availableSize.toFloat() / srcH.toFloat())
        val dstW = (srcW * scale).toInt().coerceAtLeast(1)
        val dstH = (srcH * scale).toInt().coerceAtLeast(1)
        val left = ((targetSize - dstW) / 2).toFloat()
        val top = ((targetSize - dstH) / 2).toFloat()

        val scaled = if (dstW == srcW && dstH == srcH) {
            argbSource
        } else {
            Bitmap.createScaledBitmap(argbSource, dstW, dstH, true)
        }
        val drawPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        Canvas(paddedSource).drawBitmap(scaled, left, top, drawPaint)
        ensurePixelsCopiedIfCanvasNoOp(scaled, paddedSource, left.toInt(), top.toInt())

        if (scaled !== argbSource) scaled.recycle()
        if (argbSource !== source) argbSource.recycle()

        if (safeStroke <= 0f) {
            return paddedSource
        }

        val alphaMask = paddedSource.extractAlpha()
        val output = Bitmap.createBitmap(targetSize, targetSize, Bitmap.Config.ARGB_8888)
        output.eraseColor(Color.TRANSPARENT)

        val outCanvas = Canvas(output)
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            color = strokeColor
            colorFilter = PorterDuffColorFilter(strokeColor, PorterDuff.Mode.SRC_IN)
        }

        try {
            // Outer radial pass for crisp anti-aliased silhouette
            val outerSteps = 20
            for (i in 0 until outerSteps) {
                val angle = (2.0 * Math.PI * i) / outerSteps
                val dx = (cos(angle) * safeStroke).toFloat()
                val dy = (sin(angle) * safeStroke).toFloat()
                outCanvas.drawBitmap(alphaMask, dx, dy, strokePaint)
            }
            // Inner fill pass so thick strokes have no gaps near concave edges
            if (safeStroke > 6f) {
                val midRadius = safeStroke * 0.55f
                val innerSteps = 10
                for (i in 0 until innerSteps) {
                    val angle = (2.0 * Math.PI * i) / innerSteps
                    val dx = (cos(angle) * midRadius).toFloat()
                    val dy = (sin(angle) * midRadius).toFloat()
                    outCanvas.drawBitmap(alphaMask, dx, dy, strokePaint)
                }
            }
            if (!hasTintedOutlinePixel(output, strokeColor) && hasNonTransparentPixel(paddedSource)) {
                // Fallback when running under Robolectric ShadowLegacyCanvas where ALPHA_8 tinting is ignored
                output.eraseColor(Color.TRANSPARENT)
                applyPixelOutlineFallback(paddedSource, output, safeStroke, strokeColor)
            } else {
                outCanvas.drawBitmap(paddedSource, 0f, 0f, drawPaint)
                ensurePixelsCopiedIfCanvasNoOp(paddedSource, output, 0, 0)
            }
        } finally {
            alphaMask.recycle()
            paddedSource.recycle()
        }

        return output
    }

    private fun ensurePixelsCopiedIfCanvasNoOp(
        src: Bitmap,
        dst: Bitmap,
        offsetX: Int,
        offsetY: Int
    ) {
        if (!hasNonTransparentPixel(src) || hasNonTransparentPixel(dst)) return
        val sw = src.width
        val sh = src.height
        val dw = dst.width
        val dh = dst.height
        val srcPixels = IntArray(sw * sh)
        src.getPixels(srcPixels, 0, sw, 0, 0, sw, sh)
        val dstPixels = IntArray(dw * dh)
        for (y in 0 until sh) {
            val dy = y + offsetY
            if (dy !in 0 until dh) continue
            for (x in 0 until sw) {
                val dx = x + offsetX
                if (dx !in 0 until dw) continue
                dstPixels[dy * dw + dx] = srcPixels[y * sw + x]
            }
        }
        dst.setPixels(dstPixels, 0, dw, 0, 0, dw, dh)
    }

    private fun hasTintedOutlinePixel(bmp: Bitmap, strokeColor: Int): Boolean {
        val targetR = Color.red(strokeColor)
        val targetG = Color.green(strokeColor)
        val targetB = Color.blue(strokeColor)
        val w = bmp.width
        val h = bmp.height
        val row = IntArray(w)
        for (y in 0 until h step 4) {
            bmp.getPixels(row, 0, w, 0, y, w, 1)
            for (x in 0 until w step 4) {
                val px = row[x]
                if (Color.alpha(px) > 128 &&
                    kotlin.math.abs(Color.red(px) - targetR) <= 20 &&
                    kotlin.math.abs(Color.green(px) - targetG) <= 20 &&
                    kotlin.math.abs(Color.blue(px) - targetB) <= 20
                ) {
                    return true
                }
            }
        }
        return false
    }

    private fun hasOpaqueEdgePixels(bmp: Bitmap): Boolean {
        val w = bmp.width
        val h = bmp.height
        if (w <= 0 || h <= 0) return false
        val stepX = (w / 32).coerceAtLeast(1)
        val stepY = (h / 32).coerceAtLeast(1)
        for (x in 0 until w step stepX) {
            if (Color.alpha(bmp.getPixel(x, 0)) > 0 || Color.alpha(bmp.getPixel(x, h - 1)) > 0) {
                return true
            }
        }
        for (y in 0 until h step stepY) {
            if (Color.alpha(bmp.getPixel(0, y)) > 0 || Color.alpha(bmp.getPixel(w - 1, y)) > 0) {
                return true
            }
        }
        return false
    }

    private fun hasNonTransparentPixel(bmp: Bitmap): Boolean {
        val w = bmp.width
        val h = bmp.height
        val row = IntArray(w)
        for (y in 0 until h step 4) {
            bmp.getPixels(row, 0, w, 0, y, w, 1)
            for (x in 0 until w step 4) {
                if (Color.alpha(row[x]) > 0) return true
            }
        }
        return false
    }

    private fun applyPixelOutlineFallback(
        src: Bitmap,
        dst: Bitmap,
        strokeWidthPx: Float,
        strokeColor: Int
    ) {
        val w = src.width
        val h = src.height
        val srcPixels = IntArray(w * h)
        src.getPixels(srcPixels, 0, w, 0, 0, w, h)
        val outPixels = IntArray(w * h)
        val r = ceil(strokeWidthPx).toInt().coerceAtLeast(1)
        val rSq = strokeWidthPx * strokeWidthPx

        for (y in 0 until h) {
            for (x in 0 until w) {
                val px = srcPixels[y * w + x]
                val a = Color.alpha(px)
                if (a > 0) {
                    val minY = (y - r).coerceAtLeast(0)
                    val maxY = (y + r).coerceAtMost(h - 1)
                    val minX = (x - r).coerceAtLeast(0)
                    val maxX = (x + r).coerceAtMost(w - 1)
                    // Only dilate pixels near edges or corners
                    val isEdge = x == 0 || y == 0 || x == w - 1 || y == h - 1 ||
                        Color.alpha(srcPixels[y * w + (x - 1)]) == 0 ||
                        Color.alpha(srcPixels[y * w + (x + 1)]) == 0 ||
                        Color.alpha(srcPixels[(y - 1) * w + x]) == 0 ||
                        Color.alpha(srcPixels[(y + 1) * w + x]) == 0
                    if (isEdge) {
                        for (ny in minY..maxY) {
                            val dy = ny - y
                            for (nx in minX..maxX) {
                                val dx = nx - x
                                if (dx * dx + dy * dy <= rSq && Color.alpha(outPixels[ny * w + nx]) == 0) {
                                    outPixels[ny * w + nx] = strokeColor
                                }
                            }
                        }
                    }
                }
            }
        }
        for (i in srcPixels.indices) {
            if (Color.alpha(srcPixels[i]) > 0) {
                outPixels[i] = srcPixels[i]
            }
        }
        dst.setPixels(outPixels, 0, w, 0, 0, w, h)
    }

    suspend fun applyOutlineToStaticFile(
        sourceFile: File,
        outputPngFile: File,
        outputWebpFile: File,
        config: StickerOutlineConfig,
        staticWebpConverter: StaticWebpConverter
    ): Result<File> = runCatching {
        val decoded = AnimatedWebpFrameDecoder.decodeFirstFrame(sourceFile)
            ?: android.graphics.BitmapFactory.decodeFile(sourceFile.absolutePath)
            ?: error("Failed to decode sticker for outline: ${sourceFile.name}")
        val outlined = try {
            applyStickerOutline(
                source = decoded,
                strokeWidthPx = config.preset.strokeWidthPx,
                strokeColor = config.color.argb
            )
        } finally {
            decoded.recycle()
        }
        try {
            outputPngFile.parentFile?.mkdirs()
            outputPngFile.outputStream().use { out ->
                if (!outlined.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                    error("Failed to compress outlined sticker PNG")
                }
            }
        } finally {
            outlined.recycle()
        }
        staticWebpConverter.convert(
            inputFile = outputPngFile,
            outputFile = outputWebpFile,
            maxOutputBytes = WhatsAppValidationSpec.STATIC_SAFETY_MAX_BYTES,
            allowPassthrough = false
        ).getOrThrow()
        outputWebpFile
    }
}
