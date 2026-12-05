package com.tg2wa.stickers.whatsapp

import android.app.Activity
import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.tg2wa.stickers.BuildConfig
import com.tg2wa.stickers.data.local.AppDatabase
import com.tg2wa.stickers.data.local.StickerEntity
import com.tg2wa.stickers.data.local.StickerPackEntity
import com.tg2wa.stickers.domain.converter.WhatsAppValidationSpec
import com.tg2wa.stickers.domain.model.StickerPack
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileNotFoundException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class StickerContentProviderAndExporterTest {

    @Before
    fun setUp() {
        AppDatabase.resetForTests()
    }

    @After
    fun tearDown() {
        AppDatabase.resetForTests()
    }

    @Test
    fun `provider returns exact WhatsApp metadata and stickers columns, mime types, and opens asset`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = AppDatabase.getInstance(context)
        val dao = db.stickerPackDao()

        val packDir = File(context.filesDir, "stickers/test_pack").apply { mkdirs() }
        File(packDir, "tray.png").writeBytes(byteArrayOf(1, 2, 3))
        File(packDir, "0.webp").writeBytes(byteArrayOf(4, 5, 6, 7))
        File(packDir, "1.webp").writeBytes(byteArrayOf(4, 5, 6, 7))
        File(packDir, "2.webp").writeBytes(byteArrayOf(4, 5, 6, 7))

        withContext(Dispatchers.IO) {
            dao.insertPackWithStickers(
                StickerPackEntity(
                    identifier = "test_pack",
                    name = "Test Pack",
                    publisher = "TG2WA",
                    trayImageFile = "tray.png",
                    imageDataVersion = "1",
                    avoidCache = false,
                    animatedStickerPack = true,
                    sourceTelegramName = "test_pack"
                ),
                listOf(
                    StickerEntity(packIdentifier = "test_pack", imageFileName = "0.webp", emojis = "🔥, 😂, 😎, 🎉"),
                    StickerEntity(packIdentifier = "test_pack", imageFileName = "1.webp", emojis = "😂"),
                    StickerEntity(packIdentifier = "test_pack", imageFileName = "2.webp", emojis = "😎")
                )
            )
            // Invalid pack (< 3 stickers) must be omitted from /metadata list
            dao.insertPackWithStickers(
                StickerPackEntity(
                    identifier = "invalid_small_pack",
                    name = "Invalid Small",
                    publisher = "TG2WA",
                    trayImageFile = "tray.png",
                    imageDataVersion = "1",
                    avoidCache = false,
                    animatedStickerPack = false,
                    sourceTelegramName = "invalid_small_pack"
                ),
                listOf(
                    StickerEntity(packIdentifier = "invalid_small_pack", imageFileName = "0.webp", emojis = "😀")
                )
            )
        }

        val controller = Robolectric.buildContentProvider(StickerContentProvider::class.java)
            .create()
        val provider = controller.get()
        val authority = "${BuildConfig.APPLICATION_ID}.stickercontentprovider"

        val providerInfo = context.packageManager.getProviderInfo(
            ComponentName(context, StickerContentProvider::class.java),
            PackageManager.GET_META_DATA
        )
        assertEquals(authority, providerInfo.authority)
        assertEquals(true, providerInfo.exported)
        assertEquals(true, providerInfo.enabled)
        assertEquals("com.whatsapp.sticker.READ", providerInfo.readPermission)

        withContext(Dispatchers.IO) {
            provider.query(Uri.parse("content://$authority/metadata"), null, null, null, null)?.use { cursor ->
                assertEquals(1, cursor.count)
                assertTrue(cursor.moveToFirst())
                assertEquals("test_pack", cursor.getString(0))
            } ?: error("Metadata list cursor was null")

            provider.query(Uri.parse("content://$authority/metadata/test_pack"), null, null, null, null)?.use { cursor ->
                assertArrayEquals(
                    arrayOf(
                        "sticker_pack_identifier",
                        "sticker_pack_name",
                        "sticker_pack_publisher",
                        "sticker_pack_icon",
                        "android_play_store_link",
                        "ios_app_store_link",
                        "sticker_pack_publisher_email",
                        "sticker_pack_publisher_website",
                        "sticker_pack_privacy_policy_website",
                        "sticker_pack_license_agreement_website",
                        "image_data_version",
                        "whatsapp_will_not_cache_stickers",
                        "animated_sticker_pack"
                    ),
                    cursor.columnNames
                )
                assertArrayEquals(StickerContentProvider.METADATA_COLUMNS, cursor.columnNames)
                assertEquals(13, cursor.columnCount)
                assertTrue(cursor.moveToFirst())
                assertTrue(WhatsAppValidationSpec.IDENTIFIER_REGEX.matches(cursor.getString(0)))
                assertEquals("test_pack", cursor.getString(0))
                assertEquals("Test Pack", cursor.getString(1))
                assertEquals("TG2WA", cursor.getString(2))
                assertEquals("tray.png", cursor.getString(3))
                assertEquals("1", cursor.getString(10))
                assertEquals(Cursor.FIELD_TYPE_STRING, cursor.getType(10))
                assertEquals(0, cursor.getInt(11))
                assertEquals(Cursor.FIELD_TYPE_INTEGER, cursor.getType(11))
                assertEquals(1, cursor.getInt(12))
                assertEquals(Cursor.FIELD_TYPE_INTEGER, cursor.getType(12))
            } ?: error("Metadata cursor was null")

            provider.query(Uri.parse("content://$authority/stickers/test_pack"), null, null, null, null)?.use { cursor ->
                assertArrayEquals(StickerContentProvider.STICKERS_COLUMNS, cursor.columnNames)
                assertEquals(3, cursor.count)
                assertTrue(cursor.moveToFirst())
                assertEquals("0.webp", cursor.getString(0))
                assertEquals("🔥,😂,😎", cursor.getString(1))
            } ?: error("Stickers cursor was null")

            assertEquals(
                "image/png",
                provider.getType(Uri.parse("content://$authority/stickers_asset/test_pack/tray.png"))
            )
            assertEquals(
                "image/webp",
                provider.getType(Uri.parse("content://$authority/stickers_asset/test_pack/0.webp"))
            )

            val trayAfd = provider.openAssetFile(
                Uri.parse("content://$authority/stickers_asset/test_pack/tray.png"),
                "r"
            )
            assertNotNull(trayAfd)
            assertEquals(3L, trayAfd!!.length)
            trayAfd.close()

            val afd = provider.openAssetFile(
                Uri.parse("content://$authority/stickers_asset/test_pack/0.webp"),
                "r"
            )
            assertNotNull(afd)
            assertEquals(4L, afd!!.length)
            afd.close()

            val pfd = provider.openFile(
                Uri.parse("content://$authority/stickers_asset/test_pack/0.webp"),
                "r"
            )
            assertNotNull(pfd)
            pfd!!.close()

            var traversalRejected = false
            try {
                provider.openAssetFile(
                    Uri.parse("content://$authority/stickers_asset/test_pack/..%2F..%2Fsecret"),
                    "r"
                )
            } catch (_: FileNotFoundException) {
                traversalRejected = true
            }
            assertTrue(traversalRejected)
        }
    }

    @Test
    fun `exporter creates valid ENABLE_STICKER_PACK intent with targetPackage and parses validation_error`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pack = StickerPack(
            identifier = "my_pack_1",
            name = "My Pack",
            publisher = "TG2WA",
            trayImageFile = "tray.png",
            trayImagePath = "/tmp/tray.png",
            imageDataVersion = "1",
            avoidCache = false,
            animatedStickerPack = false,
            sourceTelegramName = "my_pack",
            createdAt = 1L,
            stickers = emptyList()
        )

        val intent = WhatsAppExporter.createExportIntent(context, pack, WhitelistCheck.SMB_WHATSAPP_PACKAGE_NAME)
        assertEquals(WhatsAppExporter.ACTION_ENABLE_STICKER_PACK, intent.action)
        assertEquals(WhitelistCheck.SMB_WHATSAPP_PACKAGE_NAME, intent.`package`)
        assertEquals("my_pack_1", intent.getStringExtra(WhatsAppExporter.EXTRA_STICKER_PACK_ID))
        assertEquals("${context.packageName}.stickercontentprovider", intent.getStringExtra(WhatsAppExporter.EXTRA_STICKER_PACK_AUTHORITY))
        assertEquals("My Pack", intent.getStringExtra(WhatsAppExporter.EXTRA_STICKER_PACK_NAME))

        assertEquals(WhatsAppExportResult.Added, WhatsAppExporter.parseResult(Activity.RESULT_OK, null))
        val errIntent = Intent().putExtra(WhatsAppExporter.EXTRA_VALIDATION_ERROR, "file size > 100KB")
        assertEquals(
            WhatsAppExportResult.ValidationError("file size > 100KB"),
            WhatsAppExporter.parseResult(Activity.RESULT_CANCELED, errIntent)
        )
    }

    @Test
    fun `provider serves only selected stickers in order and excludes packs with fewer than 3 selected`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = AppDatabase.getInstance(context)
        val dao = db.stickerPackDao()

        withContext(Dispatchers.IO) {
            dao.insertPackWithStickers(
                StickerPackEntity(
                    identifier = "selective_pack",
                    name = "Selective",
                    publisher = "TG2WA",
                    trayImageFile = "tray.png",
                    imageDataVersion = "2",
                    avoidCache = false,
                    animatedStickerPack = false,
                    sourceTelegramName = "selective_pack"
                ),
                listOf(
                    StickerEntity(packIdentifier = "selective_pack", imageFileName = "0.webp", emojis = "😀", isSelected = true),
                    StickerEntity(packIdentifier = "selective_pack", imageFileName = "1.webp", emojis = "😂", isSelected = false),
                    StickerEntity(packIdentifier = "selective_pack", imageFileName = "2.webp", emojis = "😎", isSelected = true),
                    StickerEntity(packIdentifier = "selective_pack", imageFileName = "3.webp", emojis = "🔥", isSelected = true)
                )
            )
            dao.insertPackWithStickers(
                StickerPackEntity(
                    identifier = "below_min_selected",
                    name = "Too Few Selected",
                    publisher = "TG2WA",
                    trayImageFile = "tray.png",
                    imageDataVersion = "1",
                    avoidCache = false,
                    animatedStickerPack = false,
                    sourceTelegramName = "below_min_selected"
                ),
                listOf(
                    StickerEntity(packIdentifier = "below_min_selected", imageFileName = "0.webp", emojis = "😀", isSelected = true),
                    StickerEntity(packIdentifier = "below_min_selected", imageFileName = "1.webp", emojis = "😂", isSelected = true),
                    StickerEntity(packIdentifier = "below_min_selected", imageFileName = "2.webp", emojis = "😎", isSelected = false)
                )
            )
        }

        val controller = Robolectric.buildContentProvider(StickerContentProvider::class.java).create()
        val provider = controller.get()
        val authority = "${BuildConfig.APPLICATION_ID}.stickercontentprovider"

        withContext(Dispatchers.IO) {
            provider.query(Uri.parse("content://$authority/metadata"), null, null, null, null)?.use { cursor ->
                assertEquals(1, cursor.count)
                assertTrue(cursor.moveToFirst())
                assertEquals("selective_pack", cursor.getString(0))
            } ?: error("Metadata list cursor was null")

            provider.query(Uri.parse("content://$authority/stickers/selective_pack"), null, null, null, null)?.use { cursor ->
                assertEquals(3, cursor.count)
                val files = mutableListOf<String>()
                while (cursor.moveToNext()) {
                    files += cursor.getString(0)
                }
                assertEquals(listOf("0.webp", "2.webp", "3.webp"), files)
            } ?: error("Stickers cursor was null")
        }
    }
}
