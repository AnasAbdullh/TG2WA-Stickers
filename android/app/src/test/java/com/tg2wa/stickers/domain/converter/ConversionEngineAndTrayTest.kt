package com.tg2wa.stickers.domain.converter

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.core.app.ApplicationProvider
import com.tg2wa.stickers.data.local.AppDatabase
import com.tg2wa.stickers.data.local.StickerPackEntity
import com.tg2wa.stickers.data.remote.DownloadedSticker
import com.tg2wa.stickers.data.remote.ProxyApiClient
import com.tg2wa.stickers.data.remote.dto.TelegramPackDto
import com.tg2wa.stickers.data.remote.dto.TelegramStickerDto
import com.tg2wa.stickers.data.repository.StickerPackRepository
import com.tg2wa.stickers.domain.model.StickerFormat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ConversionEngineAndTrayTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Before
    fun setUp() {
        AppDatabase.resetForTests()
    }

    @After
    fun tearDown() {
        AppDatabase.resetForTests()
    }

    @Test
    fun `TrayIconGenerator always creates 96x96 PNG within 48 KB and never tray_webp`() = runBlocking {
        val sticker = File(tempFolder.root, "0.webp")
        val bmp = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        val paint = Paint().apply { color = Color.MAGENTA }
        canvas.drawCircle(256f, 256f, 200f, paint)
        sticker.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()

        val outDir = File(tempFolder.root, "pack_tray")
        val generator = TrayIconGenerator(tempFolder.root, FfmpegRunner { FfmpegExecutionResult(false, 1, "") })
        val result = generator.generate(sticker, isAnimated = false, outputDir = outDir)

        assertTrue(result.isSuccess)
        val trayFile = result.getOrThrow()
        assertEquals("tray.png", trayFile.name)
        assertFalse(File(outDir, "tray.webp").exists())
        assertTrue(WhatsAppValidationSpec.isValidTrayIcon(trayFile))
    }

    @Test
    fun `WebmVideoConverter single-frame rescue writes frame_0 and frame_1 PNGs with alpha 1 and 2 at pixel 0_0`() = runBlocking {
        val input = File(tempFolder.root, "1.webm").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val output = File(tempFolder.root, "1.webp")
        var pixel0 = 0
        var pixel1 = 0
        var capturedPattern = ""

        val converter = WebmVideoConverter(
            ffmpegRunner = FfmpegRunner { args ->
                val list = args.toList()
                val outFile = File(list.last())
                when {
                    list.contains("-frames:v") -> {
                        val bmp = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(Color.TRANSPARENT)
                        val c = Canvas(bmp)
                        c.drawCircle(256f, 256f, 150f, Paint().apply { color = Color.RED })
                        outFile.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                        bmp.recycle()
                    }
                    list.contains("-framerate") -> {
                        capturedPattern = list[list.indexOf("-i") + 1]
                        val f0 = File(capturedPattern.replace("%d", "0"))
                        val f1 = File(capturedPattern.replace("%d", "1"))
                        assertTrue(f0.exists())
                        assertTrue(f1.exists())
                        val b0 = BitmapFactory.decodeFile(f0.absolutePath)
                        val b1 = BitmapFactory.decodeFile(f1.absolutePath)
                        pixel0 = b0.getPixel(0, 0)
                        pixel1 = b1.getPixel(0, 0)
                        b0.recycle()
                        b1.recycle()
                        TestMediaFixtures.writeAnimatedWebp(outFile, frameDurationsMs = listOf(500, 500), targetSize = 60_000)
                    }
                    else -> {
                        TestMediaFixtures.writeStaticWebp(outFile, width = 512, height = 512, size = 30_000)
                    }
                }
                FfmpegExecutionResult(true, 0, "")
            },
            tempRootDir = tempFolder.root
        )

        val result = converter.convert(input, output)
        assertTrue(result.isSuccess)
        assertTrue(capturedPattern.endsWith("frame_%d.png"))
        assertEquals(Color.argb(1, 0, 0, 0), pixel0)
        assertEquals(Color.argb(2, 255, 255, 255), pixel1)
        assertTrue(WhatsAppValidationSpec.isValidAnimatedSticker(output))
    }

    @Test
    fun `WebmVideoConverter rescue falls back to BitmapFactory when FFmpeg cannot decode disguised image`() = runBlocking {
        val input = File(tempFolder.root, "disguised.webm")
        val bmp = Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.BLUE)
        input.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()

        val output = File(tempFolder.root, "disguised.webp")
        var encodeRan = false

        val converter = WebmVideoConverter(
            ffmpegRunner = FfmpegRunner { args ->
                val list = args.toList()
                if (list.contains("-framerate")) {
                    encodeRan = true
                    TestMediaFixtures.writeAnimatedWebp(File(list.last()), frameDurationsMs = listOf(500, 500), targetSize = 60_000)
                    FfmpegExecutionResult(true, 0, "")
                } else {
                    FfmpegExecutionResult(false, 1, "Invalid data found when processing input")
                }
            },
            tempRootDir = tempFolder.root
        )

        val result = converter.convert(input, output)
        assertTrue(result.isSuccess)
        assertTrue(encodeRan)
        assertTrue(WhatsAppValidationSpec.isValidAnimatedSticker(output))
    }

    @Test
    fun `ConversionEngine splits AFTER conversion so 31 inputs with 1 failure become 1 pack of 30`() = runBlocking {
        val permanentRoot = File(tempFolder.root, "stickers").apply { mkdirs() }
        val inputDir = File(tempFolder.root, "inputs").apply { mkdirs() }

        val ffmpegRunner = FfmpegRunner { args ->
            val outFile = File(args.last())
            if (outFile.name.startsWith("30.")) {
                FfmpegExecutionResult(false, 1, "Simulated corrupt webm")
            } else {
                TestMediaFixtures.writeAnimatedWebp(outFile, targetSize = 50_000)
                FfmpegExecutionResult(true, 0, "")
            }
        }

        val engine = ConversionEngine(
            staticWebpConverter = StaticWebpConverter(ffmpegRunner, tempFolder.root),
            webmVideoConverter = WebmVideoConverter(ffmpegRunner),
            tgsVectorConverter = TgsVectorConverter(tempFolder.root, ffmpegRunner),
            trayIconGenerator = TrayIconGenerator(
                tempFolder.root,
                FfmpegRunner { args ->
                    val target = File(args.last())
                    val b = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
                    b.eraseColor(Color.CYAN)
                    target.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    b.recycle()
                    FfmpegExecutionResult(true, 0, "")
                }
            ),
            permanentStickersRoot = permanentRoot,
            conversionConcurrency = 3
        )

        val downloaded = (0 until 31).map { idx ->
            val f = File(inputDir, "$idx.webm").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            DownloadedSticker(
                dto = TelegramStickerDto(
                    fileId = "id_$idx",
                    fileUniqueId = "uniq_$idx",
                    emoji = "😂",
                    isAnimated = false,
                    isVideo = true
                ),
                format = StickerFormat.VIDEO_WEBM,
                file = f
            )
        }

        val output = engine.convertAndPackage(
            tgName = "RebalancePack",
            tgTitle = "Rebalance Pack",
            downloadedStickers = downloaded,
            onConvertProgress = { _, _ -> },
            onValidating = {}
        )

        assertEquals(1, output.packs.size)
        assertEquals(30, output.packs[0].stickers.size)
        assertEquals(1, output.skippedCount)
        assertNotNull(output.warningMessage)
        output.stagingRoot?.deleteRecursively()
        Unit
    }

    @Test
    fun `StickerPackRepository replaces previous split parts atomically on re-import`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = AppDatabase.getInstance(context)
        val dao = db.stickerPackDao()

        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return MockResponse().setResponseCode(200).setBody("webmbytes")
            }
        }
        server.start()

        try {
            val permanentRoot = File(context.filesDir, "stickers").apply { mkdirs() }
            val oldDir1 = File(permanentRoot, "ShrinkPack_p1").apply { mkdirs() }
            File(oldDir1, "old.webp").writeBytes(byteArrayOf(1))
            val oldDir2 = File(permanentRoot, "ShrinkPack_p2").apply { mkdirs() }
            File(oldDir2, "old.webp").writeBytes(byteArrayOf(1))

            val runner = FfmpegRunner { args ->
                val target = File(args.last())
                if (target.extension == "png") {
                    val b = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
                    b.eraseColor(Color.GREEN)
                    target.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
                    b.recycle()
                } else {
                    TestMediaFixtures.writeAnimatedWebp(target, targetSize = 40_000)
                }
                FfmpegExecutionResult(true, 0, "")
            }

            val engine = ConversionEngine(
                staticWebpConverter = StaticWebpConverter(runner, tempFolder.root),
                webmVideoConverter = WebmVideoConverter(runner),
                tgsVectorConverter = TgsVectorConverter(tempFolder.root, runner),
                trayIconGenerator = TrayIconGenerator(tempFolder.root, runner),
                permanentStickersRoot = permanentRoot
            )

            val repo = StickerPackRepository(context, dao, ProxyApiClient(), engine)

            val dto = TelegramPackDto(
                name = "ShrinkPack",
                title = "Shrink Pack",
                stickers = (1..4).map { idx ->
                    TelegramStickerDto(
                        fileId = "CAACAgQAAxk00$idx",
                        fileUniqueId = "u$idx",
                        emoji = "😎",
                        isAnimated = false,
                        isVideo = true
                    )
                }
            )

            withContext(Dispatchers.IO) {
                dao.replacePacksForSource(
                    "ShrinkPack",
                    listOf(
                        StickerPackEntity(
                            identifier = "ShrinkPack_p1",
                            name = "Old 1",
                            publisher = "TG2WA",
                            trayImageFile = "tray.png",
                            animatedStickerPack = true,
                            sourceTelegramName = "ShrinkPack"
                        ) to emptyList(),
                        StickerPackEntity(
                            identifier = "ShrinkPack_p2",
                            name = "Old 2",
                            publisher = "TG2WA",
                            trayImageFile = "tray.png",
                            animatedStickerPack = true,
                            sourceTelegramName = "ShrinkPack"
                        ) to emptyList()
                    )
                )
            }

            val output = repo.importAndConvertPack(
                packDto = dto,
                baseUrl = server.url("/").toString(),
                tempDir = File(tempFolder.root, "dl").apply { mkdirs() },
                onDownloadProgress = { _, _ -> },
                onConvertProgress = { _, _ -> },
                onValidating = {}
            )

            assertEquals(1, output.packs.size)
            assertEquals("ShrinkPack", output.packs[0].pack.identifier)

            val savedIds = withContext(Dispatchers.IO) {
                dao.getIdentifiersBySourceTelegramName("ShrinkPack")
            }
            assertEquals(listOf("ShrinkPack"), savedIds)
            assertFalse(oldDir1.exists())
            assertFalse(oldDir2.exists())
            assertTrue(File(permanentRoot, "ShrinkPack/tray.png").exists())
            assertTrue(File(permanentRoot, "ShrinkPack/0.webp").exists())
        } finally {
            server.shutdown()
        }
    }
}
