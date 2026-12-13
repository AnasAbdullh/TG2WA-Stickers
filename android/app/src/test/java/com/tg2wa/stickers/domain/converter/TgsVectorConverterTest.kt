package com.tg2wa.stickers.domain.converter

import android.app.Application
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.GZIPOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class TgsVectorConverterTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `decompressTgs extracts UTF-8 Lottie JSON from GZIP`() {
        val sampleJson = """{"v":"5.5.2","fr":60,"ip":0,"op":60,"w":512,"h":512,"layers":[]}"""
        val tgsFile = File(tempFolder.root, "sample.tgs")
        val baos = ByteArrayOutputStream()
        GZIPOutputStream(baos).use { it.write(sampleJson.toByteArray(Charsets.UTF_8)) }
        tgsFile.writeBytes(baos.toByteArray())

        val converter = TgsVectorConverter(tempFolder.root)
        assertEquals(sampleJson, converter.decompressTgs(tgsFile))
    }

    @Test
    fun `buildFfmpegArgs uses libwebp_anim, cfr, format=rgba, cap 9_5s, threads 2, and compression_level 1 on primary pass`() {
        val converter = TgsVectorConverter(tempFolder.root)
        val framesDir = File(tempFolder.root, "frames")
        val out = File(tempFolder.root, "out.webp")
        val pass = TgsVectorConverter.ADAPTIVE_LADDER.first()
        val args = converter.buildFfmpegArgs(framesDir, out, pass).toList()

        assertEquals("libwebp_anim", args[args.indexOf("-c:v") + 1])
        assertFalse(args.contains("-vsync"))
        assertEquals("cfr", args[args.indexOf("-fps_mode") + 1])
        assertEquals("0", args[args.indexOf("-loop") + 1])
        assertEquals("9.5", args[args.indexOf("-t") + 1])
        assertEquals("1", args[args.indexOf("-compression_level") + 1])
        assertEquals("70", args[args.indexOf("-q:v") + 1])
        assertEquals("2", args[args.indexOf("-threads") + 1])
        assertEquals("15", args[args.indexOf("-r") + 1])
        assertEquals("15", args[args.indexOf("-framerate") + 1])
        val vf = args[args.indexOf("-vf") + 1]
        assertTrue(vf.contains("fps=15"))
        assertTrue(vf.contains("format=rgba"))
    }

    @Test
    fun `computeTotalRenderFrames enforces minimum frame floor for ultra-short compositions`() {
        val converter = TgsVectorConverter(tempFolder.root)
        val frames = converter.computeTotalRenderFrames(
            durationMs = 16.67f,
            fps = TgsVectorConverter.BASE_RENDER_FPS,
            maxDurationSeconds = TgsVectorConverter.MAX_DURATION_CAP_SECONDS
        )
        assertTrue("Expected at least 8 frames for 0.5s floor at 15fps, got $frames", frames >= 8)
    }

    @Test
    fun `ultra-short static-like tgs falls back to AnimatedWebpTwoFrameHelper when output collapses to single frame`() = runTest {
        val ultraShortJson = """{"v":"5.5.2","fr":60,"ip":0,"op":1,"w":512,"h":512,"layers":[]}"""
        val tgsFile = File(tempFolder.root, "ultra_short.tgs")
        val baos = ByteArrayOutputStream()
        GZIPOutputStream(baos).use { it.write(ultraShortJson.toByteArray(Charsets.UTF_8)) }
        tgsFile.writeBytes(baos.toByteArray())

        val output = File(tempFolder.root, "out.webp")
        val invokedInputs = mutableListOf<String>()

        val converter = TgsVectorConverter(
            tempRootDir = tempFolder.root,
            ffmpegRunner = FfmpegRunner { args ->
                val inputArg = args[args.indexOf("-i") + 1]
                invokedInputs += inputArg
                val outTarget = File(args.last())
                if (inputArg.contains("frame_%04d.png")) {
                    // Simulate libwebp_anim collapsing identical frames into a 1-frame static WebP
                    TestMediaFixtures.writeStaticWebp(outTarget, 512, 512, 12_000)
                } else {
                    // Simulate AnimatedWebpTwoFrameHelper producing a valid 2-frame animated WebP
                    TestMediaFixtures.writeAnimatedWebp(outTarget, targetSize = 60_000)
                }
                FfmpegExecutionResult(true, 0, "")
            }
        )

        val result = converter.convert(tgsFile, output)
        assertTrue("Expected conversion to succeed via 2-frame rescue, got ${result.exceptionOrNull()}", result.isSuccess)
        assertNull(WhatsAppValidationSpec.validateAnimatedSticker(output))
        assertEquals(2, invokedInputs.size)
        assertTrue(invokedInputs[0].contains("frame_%04d.png"))
        assertTrue(invokedInputs[1].contains("frame_%d.png"))
    }
}
