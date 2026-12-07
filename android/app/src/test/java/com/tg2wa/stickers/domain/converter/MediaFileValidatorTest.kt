package com.tg2wa.stickers.domain.converter

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MediaFileValidatorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `rejects fake webp containing PDF magic bytes`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val fakeWebp = File(tempFolder.root, "spoofed.webp").apply {
            writeBytes("%PDF-1.4\n%fake-pdf-content".toByteArray(Charsets.US_ASCII))
        }
        val uri = Uri.fromFile(fakeWebp)

        assertFalse(MediaFileValidator.isValidImageOrStickerBytes(fakeWebp.readBytes()))
        assertFalse(MediaFileValidator.isValidImageOrStickerFile(fakeWebp))
        assertFalse(MediaFileValidator.isValidImageOrSticker(context, uri))
        assertFalse(MediaFileValidator.isValidSupportedMedia(context, uri))
        assertEquals(LocalMediaKind.UNSUPPORTED, LocalMediaClassifier.classify(fakeWebp, "image/webp"))
    }

    @Test
    fun `rejects fake mp4 containing plain text or audio-only header`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val fakeMp4Text = File(tempFolder.root, "spoofed_text.mp4").apply {
            writeText("This is plain text pretending to be an MP4 video.")
        }
        val fakeMp4Audio = File(tempFolder.root, "spoofed_m4a.mp4").apply {
            // ID3 / MP3 audio header renamed to .mp4
            writeBytes(byteArrayOf(0x49, 0x44, 0x33, 0x03, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00))
        }

        assertFalse(MediaFileValidator.isValidVideoWithTrack(context, Uri.fromFile(fakeMp4Text)))
        assertFalse(MediaFileValidator.isValidVideoFileWithTrack(fakeMp4Text))
        assertFalse(MediaFileValidator.isValidSupportedMedia(context, Uri.fromFile(fakeMp4Text)))
        assertEquals(LocalMediaKind.UNSUPPORTED, LocalMediaClassifier.classify(fakeMp4Text, "video/mp4"))

        assertFalse(MediaFileValidator.isValidVideoWithTrack(context, Uri.fromFile(fakeMp4Audio)))
        assertFalse(MediaFileValidator.isValidVideoFileWithTrack(fakeMp4Audio))
        assertFalse(MediaFileValidator.isValidSupportedMedia(context, Uri.fromFile(fakeMp4Audio)))
        assertEquals(LocalMediaKind.UNSUPPORTED, LocalMediaClassifier.classify(fakeMp4Audio, "video/mp4"))
    }

    @Test
    fun `accepts genuine WebP, PNG, JPEG, and GIF magic-byte headers`() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        val validWebp = File(tempFolder.root, "real.webp").apply {
            writeBytes(TestMediaFixtures.buildStaticWebpBytes(512, 512, 64))
        }
        assertTrue(MediaFileValidator.isValidImageOrStickerFile(validWebp))
        assertTrue(MediaFileValidator.isValidImageOrSticker(context, Uri.fromFile(validWebp)))

        val validPng = File(tempFolder.root, "real.png").apply {
            writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0x00, 0x00, 0x00, 0x0D))
        }
        assertTrue(MediaFileValidator.isValidImageOrStickerFile(validPng))
        assertTrue(MediaFileValidator.isValidImageOrSticker(context, Uri.fromFile(validPng)))

        val validJpegHeader = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())
        assertTrue(MediaFileValidator.isValidImageOrStickerBytes(validJpegHeader))

        val validGifHeader = "GIF89a\u0001\u0000\u0001\u0000".toByteArray(Charsets.US_ASCII)
        assertTrue(MediaFileValidator.isValidImageOrStickerBytes(validGifHeader))

        val validTgs = File(tempFolder.root, "anim.tgs").apply {
            writeBytes(byteArrayOf(0x1F, 0x8B.toByte(), 0x08, 0x00, 0x01, 0x02))
        }
        assertTrue(MediaFileValidator.isValidTgsBytes(validTgs.readBytes()))
        assertTrue(MediaFileValidator.isValidTelegramOrStickerFile(validTgs))
        assertTrue(MediaFileValidator.isValidSupportedMedia(context, Uri.fromFile(validTgs)))

        val validWebm = File(tempFolder.root, "video.webm").apply {
            writeBytes(byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0x01, 0x02))
        }
        assertTrue(MediaFileValidator.isValidWebmBytes(validWebm.readBytes()))
        assertTrue(MediaFileValidator.isValidTelegramOrStickerFile(validWebm))
        assertTrue(MediaFileValidator.isValidSupportedMedia(context, Uri.fromFile(validWebm)))
    }

    @Test
    fun `handles missing or empty files gracefully without throwing`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val missing = File(tempFolder.root, "does_not_exist.webp")
        val empty = File(tempFolder.root, "empty.png").apply { createNewFile() }

        assertFalse(MediaFileValidator.isValidImageOrStickerFile(missing))
        assertFalse(MediaFileValidator.isValidImageOrSticker(context, Uri.fromFile(missing)))
        assertFalse(MediaFileValidator.isValidImageOrStickerFile(empty))
        assertFalse(MediaFileValidator.isValidVideoFileWithTrack(missing))
        assertFalse(MediaFileValidator.isValidSupportedMedia(context, Uri.fromFile(empty)))
    }
}
