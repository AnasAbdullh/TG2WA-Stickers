package com.tg2wa.stickers.domain.splitter

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PackSplitterTest {

    private fun makeCandidates(count: Int, isAnimated: Boolean, prefix: String = "s"): List<SplitCandidate<String>> =
        (1..count).map { SplitCandidate(isAnimated = isAnimated, payload = "$prefix$it") }

    @Test
    fun `2 stickers is flagged as TOO_FEW_STICKERS`() {
        val result = PackSplitter.split("SmallPack", "Small Pack", makeCandidates(2, isAnimated = false))
        assertTrue(result.chunks.isEmpty())
        assertEquals(1, result.rejected.size)
        assertEquals(SplitRejectionReason.TOO_FEW_STICKERS, result.rejected.first().reason)
        assertEquals(2, result.rejected.first().items.size)
    }

    @Test
    fun `3 stickers creates single valid pack`() {
        val result = PackSplitter.split("MinPack", "Min Pack", makeCandidates(3, isAnimated = true))
        assertTrue(result.rejected.isEmpty())
        assertEquals(1, result.chunks.size)
        assertEquals("MinPack", result.chunks[0].identifier)
        assertEquals("Min Pack", result.chunks[0].name)
        assertEquals(3, result.chunks[0].items.size)
        assertTrue(result.chunks[0].animatedStickerPack)
    }

    @Test
    fun `30 stickers stays single pack`() {
        val result = PackSplitter.split("ThirtyPack", "Thirty Pack", makeCandidates(30, isAnimated = false))
        assertTrue(result.rejected.isEmpty())
        assertEquals(1, result.chunks.size)
        assertEquals(30, result.chunks[0].items.size)
        assertFalse(result.chunks[0].animatedStickerPack)
    }

    @Test
    fun `31 stickers splits into 28 and 3`() {
        val result = PackSplitter.split("Pack31", "Pack 31", makeCandidates(31, isAnimated = true))
        assertTrue(result.rejected.isEmpty())
        assertEquals(2, result.chunks.size)
        assertEquals(listOf(28, 3), result.chunks.map { it.items.size })
        assertEquals(listOf("Pack31_p1", "Pack31_p2"), result.chunks.map { it.identifier })
        assertEquals(listOf("Pack 31 (1/2)", "Pack 31 (2/2)"), result.chunks.map { it.name })
        // Preserves original sticker order across split boundary
        assertEquals("s28", result.chunks[0].items.last().payload)
        assertEquals("s29", result.chunks[1].items.first().payload)
        assertEquals("s31", result.chunks[1].items.last().payload)
    }

    @Test
    fun `32 stickers splits into 29 and 3`() {
        val result = PackSplitter.split("Pack32", "Pack 32", makeCandidates(32, isAnimated = false))
        assertEquals(listOf(29, 3), result.chunks.map { it.items.size })
    }

    @Test
    fun `60 stickers splits into 30 and 30`() {
        val result = PackSplitter.split("Pack60", "Pack 60", makeCandidates(60, isAnimated = true))
        assertEquals(listOf(30, 30), result.chunks.map { it.items.size })
    }

    @Test
    fun `61 stickers splits into 30, 28, and 3`() {
        val result = PackSplitter.split("Pack61", "Pack 61", makeCandidates(61, isAnimated = true))
        assertEquals(listOf(30, 28, 3), result.chunks.map { it.items.size })
        assertEquals(listOf("Pack61_p1", "Pack61_p2", "Pack61_p3"), result.chunks.map { it.identifier })
    }

    @Test
    fun `mixed static and animated separates into distinct packs when both have at least 3`() {
        val items = makeCandidates(5, isAnimated = true, prefix = "a") +
            makeCandidates(4, isAnimated = false, prefix = "s")
        val result = PackSplitter.split("MixedPack", "Mixed Pack", items)
        assertTrue(result.rejected.isEmpty())
        assertEquals(2, result.chunks.size)

        val animChunk = result.chunks.first { it.animatedStickerPack }
        val staticChunk = result.chunks.first { !it.animatedStickerPack }
        assertEquals("MixedPack_anim", animChunk.identifier)
        assertEquals(5, animChunk.items.size)
        assertEquals("MixedPack_static", staticChunk.identifier)
        assertEquals(4, staticChunk.items.size)
    }

    @Test
    fun `1 or 2 static stickers in animated pack are promoted so they are not discarded`() {
        val items = makeCandidates(10, isAnimated = true, prefix = "a") +
            makeCandidates(2, isAnimated = false, prefix = "s")
        val result = PackSplitter.split("MostlyAnim", "Mostly Anim", items, promoteMinorStaticToAnimated = true)
        assertTrue(result.rejected.isEmpty())
        assertEquals(1, result.chunks.size)
        assertTrue(result.chunks[0].animatedStickerPack)
        assertEquals(12, result.chunks[0].items.size)
        assertEquals(2, result.chunks[0].items.count { it.promotedFromStatic })
    }

    @Test
    fun `1 or 2 animated stickers in static pack are separated and flagged if under min`() {
        val items = makeCandidates(10, isAnimated = false, prefix = "s") +
            makeCandidates(2, isAnimated = true, prefix = "a")
        val result = PackSplitter.split("MostlyStatic", "Mostly Static", items)
        assertEquals(1, result.chunks.size)
        assertFalse(result.chunks[0].animatedStickerPack)
        assertEquals(10, result.chunks[0].items.size)
        assertEquals(1, result.rejected.size)
        assertTrue(result.rejected[0].animatedStickerPack)
        assertEquals(2, result.rejected[0].items.size)
    }

    @Test
    fun `identifier respects 128 char WhatsApp limit and allowed characters`() {
        val longName = "Very_Long_Pack_Name_" + "x".repeat(150) + "!!!"
        val result = PackSplitter.split(longName, "Title", makeCandidates(35, isAnimated = true))
        assertEquals(2, result.chunks.size)
        val idRegex = Regex("^[a-zA-Z0-9_.\\-\\s]+$")
        result.chunks.forEach { chunk ->
            assertTrue("Identifier too long: ${chunk.identifier.length}", chunk.identifier.length in 1..128)
            assertTrue("Invalid chars in ${chunk.identifier}", idRegex.matches(chunk.identifier))
        }
    }
}
