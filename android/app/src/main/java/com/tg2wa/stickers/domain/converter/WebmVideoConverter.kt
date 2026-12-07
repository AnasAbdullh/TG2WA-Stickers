package com.tg2wa.stickers.domain.converter

import com.tg2wa.stickers.util.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.UUID

data class CompressionPass(
    val fps: Int,
    val quality: Int,
    val maxDurationSeconds: Double,
    val compressionLevel: Int,
    val renderScale: Int = WhatsAppValidationSpec.STICKER_DIMENSION
)

class WebmVideoConverter(
    private val ffmpegRunner: FfmpegRunner = FFmpegKitRunner(),
    private val tempRootDir: File? = null
) : StickerConverter {

    override suspend fun convert(inputFile: File, outputFile: File): Result<File> =
        convert(inputFile, outputFile, forceVp9Decoder = true)

    suspend fun convert(
        inputFile: File,
        outputFile: File,
        forceVp9Decoder: Boolean,
        allowPassthrough: Boolean = true
    ): Result<File> =
        withContext(Dispatchers.Default) {
            runCatching {
                if (!inputFile.exists() || inputFile.length() == 0L) {
                    error("Input animated/video file missing: ${inputFile.name}")
                }
                outputFile.parentFile?.mkdirs()

                if (allowPassthrough && WhatsAppValidationSpec.isValidAnimatedSticker(inputFile)) {
                    inputFile.copyTo(outputFile, overwrite = true)
                    return@runCatching outputFile
                }

                var lastFailureLog = ""
                var sawMissingAnimationOrDecodeError = false
                var sawOversizeMultiFrame = false

                for (pass in ADAPTIVE_LADDER) {
                    currentCoroutineContext().ensureActive()
                    if (outputFile.exists()) outputFile.delete()

                    val execResult = FfmpegWebpCodec.executeWithAnimFallback(ffmpegRunner) { codec ->
                        buildFfmpegArgs(
                            inputFile = inputFile,
                            outputFile = outputFile,
                            pass = pass,
                            codec = codec,
                            forceVp9Decoder = forceVp9Decoder
                        )
                    }
                    if (!execResult.isSuccess) {
                        currentCoroutineContext().ensureActive()
                        sawMissingAnimationOrDecodeError = true
                        val tail = tailLines(execResult.outputLog)
                        AppLog.w(
                            "TG2WA_WA",
                            "WebmVideoConverter pass(fps=${pass.fps},q=${pass.quality},scale=${pass.renderScale}) " +
                                "FFmpeg failed for ${inputFile.name}: rc=${execResult.returnCode} output=$tail"
                        )
                        lastFailureLog = "rc=${execResult.returnCode}: $tail"
                        // Decode/execution failure won't succeed at lower FPS or quality; jump straight to rescue fallback.
                        break
                    }

                    val info = WebpInspector.inspectWebp(outputFile)
                    if (info == null || !info.isAnimated || !info.hasAnimChunk ||
                        info.frameCount < WhatsAppValidationSpec.ANIMATED_MIN_FRAMES
                    ) {
                        sawMissingAnimationOrDecodeError = true
                        AppLog.w(
                            "TG2WA_WA",
                            "WebmVideoConverter pass(fps=${pass.fps},q=${pass.quality},scale=${pass.renderScale}) " +
                                "produced non-animated/single-frame output for ${inputFile.name} (info=$info)"
                        )
                        lastFailureLog = "missing VP8X/ANIM animation chunks"
                        continue
                    }

                    val validationIssue = WhatsAppValidationSpec.validateAnimatedSticker(outputFile)
                    if (validationIssue == null) {
                        return@runCatching outputFile
                    }
                    if (outputFile.length() > WhatsAppValidationSpec.ANIMATED_SAFETY_MAX_BYTES) {
                        sawOversizeMultiFrame = true
                    }
                    AppLog.w(
                        "TG2WA_WA",
                        "WebmVideoConverter pass(fps=${pass.fps},q=${pass.quality},scale=${pass.renderScale}) " +
                            "rejected ${inputFile.name}: $validationIssue"
                    )
                    lastFailureLog = validationIssue
                }

                // Run dedicated single-frame rescue once if standard passes failed due to decode
                // error or missing VP8X/ANIM chunks (and not purely oversized multi-frame output).
                if (sawMissingAnimationOrDecodeError && !sawOversizeMultiFrame) {
                    currentCoroutineContext().ensureActive()
                    outputFile.delete()
                    val rescueResult = rescueSingleFrameWebm(inputFile, outputFile)
                    if (rescueResult.isSuccess) {
                        val validationIssue = WhatsAppValidationSpec.validateAnimatedSticker(outputFile)
                        if (validationIssue == null) {
                            AppLog.d("TG2WA_WA", "Single-frame rescue succeeded for ${inputFile.name}")
                            return@runCatching outputFile
                        }
                        AppLog.w(
                            "TG2WA_WA",
                            "Single-frame rescue validation failed for ${inputFile.name}: $validationIssue"
                        )
                        lastFailureLog = "rescue failed validation: $validationIssue"
                    } else {
                        val msg = rescueResult.exceptionOrNull()?.message ?: lastFailureLog
                        AppLog.w("TG2WA_WA", "Single-frame rescue error for ${inputFile.name}: $msg")
                        lastFailureLog = msg
                    }
                }

                val finalSize = if (outputFile.exists()) outputFile.length() else 0L
                outputFile.delete()
                if (finalSize > WhatsAppValidationSpec.ANIMATED_SAFETY_MAX_BYTES) {
                    error("Animated WebP exceeded 490 KB WhatsApp safety limit ($finalSize bytes) after all passes.")
                } else {
                    error("FFmpeg failed to convert .webm sticker to valid animated WebP: $lastFailureLog")
                }
            }.onFailure { if (it is CancellationException) throw it }
        }

    private fun rescueSingleFrameWebm(inputFile: File, outputFile: File): Result<File> = runCatching {
        val tempBase = tempRootDir?.apply { mkdirs() }
            ?: outputFile.parentFile
            ?: error("No temp directory available for single-frame rescue")
        val extractPng = File(tempBase, "webm_extract_${UUID.randomUUID()}.png")
        try {
            // 1) Try extracting 1 frame letting FFmpeg auto-select the decoder (handles malformed/0x0 headers)
            val autoRes = ffmpegRunner.execute(
                buildExtractSingleFrameArgs(inputFile, extractPng, forceVp9Decoder = false)
            )
            var extractedOk = autoRes.isSuccess && extractPng.exists() && extractPng.length() > 0L
            if (!extractedOk) {
                AppLog.w(
                    "TG2WA_WA",
                    "Rescue auto-decoder extract failed for ${inputFile.name}: " +
                        "rc=${autoRes.returnCode} output=${tailLines(autoRes.outputLog)}"
                )
                extractPng.delete()

                // 2) Retry explicitly with libvpx-vp9 decoder
                val vp9Res = ffmpegRunner.execute(
                    buildExtractSingleFrameArgs(inputFile, extractPng, forceVp9Decoder = true)
                )
                extractedOk = vp9Res.isSuccess && extractPng.exists() && extractPng.length() > 0L
                if (!extractedOk) {
                    AppLog.w(
                        "TG2WA_WA",
                        "Rescue libvpx-vp9 extract failed for ${inputFile.name}: " +
                            "rc=${vp9Res.returnCode} output=${tailLines(vp9Res.outputLog)}"
                    )
                }
            }

            // 3) Load extracted PNG, or fall back to BitmapFactory on inputFile (e.g. WebP/PNG disguised as .webm)
            val bitmapFromExtract = if (extractedOk) AnimatedWebpTwoFrameHelper.decodeBitmap(extractPng) else null
            val decodedBitmap = bitmapFromExtract ?: AnimatedWebpTwoFrameHelper.decodeBitmap(inputFile)

            val encodeRes = if (decodedBitmap != null) {
                try {
                    AnimatedWebpTwoFrameHelper.encodeBitmapAsTwoFrameAnimatedWebp(
                        sourceBitmap = decodedBitmap,
                        outputFile = outputFile,
                        tempRootDir = tempBase,
                        ffmpegRunner = ffmpegRunner
                    )
                } finally {
                    decodedBitmap.recycle()
                }
            } else if (extractedOk) {
                // Fallback for JVM unit-test stubs where extracted PNG contains stub bytes
                FfmpegWebpCodec.executeWithAnimFallback(ffmpegRunner) { codec ->
                    AnimatedWebpTwoFrameHelper.buildTwoFrameArgs(extractPng.absolutePath, outputFile, codec)
                }
            } else {
                error("All frame extraction and BitmapFactory decode attempts failed for ${inputFile.name}")
            }

            if (!encodeRes.isSuccess) {
                val tail = tailLines(encodeRes.outputLog)
                AppLog.w(
                    "TG2WA_WA",
                    "Rescue 2-frame encode failed for ${inputFile.name}: rc=${encodeRes.returnCode} output=$tail"
                )
                error("2-frame rescue encode failed (rc=${encodeRes.returnCode}): $tail")
            }
            outputFile
        } finally {
            extractPng.delete()
        }
    }

    internal fun buildExtractSingleFrameArgs(
        inputFile: File,
        outputPng: File,
        forceVp9Decoder: Boolean = false
    ): Array<String> {
        val args = mutableListOf("-y")
        if (forceVp9Decoder) {
            args += listOf("-c:v", "libvpx-vp9")
        }
        args += listOf(
            "-i", inputFile.absolutePath,
            "-frames:v", "1",
            "-vf",
            "scale=512:512:force_original_aspect_ratio=decrease,pad=512:512:(ow-iw)/2:(oh-ih)/2:color=0x00000000,format=rgba",
            outputPng.absolutePath
        )
        return args.toTypedArray()
    }

    internal fun buildFfmpegArgs(
        inputFile: File,
        outputFile: File,
        pass: CompressionPass,
        codec: String = FfmpegWebpCodec.PREFERRED_ANIM_CODEC,
        forceVp9Decoder: Boolean = true
    ): Array<String> {
        val s = pass.renderScale
        val filtergraph =
            "fps=${pass.fps},format=rgba,scale=$s:$s:force_original_aspect_ratio=decrease," +
                "pad=512:512:(ow-iw)/2:(oh-ih)/2:color=0x00000000"

        // For VP9 .webm stickers, -c:v libvpx-vp9 before -i enables VP9 alpha decoding;
        // for local MP4/GIF/WebP files, let FFmpeg auto-select the input decoder.
        val args = mutableListOf("-y")
        if (forceVp9Decoder) {
            args += listOf("-c:v", "libvpx-vp9")
        }
        args += listOf(
            "-i", inputFile.absolutePath,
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
        return args.toTypedArray()
    }

    companion object {
        private fun tailLines(outputLog: String, maxLines: Int = 5): String =
            outputLog.lineSequence()
                .map { it.trimEnd() }
                .filter { it.isNotBlank() }
                .toList()
                .takeLast(maxLines)
                .joinToString(" | ")

        val ADAPTIVE_LADDER = listOf(
            CompressionPass(fps = 15, quality = 70, maxDurationSeconds = 9.5, compressionLevel = 1, renderScale = 512),
            CompressionPass(fps = 15, quality = 45, maxDurationSeconds = 9.5, compressionLevel = 2, renderScale = 512),
            CompressionPass(fps = 12, quality = 30, maxDurationSeconds = 8.5, compressionLevel = 2, renderScale = 512),
            CompressionPass(fps = 10, quality = 20, maxDurationSeconds = 6.5, compressionLevel = 3, renderScale = 512),
            CompressionPass(fps = 8, quality = 10, maxDurationSeconds = 5.0, compressionLevel = 3, renderScale = 384)
        )
    }
}
