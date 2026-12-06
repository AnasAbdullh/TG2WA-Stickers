package com.tg2wa.stickers.domain.metadata

import com.tg2wa.stickers.domain.converter.TestMediaFixtures
import com.tg2wa.stickers.domain.converter.WebpInspector
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.UUID

class WebpMetadataEditorTest {

    private data class ParsedChunk(val id: String, val payload: ByteArray)

    @Test
    fun `scenario 1 - static WebP without EXIF returns null from readMetadata`() {
        val rawStatic = TestMediaFixtures.buildStaticWebpBytes(512, 512, 256)
        assertTrue(WebpMetadataEditor.isWebp(rawStatic))
        assertFalse(WebpMetadataEditor.isAnimated(rawStatic))
        assertNull(WebpMetadataEditor.readMetadata(rawStatic))
    }

    @Test
    fun `scenario 2 - static VP8 and VP8L injection creates VP8X with FLAG_EXIF, FLAG_ALPHA, and 512x512 dimensions`() {
        // VP8 without alpha
        val rawVp8 = TestMediaFixtures.buildStaticWebpBytes(512, 512, 128)
        val signedVp8 = WebpMetadataEditor.writeMetadata(
            rawVp8,
            StickerMetadata("Pack VP8", "Anas", "pack_vp8_1")
        )
        val vp8Chunks = parseChunks(signedVp8)
        assertEquals("VP8X", vp8Chunks.first().id)
        val vp8xFlags = vp8Chunks.first().payload[0].toInt() and 0xFF
        assertEquals(0x08, vp8xFlags and 0x08) // FLAG_EXIF
        assertEquals(0x00, vp8xFlags and 0x10) // no alpha
        val vp8Info = WebpInspector.inspectWebpBytes(signedVp8)
        assertNotNull(vp8Info)
        assertEquals(512, vp8Info!!.width)
        assertEquals(512, vp8Info.height)
        assertFalse(vp8Info.isAnimated)

        // VP8L with alpha bit set
        val rawVp8l = buildStaticVp8lBytes(width = 512, height = 512, hasAlpha = true)
        val signedVp8l = WebpMetadataEditor.writeMetadata(
            rawVp8l,
            StickerMetadata("Pack VP8L", "Anas Alpha", "pack_vp8l_1")
        )
        val vp8lChunks = parseChunks(signedVp8l)
        assertEquals("VP8X", vp8lChunks.first().id)
        val vp8lFlags = vp8lChunks.first().payload[0].toInt() and 0xFF
        assertEquals(0x08, vp8lFlags and 0x08) // FLAG_EXIF
        assertEquals(0x10, vp8lFlags and 0x10) // FLAG_ALPHA
        val vp8lInfo = WebpInspector.inspectWebpBytes(signedVp8l)
        assertNotNull(vp8lInfo)
        assertEquals(512, vp8lInfo!!.width)
        assertEquals(512, vp8lInfo.height)
        assertFalse(vp8lInfo.isAnimated)
    }

    @Test
    fun `scenario 3 - animated re-sign twice replaces EXIF once, preserves FLAG_ANIM and FLAG_EXIF, and leaves ANIM and ANMF identical`() {
        val rawAnim = TestMediaFixtures.buildAnimatedWebpBytes(
            width = 512,
            height = 512,
            frameDurationsMs = listOf(50, 100, 150),
            targetSize = 2_048
        )
        assertTrue(WebpMetadataEditor.isAnimated(rawAnim))
        val originalChunks = parseChunks(rawAnim)
        val origAnimPayload = originalChunks.first { it.id == "ANIM" }.payload
        val origAnmfPayloads = originalChunks.filter { it.id == "ANMF" }.map { it.payload }

        val firstSigned = WebpMetadataEditor.writeMetadata(
            rawAnim,
            StickerMetadata("Old Name", "Old Pub", "old_id")
        )
        val secondSigned = WebpMetadataEditor.writeMetadata(
            firstSigned,
            StickerMetadata("New Name", "New Pub", "new_id")
        )

        val finalChunks = parseChunks(secondSigned)
        assertEquals(1, finalChunks.count { it.id == "EXIF" })
        val vp8xFlags = finalChunks.first { it.id == "VP8X" }.payload[0].toInt() and 0xFF
        assertEquals(0x02 or 0x08, vp8xFlags and (0x02 or 0x08))

        val finalAnimPayload = finalChunks.first { it.id == "ANIM" }.payload
        val finalAnmfPayloads = finalChunks.filter { it.id == "ANMF" }.map { it.payload }
        assertArrayEquals(origAnimPayload, finalAnimPayload)
        assertEquals(origAnmfPayloads.size, finalAnmfPayloads.size)
        origAnmfPayloads.zip(finalAnmfPayloads).forEach { (before, after) ->
            assertArrayEquals(before, after)
        }

        val readBack = WebpMetadataEditor.readMetadata(secondSigned)
        assertEquals(StickerMetadata("New Name", "New Pub", "new_id"), readBack)
    }

    @Test
    fun `scenario 4 - RIFF size equals out size minus 8 and odd-length chunks get single zero pad byte`() {
        val raw = TestMediaFixtures.buildStaticWebpBytes(512, 512, 100)
        // Force odd-length JSON so EXIF payload size is odd, exercising chunk padding
        val oddMeta = StickerMetadata(packName = "Odd", publisher = "AB", packId = "id1")
        val signed = WebpMetadataEditor.writeMetadata(raw, oddMeta)

        assertEquals(0, signed.size % 2)
        val riffSize = u32le(signed, 4)
        assertEquals((signed.size - 8).toLong(), riffSize)

        // Ensure padding byte at end of odd EXIF chunk is 0x00 if odd
        val exifChunkOffset = findChunkOffset(signed, "EXIF")
        assertTrue(exifChunkOffset >= 12)
        val exifPayloadLen = u32le(signed, exifChunkOffset + 4).toInt()
        if (exifPayloadLen % 2 == 1) {
            assertEquals(0.toByte(), signed[exifChunkOffset + 8 + exifPayloadLen])
        }
    }

    @Test
    fun `scenario 5 - Arabic text, quotes, backslashes, and emojis survive write and read round-trip`() {
        val raw = TestMediaFixtures.buildStaticWebpBytes(512, 512, 128)
        val specialMeta = StickerMetadata(
            packName = """حزمة "ستيكرز" \ رائعة 😎🔥""",
            publisher = """أنس عبدالله "TG2WA" \ Studio 🇸🇦""",
            packId = "ar_pack_123"
        )
        val signed = WebpMetadataEditor.writeMetadata(raw, specialMeta)
        val readBack = WebpMetadataEditor.readMetadata(signed)
        assertEquals(specialMeta, readBack)
    }

    @Test
    fun `scenario 6 - null or blank packId automatically generates a valid UUID`() {
        val raw = TestMediaFixtures.buildStaticWebpBytes(512, 512, 128)

        val signedNull = WebpMetadataEditor.writeMetadata(raw, StickerMetadata("N", "P", null))
        val idNull = WebpMetadataEditor.readMetadata(signedNull)?.packId
        assertNotNull(idNull)
        assertTrue(idNull!!.isNotBlank())
        UUID.fromString(idNull) // throws if invalid UUID

        val signedBlank = WebpMetadataEditor.writeMetadata(raw, StickerMetadata("N", "P", "   "))
        val idBlank = WebpMetadataEditor.readMetadata(signedBlank)?.packId
        assertNotNull(idBlank)
        assertTrue(idBlank!!.isNotBlank())
        UUID.fromString(idBlank)
    }

    private fun buildStaticVp8lBytes(width: Int, height: Int, hasAlpha: Boolean): ByteArray {
        val payload = ByteArray(9)
        payload[0] = 0x2F.toByte()
        val bits = ((width - 1) and 0x3FFF) or
            (((height - 1) and 0x3FFF) shl 14) or
            (if (hasAlpha) (1 shl 28) else 0)
        payload[1] = (bits and 0xFF).toByte()
        payload[2] = ((bits ushr 8) and 0xFF).toByte()
        payload[3] = ((bits ushr 16) and 0xFF).toByte()
        payload[4] = ((bits ushr 24) and 0xFF).toByte()

        val body = ByteArrayOutputStream()
        body.write("VP8L".toByteArray(Charsets.US_ASCII))
        body.write(le32(payload.size))
        body.write(payload)
        if (payload.size % 2 == 1) body.write(0)

        val out = ByteArrayOutputStream()
        out.write("RIFF".toByteArray(Charsets.US_ASCII))
        out.write(le32(body.size() + 4))
        out.write("WEBP".toByteArray(Charsets.US_ASCII))
        out.write(body.toByteArray())
        return out.toByteArray()
    }

    private fun parseChunks(bytes: ByteArray): List<ParsedChunk> {
        val list = mutableListOf<ParsedChunk>()
        val end = minOf(bytes.size.toLong(), 8L + u32le(bytes, 4)).toInt()
        var p = 12
        while (p + 8 <= end) {
            val id = String(bytes, p, 4, Charsets.US_ASCII)
            val size = u32le(bytes, p + 4).toInt()
            val s = p + 8
            list += ParsedChunk(id, bytes.copyOfRange(s, s + size))
            p = s + size + (size and 1)
        }
        return list
    }

    private fun findChunkOffset(bytes: ByteArray, targetId: String): Int {
        var p = 12
        while (p + 8 <= bytes.size) {
            val id = String(bytes, p, 4, Charsets.US_ASCII)
            val size = u32le(bytes, p + 4).toInt()
            if (id == targetId) return p
            p = p + 8 + size + (size and 1)
        }
        return -1
    }

    private fun u32le(b: ByteArray, o: Int): Long =
        (b[o].toLong() and 0xFFL) or
            ((b[o + 1].toLong() and 0xFFL) shl 8) or
            ((b[o + 2].toLong() and 0xFFL) shl 16) or
            ((b[o + 3].toLong() and 0xFFL) shl 24)

    private fun le32(v: Int): ByteArray =
        byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())
}
