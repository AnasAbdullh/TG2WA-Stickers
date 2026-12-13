package com.tg2wa.stickers.domain.converter

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import com.airbnb.lottie.LottieComposition
import com.airbnb.lottie.LottieCompositionFactory
import com.airbnb.lottie.LottieDrawable
import com.tg2wa.stickers.util.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.zip.GZIPInputStream
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class TgsVectorConverter(
    private val tempRootDir: File,
    private val ffmpegRunner: FfmpegRunner = FFmpegKitRunner()
) : StickerConverter {

    override suspend fun convert(inputFile: File, outputFile: File): Result<File> =
        withContext(Dispatchers.Default) {
            runCatching {
                if (!inputFile.exists() || inputFile.length() == 0L) {
                    error("Input .tgs file missing: ${inputFile.name}")
                }
                outputFile.parentFile?.mkdirs()

                val lottieJson = decompressTgs(inputFile)
                // Pass cacheKey = null to avoid collisions across different packs using temp names like 0.tgs.
                val compositionResult = LottieCompositionFactory.fromJsonStringSync(lottieJson, null)
                val composition = compositionResult.value
                    ?: throw IllegalStateException(
                        "Failed to parse .tgs Lottie JSON",
                        compositionResult.exception
                    )

                val framesDir = File(tempRootDir, "tgs_frames_${UUID.randomUUID()}").apply {
                    mkdirs()
                }
                var lastFailureLog = ""
                try {
                    renderFrames(
                        composition = composition,
                        framesDir = framesDir,
                        fps = BASE_RENDER_FPS,
                        maxDurationSeconds = MAX_DURATION_CAP_SECONDS
                    )

                    var singleFrameCollapse = false
                    for (pass in ADAPTIVE_LADDER) {
                        currentCoroutineContext().ensureActive()
                        if (outputFile.exists()) outputFile.delete()
                        val exec = FfmpegWebpCodec.executeWithAnimFallback(ffmpegRunner) { codec ->
                            buildFfmpegArgs(framesDir, outputFile, pass, codec = codec)
                        }
                        if (!exec.isSuccess) {
                            currentCoroutineContext().ensureActive()
                            lastFailureLog = exec.outputLog.takeLast(400)
                            continue
                        }
                        val validationIssue = WhatsAppValidationSpec.validateAnimatedSticker(outputFile)
                        if (validationIssue == null) {
                            return@runCatching outputFile
                        }
                        AppLog.w(
                            "TG2WA_WA",
                            "TgsVectorConverter pass(fps=${pass.fps},q=${pass.quality}) rejected ${inputFile.name}: $validationIssue"
                        )
                        lastFailureLog = validationIssue
                        if (isSingleFrameCollapseIssue(validationIssue)) {
                            singleFrameCollapse = true
                            break
                        }
                    }

                    if (singleFrameCollapse) {
                        currentCoroutineContext().ensureActive()
                        val frameZero = File(framesDir, "frame_0000.png")
                        if (rescueWithTwoFrameAnimatedWebp(frameZero, outputFile)) {
                            return@runCatching outputFile
                        }
                        lastFailureLog = WhatsAppValidationSpec.validateAnimatedSticker(outputFile)
                            ?: "2-frame animated rescue failed"
                    }
                } finally {
                    framesDir.deleteRecursively()
                }

                val finalSize = if (outputFile.exists()) outputFile.length() else 0L
                outputFile.delete()
                if (finalSize > WhatsAppValidationSpec.ANIMATED_SAFETY_MAX_BYTES) {
                    error("Animated .tgs WebP exceeded 490 KB WhatsApp safety limit ($finalSize bytes).")
                } else {
                    error("FFmpeg failed to encode .tgs frames to valid animated WebP: $lastFailureLog")
                }
            }.onFailure { if (it is CancellationException) throw it }
        }

    internal fun decompressTgs(tgsFile: File): String =
        GZIPInputStream(tgsFile.inputStream().buffered()).bufferedReader(Charsets.UTF_8).use {
            it.readText()
        }

    internal fun computeTotalRenderFrames(
        durationMs: Float,
        fps: Int,
        maxDurationSeconds: Double
    ): Int {
        val safeDurationMs = durationMs.takeIf { it > 0f } ?: 3000f
        val effectiveDurationSec = min(safeDurationMs / 1000f, maxDurationSeconds.toFloat())
        val minFrames = if (effectiveDurationSec < MIN_EFFECTIVE_DURATION_SECONDS) {
            max(WhatsAppValidationSpec.ANIMATED_MIN_FRAMES, (MIN_EFFECTIVE_DURATION_SECONDS * fps).roundToInt())
        } else {
            WhatsAppValidationSpec.ANIMATED_MIN_FRAMES
        }
        return max(minFrames, (effectiveDurationSec * fps).roundToInt())
    }

    private fun isSingleFrameCollapseIssue(validationIssue: String): Boolean =
        validationIssue.contains("missing VP8X/ANIM", ignoreCase = true) ||
            validationIssue.startsWith("frameCount=", ignoreCase = true)

    private fun rescueWithTwoFrameAnimatedWebp(
        frameZeroFile: File,
        outputFile: File
    ): Boolean {
        if (!frameZeroFile.exists() || frameZeroFile.length() == 0L) return false
        if (outputFile.exists()) outputFile.delete()

        val decodedBitmap = AnimatedWebpTwoFrameHelper.decodeBitmap(frameZeroFile)
        val encodeRes = if (decodedBitmap != null) {
            try {
                AnimatedWebpTwoFrameHelper.encodeBitmapAsTwoFrameAnimatedWebp(
                    sourceBitmap = decodedBitmap,
                    outputFile = outputFile,
                    tempRootDir = tempRootDir,
                    ffmpegRunner = ffmpegRunner
                )
            } finally {
                decodedBitmap.recycle()
            }
        } else {
            FfmpegWebpCodec.executeWithAnimFallback(ffmpegRunner) { codec ->
                AnimatedWebpTwoFrameHelper.buildTwoFrameArgs(frameZeroFile.absolutePath, outputFile, codec)
            }
        }
        if (!encodeRes.isSuccess) return false
        return WhatsAppValidationSpec.validateAnimatedSticker(outputFile) == null
    }

    private fun renderFrames(
        composition: LottieComposition,
        framesDir: File,
        fps: Int,
        maxDurationSeconds: Double
    ) {
        val totalFrames = computeTotalRenderFrames(
            durationMs = composition.duration,
            fps = fps,
            maxDurationSeconds = maxDurationSeconds
        )

        val compBounds = composition.bounds
        val compWidth = compBounds.width().coerceAtLeast(1)
        val compHeight = compBounds.height().coerceAtLeast(1)

        val target = WhatsAppValidationSpec.STICKER_DIMENSION
        val scale = min(target.toFloat() / compWidth, target.toFloat() / compHeight)
        val dx = (target - compWidth * scale) / 2f
        val dy = (target - compHeight * scale) / 2f

        val drawable = LottieDrawable().apply {
            this.composition = composition
            enableMergePathsForKitKatAndAbove(true)
            setBounds(0, 0, compWidth, compHeight)
        }

        val bitmap = Bitmap.createBitmap(target, target, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        try {
            for (frameIdx in 0 until totalFrames) {
                bitmap.eraseColor(Color.TRANSPARENT)
                val progress = if (totalFrames <= 1) 0f else frameIdx.toFloat() / (totalFrames - 1).toFloat()
                drawable.progress = progress

                canvas.save()
                canvas.translate(dx, dy)
                canvas.scale(scale, scale)
                drawable.draw(canvas)
                canvas.restore()

                val frameFile = File(framesDir, String.format(Locale.US, "frame_%04d.png", frameIdx))
                frameFile.outputStream().use { out ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
            }
        } finally {
            bitmap.recycle()
        }
    }

    internal fun buildFfmpegArgs(
        framesDir: File,
        outputFile: File,
        pass: CompressionPass,
        codec: String = FfmpegWebpCodec.PREFERRED_ANIM_CODEC
    ): Array<String> {
        val inputPattern = File(framesDir, "frame_%04d.png").absolutePath
        val filtergraph = "fps=${pass.fps},format=rgba"
        return arrayOf(
            "-y",
            "-framerate", BASE_RENDER_FPS.toString(),
            "-i", inputPattern,
            "-t", String.format(Locale.US, "%.1f", pass.maxDurationSeconds),
            "-vf", filtergraph,
            "-threads", "2",
            "-c:v", codec,
            "-lossless", "0",
            "-compression_level", pass.compressionLevel.toString(),
            "-q:v", pass.quality.toString(),
            "-r", pass.fps.toString(),
            "-loop", "0",
            "-an",
            "-fps_mode", "cfr",
            outputFile.absolutePath
        )
    }

    companion object {
        const val BASE_RENDER_FPS = 15
        const val MAX_DURATION_CAP_SECONDS = 9.5
        const val MIN_EFFECTIVE_DURATION_SECONDS = 0.5f

        val ADAPTIVE_LADDER = listOf(
            CompressionPass(fps = 15, quality = 70, maxDurationSeconds = 9.5, compressionLevel = 1),
            CompressionPass(fps = 15, quality = 45, maxDurationSeconds = 9.5, compressionLevel = 2),
            CompressionPass(fps = 12, quality = 30, maxDurationSeconds = 8.5, compressionLevel = 2),
            CompressionPass(fps = 10, quality = 20, maxDurationSeconds = 6.5, compressionLevel = 3),
            CompressionPass(fps = 8, quality = 15, maxDurationSeconds = 5.0, compressionLevel = 3)
        )
    }
}
