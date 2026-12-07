package com.tg2wa.stickers.domain.converter

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.math.min

class StaticWebpConverter(
    private val ffmpegRunner: FfmpegRunner = FFmpegKitRunner(),
    private val tempRootDir: File? = null
) : StickerConverter {

    override suspend fun convert(inputFile: File, outputFile: File): Result<File> =
        convert(
            inputFile = inputFile,
            outputFile = outputFile,
            maxOutputBytes = WhatsAppValidationSpec.STATIC_SAFETY_MAX_BYTES,
            allowPassthrough = true
        )

    suspend fun convert(
        inputFile: File,
        outputFile: File,
        maxOutputBytes: Long = WhatsAppValidationSpec.STATIC_SAFETY_MAX_BYTES,
        allowPassthrough: Boolean = true
    ): Result<File> =
        withContext(Dispatchers.Default) {
            runCatching {
                if (!inputFile.exists() || inputFile.length() == 0L) {
                    error("Input static sticker file missing: ${inputFile.name}")
                }
                outputFile.parentFile?.mkdirs()

                if (allowPassthrough && WhatsAppValidationSpec.isValidStaticSticker(inputFile)) {
                    inputFile.copyTo(outputFile, overwrite = true)
                    return@runCatching outputFile
                }

                val decoded = decodeStaticBitmap(inputFile)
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
                        if (outputFile.length() in 1..maxOutputBytes &&
                            WhatsAppValidationSpec.isValidStaticSticker(outputFile)
                        ) {
                            encodedOk = true
                            break
                        }
                    }

                    if (!encodedOk && !(outputFile.length() in 1..maxOutputBytes && WhatsAppValidationSpec.isValidStaticSticker(outputFile))) {
                        val fallbackPng = File(
                            tempRootDir?.apply { mkdirs() } ?: outputFile.parentFile!!,
                            "static_fb_${UUID.randomUUID()}.png"
                        )
                        try {
                            fallbackPng.outputStream().use { canvasBitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                            val fbRes = ffmpegRunner.execute(
                                arrayOf(
                                    "-y",
                                    "-i", fallbackPng.absolutePath,
                                    "-c:v", "libwebp",
                                    "-lossless", "0",
                                    "-q:v", "80",
                                    outputFile.absolutePath
                                )
                            )
                            encodedOk = fbRes.isSuccess &&
                                outputFile.length() in 1..maxOutputBytes &&
                                WhatsAppValidationSpec.isValidStaticSticker(outputFile)
                        } finally {
                            fallbackPng.delete()
                        }
                    }

                    if (!encodedOk && !(outputFile.length() in 1..maxOutputBytes && WhatsAppValidationSpec.isValidStaticSticker(outputFile))) {
                        outputFile.delete()
                        error("Static sticker failed WhatsApp validation or exceeded 100 KB limit.")
                    }
                    outputFile
                } finally {
                    canvasBitmap.recycle()
                }
            }.onFailure { if (it is CancellationException) throw it }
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
            }.onFailure { if (it is CancellationException) throw it }
        }

    private fun decodeStaticBitmap(file: File): Bitmap? {
        val targetDim = WhatsAppValidationSpec.STICKER_DIMENSION
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val decoded = runCatching {
                val source = ImageDecoder.createSource(file)
                ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    val srcW = info.size.width.coerceAtLeast(1)
                    val srcH = info.size.height.coerceAtLeast(1)
                    if (srcW > targetDim || srcH > targetDim) {
                        val scale = min(targetDim.toFloat() / srcW, targetDim.toFloat() / srcH)
                        val dstW = (srcW * scale).toInt().coerceAtLeast(1)
                        val dstH = (srcH * scale).toInt().coerceAtLeast(1)
                        decoder.setTargetSize(dstW, dstH)
                    }
                }
            }.getOrNull()
            if (decoded != null) return decoded
        }

        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, boundsOpts)
        var inSampleSize = 1
        if (boundsOpts.outWidth > targetDim || boundsOpts.outHeight > targetDim) {
            val halfW = boundsOpts.outWidth / 2
            val halfH = boundsOpts.outHeight / 2
            while (halfW / inSampleSize >= targetDim && halfH / inSampleSize >= targetDim) {
                inSampleSize *= 2
            }
        }
        val decodeOpts = BitmapFactory.Options().apply {
            this.inSampleSize = inSampleSize
        }
        return BitmapFactory.decodeFile(file.absolutePath, decodeOpts)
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
