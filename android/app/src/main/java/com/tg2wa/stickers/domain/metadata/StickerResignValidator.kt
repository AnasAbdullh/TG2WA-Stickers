package com.tg2wa.stickers.domain.metadata

import com.tg2wa.stickers.domain.converter.CompressionPass
import com.tg2wa.stickers.domain.converter.FFmpegKitRunner
import com.tg2wa.stickers.domain.converter.FfmpegRunner
import com.tg2wa.stickers.domain.converter.FfmpegWebpCodec
import com.tg2wa.stickers.domain.converter.StaticWebpConverter
import com.tg2wa.stickers.domain.converter.WebmVideoConverter
import com.tg2wa.stickers.domain.converter.WhatsAppValidationSpec
import com.tg2wa.stickers.domain.export.AnimatedWebpFrameDecoder
import com.tg2wa.stickers.domain.export.StickerOutlineConfig
import com.tg2wa.stickers.domain.export.StickerOutlineProcessor
import com.tg2wa.stickers.domain.splitter.PackSplitResult
import com.tg2wa.stickers.domain.splitter.PackSplitter
import com.tg2wa.stickers.domain.splitter.SplitCandidate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.UUID

enum class ResignDestinationMode {
    NEW_PACK,
    EXISTING_PACK
}

data class ExistingPackSummary(
    val identifier: String,
    val name: String,
    val animatedStickerPack: Boolean,
    val totalStickerCount: Int,
    val selectedStickerCount: Int
)

enum class ResignInvalidReason {
    EMPTY_SELECTION,
    MIXED_TYPES,
    TOO_FEW_FOR_NEW_PACK,
    TYPE_MISMATCH_EXISTING_PACK,
    EXISTING_PACK_CAPACITY_EXCEEDED
}

sealed interface ResignValidationResult {
    data object Valid : ResignValidationResult
    data class Invalid(val reason: ResignInvalidReason) : ResignValidationResult
}

object StickerResignValidator {
    const val MIN_NEW_PACK_STICKERS = PackSplitter.MIN_PACK_SIZE
    const val MAX_PACK_STICKERS = PackSplitter.MAX_PACK_SIZE

    fun validateSelection(
        selectedIsAnimatedFlags: List<Boolean>,
        mode: ResignDestinationMode,
        targetPack: ExistingPackSummary? = null,
        allowUnderMinWithPadding: Boolean = false
    ): ResignValidationResult {
        if (selectedIsAnimatedFlags.isEmpty()) {
            return ResignValidationResult.Invalid(ResignInvalidReason.EMPTY_SELECTION)
        }
        val hasAnim = selectedIsAnimatedFlags.any { it }
        val hasStatic = selectedIsAnimatedFlags.any { !it }
        if (hasAnim && hasStatic) {
            return ResignValidationResult.Invalid(ResignInvalidReason.MIXED_TYPES)
        }
        val isAnimatedSelection = hasAnim

        return when (mode) {
            ResignDestinationMode.NEW_PACK -> {
                if (!allowUnderMinWithPadding && selectedIsAnimatedFlags.size < MIN_NEW_PACK_STICKERS) {
                    ResignValidationResult.Invalid(ResignInvalidReason.TOO_FEW_FOR_NEW_PACK)
                } else {
                    ResignValidationResult.Valid
                }
            }
            ResignDestinationMode.EXISTING_PACK -> {
                val dest = targetPack
                    ?: return ResignValidationResult.Invalid(ResignInvalidReason.TYPE_MISMATCH_EXISTING_PACK)
                if (dest.animatedStickerPack != isAnimatedSelection) {
                    return ResignValidationResult.Invalid(ResignInvalidReason.TYPE_MISMATCH_EXISTING_PACK)
                }
                val newTotal = dest.totalStickerCount + selectedIsAnimatedFlags.size
                if (newTotal > MAX_PACK_STICKERS || newTotal < MIN_NEW_PACK_STICKERS) {
                    ResignValidationResult.Invalid(ResignInvalidReason.EXISTING_PACK_CAPACITY_EXCEEDED)
                } else {
                    ResignValidationResult.Valid
                }
            }
        }
    }

    fun <T> splitForNewPacks(
        baseIdentifier: String,
        packTitle: String,
        items: List<SplitCandidate<T>>
    ): PackSplitResult<T> = PackSplitter.split(
        tgName = baseIdentifier,
        tgTitle = packTitle,
        items = items,
        promoteMinorStaticToAnimated = false
    )
}

/**
 * Applies [WebpMetadataEditor.writeMetadata] and validates the resulting file against
 * [WhatsAppValidationSpec]. If injecting EXIF pushes a borderline sticker over the 100 KB / 500 KB
 * WhatsApp cap or if dimensions are not 512x512, falls back to re-compressing below safety margins
 * (~98 KB static / ~490 KB animated) and re-applies EXIF.
 */
class StickerResignProcessor(
    private val staticWebpConverter: StaticWebpConverter,
    private val webmVideoConverter: WebmVideoConverter,
    private val ffmpegRunner: FfmpegRunner = FFmpegKitRunner(),
    private val tempRootDir: File
) {

    suspend fun writeMetadataWithGuard(
        sourceFile: File,
        outputFile: File,
        meta: StickerMetadata,
        isAnimated: Boolean,
        androidLink: String = "",
        iosLink: String = "",
        outlineConfig: StickerOutlineConfig = StickerOutlineConfig()
    ): Result<File> = withContext(Dispatchers.Default) {
        runCatching {
            if (!sourceFile.exists() || sourceFile.length() == 0L) {
                error("Source sticker missing: ${sourceFile.name}")
            }
            outputFile.parentFile?.mkdirs()

            var workingSource = sourceFile
            var outlineTempDir: File? = null
            if (!isAnimated && outlineConfig.isEnabled) {
                val tmpDir = File(tempRootDir, "outline_${UUID.randomUUID()}").apply { mkdirs() }
                outlineTempDir = tmpDir
                workingSource = StickerOutlineProcessor.applyOutlineToStaticFile(
                    sourceFile = sourceFile,
                    outputPngFile = File(tmpDir, "outlined.png"),
                    outputWebpFile = File(tmpDir, "outlined.webp"),
                    config = outlineConfig,
                    staticWebpConverter = staticWebpConverter
                ).getOrThrow()
            }

            try {
                val rawBytes = workingSource.readBytes()
                require(WebpMetadataEditor.isWebp(rawBytes)) { "Not a valid RIFF/WEBP file: ${workingSource.name}" }

                val signedBytes = WebpMetadataEditor.writeMetadata(
                    bytes = rawBytes,
                    meta = meta,
                    androidLink = androidLink,
                    iosLink = iosLink
                )
                outputFile.writeBytes(signedBytes)

                val issue = validatePostExif(outputFile, isAnimated)
                if (issue == null) {
                    return@runCatching outputFile
                }

                // Borderline size or non-512x512 dimensions: re-compress under safety cap then re-sign.
                val workDir = File(tempRootDir, "resign_fb_${UUID.randomUUID()}").apply { mkdirs() }
                try {
                    val recompressedFile = File(workDir, "recompressed.webp")
                    val recompressedOk = if (isAnimated) {
                        recompressAnimatedWebp(workingSource, recompressedFile)
                    } else {
                        staticWebpConverter.convert(
                            inputFile = workingSource,
                            outputFile = recompressedFile,
                            maxOutputBytes = WhatsAppValidationSpec.STATIC_SAFETY_MAX_BYTES,
                            allowPassthrough = false
                        ).isSuccess
                    }

                    if (!recompressedOk || !recompressedFile.exists() || recompressedFile.length() == 0L) {
                        outputFile.delete()
                        error("Post-EXIF fallback re-compression failed ($issue)")
                    }

                    val reSigned = WebpMetadataEditor.writeMetadata(
                        bytes = recompressedFile.readBytes(),
                        meta = meta,
                        androidLink = androidLink,
                        iosLink = iosLink
                    )
                    outputFile.writeBytes(reSigned)

                    val finalIssue = validatePostExif(outputFile, isAnimated)
                    if (finalIssue != null) {
                        outputFile.delete()
                        error("Sticker still failed WhatsApp validation after EXIF guard: $finalIssue")
                    }
                    outputFile
                } finally {
                    workDir.deleteRecursively()
                }
            } finally {
                outlineTempDir?.deleteRecursively()
            }
        }
    }

    private fun validatePostExif(file: File, isAnimated: Boolean): String? =
        if (isAnimated) {
            WhatsAppValidationSpec.validateAnimatedStickerPostExif(file)
        } else {
            WhatsAppValidationSpec.validateStaticStickerPostExif(file)
        }

    private suspend fun recompressAnimatedWebp(sourceFile: File, outputFile: File): Boolean {
        val framesDir = File(tempRootDir, "anim_fb_${UUID.randomUUID()}").apply { mkdirs() }
        return try {
            val frames = AnimatedWebpFrameDecoder.extractFramesToDirectory(
                webpFile = sourceFile,
                framesDir = framesDir,
                targetSize = WhatsAppValidationSpec.STICKER_DIMENSION,
                backgroundColor = null
            )
            if (frames.isNotEmpty()) {
                val concatFile = AnimatedWebpFrameDecoder.writeFfconcatFile(frames, File(framesDir, "frames.txt"))
                for (pass in ANIMATED_FALLBACK_LADDER) {
                    outputFile.delete()
                    val res = FfmpegWebpCodec.executeWithAnimFallback(ffmpegRunner) { codec ->
                        buildAnimatedConcatArgs(concatFile, outputFile, pass, codec)
                    }
                    if (res.isSuccess && WhatsAppValidationSpec.isValidAnimatedSticker(outputFile)) {
                        return true
                    }
                }
            }
            outputFile.delete()
            webmVideoConverter.convert(
                inputFile = sourceFile,
                outputFile = outputFile,
                forceVp9Decoder = false,
                allowPassthrough = false
            ).isSuccess && WhatsAppValidationSpec.isValidAnimatedSticker(outputFile)
        } finally {
            framesDir.deleteRecursively()
        }
    }

    companion object {
        private val ANIMATED_FALLBACK_LADDER = listOf(
            CompressionPass(fps = 15, quality = 60, maxDurationSeconds = 9.5, compressionLevel = 2, renderScale = 512),
            CompressionPass(fps = 12, quality = 40, maxDurationSeconds = 9.0, compressionLevel = 2, renderScale = 512),
            CompressionPass(fps = 10, quality = 25, maxDurationSeconds = 7.5, compressionLevel = 3, renderScale = 512),
            CompressionPass(fps = 8, quality = 15, maxDurationSeconds = 5.5, compressionLevel = 3, renderScale = 384)
        )

        private fun buildAnimatedConcatArgs(
            concatFile: File,
            outputFile: File,
            pass: CompressionPass,
            codec: String
        ): Array<String> {
            val s = pass.renderScale
            val vf = "fps=${pass.fps},format=rgba,scale=$s:$s:force_original_aspect_ratio=decrease," +
                "pad=512:512:(ow-iw)/2:(oh-ih)/2:color=0x00000000"
            return arrayOf(
                "-y",
                "-f", "concat",
                "-safe", "0",
                "-i", concatFile.absolutePath,
                "-t", String.format(Locale.US, "%.1f", pass.maxDurationSeconds),
                "-vf", vf,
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
    }
}
