package com.tg2wa.stickers.domain.converter

import com.tg2wa.stickers.domain.model.StickerFormat
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class StaticWebpAndValidationTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `WhatsAppValidationSpec enforces binary WebP, duration, frame count, PNG tray, and byte bounds`() {
        val staticOk = TestMediaFixtures.writeStaticWebp(File(tempFolder.root, "static_ok.webp"), 512, 512, 102_400)
        val staticWrongDim = TestMediaFixtures.writeStaticWebp(File(tempFolder.root, "static_256.webp"), 256, 256, 4_096)
        val staticOver = TestMediaFixtures.writeStaticWebp(File(tempFolder.root, "static_over.webp"), 512, 512, 102_401)
        val garbageBytes = File(tempFolder.root, "garbage.webp").apply { writeBytes(ByteArray(1_024)) }

        assertTrue(WhatsAppValidationSpec.isValidStaticSticker(staticOk))
        assertFalse(WhatsAppValidationSpec.isValidStaticSticker(staticWrongDim))
        assertFalse(WhatsAppValidationSpec.isValidStaticSticker(staticOver))
        assertFalse(WhatsAppValidationSpec.isValidStaticSticker(garbageBytes))

        val animOk = TestMediaFixtures.writeAnimatedWebp(
            File(tempFolder.root, "anim_ok.webp"),
            frameDurationsMs = listOf(67, 67, 67),
            targetSize = 490_000
        )
        val animOverSafety = TestMediaFixtures.writeAnimatedWebp(
            File(tempFolder.root, "anim_over_safety.webp"),
            frameDurationsMs = listOf(67, 67, 67),
            targetSize = 490_500
        )
        val animOneFrame = TestMediaFixtures.writeAnimatedWebp(
            File(tempFolder.root, "anim_1frame.webp"),
            frameDurationsMs = listOf(100)
        )
        val animSub8ms = TestMediaFixtures.writeAnimatedWebp(
            File(tempFolder.root, "anim_fast_frame.webp"),
            frameDurationsMs = listOf(5, 50)
        )
        val animTooLong = TestMediaFixtures.writeAnimatedWebp(
            File(tempFolder.root, "anim_long.webp"),
            frameDurationsMs = listOf(5_000, 5_100)
        )
        val animNoChunk = File(tempFolder.root, "anim_no_anim.webp").apply {
            writeBytes(TestMediaFixtures.buildAnimatedWebpBytes(includeAnimChunk = false))
        }
        val animFiniteLoop = File(tempFolder.root, "anim_finite_loop.webp").apply {
            writeBytes(TestMediaFixtures.buildAnimatedWebpBytes(loopCount = 2))
        }

        assertTrue(WhatsAppValidationSpec.isValidAnimatedSticker(animOk))
        assertFalse(WhatsAppValidationSpec.isValidAnimatedSticker(animOverSafety))
        assertFalse(WhatsAppValidationSpec.isValidAnimatedSticker(animOneFrame))
        assertFalse(WhatsAppValidationSpec.isValidAnimatedSticker(animSub8ms))
        assertFalse(WhatsAppValidationSpec.isValidAnimatedSticker(animTooLong))
        assertFalse(WhatsAppValidationSpec.isValidAnimatedSticker(animNoChunk))
        assertFalse(WhatsAppValidationSpec.isValidAnimatedSticker(animFiniteLoop))
        assertFalse(WhatsAppValidationSpec.isValidStaticSticker(animOk))

        val trayOk = File(tempFolder.root, "tray_ok.png").apply {
            writeBytes(TestMediaFixtures.buildPngBytes(96, 96, 48_000))
        }
        val trayWrongDim = File(tempFolder.root, "tray_128.png").apply {
            writeBytes(TestMediaFixtures.buildPngBytes(128, 128, 4_000))
        }
        val trayWebpDisguised = TestMediaFixtures.writeStaticWebp(File(tempFolder.root, "tray_fake.png"), 96, 96, 2_000)

        assertTrue(WhatsAppValidationSpec.isValidTrayIcon(trayOk))
        assertFalse(WhatsAppValidationSpec.isValidTrayIcon(trayWrongDim))
        assertFalse(WhatsAppValidationSpec.isValidTrayIcon(trayWebpDisguised))
    }

    @Test
    fun `WebpInspector parses dimensions and frame timings accurately`() {
        val bytes = TestMediaFixtures.buildAnimatedWebpBytes(
            width = 512,
            height = 512,
            frameDurationsMs = listOf(50, 100, 150)
        )
        val info = WebpInspector.inspectWebpBytes(bytes)
        assertNotNull(info)
        assertEquals(512, info!!.width)
        assertEquals(512, info.height)
        assertTrue(info.isAnimated)
        assertTrue(info.hasAnimChunk)
        assertEquals(3, info.frameCount)
        assertEquals(50, info.minFrameDurationMs)
        assertEquals(300L, info.totalDurationMs)
    }

    @Test
    fun `ConversionEngine sanitizeEmojis handles ZWJ, multi-codepoint, and multi-emoji strings`() {
        assertEquals("😀", ConversionEngine.sanitizeEmojis(null))
        assertEquals("😀", ConversionEngine.sanitizeEmojis("   "))
        assertEquals("🔥", ConversionEngine.sanitizeEmojis(" 🔥 "))
        assertEquals("🏳️‍🌈", ConversionEngine.sanitizeEmojis("🏳️‍🌈"))
        assertEquals("👨‍👩‍👧‍👦", ConversionEngine.sanitizeEmojis("👨‍👩‍👧‍👦"))
        assertEquals("❤️", ConversionEngine.sanitizeEmojis("❤️"))
        assertEquals("😀,😎,🎉", ConversionEngine.sanitizeEmojis("😀😎🎉🔥"))
        assertEquals("😂,🔥", ConversionEngine.sanitizeEmojis("😂, 🔥"))
    }

    @Test
    fun `StickerFormat fromTelegramFlags maps video, animated, and static correctly`() {
        assertEquals(StickerFormat.VIDEO_WEBM, StickerFormat.fromTelegramFlags(isAnimated = false, isVideo = true))
        assertEquals(StickerFormat.VIDEO_WEBM, StickerFormat.fromTelegramFlags(isAnimated = true, isVideo = true))
        assertEquals(StickerFormat.ANIMATED_TGS, StickerFormat.fromTelegramFlags(isAnimated = true, isVideo = false))
        assertEquals(StickerFormat.STATIC_WEBP, StickerFormat.fromTelegramFlags(isAnimated = false, isVideo = false))
    }

    @Test
    fun `StaticWebpConverter single-frame promotion uses libwebp_anim, cfr, lossless 1, and produces animated WebP`() = runTest {
        val input = File(tempFolder.root, "static.webp").apply { writeBytes(ByteArray(256)) }
        val output = File(tempFolder.root, "promoted.webp")
        var capturedArgs: List<String> = emptyList()

        val converter = StaticWebpConverter(
            ffmpegRunner = FfmpegRunner { args ->
                capturedArgs = args.toList()
                TestMediaFixtures.writeAnimatedWebp(File(args.last()), targetSize = 20_000)
                FfmpegExecutionResult(true, 0, "")
            },
            tempRootDir = tempFolder.root
        )

        val result = converter.convertToSingleFrameAnimatedWebp(input, output)
        assertTrue(result.isSuccess)
        assertTrue(capturedArgs.contains("libwebp_anim"))
        assertEquals("cfr", capturedArgs[capturedArgs.indexOf("-fps_mode") + 1])
        assertEquals("2", capturedArgs[capturedArgs.indexOf("-framerate") + 1])
        assertEquals("1", capturedArgs[capturedArgs.indexOf("-lossless") + 1])
        assertEquals("0", capturedArgs[capturedArgs.indexOf("-loop") + 1])
        assertFalse(capturedArgs.contains("-vsync"))
    }
}
