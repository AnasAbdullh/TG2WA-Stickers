package com.tg2wa.stickers.domain.converter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.GZIPOutputStream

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
}
