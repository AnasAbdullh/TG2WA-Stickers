package com.tg2wa.stickers.domain.export

import android.Manifest
import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.tg2wa.stickers.ui.common.needsLegacyWritePermission
import com.tg2wa.stickers.domain.converter.FfmpegExecutionResult
import com.tg2wa.stickers.domain.converter.FfmpegRunner
import com.tg2wa.stickers.domain.converter.TestMediaFixtures
import com.tg2wa.stickers.domain.converter.WebpInspector
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class StickerMediaExporterTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `scenario 12a - lossless PNG export preserves 512x512 resolution and full alpha transparency`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val sourceFile = File(tempFolder.root, "transparent_sticker.png")
        val bmp = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.TRANSPARENT)
        bmp.setPixel(256, 256, Color.argb(200, 56, 189, 248))
        sourceFile.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()

        val exporter = StickerMediaExporter(
            context = context,
            ffmpegRunner = FfmpegRunner { FfmpegExecutionResult(false, 1, "FFmpeg should not run for PNG") },
            tempRootDir = tempFolder.root
        )
        val outPng = File(tempFolder.root, "exported_512.png")
        val result = exporter.exportSingleToFile(sourceFile, MediaExportFormat.PNG, outPng)

        assertTrue(result.isSuccess)
        assertTrue(outPng.exists())
        val decoded = BitmapFactory.decodeFile(outPng.absolutePath)
        assertNotNull(decoded)
        assertEquals(512, decoded.width)
        assertEquals(512, decoded.height)
        assertEquals(0, Color.alpha(decoded.getPixel(0, 0)))
        assertEquals(200, Color.alpha(decoded.getPixel(256, 256)))
        decoded.recycle()
    }

    @Test
    fun `StickerOutlineProcessor adds non-transparent border pixels around center shape in 512x512 ARGB_8888 output`() {
        val src = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
        src.eraseColor(Color.TRANSPARENT)
        // Fill opaque 120x120 square in the middle (196..315) directly so Robolectric shadow buffer receives pixels
        for (y in 196 until 316) {
            for (x in 196 until 316) {
                src.setPixel(x, y, Color.RED)
            }
        }

        val outlined = StickerOutlineProcessor.applyStickerOutline(
            source = src,
            strokeWidthPx = 12f,
            strokeColor = StickerOutlineColor.WHITE.argb
        )
        src.recycle()

        assertEquals(512, outlined.width)
        assertEquals(512, outlined.height)
        assertEquals(Bitmap.Config.ARGB_8888, outlined.config)
        // Outer corner remains transparent
        assertEquals(0, Color.alpha(outlined.getPixel(0, 0)))
        // Center remains opaque red
        assertEquals(Color.RED, outlined.getPixel(256, 256))
        // Immediately outside the scaled inner square, border pixels are white & non-transparent
        var whiteOutlineCount = 0
        for (x in 150..210) {
            val px = outlined.getPixel(x, 256)
            if (Color.alpha(px) > 200 && Color.red(px) > 240 && Color.green(px) > 240 && Color.blue(px) > 240) {
                whiteOutlineCount++
            }
        }
        assertTrue("Expected white outline pixels outside center shape, found $whiteOutlineCount", whiteOutlineCount >= 5)
        outlined.recycle()
    }

    @Test
    fun `scenario 12b - AnimatedWebpFrameDecoder clamps 0ms duration, applies XY times 2 offsets, and writes ffconcat safely`() {
        val frame0Webp = TestMediaFixtures.buildStaticWebpBytes(100, 100, 64)
        val frame1Webp = buildStaticWebpWithAlpha(100, 100)
        val animWebpBytes = buildAnimatedWebpWithRealFrames(
            canvasW = 512,
            canvasH = 512,
            frames = listOf(
                Triple(frame0Webp, 0 /* 0ms must clamp to >= 16ms */, Pair(10, 20)),
                Triple(frame1Webp, 80, Pair(50, 60))
            )
        )
        val animFile = File(tempFolder.root, "anim ملصق.webp").apply { writeBytes(animWebpBytes) }
        val framesDir = tempFolder.newFolder("decoded_frames")

        val decodedInputs = mutableListOf<ByteArray>()
        val decodedFrames = AnimatedWebpFrameDecoder.extractFramesToDirectory(
            webpFile = animFile,
            framesDir = framesDir,
            targetSize = 512,
            frameDecoder = { staticBytes ->
                decodedInputs += staticBytes
                val info = WebpInspector.inspectWebpBytes(staticBytes)
                assertNotNull(info)
                assertEquals(100, info!!.width)
                assertEquals(100, info.height)
                Bitmap.createBitmap(info.width, info.height, Bitmap.Config.ARGB_8888).apply {
                    eraseColor(if (decodedInputs.size == 1) Color.RED else Color.BLUE)
                }
            }
        )
        assertEquals(2, decodedFrames.size)
        assertEquals(16, decodedFrames[0].durationMs)
        assertEquals(80, decodedFrames[1].durationMs)
        assertTrue(decodedFrames.all { it.file.exists() && it.file.length() > 0L })
        // Frame 1 included ALPH chunk -> wrapped standalone WebP must prepend VP8X with FLAG_ALPHA (0x10)
        assertEquals("VP8X", String(decodedInputs[1], 12, 4, Charsets.US_ASCII))
        assertEquals(0x10, decodedInputs[1][20].toInt() and 0x10)

        val frame0Out = BitmapFactory.decodeFile(decodedFrames[0].file.absolutePath)
        assertEquals(512, frame0Out.width)
        assertEquals(512, frame0Out.height)
        assertEquals(0, Color.alpha(frame0Out.getPixel(0, 0)))
        assertEquals(Color.RED, frame0Out.getPixel(10, 20))
        frame0Out.recycle()

        val concatFile = AnimatedWebpFrameDecoder.writeFfconcatFile(
            decodedFrames,
            File(tempFolder.root, "path with spaces 'quote' عربي/frames.txt")
        )
        val concatContent = concatFile.readText(Charsets.UTF_8)
        assertTrue(concatContent.startsWith("ffconcat version 1.0"))
        assertTrue(concatContent.contains("duration 0.016"))
        assertTrue(concatContent.contains("duration 0.080"))
        // Last frame repeated after its duration per FFmpeg concat demuxer spec
        assertEquals(3, concatContent.lines().count { it.startsWith("file ") })
    }

    @Test
    fun `scenario 12c - GIF and MP4 export commands use palettegen, libopenh264 with fallback, and preserve spaces and Arabic paths`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val arabicSubdir = File(tempFolder.root, "my stickers عربي").apply { mkdirs() }
        val inputWebm = File(arabicSubdir, "sticker 01 عربي.webm").apply {
            // EBML header so LocalMediaClassifier recognizes VIDEO_WEBM
            writeBytes(byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0x01, 0x02))
        }

        val capturedCommands = mutableListOf<List<String>>()
        val runner = FfmpegRunner { args ->
            val list = args.toList()
            capturedCommands += list
            // Simulate libopenh264 unavailable on first MP4 attempt -> triggers h264_mediacodec fallback
            val isOpenH264 = list.contains("libopenh264")
            if (isOpenH264) {
                FfmpegExecutionResult(false, 1, "Unknown encoder 'libopenh264'")
            } else {
                File(list.last()).apply {
                    parentFile?.mkdirs()
                    writeBytes(byteArrayOf(1, 2, 3, 4))
                }
                FfmpegExecutionResult(true, 0, "")
            }
        }

        val savedNames = mutableListOf<Pair<String, MediaExportFormat>>()
        val fakeWriter = object : MediaStoreWriter {
            override fun saveFileToGallery(
                context: Context,
                sourceFile: File,
                displayName: String,
                format: MediaExportFormat
            ): Uri {
                savedNames += displayName to format
                return Uri.parse("content://media/external/test/$displayName.${format.extension}")
            }
        }

        val exporter = StickerMediaExporter(
            context = context,
            ffmpegRunner = runner,
            tempRootDir = tempFolder.root,
            mediaStoreWriter = fakeWriter
        )

        // GIF export
        val gifRes = exporter.exportBatch(
            sources = listOf(ExportableStickerSource("ملصق رقم 1", inputWebm, isAnimated = true)),
            format = MediaExportFormat.GIF
        )
        assertTrue(gifRes.isSuccess)
        assertEquals("Pictures/TG2WA Stickers", gifRes.getOrThrow().destinationFolder)
        val gifCmd = capturedCommands.first()
        assertTrue(gifCmd.any { it.contains("palettegen") && it.contains("paletteuse") })
        assertTrue(gifCmd.any { it.contains("my stickers عربي") && it.contains("sticker 01 عربي.webm") })

        capturedCommands.clear()

        // MP4 export (tests libopenh264 + fallback to h264_mediacodec)
        val mp4Res = exporter.exportBatch(
            sources = listOf(ExportableStickerSource("ملصق رقم 1", inputWebm, isAnimated = true)),
            format = MediaExportFormat.MP4
        )
        assertTrue(mp4Res.isSuccess)
        assertEquals("Movies/TG2WA Stickers", mp4Res.getOrThrow().destinationFolder)
        assertEquals(2, capturedCommands.size)
        val primaryMp4 = capturedCommands[0]
        assertTrue(primaryMp4.contains("libopenh264"))
        assertFalse(primaryMp4.contains("libx264"))
        assertTrue(primaryMp4.contains("yuv420p"))
        assertTrue(primaryMp4.contains("+faststart"))
        val fallbackMp4 = capturedCommands[1]
        assertTrue(fallbackMp4.contains("h264_mediacodec"))
        assertTrue(fallbackMp4.any { it.contains("sticker 01 عربي.webm") })
    }

    @Test
    fun `exportBatch preserves pack_1 naming without duplicate suffix and deduplicates collisions`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val sourcePng = File(tempFolder.root, "src.png")
        val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.GREEN)
        sourcePng.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()

        val recordedNames = mutableListOf<String>()
        val fakeWriter = object : MediaStoreWriter {
            override fun saveFileToGallery(
                context: Context,
                sourceFile: File,
                displayName: String,
                format: MediaExportFormat
            ): Uri {
                recordedNames += displayName
                return Uri.parse("content://media/external/test/$displayName.${format.extension}")
            }
        }
        val exporter = StickerMediaExporter(
            context = context,
            tempRootDir = tempFolder.root,
            mediaStoreWriter = fakeWriter
        )

        val res = exporter.exportBatch(
            sources = listOf(
                ExportableStickerSource("pack_1", sourcePng, isAnimated = false),
                ExportableStickerSource("pack_2", sourcePng, isAnimated = false),
                ExportableStickerSource("sticker", sourcePng, isAnimated = false),
                ExportableStickerSource("sticker", sourcePng, isAnimated = false)
            ),
            format = MediaExportFormat.PNG
        )
        assertTrue(res.isSuccess)
        assertEquals(listOf("pack_1", "pack_2", "sticker", "sticker_2"), recordedNames)
    }

    @Test
    @Config(sdk = [28])
    fun `API 28 requires legacy write permission and throws SecurityException if missing`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertTrue(needsLegacyWritePermission(context, Build.VERSION_CODES.P))
        assertFalse(needsLegacyWritePermission(context, Build.VERSION_CODES.Q))
        assertFalse(DefaultMediaStoreWriter.hasLegacyWritePermission(context, Build.VERSION_CODES.P))
        assertTrue(DefaultMediaStoreWriter.hasLegacyWritePermission(context, Build.VERSION_CODES.Q))

        val src = File(tempFolder.root, "legacy.png").apply {
            writeBytes(TestMediaFixtures.buildPngBytes(64, 64, 32))
        }
        var thrown: Throwable? = null
        try {
            DefaultMediaStoreWriter.saveFileToGallery(context, src, "pack_1", MediaExportFormat.PNG)
        } catch (t: Throwable) {
            thrown = t
        }
        assertTrue("Expected SecurityException on API 28 without permission, got $thrown", thrown is SecurityException)
    }

    private fun buildStaticWebpWithAlpha(w: Int, h: Int): ByteArray {
        val rawVp8 = TestMediaFixtures.buildStaticWebpBytes(w, h, 32)
        val vp8Payload = ByteArrayOutputStream()
        var p = 12
        while (p + 8 <= rawVp8.size) {
            val id = String(rawVp8, p, 4, Charsets.US_ASCII)
            val size = u32le(rawVp8, p + 4)
            val s = p + 8
            if (id == "VP8 ") {
                writeChunk(vp8Payload, "ALPH", byteArrayOf(0x00, 0x00, 0x00, 0x00))
                writeChunk(vp8Payload, "VP8 ", rawVp8.copyOfRange(s, s + size))
            }
            p = s + size + (size and 1)
        }
        val out = ByteArrayOutputStream()
        out.write("RIFF".toByteArray(Charsets.US_ASCII))
        out.write(le32(vp8Payload.size() + 4))
        out.write("WEBP".toByteArray(Charsets.US_ASCII))
        out.write(vp8Payload.toByteArray())
        return out.toByteArray()
    }

    private fun buildAnimatedWebpWithRealFrames(
        canvasW: Int,
        canvasH: Int,
        frames: List<Triple<ByteArray, Int, Pair<Int, Int>>>
    ): ByteArray {
        val chunks = ByteArrayOutputStream()

        val vp8x = ByteArray(10)
        vp8x[0] = 0x02 // FLAG_ANIM
        put24(vp8x, 4, canvasW - 1)
        put24(vp8x, 7, canvasH - 1)
        writeChunk(chunks, "VP8X", vp8x)

        val anim = ByteArray(6)
        writeChunk(chunks, "ANIM", anim)

        for ((webpBytes, durationMs, xy) in frames) {
            // Extract VP8 / VP8L / ALPH chunks from static webpBytes
            val subBody = ByteArrayOutputStream()
            var p = 12
            while (p + 8 <= webpBytes.size) {
                val id = String(webpBytes, p, 4, Charsets.US_ASCII)
                val size = u32le(webpBytes, p + 4)
                val s = p + 8
                if (id == "VP8 " || id == "VP8L" || id == "ALPH") {
                    writeChunk(subBody, id, webpBytes.copyOfRange(s, s + size))
                }
                p = s + size + (size and 1)
            }
            val anmfHeader = ByteArray(16)
            put24(anmfHeader, 0, xy.first / 2)
            put24(anmfHeader, 3, xy.second / 2)
            put24(anmfHeader, 6, 99) // 100 - 1
            put24(anmfHeader, 9, 99) // 100 - 1
            put24(anmfHeader, 12, durationMs)
            anmfHeader[15] = 0x00

            val anmfPayload = ByteArrayOutputStream()
            anmfPayload.write(anmfHeader)
            anmfPayload.write(subBody.toByteArray())
            writeChunk(chunks, "ANMF", anmfPayload.toByteArray())
        }

        val out = ByteArrayOutputStream()
        out.write("RIFF".toByteArray(Charsets.US_ASCII))
        out.write(le32(chunks.size() + 4))
        out.write("WEBP".toByteArray(Charsets.US_ASCII))
        out.write(chunks.toByteArray())
        return out.toByteArray()
    }

    private fun writeChunk(out: ByteArrayOutputStream, id: String, payload: ByteArray) {
        out.write(id.toByteArray(Charsets.US_ASCII))
        out.write(le32(payload.size))
        out.write(payload)
        if ((payload.size and 1) == 1) out.write(0)
    }

    private fun put24(a: ByteArray, o: Int, v: Int) {
        a[o] = v.toByte(); a[o + 1] = (v shr 8).toByte(); a[o + 2] = (v shr 16).toByte()
    }

    private fun le32(v: Int): ByteArray =
        byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())

    private fun u32le(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF) or
            ((b[o + 1].toInt() and 0xFF) shl 8) or
            ((b[o + 2].toInt() and 0xFF) shl 16) or
            ((b[o + 3].toInt() and 0xFF) shl 24)
}
