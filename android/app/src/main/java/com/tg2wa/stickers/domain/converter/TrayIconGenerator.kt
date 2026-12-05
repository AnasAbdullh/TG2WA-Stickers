package com.tg2wa.stickers.domain.converter

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.math.min

class TrayIconGenerator(
    private val tempRootDir: File,
    private val ffmpegRunner: FfmpegRunner = FFmpegKitRunner()
) {

    suspend fun generate(
        firstStickerFile: File,
        isAnimated: Boolean,
        outputDir: File
    ): Result<File> = generateToFile(
        sourceFile = firstStickerFile,
        isAnimated = isAnimated,
        outputFile = File(outputDir, "tray.png")
    )

    suspend fun generateToFile(
        sourceFile: File,
        isAnimated: Boolean,
        outputFile: File
    ): Result<File> = withContext(Dispatchers.Default) {
        runCatching {
            if (!sourceFile.exists() || sourceFile.length() == 0L) {
                error("Cannot generate tray icon: source image missing.")
            }
            outputFile.parentFile?.mkdirs()

            val decoded = decodeFirstVisibleFrame(sourceFile, isAnimated)
                ?: error("Failed to decode image for tray icon.")

            val trayBitmap = renderCenteredOn96Canvas(decoded)
            if (decoded != trayBitmap) {
                decoded.recycle()
            }

            try {
                // WhatsApp strictly requires a 96x96 PNG <= 50 KB (never fall back to WebP).
                outputFile.outputStream().use { out ->
                    trayBitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
                if (outputFile.length() in 1..WhatsAppValidationSpec.TRAY_SAFETY_MAX_BYTES &&
                    WhatsAppValidationSpec.isValidTrayIcon(outputFile)
                ) {
                    return@runCatching outputFile
                }

                // Quantize RGB/Alpha channels progressively until PNG fits <= 48 KB
                val bitShifts = listOf(3, 4, 5, 6)
                for (shift in bitShifts) {
                    val quantized = quantizeBitmap(trayBitmap, colorBitShift = shift)
                    try {
                        outputFile.outputStream().use { out ->
                            quantized.compress(Bitmap.CompressFormat.PNG, 100, out)
                        }
                    } finally {
                        quantized.recycle()
                    }
                    if (outputFile.length() in 1..WhatsAppValidationSpec.TRAY_SAFETY_MAX_BYTES &&
                        WhatsAppValidationSpec.isValidTrayIcon(outputFile)
                    ) {
                        return@runCatching outputFile
                    }
                }

                if (!WhatsAppValidationSpec.isValidTrayIcon(outputFile)) {
                    outputFile.delete()
                    error("Tray PNG icon exceeds 50 KB WhatsApp limit even after color quantization.")
                }
                outputFile
            } finally {
                trayBitmap.recycle()
            }
        }
    }

    private fun decodeFirstVisibleFrame(stickerFile: File, isAnimated: Boolean): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val decoded = runCatching {
                val source = ImageDecoder.createSource(stickerFile)
                ImageDecoder.decodeBitmap(source) { decoder, _, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
            }.getOrNull()
            if (decoded != null) {
                if (!isAnimated || !isFullyTransparent(decoded)) return decoded
                decoded.recycle()
            }
        }
        if (!isAnimated) {
            return BitmapFactory.decodeFile(stickerFile.absolutePath)
        }

        // Try extracting a slightly later frame first in case frame 0 is a transparent fade-in,
        // then fall back to frame 0.
        val tempPng = File(tempRootDir, "tray_frame_${UUID.randomUUID()}.png")
        return try {
            val seekRes = ffmpegRunner.execute(
                arrayOf("-y", "-ss", "0.3", "-i", stickerFile.absolutePath, "-vframes", "1", tempPng.absolutePath)
            )
            if (seekRes.isSuccess && tempPng.exists() && tempPng.length() > 0L) {
                val seekBitmap = BitmapFactory.decodeFile(tempPng.absolutePath)
                if (seekBitmap != null && !isFullyTransparent(seekBitmap)) {
                    return seekBitmap
                }
                seekBitmap?.recycle()
            }

            tempPng.delete()
            val res = ffmpegRunner.execute(
                arrayOf("-y", "-i", stickerFile.absolutePath, "-vframes", "1", tempPng.absolutePath)
            )
            if (res.isSuccess && tempPng.exists()) {
                BitmapFactory.decodeFile(tempPng.absolutePath)
            } else {
                BitmapFactory.decodeFile(stickerFile.absolutePath)
            }
        } finally {
            tempPng.delete()
        }
    }

    companion object {
        fun renderCenteredOn96Canvas(source: Bitmap): Bitmap {
            val target = WhatsAppValidationSpec.TRAY_DIMENSION
            val output = Bitmap.createBitmap(target, target, Bitmap.Config.ARGB_8888)
            output.eraseColor(Color.TRANSPARENT)

            val scale = min(
                target.toFloat() / source.width.coerceAtLeast(1),
                target.toFloat() / source.height.coerceAtLeast(1)
            )
            val drawnWidth = source.width * scale
            val drawnHeight = source.height * scale
            val left = (target - drawnWidth) / 2f
            val top = (target - drawnHeight) / 2f
            val dst = RectF(left, top, left + drawnWidth, top + drawnHeight)

            val canvas = Canvas(output)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            canvas.drawBitmap(source, null, dst, paint)
            return output
        }

        fun quantizeBitmap(source: Bitmap, colorBitShift: Int): Bitmap {
            val w = source.width
            val h = source.height
            val pixels = IntArray(w * h)
            source.getPixels(pixels, 0, w, 0, 0, w, h)
            val rgbMask = (0xFF shl colorBitShift) and 0xFF
            val alphaShift = (colorBitShift - 1).coerceAtLeast(1)
            val alphaMask = (0xFF shl alphaShift) and 0xFF

            for (i in pixels.indices) {
                val argb = pixels[i]
                val a = (argb ushr 24) and 0xFF
                if (a < 16) {
                    pixels[i] = 0
                } else {
                    val qa = (a and alphaMask).coerceAtLeast(16)
                    val r = ((argb ushr 16) and 0xFF) and rgbMask
                    val g = ((argb ushr 8) and 0xFF) and rgbMask
                    val b = (argb and 0xFF) and rgbMask
                    pixels[i] = (qa shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
            return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
        }

        private fun isFullyTransparent(bitmap: Bitmap): Boolean {
            val w = bitmap.width
            val h = bitmap.height
            if (w <= 0 || h <= 0) return true
            val stepX = (w / 12).coerceAtLeast(1)
            val stepY = (h / 12).coerceAtLeast(1)
            for (y in 0 until h step stepY) {
                for (x in 0 until w step stepX) {
                    if (Color.alpha(bitmap.getPixel(x, y)) > 10) return false
                }
            }
            return true
        }
    }
}
