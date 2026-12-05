package com.tg2wa.stickers.domain.converter

import java.io.ByteArrayOutputStream
import java.io.File

internal object TestMediaFixtures {

    fun buildStaticWebpBytes(width: Int = 512, height: Int = 512, totalMinSize: Int = 64): ByteArray {
        val vp8Payload = ByteArray(10)
        // Start code 0x9D 0x01 0x2A at bytes 3..5
        vp8Payload[3] = 0x9D.toByte()
        vp8Payload[4] = 0x01.toByte()
        vp8Payload[5] = 0x2A.toByte()
        writeU16LE(vp8Payload, 6, width and 0x3FFF)
        writeU16LE(vp8Payload, 8, height and 0x3FFF)

        val chunks = ByteArrayOutputStream()
        writeChunk(chunks, "VP8 ", vp8Payload)
        val padBytes = (totalMinSize - 12 - chunks.size() - 8).coerceAtLeast(0)
        if (padBytes > 0) {
            writeChunk(chunks, "JUNK", ByteArray(padBytes))
        }
        return wrapRiffWebp(chunks.toByteArray())
    }

    fun buildAnimatedWebpBytes(
        width: Int = 512,
        height: Int = 512,
        frameDurationsMs: List<Int> = listOf(67, 67, 67),
        includeAnimChunk: Boolean = true,
        includeVp8xAnimFlag: Boolean = true,
        loopCount: Int = 0,
        targetSize: Int = 0
    ): ByteArray {
        val chunks = ByteArrayOutputStream()

        val vp8x = ByteArray(10)
        vp8x[0] = if (includeVp8xAnimFlag) 0x02 else 0x00
        writeU24LE(vp8x, 4, width - 1)
        writeU24LE(vp8x, 7, height - 1)
        writeChunk(chunks, "VP8X", vp8x)

        if (includeAnimChunk) {
            val anim = ByteArray(6)
            writeU16LE(anim, 4, loopCount)
            writeChunk(chunks, "ANIM", anim)
        }

        for (dur in frameDurationsMs) {
            val anmf = ByteArray(16)
            writeU24LE(anmf, 6, width - 1)
            writeU24LE(anmf, 9, height - 1)
            writeU24LE(anmf, 12, dur)
            writeChunk(chunks, "ANMF", anmf)
        }

        val currentLen = 12 + chunks.size()
        if (targetSize > currentLen + 8) {
            writeChunk(chunks, "JUNK", ByteArray(targetSize - currentLen - 8))
        }

        return wrapRiffWebp(chunks.toByteArray())
    }

    fun buildPngBytes(width: Int = 96, height: Int = 96, targetSize: Int = 64): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        val ihdr = ByteArray(13)
        writeU32BE(ihdr, 0, width)
        writeU32BE(ihdr, 4, height)
        ihdr[8] = 8
        ihdr[9] = 6
        val ihdrLen = ByteArray(4)
        writeU32BE(ihdrLen, 0, ihdr.size)
        out.write(ihdrLen)
        out.write("IHDR".toByteArray(Charsets.US_ASCII))
        out.write(ihdr)
        out.write(ByteArray(4)) // CRC placeholder

        if (targetSize > out.size() + 12) {
            val extra = ByteArray(targetSize - out.size() - 12)
            val lenBytes = ByteArray(4)
            writeU32BE(lenBytes, 0, extra.size)
            out.write(lenBytes)
            out.write("tEXt".toByteArray(Charsets.US_ASCII))
            out.write(extra)
            out.write(ByteArray(4))
        }
        return out.toByteArray()
    }

    fun writeStaticWebp(file: File, width: Int = 512, height: Int = 512, size: Int = 64): File {
        file.parentFile?.mkdirs()
        file.writeBytes(buildStaticWebpBytes(width, height, size))
        return file
    }

    fun writeAnimatedWebp(
        file: File,
        width: Int = 512,
        height: Int = 512,
        frameDurationsMs: List<Int> = listOf(67, 67, 67),
        targetSize: Int = 0
    ): File {
        file.parentFile?.mkdirs()
        file.writeBytes(
            buildAnimatedWebpBytes(
                width = width,
                height = height,
                frameDurationsMs = frameDurationsMs,
                targetSize = targetSize
            )
        )
        return file
    }

    private fun wrapRiffWebp(payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(12 + payload.size)
        out.write("RIFF".toByteArray(Charsets.US_ASCII))
        val riffSize = ByteArray(4)
        writeU32LE(riffSize, 0, 4L + payload.size)
        out.write(riffSize)
        out.write("WEBP".toByteArray(Charsets.US_ASCII))
        out.write(payload)
        return out.toByteArray()
    }

    private fun writeChunk(out: ByteArrayOutputStream, fourCc: String, data: ByteArray) {
        out.write(fourCc.toByteArray(Charsets.US_ASCII))
        val sizeBytes = ByteArray(4)
        writeU32LE(sizeBytes, 0, data.size.toLong())
        out.write(sizeBytes)
        out.write(data)
        if ((data.size and 1) == 1) {
            out.write(0)
        }
    }

    private fun writeU16LE(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = (value and 0xFF).toByte()
        buf[offset + 1] = ((value ushr 8) and 0xFF).toByte()
    }

    private fun writeU24LE(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = (value and 0xFF).toByte()
        buf[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        buf[offset + 2] = ((value ushr 16) and 0xFF).toByte()
    }

    private fun writeU32LE(buf: ByteArray, offset: Int, value: Long) {
        buf[offset] = (value and 0xFFL).toByte()
        buf[offset + 1] = ((value ushr 8) and 0xFFL).toByte()
        buf[offset + 2] = ((value ushr 16) and 0xFFL).toByte()
        buf[offset + 3] = ((value ushr 24) and 0xFFL).toByte()
    }

    private fun writeU32BE(buf: ByteArray, offset: Int, value: Int) {
        buf[offset] = ((value ushr 24) and 0xFF).toByte()
        buf[offset + 1] = ((value ushr 16) and 0xFF).toByte()
        buf[offset + 2] = ((value ushr 8) and 0xFF).toByte()
        buf[offset + 3] = (value and 0xFF).toByte()
    }
}
