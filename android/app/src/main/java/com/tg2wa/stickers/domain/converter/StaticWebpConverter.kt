package com.tg2wa.stickers.domain.converter

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.min

class StaticWebpConverter(
    private val ffmpegRunner: FfmpegRunner = FFmpegKitRunner(),
    private val tempRootDir: File? = null
) : StickerConverter {

    override suspend fun convert(inputFile: File, outputFile: File): Result<File> =
        withContext(Dispatchers.Default) {
            runCatching {
                if (!inputFile.exists() || inputFile.length() == 0L) {
                    error("Input static sticker file missing: ${inputFile.name}")
                }
                outputFile.parentFile?.mkdirs()

                val decoded = BitmapFactory.decodeFile(inputFile.absolutePath)
                    ?: error("Failed to decode static sticker: ${inputFile.name}")

                val canvasBitmap = renderCenteredOn512Canvas(decoded)
                if (decoded != canvasBitmap) {
                    decoded.recycle()
                }

                try {
                    val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        Bitmap.CompressFormat.WEBP_LOSSY
                    } else {
                        @Suppress("DEPRECATION")
                        Bitmap.CompressFormat.WEBP
                    }

                    val qualities = listOf(85, 70, 55, 40, 25, 15, 10)
                    var encodedOk = false
                    for (quality in qualities) {
                        outputFile.outputStream().use { out ->
                            canvasBitmap.compress(format, quality, out)
                        }
                        if (outputFile.length() in 1..WhatsAppValidationSpec.STATIC_SAFETY_MAX_BYTES &&
                            WhatsAppValidationSpec.isValidStaticSticker(outputFile)
                        ) {
                            encodedOk = true
                            break
                        }
                    }

                    if (!encodedOk && !WhatsAppValidationSpec.isValidStaticSticker(outputFile)) {
                        outputFile.delete()
                        error("Static sticker failed WhatsApp validation or exceeded 100 KB limit.")
                    }
                    outputFile
                } finally {
                    canvasBitmap.recycle()
                }
            }
        }

    /**
     * Promotes a static sticker into a 2-frame Animated WebP (VP8X + ANIM + 2 ANMF) so mixed
     * packs with 1-2 static stickers comply with WhatsApp's animated pack requirements.
     */
    suspend fun convertToSingleFrameAnimatedWebp(inputFile: File, outputFile: File): Result<File> =
        withContext(Dispatchers.Default) {
            runCatching {
                if (!inputFile.exists() || inputFile.length() == 0L) {
                    error("Input static sticker file missing: ${inputFile.name}")
                }
                outputFile.parentFile?.mkdirs()

                val tempDir = tempRootDir?.apply { mkdirs() } ?: outputFile.parentFile!!
                val decoded = AnimatedWebpTwoFrameHelper.decodeBitmap(inputFile)
                val res = if (decoded != null) {
                    try {
                        AnimatedWebpTwoFrameHelper.encodeBitmapAsTwoFrameAnimatedWebp(
                            sourceBitmap = decoded,
                            outputFile = outputFile,
                            tempRootDir = tempDir,
                            ffmpegRunner = ffmpegRunner
                        )
                    } finally {
                        decoded.recycle()
                    }
                } else {
                    FfmpegWebpCodec.executeWithAnimFallback(ffmpegRunner) { codec ->
                        AnimatedWebpTwoFrameHelper.buildTwoFrameArgs(inputFile.absolutePath, outputFile, codec)
                    }
                }

                if (!res.isSuccess || !WhatsAppValidationSpec.isValidAnimatedSticker(outputFile)) {
                    outputFile.delete()
                    error("Failed to promote static sticker to animated WebP: ${res.outputLog.takeLast(300)}")
                }
                outputFile
            }
        }

    companion object {
        fun renderCenteredOn512Canvas(source: Bitmap): Bitmap {
            val target = WhatsAppValidationSpec.STICKER_DIMENSION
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
    }
}
