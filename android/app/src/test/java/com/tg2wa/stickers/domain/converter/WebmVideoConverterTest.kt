package com.tg2wa.stickers.domain.converter

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class WebmVideoConverterTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `ffmpeg command places libvpx-vp9 before input, uses libwebp_anim, cfr, format=rgba before pad, threads 2, and compression_level 1`() {
        val converter = WebmVideoConverter(FfmpegRunner { FfmpegExecutionResult(true, 0, "") })
        val input = File(tempFolder.root, "in.webm")
        val output = File(tempFolder.root, "out.webp")
        val args = converter.buildFfmpegArgs(input, output, WebmVideoConverter.ADAPTIVE_LADDER.first()).toList()

        val firstCodecIdx = args.indexOf("libvpx-vp9")
        val inputIdx = args.indexOf("-i")
        assertTrue("libvpx-vp9 must be passed", firstCodecIdx > 0)
        assertTrue("-c:v libvpx-vp9 must precede -i", firstCodecIdx < inputIdx)
        assertEquals("-c:v", args[firstCodecIdx - 1])

        assertTrue(args.contains("libwebp_anim"))
        assertEquals("1", args[args.indexOf("-compression_level") + 1])
        assertEquals("70", args[args.indexOf("-q:v") + 1])
        assertEquals("15", args[args.indexOf("-r") + 1])
        assertEquals("2", args[args.indexOf("-threads") + 1])
        assertEquals("9.5", args[args.indexOf("-t") + 1])

        val vf = args[args.indexOf("-vf") + 1]
        assertTrue(vf.indexOf("format=rgba") in 0 until vf.indexOf("pad="))

        assertFalse("-vsync must never be used", args.contains("-vsync"))
        assertEquals("cfr", args[args.indexOf("-fps_mode") + 1])
    }

    @Test
    fun `ladder includes aggressive final 384px padded pass`() {
        val converter = WebmVideoConverter(FfmpegRunner { FfmpegExecutionResult(true, 0, "") })
        val lastPass = WebmVideoConverter.ADAPTIVE_LADDER.last()
        assertEquals(5, WebmVideoConverter.ADAPTIVE_LADDER.size)
        assertEquals(8, lastPass.fps)
        assertEquals(10, lastPass.quality)
        assertEquals(384, lastPass.renderScale)

        val args = converter.buildFfmpegArgs(
            File(tempFolder.root, "in.webm"),
            File(tempFolder.root, "out.webp"),
            lastPass
        ).toList()
        val vf = args[args.indexOf("-vf") + 1]
        assertTrue(vf.contains("scale=384:384:force_original_aspect_ratio=decrease"))
        assertTrue(vf.contains("pad=512:512:"))
    }

    @Test
    fun `falls back to libwebp when libwebp_anim encoder is unavailable`() = runTest {
        val input = File(tempFolder.root, "in.webm").apply { writeBytes(ByteArray(100)) }
        val output = File(tempFolder.root, "out.webp")
        val codecsAttempted = mutableListOf<String>()

        val converter = WebmVideoConverter(
            FfmpegRunner { args ->
                val outCodec = args[args.lastIndexOf("-c:v") + 1]
                codecsAttempted += outCodec
                if (outCodec == "libwebp_anim") {
                    FfmpegExecutionResult(false, 1, "Unknown encoder 'libwebp_anim'")
                } else {
                    TestMediaFixtures.writeAnimatedWebp(File(args.last()), targetSize = 120_000)
                    FfmpegExecutionResult(true, 0, "")
                }
            },
            tempRootDir = tempFolder.root
        )

        val result = converter.convert(input, output)
        assertTrue(result.isSuccess)
        assertEquals(listOf("libwebp_anim", "libwebp"), codecsAttempted)
    }

    @Test
    fun `runs single-frame lossless 2-frame rescue ONCE after all 5 standard passes lack VP8X ANIM`() = runTest {
        val input = File(tempFolder.root, "single.webm").apply { writeBytes(ByteArray(100)) }
        val output = File(tempFolder.root, "out.webp")
        val capturedCalls = mutableListOf<List<String>>()

        val converter = WebmVideoConverter(
            FfmpegRunner { args ->
                val list = args.toList()
                capturedCalls += list
                val outFile = File(list.last())
                when {
                    list.contains("-frames:v") -> {
                        // Simulated frame extract PNG (non-decodable stub exercises fallback path)
                        outFile.writeBytes(TestMediaFixtures.buildPngBytes(512, 512, 128))
                    }
                    list.contains("-lossless") && list[list.indexOf("-lossless") + 1] == "1" -> {
                        TestMediaFixtures.writeAnimatedWebp(outFile, frameDurationsMs = listOf(500, 500), targetSize = 80_000)
                    }
                    else -> {
                        // Simulate standard passes producing static WebP lacking VP8X/ANIM
                        TestMediaFixtures.writeStaticWebp(outFile, width = 512, height = 512, size = 40_000)
                    }
                }
                FfmpegExecutionResult(true, 0, "")
            },
            tempRootDir = tempFolder.root
        )

        val result = converter.convert(input, output)
        assertTrue(result.isSuccess)
        // 5 standard passes + 1 extract + 1 lossless encode = 7 calls (not repeated inside loop)
        assertEquals(7, capturedCalls.size)
        val extractCall = capturedCalls[5]
        assertTrue(extractCall.contains("-frames:v"))
        assertFalse("First rescue attempt must let FFmpeg auto-select decoder", extractCall.contains("libvpx-vp9"))
        assertTrue(extractCall[extractCall.indexOf("-vf") + 1].contains("format=rgba"))
        val encodeCall = capturedCalls[6]
        assertEquals("2", encodeCall[encodeCall.indexOf("-framerate") + 1])
        assertEquals("libwebp_anim", encodeCall[encodeCall.indexOf("-c:v") + 1])
        assertEquals("1", encodeCall[encodeCall.indexOf("-lossless") + 1])
        assertEquals("0", encodeCall[encodeCall.indexOf("-loop") + 1])
        assertTrue(WhatsAppValidationSpec.isValidAnimatedSticker(output))
    }

    @Test
    fun `rescue retries with libvpx-vp9 when auto-decoder fails and falls back to BitmapFactory if FFmpeg fails`() = runTest {
        val input = File(tempFolder.root, "malformed.webm").apply { writeBytes(ByteArray(100)) }
        val output = File(tempFolder.root, "out.webp")
        val calls = mutableListOf<List<String>>()

        val converter = WebmVideoConverter(
            FfmpegRunner { args ->
                val list = args.toList()
                calls += list
                if (list.contains("-frames:v") && !list.contains("libvpx-vp9")) {
                    // Auto-decoder fails
                    FfmpegExecutionResult(false, 1, "line1\nline2\nline3\nInvalid data found\nHeader 0x0")
                } else if (list.contains("-frames:v") && list.contains("libvpx-vp9")) {
                    // Explicit libvpx-vp9 succeeds
                    File(list.last()).writeBytes(TestMediaFixtures.buildPngBytes(512, 512, 128))
                    FfmpegExecutionResult(true, 0, "")
                } else if (list.contains("-lossless") && list[list.indexOf("-lossless") + 1] == "1") {
                    TestMediaFixtures.writeAnimatedWebp(File(list.last()), frameDurationsMs = listOf(500, 500), targetSize = 70_000)
                    FfmpegExecutionResult(true, 0, "")
                } else {
                    // Standard passes fail decode
                    FfmpegExecutionResult(false, 1, "Invalid data found when processing input")
                }
            },
            tempRootDir = tempFolder.root
        )

        val result = converter.convert(input, output)
        assertTrue(result.isSuccess)
        // Decode error skips remaining 4 ladder steps and jumps straight to rescue:
        // 1 standard fail + 1 auto-decoder fail + 1 libvpx-vp9 extract + 1 lossless encode = 4 calls
        assertEquals(4, calls.size)
        assertFalse(calls[1].contains("libvpx-vp9"))
        assertTrue(calls[2].contains("libvpx-vp9"))
        assertTrue(WhatsAppValidationSpec.isValidAnimatedSticker(output))
    }

    @Test
    fun `adaptive ladder stops on first pass under 490 KB`() = runTest {
        val input = File(tempFolder.root, "in.webm").apply { writeBytes(ByteArray(100)) }
        val output = File(tempFolder.root, "out.webp")

        var calls = 0
        val converter = WebmVideoConverter(
            FfmpegRunner { args ->
                calls++
                val size = if (calls == 1) 505_000 else 350_000
                TestMediaFixtures.writeAnimatedWebp(File(args.last()), targetSize = size)
                FfmpegExecutionResult(true, 0, "")
            },
            tempRootDir = tempFolder.root
        )

        val result = converter.convert(input, output)
        assertTrue(result.isSuccess)
        assertEquals(2, calls)
        assertTrue(output.length() <= WhatsAppValidationSpec.ANIMATED_SAFETY_MAX_BYTES)
    }

    @Test
    fun `fails cleanly without running rescue when all 5 multi-frame passes exceed 490 KB`() = runTest {
        val input = File(tempFolder.root, "big.webm").apply { writeBytes(ByteArray(100)) }
        val output = File(tempFolder.root, "big.webp")

        var calls = 0
        val converter = WebmVideoConverter(
            FfmpegRunner { args ->
                calls++
                TestMediaFixtures.writeAnimatedWebp(File(args.last()), targetSize = 495_000)
                FfmpegExecutionResult(true, 0, "")
            },
            tempRootDir = tempFolder.root
        )

        val result = converter.convert(input, output)
        assertTrue(result.isFailure)
        assertEquals(5, calls)
        assertFalse("Oversized file must be deleted", output.exists())
    }
}
