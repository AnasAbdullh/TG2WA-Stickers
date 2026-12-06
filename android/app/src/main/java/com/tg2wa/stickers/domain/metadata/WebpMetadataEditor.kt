package com.tg2wa.stickers.domain.metadata

import java.io.ByteArrayOutputStream
import java.util.UUID

data class StickerMetadata(val packName: String?, val publisher: String?, val packId: String?)

object WebpMetadataEditor {

    private class Chunk(val id: String, val payload: ByteArray)

    private const val FLAG_ANIM = 0x02
    private const val FLAG_EXIF = 0x08
    private const val FLAG_ALPHA = 0x10

    fun isWebp(b: ByteArray) = b.size >= 12 &&
        String(b, 0, 4, Charsets.US_ASCII) == "RIFF" &&
        String(b, 8, 4, Charsets.US_ASCII) == "WEBP"

    fun isAnimated(b: ByteArray): Boolean = parse(b).any { it.id == "ANIM" || it.id == "ANMF" }

    fun readMetadata(bytes: ByteArray): StickerMetadata? {
        val exif = parse(bytes).firstOrNull { it.id == "EXIF" }?.payload ?: return null
        val start = exif.indexOf('{'.code.toByte())
        if (start < 0) return null
        val json = String(exif, start, exif.size - start, Charsets.UTF_8)
        fun field(k: String) = Regex("\"$k\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"")
            .find(json)?.groupValues?.get(1)?.let(::unescape)
        val md = StickerMetadata(
            field("sticker-pack-name"), field("sticker-pack-publisher"), field("sticker-pack-id")
        )
        return if (md.packName == null && md.publisher == null && md.packId == null) null else md
    }

    /** Zero re-encode: only container chunks are touched. */
    fun writeMetadata(
        bytes: ByteArray,
        meta: StickerMetadata,
        androidLink: String = "",
        iosLink: String = "",
    ): ByteArray {
        val chunks = parse(bytes).toMutableList()
        chunks.removeAll { it.id == "EXIF" }

        var vp8x = chunks.firstOrNull { it.id == "VP8X" }
        if (vp8x == null) {
            val (w, h, alpha) = dimensions(chunks)
            var flags = FLAG_EXIF
            if (alpha) flags = flags or FLAG_ALPHA
            vp8x = Chunk("VP8X", ByteArray(10).also {
                it[0] = flags.toByte()
                put24(it, 4, w - 1); put24(it, 7, h - 1)
            })
            chunks.add(0, vp8x)
        } else {
            vp8x.payload[0] = (vp8x.payload[0].toInt() or FLAG_EXIF).toByte()
        }

        val resolvedMeta = if (meta.packId.isNullOrBlank()) {
            meta.copy(packId = UUID.randomUUID().toString())
        } else meta

        val exif = Chunk("EXIF", buildExif(resolvedMeta, androidLink, iosLink))
        val xmpIdx = chunks.indexOfFirst { it.id == "XMP " }
        if (xmpIdx >= 0) chunks.add(xmpIdx, exif) else chunks.add(exif)

        val body = ByteArrayOutputStream()
        for (c in chunks) {
            body.write(c.id.toByteArray(Charsets.US_ASCII))
            body.write(le32(c.payload.size))
            body.write(c.payload)
            if (c.payload.size % 2 == 1) body.write(0)
        }
        val out = ByteArrayOutputStream()
        out.write("RIFF".toByteArray()); out.write(le32(body.size() + 4))
        out.write("WEBP".toByteArray()); out.write(body.toByteArray())
        return out.toByteArray()
    }

    // ---- internals ----

    private fun buildExif(m: StickerMetadata, a: String, i: String): ByteArray {
        val json = """{"sticker-pack-id":"${esc(m.packId.orEmpty())}",""" +
            """"sticker-pack-name":"${esc(m.packName.orEmpty())}",""" +
            """"sticker-pack-publisher":"${esc(m.publisher.orEmpty())}",""" +
            """"android-app-store-link":"${esc(a)}","ios-app-store-link":"${esc(i)}"}"""
        val j = json.toByteArray(Charsets.UTF_8)
        val o = ByteArrayOutputStream()
        o.write(byteArrayOf(0x49, 0x49, 0x2A, 0x00, 0x08, 0x00, 0x00, 0x00)) // TIFF LE header
        o.write(byteArrayOf(0x01, 0x00))                                     // 1 IFD entry
        o.write(byteArrayOf(0x41, 0x57, 0x07, 0x00))                         // tag 0x5741, UNDEFINED
        o.write(le32(j.size)); o.write(le32(22))                             // count, data offset
        o.write(j)
        return o.toByteArray()
    }

    private fun parse(b: ByteArray): List<Chunk> {
        require(isWebp(b)) { "Not a RIFF/WEBP file" }
        val end = minOf(b.size.toLong(), 8L + u32(b, 4)).toInt()
        val list = ArrayList<Chunk>()
        var p = 12
        while (p + 8 <= end) {
            val id = String(b, p, 4, Charsets.US_ASCII)
            val size = u32(b, p + 4).toInt()
            val s = p + 8
            if (size < 0 || s + size > b.size) break
            list.add(Chunk(id, b.copyOfRange(s, s + size)))
            p = s + size + (size and 1)
        }
        return list
    }

    private fun dimensions(chunks: List<Chunk>): Triple<Int, Int, Boolean> {
        val hasAlph = chunks.any { it.id == "ALPH" }
        chunks.firstOrNull { it.id == "VP8L" }?.payload?.let { p ->
            require(p.size >= 5 && p[0] == 0x2F.toByte()) { "Bad VP8L" }
            val v = u32(p, 1)
            return Triple(((v and 0x3FFF) + 1).toInt(), (((v shr 14) and 0x3FFF) + 1).toInt(), ((v shr 28) and 1L) == 1L)
        }
        chunks.firstOrNull { it.id == "VP8 " }?.payload?.let { p ->
            require(p.size >= 10) { "Bad VP8" }
            val w = ((p[6].toInt() and 0xFF) or ((p[7].toInt() and 0x3F) shl 8))
            val h = ((p[8].toInt() and 0xFF) or ((p[9].toInt() and 0x3F) shl 8))
            return Triple(w, h, hasAlph)
        }
        error("No VP8/VP8L bitstream found")
    }

    private fun u32(b: ByteArray, o: Int): Long =
        (b[o].toLong() and 0xFF) or ((b[o + 1].toLong() and 0xFF) shl 8) or
            ((b[o + 2].toLong() and 0xFF) shl 16) or ((b[o + 3].toLong() and 0xFF) shl 24)

    private fun le32(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())
    private fun put24(a: ByteArray, o: Int, v: Int) {
        a[o] = v.toByte(); a[o + 1] = (v shr 8).toByte(); a[o + 2] = (v shr 16).toByte()
    }

    private fun esc(s: String) = buildString {
        for (c in s) when {
            c == '"' -> append("\\\""); c == '\\' -> append("\\\\")
            c < ' ' -> append("\\u%04x".format(c.code)); else -> append(c)
        }
    }

    private fun unescape(s: String) = Regex("\\\\(u[0-9a-fA-F]{4}|.)").replace(s) {
        val t = it.groupValues[1]
        when {
            t.length == 5 -> t.substring(1).toInt(16).toChar().toString()
            t == "n" -> "\n"; t == "t" -> "\t"; t == "r" -> "\r"
            else -> t
        }
    }
}
