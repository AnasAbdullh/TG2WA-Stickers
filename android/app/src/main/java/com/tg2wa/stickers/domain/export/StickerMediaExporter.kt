package com.tg2wa.stickers.domain.export

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import com.airbnb.lottie.LottieCompositionFactory
import com.airbnb.lottie.LottieDrawable
import com.tg2wa.stickers.domain.converter.FFmpegKitRunner
import com.tg2wa.stickers.domain.converter.FfmpegExecutionResult
import com.tg2wa.stickers.domain.converter.FfmpegRunner
import com.tg2wa.stickers.domain.converter.LocalMediaClassifier
import com.tg2wa.stickers.domain.converter.LocalMediaKind
import com.tg2wa.stickers.domain.converter.WhatsAppValidationSpec
import com.tg2wa.stickers.domain.metadata.WebpMetadataEditor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.zip.GZIPInputStream
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class MediaExportFormat(
    val extension: String,
    val mimeType: String,
    val isAnimatedOnly: Boolean
) {
    PNG(extension = "png", mimeType = "image/png", isAnimatedOnly = false),
    GIF(extension = "gif", mimeType = "image/gif", isAnimatedOnly = true),
    MP4(extension = "mp4", mimeType = "video/mp4", isAnimatedOnly = true);

    val galleryRelativeDir: String
        get() = when (this) {
            PNG, GIF -> "${Environment.DIRECTORY_PICTURES}/$GALLERY_ALBUM_NAME"
            MP4 -> "${Environment.DIRECTORY_MOVIES}/$GALLERY_ALBUM_NAME"
        }

    companion object {
        const val GALLERY_ALBUM_NAME = "TG2WA Stickers"
    }
}

data class ExportableStickerSource(
    val displayName: String,
    val file: File,
    val isAnimated: Boolean
)

data class MediaExportBatchResult(
    val savedCount: Int,
    val skippedCount: Int,
    val savedUris: List<Uri>,
    val destinationFolder: String
)

interface MediaStoreWriter {
    fun saveFileToGallery(
        context: Context,
        sourceFile: File,
        displayName: String,
        format: MediaExportFormat
    ): Uri?
}

object DefaultMediaStoreWriter : MediaStoreWriter {
    override fun saveFileToGallery(
        context: Context,
        sourceFile: File,
        displayName: String,
        format: MediaExportFormat
    ): Uri? {
        if (!sourceFile.exists() || sourceFile.length() == 0L) return null
        val safeBase = sanitizeBaseName(displayName)
        val fileName = "$safeBase.${format.extension}"

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            saveViaScopedMediaStore(context, sourceFile, fileName, format)
        } else {
            saveViaLegacyPublicDir(context, sourceFile, fileName, format)
        }
    }

    private fun saveViaScopedMediaStore(
        context: Context,
        sourceFile: File,
        fileName: String,
        format: MediaExportFormat
    ): Uri? {
        val resolver = context.contentResolver
        val collection = when (format) {
            MediaExportFormat.PNG, MediaExportFormat.GIF ->
                MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            MediaExportFormat.MP4 ->
                MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
            put(MediaStore.MediaColumns.MIME_TYPE, format.mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, format.galleryRelativeDir)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: return null
        return try {
            resolver.openOutputStream(uri)?.use { out ->
                sourceFile.inputStream().use { input -> input.copyTo(out) }
            } ?: error("Failed to open MediaStore output stream")

            val doneValues = ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }
            resolver.update(uri, doneValues, null, null)
            uri
        } catch (t: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw t
        }
    }

    @Suppress("DEPRECATION")
    private fun saveViaLegacyPublicDir(
        context: Context,
        sourceFile: File,
        fileName: String,
        format: MediaExportFormat
    ): Uri? {
        if (!hasLegacyWritePermission(context)) {
            throw SecurityException("WRITE_EXTERNAL_STORAGE permission required on Android 8-9")
        }
        val rootType = when (format) {
            MediaExportFormat.PNG, MediaExportFormat.GIF -> Environment.DIRECTORY_PICTURES
            MediaExportFormat.MP4 -> Environment.DIRECTORY_MOVIES
        }
        val publicDir = File(
            Environment.getExternalStoragePublicDirectory(rootType),
            MediaExportFormat.GALLERY_ALBUM_NAME
        ).apply { mkdirs() }
        var dest = File(publicDir, fileName)
        if (dest.exists()) {
            dest = File(publicDir, "${dest.nameWithoutExtension}_${System.currentTimeMillis()}.${format.extension}")
        }
        sourceFile.copyTo(dest, overwrite = true)
        MediaScannerConnection.scanFile(
            context,
            arrayOf(dest.absolutePath),
            arrayOf(format.mimeType),
            null
        )
        return Uri.fromFile(dest)
    }

    internal fun hasLegacyWritePermission(
        context: Context,
        sdkInt: Int = Build.VERSION.SDK_INT
    ): Boolean {
        if (sdkInt >= Build.VERSION_CODES.Q) return true
        return ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.WRITE_EXTERNAL_STORAGE
        ) == PackageManager.PERMISSION_GRANTED
    }

    internal fun sanitizeBaseName(raw: String): String {
        val cleaned = raw.trim()
            .replace(Regex("""[\\/:*?"<>|]+"""), "_")
            .replace(Regex("""\s+"""), "_")
            .trim('_')
        return cleaned.ifEmpty { "sticker_${System.currentTimeMillis()}" }.take(64)
    }
}

class StickerMediaExporter(
    private val context: Context,
    private val ffmpegRunner: FfmpegRunner = FFmpegKitRunner(),
    private val tempRootDir: File = File(context.cacheDir, "media_export_tmp").apply { mkdirs() },
    private val mediaStoreWriter: MediaStoreWriter = DefaultMediaStoreWriter
) {

    suspend fun exportBatch(
        sources: List<ExportableStickerSource>,
        format: MediaExportFormat,
        outlineConfig: StickerOutlineConfig = StickerOutlineConfig(),
        onProgress: suspend (completed: Int, total: Int) -> Unit = { _, _ -> }
    ): Result<MediaExportBatchResult> = withContext(Dispatchers.IO) {
        runCatching {
            require(sources.isNotEmpty()) { "No stickers selected for export." }
            val workDir = File(tempRootDir, "batch_${UUID.randomUUID()}").apply { mkdirs() }
            try {
                val savedUris = mutableListOf<Uri>()
                val usedDisplayNames = HashSet<String>()
                var skipped = 0
                val total = sources.size
                sources.forEachIndexed { index, source ->
                    coroutineContext.ensureActive()
                    val tempOut = File(workDir, "out_$index.${format.extension}")
                    val rendered = exportSingleToFile(source.file, format, tempOut, outlineConfig)
                    if (rendered.isSuccess && tempOut.exists() && tempOut.length() > 0L) {
                        val exportName = resolveUniqueDisplayName(
                            rawDisplayName = source.displayName,
                            fallbackIndex = index + 1,
                            usedNames = usedDisplayNames
                        )
                        val savedUri = try {
                            mediaStoreWriter.saveFileToGallery(
                                context = context,
                                sourceFile = tempOut,
                                displayName = exportName,
                                format = format
                            )
                        } catch (se: SecurityException) {
                            throw se
                        } catch (_: Throwable) {
                            null
                        }
                        if (savedUri != null) {
                            savedUris += savedUri
                        } else {
                            skipped++
                        }
                    } else {
                        skipped++
                    }
                    tempOut.delete()
                    onProgress(index + 1, total)
                }

                if (savedUris.isEmpty()) {
                    error("Failed to export any stickers as ${format.name}.")
                }

                MediaExportBatchResult(
                    savedCount = savedUris.size,
                    skippedCount = skipped,
                    savedUris = savedUris,
                    destinationFolder = format.galleryRelativeDir
                )
            } finally {
                workDir.deleteRecursively()
            }
        }
    }

    suspend fun exportSingleToFile(
        sourceFile: File,
        format: MediaExportFormat,
        outputFile: File,
        outlineConfig: StickerOutlineConfig = StickerOutlineConfig()
    ): Result<File> = withContext(Dispatchers.Default) {
        runCatching {
            if (!sourceFile.exists() || !sourceFile.isFile || sourceFile.length() == 0L) {
                error("Sticker file missing: ${sourceFile.name}")
            }
            outputFile.parentFile?.mkdirs()

            when (format) {
                MediaExportFormat.PNG -> exportLosslessPng(sourceFile, outputFile, outlineConfig)
                MediaExportFormat.GIF -> exportAnimatedMedia(sourceFile, MediaExportFormat.GIF, outputFile)
                MediaExportFormat.MP4 -> exportAnimatedMedia(sourceFile, MediaExportFormat.MP4, outputFile)
            }
            outputFile
        }
    }

    private fun exportLosslessPng(
        sourceFile: File,
        outputFile: File,
        outlineConfig: StickerOutlineConfig = StickerOutlineConfig()
    ) {
        val kind = classifySource(sourceFile)
        val decoded: Bitmap = when (kind) {
            SourceKind.TGS -> renderTgsFirstFrame(sourceFile)
            SourceKind.WEBM -> extractWebmFirstFrame(sourceFile)
            SourceKind.WEBP -> AnimatedWebpFrameDecoder.decodeFirstFrame(sourceFile)
                ?: decodeImageBitmap(sourceFile)
            SourceKind.IMAGE -> decodeImageBitmap(sourceFile)
        } ?: error("Failed to decode sticker for PNG export: ${sourceFile.name}")

        val rendered = try {
            StickerOutlineProcessor.applyStickerOutline(
                source = decoded,
                strokeWidthPx = outlineConfig.preset.strokeWidthPx,
                strokeColor = outlineConfig.color.argb,
                targetSize = WhatsAppValidationSpec.STICKER_DIMENSION
            )
        } finally {
            decoded.recycle()
        }
        try {
            outputFile.outputStream().use { out ->
                if (!rendered.compress(Bitmap.CompressFormat.PNG, 100, out)) {
                    error("Bitmap PNG compression failed")
                }
            }
        } finally {
            rendered.recycle()
        }
    }

    private fun exportAnimatedMedia(
        sourceFile: File,
        format: MediaExportFormat,
        outputFile: File
    ) {
        val kind = classifySource(sourceFile)
        if (kind == SourceKind.WEBM) {
            val res = runFfmpegForDirectVideo(sourceFile, format, outputFile)
            if (!res.isSuccess || !outputFile.exists() || outputFile.length() == 0L) {
                outputFile.delete()
                error("FFmpeg ${format.name} export failed for ${sourceFile.name}: ${res.outputLog.takeLast(300)}")
            }
            return
        }

        val jobDir = File(tempRootDir, "frames_${UUID.randomUUID()}").apply { mkdirs() }
        try {
            val bgColor = if (format == MediaExportFormat.MP4) Color.WHITE else null
            val frames: List<DecodedWebpFrame> = when (kind) {
                SourceKind.TGS -> renderTgsFrames(sourceFile, jobDir, bgColor)
                SourceKind.WEBP, SourceKind.IMAGE -> AnimatedWebpFrameDecoder.extractFramesToDirectory(
                    webpFile = sourceFile,
                    framesDir = jobDir,
                    targetSize = WhatsAppValidationSpec.STICKER_DIMENSION,
                    backgroundColor = bgColor
                )
                SourceKind.WEBM -> emptyList()
            }

            if (frames.isEmpty()) {
                error("No frames decoded for ${sourceFile.name}")
            }

            val concatFile = AnimatedWebpFrameDecoder.writeFfconcatFile(
                frames = frames,
                concatFile = File(jobDir, "frames.txt")
            )
            val res = runFfmpegForConcatFrames(concatFile, format, outputFile)
            if (!res.isSuccess || !outputFile.exists() || outputFile.length() == 0L) {
                outputFile.delete()
                error("FFmpeg ${format.name} encode failed for ${sourceFile.name}: ${res.outputLog.takeLast(300)}")
            }
        } finally {
            jobDir.deleteRecursively()
        }
    }

    private fun runFfmpegForDirectVideo(
        inputFile: File,
        format: MediaExportFormat,
        outputFile: File
    ): FfmpegExecutionResult {
        return when (format) {
            MediaExportFormat.GIF -> {
                val resVp9 = ffmpegRunner.execute(buildWebmToGifArgs(inputFile, outputFile, forceVp9 = true))
                if (resVp9.isSuccess) resVp9
                else ffmpegRunner.execute(buildWebmToGifArgs(inputFile, outputFile, forceVp9 = false))
            }
            MediaExportFormat.MP4 -> {
                executeMp4WithEncoderFallback { encoder ->
                    buildWebmToMp4Args(inputFile, outputFile, encoder, forceVp9 = true)
                }.let { vp9Res ->
                    if (vp9Res.isSuccess) vp9Res
                    else executeMp4WithEncoderFallback { encoder ->
                        buildWebmToMp4Args(inputFile, outputFile, encoder, forceVp9 = false)
                    }
                }
            }
            MediaExportFormat.PNG -> error("PNG does not use animated FFmpeg export")
        }
    }

    private fun runFfmpegForConcatFrames(
        concatFile: File,
        format: MediaExportFormat,
        outputFile: File
    ): FfmpegExecutionResult {
        return when (format) {
            MediaExportFormat.GIF -> ffmpegRunner.execute(buildConcatToGifArgs(concatFile, outputFile))
            MediaExportFormat.MP4 -> executeMp4WithEncoderFallback { encoder ->
                buildConcatToMp4Args(concatFile, outputFile, encoder)
            }
            MediaExportFormat.PNG -> error("PNG does not use animated FFmpeg export")
        }
    }

    private fun executeMp4WithEncoderFallback(
        argsBuilder: (encoder: Mp4Encoder) -> Array<String>
    ): FfmpegExecutionResult {
        var lastResult = FfmpegExecutionResult(false, -1, "No MP4 encoder attempted")
        for (encoder in MP4_ENCODERS) {
            val res = ffmpegRunner.execute(argsBuilder(encoder))
            if (res.isSuccess) return res
            lastResult = res
        }
        return lastResult
    }

    private fun renderTgsFirstFrame(tgsFile: File): Bitmap? {
        val json = GZIPInputStream(tgsFile.inputStream().buffered()).bufferedReader(Charsets.UTF_8).use {
            it.readText()
        }
        val comp = LottieCompositionFactory.fromJsonStringSync(json, null).value ?: return null
        val dim = WhatsAppValidationSpec.STICKER_DIMENSION
        val compW = comp.bounds.width().coerceAtLeast(1)
        val compH = comp.bounds.height().coerceAtLeast(1)
        val scale = min(dim.toFloat() / compW, dim.toFloat() / compH)
        val dx = (dim - compW * scale) / 2f
        val dy = (dim - compH * scale) / 2f

        val drawable = LottieDrawable().apply {
            composition = comp
            setBounds(0, 0, compW, compH)
            progress = 0f
        }
        val bmp = Bitmap.createBitmap(dim, dim, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.TRANSPARENT)
        val canvas = Canvas(bmp)
        canvas.translate(dx, dy)
        canvas.scale(scale, scale)
        drawable.draw(canvas)
        return bmp
    }

    private fun renderTgsFrames(
        tgsFile: File,
        framesDir: File,
        backgroundColor: Int?
    ): List<DecodedWebpFrame> {
        val json = GZIPInputStream(tgsFile.inputStream().buffered()).bufferedReader(Charsets.UTF_8).use {
            it.readText()
        }
        val comp = LottieCompositionFactory.fromJsonStringSync(json, null).value ?: return emptyList()
        val durationMs = comp.duration.takeIf { it > 0f } ?: 3000f
        val fps = 24
        val frameDurationMs = (1000f / fps).roundToInt().coerceAtLeast(16)
        val totalFrames = max(2, ((durationMs / 1000f) * fps).roundToInt())

        val dim = WhatsAppValidationSpec.STICKER_DIMENSION
        val compW = comp.bounds.width().coerceAtLeast(1)
        val compH = comp.bounds.height().coerceAtLeast(1)
        val scale = min(dim.toFloat() / compW, dim.toFloat() / compH)
        val dx = (dim - compW * scale) / 2f
        val dy = (dim - compH * scale) / 2f

        val drawable = LottieDrawable().apply {
            composition = comp
            setBounds(0, 0, compW, compH)
        }
        val bmp = Bitmap.createBitmap(dim, dim, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val frames = mutableListOf<DecodedWebpFrame>()
        try {
            for (i in 0 until totalFrames) {
                bmp.eraseColor(backgroundColor ?: Color.TRANSPARENT)
                drawable.progress = if (totalFrames <= 1) 0f else i.toFloat() / totalFrames.toFloat()
                canvas.save()
                canvas.translate(dx, dy)
                canvas.scale(scale, scale)
                drawable.draw(canvas)
                canvas.restore()

                val f = File(framesDir, String.format(Locale.US, "frame_%04d.png", i))
                f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                frames += DecodedWebpFrame(f, frameDurationMs)
            }
        } finally {
            bmp.recycle()
        }
        return frames
    }

    private fun extractWebmFirstFrame(webmFile: File): Bitmap? {
        val tmpPng = File(tempRootDir, "webm_png_${UUID.randomUUID()}.png")
        return try {
            val res = ffmpegRunner.execute(
                arrayOf(
                    "-y", "-c:v", "libvpx-vp9", "-i", webmFile.absolutePath,
                    "-frames:v", "1",
                    "-vf", "scale=512:512:force_original_aspect_ratio=decrease,pad=512:512:(ow-iw)/2:(oh-ih)/2:color=0x00000000,format=rgba",
                    tmpPng.absolutePath
                )
            )
            if (res.isSuccess && tmpPng.exists() && tmpPng.length() > 0L) {
                BitmapFactory.decodeFile(tmpPng.absolutePath)
            } else {
                null
            }
        } finally {
            tmpPng.delete()
        }
    }

    private fun decodeImageBitmap(file: File): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val decoded = runCatching {
                val src = ImageDecoder.createSource(file)
                ImageDecoder.decodeBitmap(src) { decoder, _, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
            }.getOrNull()
            if (decoded != null) return decoded
        }
        return BitmapFactory.decodeFile(file.absolutePath)
    }

    private fun ensureArgb8888FullResolution(bmp: Bitmap): Bitmap =
        if (bmp.config == Bitmap.Config.ARGB_8888) bmp else bmp.copy(Bitmap.Config.ARGB_8888, false)

    private enum class SourceKind { WEBP, WEBM, TGS, IMAGE }

    private fun classifySource(file: File): SourceKind {
        val bytesHeader = ByteArray(12)
        val n = runCatching { file.inputStream().use { it.read(bytesHeader) } }.getOrDefault(0)
        if (n >= 2 && (bytesHeader[0].toInt() and 0xFF) == 0x1F && (bytesHeader[1].toInt() and 0xFF) == 0x8B) {
            return SourceKind.TGS
        }
        if (n >= 12 && WebpMetadataEditor.isWebp(bytesHeader)) {
            return SourceKind.WEBP
        }
        return when (LocalMediaClassifier.classify(file)) {
            LocalMediaKind.VIDEO_WEBM -> SourceKind.WEBM
            LocalMediaKind.ANIMATED_WEBP, LocalMediaKind.STATIC_IMAGE ->
                if (file.extension.equals("webp", ignoreCase = true)) SourceKind.WEBP else SourceKind.IMAGE
            else -> if (file.extension.equals("tgs", ignoreCase = true)) SourceKind.TGS else SourceKind.IMAGE
        }
    }

    enum class Mp4Encoder(val codecName: String) {
        OPENH264("libopenh264"),
        MEDIACODEC("h264_mediacodec"),
        MPEG4("mpeg4")
    }

    companion object {
        private val MP4_ENCODERS = listOf(Mp4Encoder.OPENH264, Mp4Encoder.MEDIACODEC, Mp4Encoder.MPEG4)

        internal fun buildConcatToGifArgs(concatFile: File, outputFile: File): Array<String> = arrayOf(
            "-y",
            "-f", "concat",
            "-safe", "0",
            "-i", concatFile.absolutePath,
            "-vf",
            "scale=512:512:force_original_aspect_ratio=decrease,pad=512:512:(ow-iw)/2:(oh-ih)/2:color=0x00000000,format=rgba," +
                "split[s0][s1];[s0]palettegen=reserve_transparent=1:stats_mode=diff[p];[s1][p]paletteuse=dither=bayer:bayer_scale=3:alpha_threshold=128",
            "-fps_mode", "vfr",
            "-loop", "0",
            outputFile.absolutePath
        )

        internal fun buildWebmToGifArgs(
            inputFile: File,
            outputFile: File,
            forceVp9: Boolean = true
        ): Array<String> {
            val args = mutableListOf("-y")
            if (forceVp9) args += listOf("-c:v", "libvpx-vp9")
            args += listOf(
                "-i", inputFile.absolutePath,
                "-vf",
                "fps=15,scale=512:512:force_original_aspect_ratio=decrease,pad=512:512:(ow-iw)/2:(oh-ih)/2:color=0x00000000,format=rgba," +
                    "split[s0][s1];[s0]palettegen=reserve_transparent=1:stats_mode=diff[p];[s1][p]paletteuse=dither=bayer:bayer_scale=3:alpha_threshold=128",
                "-loop", "0",
                "-an",
                outputFile.absolutePath
            )
            return args.toTypedArray()
        }

        internal fun buildConcatToMp4Args(
            concatFile: File,
            outputFile: File,
            encoder: Mp4Encoder = Mp4Encoder.OPENH264
        ): Array<String> {
            val filter = "fps=24,scale=512:512:force_original_aspect_ratio=decrease," +
                "pad=512:512:(ow-iw)/2:(oh-ih)/2:color=white,format=yuv420p"
            return buildList {
                addAll(listOf("-y", "-f", "concat", "-safe", "0", "-i", concatFile.absolutePath))
                addAll(listOf("-vf", filter, "-r", "24", "-fps_mode", "cfr", "-an"))
                addAll(encoderArgs(encoder))
                add(outputFile.absolutePath)
            }.toTypedArray()
        }

        internal fun buildWebmToMp4Args(
            inputFile: File,
            outputFile: File,
            encoder: Mp4Encoder = Mp4Encoder.OPENH264,
            forceVp9: Boolean = true
        ): Array<String> {
            val filter = "fps=24,scale=512:512:force_original_aspect_ratio=decrease," +
                "pad=512:512:(ow-iw)/2:(oh-ih)/2:color=0x00000000,format=rgba,split[fg][bg];" +
                "[bg]format=rgb24,drawbox=x=0:y=0:w=iw:h=ih:color=white:t=fill[white];" +
                "[white][fg]overlay=0:0:format=auto,format=yuv420p"
            return buildList {
                add("-y")
                if (forceVp9) addAll(listOf("-c:v", "libvpx-vp9"))
                addAll(listOf("-i", inputFile.absolutePath, "-vf", filter, "-r", "24", "-fps_mode", "cfr", "-an"))
                addAll(encoderArgs(encoder))
                add(outputFile.absolutePath)
            }.toTypedArray()
        }

        internal fun resolveUniqueDisplayName(
            rawDisplayName: String,
            fallbackIndex: Int,
            usedNames: MutableSet<String>
        ): String {
            val base = rawDisplayName.trim().ifBlank { "sticker_$fallbackIndex" }
            val normalizedKey = base.lowercase(Locale.ROOT)
            if (usedNames.add(normalizedKey)) {
                return base
            }
            var suffix = 2
            while (true) {
                val candidate = "${base}_$suffix"
                if (usedNames.add(candidate.lowercase(Locale.ROOT))) {
                    return candidate
                }
                suffix++
            }
        }

        private fun encoderArgs(encoder: Mp4Encoder): List<String> = when (encoder) {
            Mp4Encoder.OPENH264 -> listOf(
                "-c:v", encoder.codecName,
                "-b:v", "1800k",
                "-pix_fmt", "yuv420p",
                "-profile:v", "main",
                "-allow_skip_frames", "0",
                "-movflags", "+faststart"
            )
            Mp4Encoder.MEDIACODEC -> listOf(
                "-c:v", encoder.codecName,
                "-b:v", "1800k",
                "-pix_fmt", "yuv420p",
                "-movflags", "+faststart"
            )
            Mp4Encoder.MPEG4 -> listOf(
                "-c:v", encoder.codecName,
                "-q:v", "3",
                "-pix_fmt", "yuv420p",
                "-movflags", "+faststart"
            )
        }
    }
}
