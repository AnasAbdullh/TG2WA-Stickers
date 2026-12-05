package com.tg2wa.stickers.domain.converter

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import com.tg2wa.stickers.util.AppLog
import java.io.File
import java.util.UUID

/**
 * Encodes a single static 512x512 RGBA image into a 2-frame Animated WebP (VP8X + ANIM + 2 ANMF)
 * by introducing an imperceptible alpha/RGB difference at pixel (0,0) and encoding losslessly so
 * libwebp's WebPAnimEncoder cannot coalesce the two frames back into a static WebP.
 */
internal object AnimatedWebpTwoFrameHelper {

    fun encodeBitmapAsTwoFrameAnimatedWebp(
        sourceBitmap: Bitmap,
        outputFile: File,
        tempRootDir: File,
        ffmpegRunner: FfmpegRunner
    ): FfmpegExecutionResult {
        val workDir = File(tempRootDir, "twoframe_${UUID.randomUUID()}").apply { mkdirs() }
        return try {
            val canvasBitmap = StaticWebpConverter.renderCenteredOn512Canvas(sourceBitmap)
            try {
                val frame0 = canvasBitmap.copy(Bitmap.Config.ARGB_8888, true)
                val frame1 = canvasBitmap.copy(Bitmap.Config.ARGB_8888, true)
                try {
                    frame0.setPixel(0, 0, Color.argb(1, 0, 0, 0))
                    frame1.setPixel(0, 0, Color.argb(2, 255, 255, 255))

                    val file0 = File(workDir, "frame_0.png")
                    val file1 = File(workDir, "frame_1.png")
                    file0.outputStream().use { frame0.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    file1.outputStream().use { frame1.compress(Bitmap.CompressFormat.PNG, 100, it) }
                } finally {
                    frame0.recycle()
                    frame1.recycle()
                }
            } finally {
                if (canvasBitmap != sourceBitmap) {
                    canvasBitmap.recycle()
                }
            }

            val inputPattern = File(workDir, "frame_%d.png").absolutePath
            val res = FfmpegWebpCodec.executeWithAnimFallback(ffmpegRunner) { codec ->
                buildTwoFrameArgs(inputPattern, outputFile, codec, lossless = true)
            }
            if (res.isSuccess && outputFile.length() > WhatsAppValidationSpec.ANIMATED_SAFETY_MAX_BYTES) {
                AppLog.w(
                    "TG2WA_WA",
                    "Lossless 2-frame rescue exceeded 490 KB (${outputFile.length()}B); retrying with high-quality lossy."
                )
                outputFile.delete()
                return FfmpegWebpCodec.executeWithAnimFallback(ffmpegRunner) { codec ->
                    buildTwoFrameArgs(inputPattern, outputFile, codec, lossless = false)
                }
            }
            res
        } finally {
            workDir.deleteRecursively()
        }
    }

    fun decodeBitmap(file: File): Bitmap? =
        runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull()

    internal fun buildTwoFrameArgs(
        inputPattern: String,
        outputFile: File,
        codec: String = FfmpegWebpCodec.PREFERRED_ANIM_CODEC,
        lossless: Boolean = true
    ): Array<String> = arrayOf(
        "-y",
        "-framerate", "2",
        "-i", inputPattern,
        "-c:v", codec,
        "-lossless", if (lossless) "1" else "0",
        "-q:v", if (lossless) "100" else "85",
        "-loop", "0",
        "-an",
        "-fps_mode", "cfr",
        outputFile.absolutePath
    )
}
