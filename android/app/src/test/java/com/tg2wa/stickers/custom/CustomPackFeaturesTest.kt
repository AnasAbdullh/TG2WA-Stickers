package com.tg2wa.stickers.custom

import android.app.Activity
import android.app.Application
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkInfo
import com.tg2wa.stickers.BuildConfig
import com.tg2wa.stickers.R
import com.tg2wa.stickers.ProxySettingsStore
import com.tg2wa.stickers.data.backup.BackupManager
import com.tg2wa.stickers.data.backup.BackupManifest
import com.tg2wa.stickers.data.local.AppDatabase
import com.tg2wa.stickers.data.local.StickerEntity
import com.tg2wa.stickers.data.local.StickerPackEntity
import com.tg2wa.stickers.data.remote.DownloadedSticker
import com.tg2wa.stickers.data.remote.ProxyApiClient
import com.tg2wa.stickers.data.remote.StreamedDownloadItem
import com.tg2wa.stickers.data.remote.dto.TelegramStickerDto
import com.tg2wa.stickers.data.repository.StickerPackRepository
import com.tg2wa.stickers.domain.converter.ConversionEngine
import com.tg2wa.stickers.domain.converter.ConversionSemaphore
import com.tg2wa.stickers.domain.converter.FfmpegExecutionResult
import com.tg2wa.stickers.domain.converter.FfmpegRunner
import com.tg2wa.stickers.domain.converter.LocalMediaClassifier
import com.tg2wa.stickers.domain.converter.LocalMediaInput
import com.tg2wa.stickers.domain.converter.LocalMediaKind
import com.tg2wa.stickers.domain.converter.StaticWebpConverter
import com.tg2wa.stickers.domain.converter.TestMediaFixtures
import com.tg2wa.stickers.domain.converter.TgsVectorConverter
import com.tg2wa.stickers.domain.converter.TrayIconGenerator
import com.tg2wa.stickers.domain.converter.WebmVideoConverter
import com.tg2wa.stickers.domain.converter.WebpInspector
import com.tg2wa.stickers.domain.converter.WhatsAppValidationSpec
import com.tg2wa.stickers.domain.model.PackActionMode
import com.tg2wa.stickers.domain.model.StickerFormat
import com.tg2wa.stickers.domain.model.StickerItem
import com.tg2wa.stickers.domain.model.StickerPack
import com.tg2wa.stickers.domain.splitter.PackGroupHelper
import com.tg2wa.stickers.domain.splitter.StickerSelectionHelper
import com.tg2wa.stickers.domain.vault.VaultSortOrder
import com.tg2wa.stickers.domain.vault.VaultStickerItem
import com.tg2wa.stickers.domain.vault.VaultStickerScanner
import com.tg2wa.stickers.ui.vault.VaultSelectionState
import com.tg2wa.stickers.ui.detail.SequentialAddCoordinator
import com.tg2wa.stickers.ui.detail.SequentialNextStep
import com.tg2wa.stickers.ui.home.HomeViewModel
import com.tg2wa.stickers.ui.home.InlineUpdateState
import com.tg2wa.stickers.ui.home.LocalFileManagerGetContentContract
import com.tg2wa.stickers.ui.home.PackFilter
import com.tg2wa.stickers.ui.home.TelegramImportDecision
import com.tg2wa.stickers.ui.theme.ThemeMode
import com.tg2wa.stickers.update.LatestReleaseInfo
import com.tg2wa.stickers.update.RemoteNotice
import com.tg2wa.stickers.update.UpdateCheckOutcome
import com.tg2wa.stickers.util.IncomingShareAction
import com.tg2wa.stickers.util.ShareIntentParser
import com.tg2wa.stickers.util.UriMediaCopier
import com.tg2wa.stickers.util.isNetworkAvailable
import com.tg2wa.stickers.util.resolveFriendlyNetworkError
import com.tg2wa.stickers.worker.PackConversionWorker
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetworkCapabilities
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class CustomPackFeaturesTest {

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
    fun `sticker selection helper enforces 3 to 30 bounds`() {
        assertFalse(StickerSelectionHelper.isExportAllowed(0))
        assertFalse(StickerSelectionHelper.isExportAllowed(2))
        assertTrue(StickerSelectionHelper.isExportAllowed(3))
        assertTrue(StickerSelectionHelper.isExportAllowed(30))
        assertFalse(StickerSelectionHelper.isExportAllowed(31))

        val ids = (1L..45L).toList()
        val selected30 = StickerSelectionHelper.selectAllUpToLimit(ids)
        assertEquals(30, selected30.size)

        val blocked = StickerSelectionHelper.toggle(selected30, 31L)
        assertEquals(StickerSelectionHelper.ToggleOutcome.LimitReached, blocked)

        val removed = StickerSelectionHelper.toggle(selected30, 1L)
        assertTrue(removed is StickerSelectionHelper.ToggleOutcome.Updated)
        assertEquals(29, (removed as StickerSelectionHelper.ToggleOutcome.Updated).selectedIds.size)
    }

    @Test
    fun `tray icon generator resizes arbitrary gallery image to 96x96 PNG under 50 KB`() = runBlocking {
        val galleryPhoto = File(tempFolder.root, "photo.jpg")
        val largeBmp = Bitmap.createBitmap(1200, 800, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(largeBmp)
        canvas.drawColor(Color.rgb(30, 140, 200))
        canvas.drawCircle(600f, 400f, 300f, Paint().apply { color = Color.YELLOW })
        galleryPhoto.outputStream().use { largeBmp.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        largeBmp.recycle()

        val generator = TrayIconGenerator(tempFolder.root, FfmpegRunner { FfmpegExecutionResult(false, 1, "") })
        val trayOut = File(tempFolder.root, "custom_tray.png")
        val res = generator.generateToFile(galleryPhoto, isAnimated = false, outputFile = trayOut)

        assertTrue(res.isSuccess)
        assertTrue(trayOut.exists())
        assertTrue(trayOut.length() in 1..WhatsAppValidationSpec.TRAY_HARD_MAX_BYTES)
        val pngInfo = WebpInspector.inspectPng(trayOut)
        assertEquals(96, pngInfo?.width)
        assertEquals(96, pngInfo?.height)
        assertTrue(WhatsAppValidationSpec.isValidTrayIcon(trayOut))
    }

    @Test
    fun `share intent parser handles Telegram links, single media URI, and multiple media URIs`() {
        val viewIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://t.me/addemoji/SampleEmoji"))
        assertEquals(IncomingShareAction.TelegramPack("SampleEmoji"), ShareIntentParser.parse(viewIntent))

        val sendLinkIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, "Check this out https://t.me/addstickers/CoolPack")
        }
        assertEquals(IncomingShareAction.TelegramPack("CoolPack"), ShareIntentParser.parse(sendLinkIntent))

        val badTextIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, "https://example.com/not-telegram")
        }
        assertTrue(ShareIntentParser.parse(badTextIntent) is IncomingShareAction.InvalidTelegramLink)

        val uri1 = Uri.parse("content://media/external/images/1")
        val uri2 = Uri.parse("content://media/external/video/2")
        val singleMedia = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"
            putExtra(Intent.EXTRA_STREAM, uri1)
        }
        assertEquals(IncomingShareAction.LocalMedia(listOf(uri1)), ShareIntentParser.parse(singleMedia))

        val multiMedia = Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            type = "*/*"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, arrayListOf(uri1, uri2))
            clipData = ClipData.newRawUri("extra", uri1)
        }
        assertEquals(
            IncomingShareAction.LocalMedia(listOf(uri1, uri2)),
            ShareIntentParser.parse(multiMedia)
        )
    }

    @Test
    fun `local conversion separates static and animated files and updates tray icon in Room`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = AppDatabase.getInstance(context)
        val permanentRoot = File(context.filesDir, "stickers").apply {
            deleteRecursively()
            mkdirs()
        }

        val runner = FfmpegRunner { args ->
            val out = File(args.last())
            if (args.any { it == "libwebp_anim" || it.contains("16:") }) {
                TestMediaFixtures.writeAnimatedWebp(out, frameDurationsMs = listOf(100, 100), targetSize = 40_000)
            } else if (args.any { it == "libwebp" }) {
                TestMediaFixtures.writeStaticWebp(out, width = 512, height = 512, size = 25_000)
            }
            FfmpegExecutionResult(true, 0, "")
        }

        val engine = ConversionEngine(
            staticWebpConverter = StaticWebpConverter(runner, tempFolder.root),
            webmVideoConverter = WebmVideoConverter(runner, tempFolder.root),
            tgsVectorConverter = TgsVectorConverter(tempFolder.root, runner),
            trayIconGenerator = TrayIconGenerator(tempFolder.root, runner),
            permanentStickersRoot = permanentRoot,
            conversionConcurrency = 2
        )

        val repo = StickerPackRepository(
            context = context,
            dao = db.stickerPackDao(),
            apiClient = ProxyApiClient(),
            conversionEngine = engine
        )

        // Create 3 PNGs (static) + 3 GIFs (animated)
        val staticFiles = (1..3).map { idx ->
            File(tempFolder.root, "s$idx.png").also { file ->
                val bmp = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.BLUE)
                file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bmp.recycle()
            }
        }
        val gifFiles = (1..3).map { idx ->
            File(tempFolder.root, "a$idx.gif").apply {
                writeBytes("GIF89a\u0001\u0000\u0001\u0000\u0000\u0000\u0000;".toByteArray(Charsets.US_ASCII))
            }
        }

        assertEquals(LocalMediaKind.STATIC_IMAGE, LocalMediaClassifier.classify(staticFiles[0]))
        assertEquals(LocalMediaKind.ANIMATED_GIF, LocalMediaClassifier.classify(gifFiles[0]))

        val inputs = staticFiles.map { LocalMediaInput(it, LocalMediaKind.STATIC_IMAGE) } +
            gifFiles.map { LocalMediaInput(it, LocalMediaKind.ANIMATED_GIF) }

        val output = repo.importAndConvertLocalFiles(
            sourceKey = "custom_123",
            packTitle = "Custom Stickers",
            localInputs = inputs,
            onConvertProgress = { _, _ -> },
            onValidating = {}
        )

        assertEquals(2, output.packs.size)
        assertTrue(output.packs.any { it.pack.animatedStickerPack && it.stickers.size == 3 })
        assertTrue(output.packs.any { !it.pack.animatedStickerPack && it.stickers.size == 3 })

        val staticPack = output.packs.first { !it.pack.animatedStickerPack }.pack
        val trayRes = repo.updateTrayIconFromFile(
            identifier = staticPack.identifier,
            sourceFile = staticFiles[1],
            isAnimatedSource = false
        )
        assertTrue(trayRes.isSuccess)
        val updatedEntity = withContext(Dispatchers.IO) {
            db.stickerPackDao().getPackWithStickers(staticPack.identifier)?.pack
        }
        assertNotEquals(staticPack.trayImageFile, updatedEntity?.trayImageFile)
        assertEquals("2", updatedEntity?.imageDataVersion)
    }

    @Test
    fun `home repository observeAllPacks returns accurate selected counts for local packs and toggles`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = AppDatabase.getInstance(context)
        val permanentRoot = File(context.filesDir, "stickers").apply {
            deleteRecursively()
            mkdirs()
        }

        val runner = FfmpegRunner { args ->
            val out = File(args.last())
            if (args.any { it == "libwebp" }) {
                TestMediaFixtures.writeStaticWebp(out, width = 512, height = 512, size = 20_000)
            }
            FfmpegExecutionResult(true, 0, "")
        }

        val engine = ConversionEngine(
            staticWebpConverter = StaticWebpConverter(runner, tempFolder.root),
            webmVideoConverter = WebmVideoConverter(runner, tempFolder.root),
            tgsVectorConverter = TgsVectorConverter(tempFolder.root, runner),
            trayIconGenerator = TrayIconGenerator(tempFolder.root, runner),
            permanentStickersRoot = permanentRoot
        )
        val repo = StickerPackRepository(context, db.stickerPackDao(), ProxyApiClient(), engine)

        val pngs = (1..3).map { idx ->
            File(tempFolder.root, "local_$idx.png").also { f ->
                val bmp = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.GREEN)
                f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bmp.recycle()
            }
        }
        val output = repo.importAndConvertLocalFiles(
            sourceKey = "local_reg_1",
            packTitle = "Local Pack",
            localInputs = pngs.map { LocalMediaInput(it, LocalMediaKind.STATIC_IMAGE) },
            onConvertProgress = { _, _ -> },
            onValidating = {}
        )
        val packId = output.packs.single().pack.identifier

        val observedInitial = repo.observeAllPacks().first { it.any { p -> p.identifier == packId } }
        val homePackInitial = observedInitial.first { it.identifier == packId }
        assertEquals(3, homePackInitial.stickers.size)
        assertEquals(3, homePackInitial.selectedStickerCount)
        assertEquals(3, homePackInitial.displayStickerCount)

        // Deselect 1 sticker -> selectedStickerCount must immediately drop to 2 while total stays 3
        val keptIds = homePackInitial.stickers.take(2).map { it.id }.toSet()
        repo.setSelectedStickers(packId, keptIds)

        val observedUpdated = repo.observeAllPacks().first { list ->
            list.firstOrNull { it.identifier == packId }?.selectedStickerCount == 2
        }
        val homePackUpdated = observedUpdated.first { it.identifier == packId }
        assertEquals(3, homePackUpdated.totalStickerCount)
        assertEquals(2, homePackUpdated.selectedStickerCount)
        assertEquals(2, homePackUpdated.displayStickerCount)
    }

    @Test
    fun `backup and restore round-trip preserves packs, files, tray icons, and selection state while blocking zip slip`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = AppDatabase.getInstance(context)
        val dao = db.stickerPackDao()
        val stickersRoot = File(context.filesDir, "stickers").apply {
            deleteRecursively()
            mkdirs()
        }

        val packDir = File(stickersRoot, "backup_pack_1").apply { mkdirs() }
        val trayBytes = TestMediaFixtures.buildPngBytes(96, 96, 1_500)
        val sticker0Bytes = TestMediaFixtures.buildStaticWebpBytes(512, 512, 5_000)
        val sticker1Bytes = TestMediaFixtures.buildStaticWebpBytes(512, 512, 6_000)
        val sticker2Bytes = TestMediaFixtures.buildStaticWebpBytes(512, 512, 7_000)
        File(packDir, "tray_custom.png").writeBytes(trayBytes)
        File(packDir, "0.webp").writeBytes(sticker0Bytes)
        File(packDir, "1.webp").writeBytes(sticker1Bytes)
        File(packDir, "2.webp").writeBytes(sticker2Bytes)

        withContext(Dispatchers.IO) {
            dao.insertPackWithStickers(
                StickerPackEntity(
                    identifier = "backup_pack_1",
                    name = "Backup Pack",
                    publisher = "Custom Pub",
                    trayImageFile = "tray_custom.png",
                    imageDataVersion = "4",
                    avoidCache = false,
                    animatedStickerPack = false,
                    sourceTelegramName = "custom_src",
                    createdAt = 1234567L
                ),
                listOf(
                    StickerEntity(packIdentifier = "backup_pack_1", imageFileName = "0.webp", emojis = "😀", isSelected = true),
                    StickerEntity(packIdentifier = "backup_pack_1", imageFileName = "1.webp", emojis = "🔥", isSelected = false),
                    StickerEntity(packIdentifier = "backup_pack_1", imageFileName = "2.webp", emojis = "🚀", isSelected = true)
                )
            )
        }

        val backupManager = BackupManager(context, dao)
        val zipOut = ByteArrayOutputStream()
        val exportRes = backupManager.exportBackup(zipOut)
        assertTrue(exportRes.isSuccess)
        assertEquals(1, exportRes.getOrThrow())
        val zipBytes = zipOut.toByteArray()

        // Wipe DB and files directory completely
        withContext(Dispatchers.IO) {
            dao.deletePackByIdentifier("backup_pack_1")
            stickersRoot.deleteRecursively()
            assertEquals(0, dao.getAllPacksWithStickers().size)
        }

        // Restore from ZIP
        val restoreRes = backupManager.restoreBackup(ByteArrayInputStream(zipBytes))
        assertTrue(restoreRes.isSuccess)
        assertEquals(1, restoreRes.getOrThrow())

        val restored = withContext(Dispatchers.IO) {
            dao.getPackWithStickers("backup_pack_1")
        }!!
        assertEquals("Backup Pack", restored.pack.name)
        assertEquals("Custom Pub", restored.pack.publisher)
        assertEquals("tray_custom.png", restored.pack.trayImageFile)
        assertEquals(3, restored.stickers.size)
        val byName = restored.stickers.associateBy { it.imageFileName }
        assertEquals(true, byName["0.webp"]?.isSelected)
        assertEquals(false, byName["1.webp"]?.isSelected)
        assertEquals(true, byName["2.webp"]?.isSelected)
        assertTrue(File(stickersRoot, "backup_pack_1/tray_custom.png").readBytes().contentEquals(trayBytes))
        assertTrue(File(stickersRoot, "backup_pack_1/1.webp").readBytes().contentEquals(sticker1Bytes))

        // Verify Zip Slip archive is rejected safely
        val evilZipOut = ByteArrayOutputStream()
        ZipOutputStream(evilZipOut).use { zos ->
            zos.putNextEntry(ZipEntry("../../evil.txt"))
            zos.write("pwned".toByteArray())
            zos.closeEntry()
        }
        val evilRes = backupManager.restoreBackup(ByteArrayInputStream(evilZipOut.toByteArray()))
        assertTrue(evilRes.isFailure)
        assertFalse(File(context.cacheDir.parentFile, "evil.txt").exists())
    }

    @Test
    fun `home search filter matches name or publisher case-insensitively`() {
        val packA = StickerPack(
            identifier = "cats",
            name = "Cute Cats",
            publisher = "Anas Studio",
            trayImageFile = "tray.png",
            trayImagePath = "/tmp/tray.png",
            imageDataVersion = "1",
            avoidCache = false,
            animatedStickerPack = false,
            sourceTelegramName = "cats",
            createdAt = 1L,
            stickers = emptyList()
        )
        val packB = packA.copy(
            identifier = "memes",
            name = "Arabic Memes",
            publisher = "TG2WA Converter",
            animatedStickerPack = true
        )
        val all = listOf(packA, packB)

        assertEquals(all, HomeViewModel.filterPacks(all, "  "))
        assertEquals(listOf(packA), HomeViewModel.filterPacks(all, "CATS"))
        assertEquals(listOf(packB), HomeViewModel.filterPacks(all, "converter"))
        assertEquals(emptyList<StickerPack>(), HomeViewModel.filterPacks(all, "nonexistent"))
    }

    @Test
    fun `PackGroupHelper groups multi-part packs with natural sort, counts, added progress, and search`() {
        fun makePack(id: String, name: String, source: String, count: Int, added: Boolean): StickerPack {
            val items = (0 until count).map { i ->
                StickerItem(id = i.toLong() + 1, imageFileName = "$i.webp", emojis = listOf("😀"), filePath = "/tmp/$i.webp", isSelected = true)
            }
            return StickerPack(
                identifier = id,
                name = name,
                publisher = "Anas Studio",
                trayImageFile = "tray.png",
                trayImagePath = "/tmp/tray.png",
                imageDataVersion = "1",
                avoidCache = false,
                animatedStickerPack = false,
                sourceTelegramName = source,
                createdAt = 1L,
                stickers = items,
                isAddedToWhatsApp = added
            )
        }

        val mixedInput = listOf(
            makePack("big_p3", "Mega Pack (3/4)", "big_src", 30, added = false),
            makePack("big_p1", "Mega Pack (1/4)", "big_src", 30, added = true),
            makePack("big_p4", "Mega Pack (4/4)", "big_src", 29, added = false),
            makePack("big_p2", "Mega Pack (2/4)", "big_src", 30, added = false),
            makePack("single_1", "Solo Pack", "solo_src", 10, added = false)
        )

        val groups = PackGroupHelper.groupPacks(mixedInput)
        assertEquals(2, groups.size)

        val folder = groups[0]
        assertTrue(folder.isMultiPart)
        assertEquals("Mega Pack", folder.baseTitle)
        assertEquals(listOf("big_p1", "big_p2", "big_p3", "big_p4"), folder.parts.map { it.identifier })
        assertEquals(119, folder.totalSelectedStickers)
        assertEquals(1, folder.addedCount)
        assertFalse(folder.allAdded)
        assertEquals("big_p2", folder.targetDetailPackId)

        val single = groups[1]
        assertFalse(single.isMultiPart)
        assertEquals("Solo Pack", single.baseTitle)

        // Search works across grouped base title and publisher
        assertEquals(listOf(folder), PackGroupHelper.filterGroups(groups, "mega"))
        assertEquals(listOf(single), PackGroupHelper.filterGroups(groups, "solo"))
        assertEquals(groups, PackGroupHelper.filterGroups(groups, "anas"))
    }

    @Test
    fun `SequentialAddCoordinator advances strictly on verified add and stops on cancel or update-cancel`() {
        assertTrue(SequentialAddCoordinator.isVerifiedAdded(Activity.RESULT_OK, wasAlreadyAdded = false, isNowWhitelisted = false))
        assertTrue(SequentialAddCoordinator.isVerifiedAdded(Activity.RESULT_CANCELED, wasAlreadyAdded = false, isNowWhitelisted = true))
        assertFalse(SequentialAddCoordinator.isVerifiedAdded(Activity.RESULT_CANCELED, wasAlreadyAdded = false, isNowWhitelisted = false))
        assertFalse(SequentialAddCoordinator.isVerifiedAdded(Activity.RESULT_CANCELED, wasAlreadyAdded = true, isNowWhitelisted = true))

        val parts = (1..4).map { idx ->
            StickerPack(
                identifier = "pack_p$idx",
                name = "Pack ($idx/4)",
                publisher = "TG2WA",
                trayImageFile = "tray.png",
                trayImagePath = "/tmp/tray.png",
                imageDataVersion = "1",
                avoidCache = false,
                animatedStickerPack = false,
                sourceTelegramName = "pack",
                createdAt = 1L,
                stickers = emptyList(),
                isAddedToWhatsApp = false
            )
        }

        val step1 = SequentialAddCoordinator.resolveNextStep(
            parts = parts,
            currentIdentifier = "pack_p1",
            verifiedAdded = true,
            sequentialActive = true,
            locallyAddedIds = setOf("pack_p1")
        )
        assertTrue(step1 is SequentialNextStep.AdvanceToNext)
        assertEquals(1, (step1 as SequentialNextStep.AdvanceToNext).nextPartIndex)
        assertEquals(2, step1.nextPartNumber)

        val cancelled = SequentialAddCoordinator.resolveNextStep(
            parts = parts,
            currentIdentifier = "pack_p2",
            verifiedAdded = false,
            sequentialActive = true,
            locallyAddedIds = setOf("pack_p1")
        )
        assertEquals(SequentialNextStep.StoppedOrCancelled, cancelled)

        val finalStep = SequentialAddCoordinator.resolveNextStep(
            parts = parts,
            currentIdentifier = "pack_p4",
            verifiedAdded = true,
            sequentialActive = true,
            locallyAddedIds = setOf("pack_p1", "pack_p2", "pack_p3", "pack_p4")
        )
        assertEquals(SequentialNextStep.AllCompleted(4), finalStep)
    }

    @Test
    fun `50 local files split uniformly into multi-part folder with shared tray, explicit selection, and unified group edits`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = AppDatabase.getInstance(context)
        val permanentRoot = File(context.filesDir, "stickers").apply {
            deleteRecursively()
            mkdirs()
        }

        val runner = FfmpegRunner { args ->
            val out = File(args.last())
            if (args.any { it == "libwebp" }) {
                TestMediaFixtures.writeStaticWebp(out, width = 512, height = 512, size = 18_000)
            }
            FfmpegExecutionResult(true, 0, "")
        }

        val engine = ConversionEngine(
            staticWebpConverter = StaticWebpConverter(runner, tempFolder.root),
            webmVideoConverter = WebmVideoConverter(runner, tempFolder.root),
            tgsVectorConverter = TgsVectorConverter(tempFolder.root, runner),
            trayIconGenerator = TrayIconGenerator(tempFolder.root, runner),
            permanentStickersRoot = permanentRoot,
            conversionConcurrency = 4
        )
        val repo = StickerPackRepository(context, db.stickerPackDao(), ProxyApiClient(), engine)

        val srcFile = File(tempFolder.root, "sample.png").also { f ->
            val bmp = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.CYAN)
            f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bmp.recycle()
        }

        val inputs = (1..35).map { LocalMediaInput(srcFile, LocalMediaKind.STATIC_IMAGE) }
        val output = repo.importAndConvertLocalFiles(
            sourceKey = "local_multi_src",
            packTitle = "Custom Stickers",
            localInputs = inputs,
            onConvertProgress = { _, _ -> },
            onValidating = {}
        )

        assertEquals(2, output.packs.size)
        assertEquals(30, output.packs[0].stickers.size)
        assertEquals(5, output.packs[1].stickers.size)
        assertTrue(output.packs.all { b -> b.stickers.all { it.isSelected } })

        // Verify Home observation groups cleanly with 35 total selected stickers and shared tray
        val observed = repo.observeAllPacks().first { it.size == 2 }
        val groups = PackGroupHelper.groupPacks(observed)
        assertEquals(1, groups.size)
        assertEquals(35, groups.single().totalSelectedStickers)
        assertEquals("Custom Stickers", groups.single().baseTitle)

        // Updating name & publisher on Part 1 keeps clean base name across both siblings
        repo.updatePackMetadata(observed[0].identifier, "Holiday Pack (Animated 1/2)", "New Studio")
        val renamed = PackGroupHelper.sortParts(repo.observeAllPacks().first {
            it.any { p -> p.publisher == "New Studio" }
        })
        assertEquals("Holiday Pack", renamed[0].name)
        assertEquals("Holiday Pack", renamed[1].name)
        assertEquals("New Studio", renamed[0].publisher)
        assertEquals("New Studio", renamed[1].publisher)
        assertEquals("Holiday Pack 1/2", PackGroupHelper.formatExportPackName(renamed[0].name, 1, 2))
        assertEquals("Holiday Pack 2/2", PackGroupHelper.formatExportPackName(renamed[1].name, 2, 2))
    }

    @Test
    fun `MIGRATION_2_3 repairs packs stuck with zero selected stickers while preserving partial selections`() {
        val dbFile = File(tempFolder.root, "migration_test.db")
        val callback = object : SupportSQLiteOpenHelper.Callback(2) {
            override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `sticker_packs` (`identifier` TEXT NOT NULL, `name` TEXT NOT NULL, `publisher` TEXT NOT NULL, `trayImageFile` TEXT NOT NULL, `imageDataVersion` TEXT NOT NULL, `avoidCache` INTEGER NOT NULL, `animatedStickerPack` INTEGER NOT NULL, `sourceTelegramName` TEXT NOT NULL, `createdAt` INTEGER NOT NULL, PRIMARY KEY(`identifier`))"
                )
                db.execSQL(
                    "CREATE TABLE IF NOT EXISTS `stickers` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `packIdentifier` TEXT NOT NULL, `imageFileName` TEXT NOT NULL, `emojis` TEXT NOT NULL, `isSelected` INTEGER NOT NULL, FOREIGN KEY(`packIdentifier`) REFERENCES `sticker_packs`(`identifier`) ON UPDATE NO ACTION ON DELETE CASCADE)"
                )
            }

            override fun onUpgrade(
                db: androidx.sqlite.db.SupportSQLiteDatabase,
                oldVersion: Int,
                newVersion: Int
            ) = Unit
        }
        val helper = FrameworkSQLiteOpenHelperFactory().create(
            SupportSQLiteOpenHelper.Configuration.builder(ApplicationProvider.getApplicationContext())
                .name(dbFile.absolutePath)
                .callback(callback)
                .build()
        )
        val db = helper.writableDatabase
        db.execSQL("INSERT INTO sticker_packs VALUES ('stuck_local','Custom Stickers','TG2WA','tray.png','1',0,0,'stuck_local',1)")
        db.execSQL("INSERT INTO sticker_packs VALUES ('partial_pack','Partial','TG2WA','tray.png','1',0,0,'partial_pack',2)")
        db.execSQL("INSERT INTO stickers VALUES (1,'stuck_local','0.webp','😀',0)")
        db.execSQL("INSERT INTO stickers VALUES (2,'stuck_local','1.webp','😀',0)")
        db.execSQL("INSERT INTO stickers VALUES (3,'stuck_local','2.webp','😀',0)")
        db.execSQL("INSERT INTO stickers VALUES (4,'partial_pack','0.webp','😀',1)")
        db.execSQL("INSERT INTO stickers VALUES (5,'partial_pack','1.webp','😀',0)")
        db.execSQL("INSERT INTO stickers VALUES (6,'partial_pack','2.webp','😀',1)")

        AppDatabase.MIGRATION_2_3.migrate(db)

        db.query("SELECT SUM(isSelected) FROM stickers WHERE packIdentifier='stuck_local'").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(3, c.getInt(0))
        }
        db.query("SELECT SUM(isSelected) FROM stickers WHERE packIdentifier='partial_pack'").use { c ->
            assertTrue(c.moveToFirst())
            assertEquals(2, c.getInt(0))
        }
        helper.close()
    }

    @Test
    fun `actionMode resolves ADD vs OPEN vs UPDATE based on isAddedToWhatsApp and hasPendingChanges`() = runBlocking {
        val unadded = StickerPack(
            identifier = "pack_a",
            name = "Pack A",
            publisher = "TG2WA",
            trayImageFile = "tray.png",
            trayImagePath = "/tmp/tray.png",
            imageDataVersion = "1",
            avoidCache = false,
            animatedStickerPack = false,
            sourceTelegramName = "pack_a",
            createdAt = 1L,
            stickers = emptyList(),
            isAddedToWhatsApp = false,
            hasPendingChanges = false
        )
        assertEquals(PackActionMode.ADD, unadded.actionMode)

        val addedUnmodified = unadded.copy(isAddedToWhatsApp = true, hasPendingChanges = false)
        assertEquals(PackActionMode.OPEN, addedUnmodified.actionMode)

        val addedModified = unadded.copy(isAddedToWhatsApp = true, hasPendingChanges = true)
        assertEquals(PackActionMode.UPDATE, addedModified.actionMode)

        // Multi-part partial addition stays ADD until all parts are added
        val part1Added = addedUnmodified.copy(identifier = "multi_p1", sourceTelegramName = "multi")
        val part2Unadded = unadded.copy(identifier = "multi_p2", sourceTelegramName = "multi")
        val partialGroup = PackGroupHelper.groupPacks(listOf(part1Added, part2Unadded)).single()
        assertFalse(partialGroup.allAdded)
        assertEquals(PackActionMode.ADD, partialGroup.actionMode)

        // Multi-part all added & unmodified -> OPEN; if one part has pending changes -> UPDATE
        val part2Added = part2Unadded.copy(isAddedToWhatsApp = true, hasPendingChanges = false)
        val allSyncedGroup = PackGroupHelper.groupPacks(listOf(part1Added, part2Added)).single()
        assertTrue(allSyncedGroup.allAdded)
        assertEquals(PackActionMode.OPEN, allSyncedGroup.actionMode)

        val part2Dirty = part2Added.copy(hasPendingChanges = true)
        val dirtyGroup = PackGroupHelper.groupPacks(listOf(part1Added, part2Dirty)).single()
        assertEquals(PackActionMode.UPDATE, dirtyGroup.actionMode)
    }

    @Test
    fun `repository sets hasPendingChanges on edits and clears it on markPackSyncedWithWhatsApp`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = androidx.room.Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val repo = StickerPackRepository(
            context = context,
            dao = db.stickerPackDao(),
            apiClient = ProxyApiClient(),
            conversionEngine = createEngine(tempFolder.newFolder("stickers_sync"))
        )
        val pack = StickerPackEntity(
            identifier = "sync_pack",
            name = "Sync Pack",
            publisher = "TG2WA",
            trayImageFile = "tray.png",
            animatedStickerPack = false,
            sourceTelegramName = "sync_pack"
        )
        val stickers = (0..3).map {
            StickerEntity(packIdentifier = "sync_pack", imageFileName = "$it.webp", emojis = "😀")
        }
        db.stickerPackDao().insertPackWithStickers(pack, stickers)

        val initial = repo.observeAllPacks().first { it.isNotEmpty() }.single()
        assertFalse(initial.hasPendingChanges)

        repo.updatePackMetadata("sync_pack", "Renamed Pack", "Author")
        val afterEdit = repo.observeAllPacks().first { it.single().name == "Renamed Pack" }.single()
        assertTrue(afterEdit.hasPendingChanges)

        repo.markPackSyncedWithWhatsApp("sync_pack")
        val afterSync = repo.observeAllPacks().first { !it.single().hasPendingChanges }.single()
        assertFalse(afterSync.hasPendingChanges)
        db.close()
    }

    @Test
    fun `resolveInlineUpdateState and filterGroupsByQueryAndChip transition cleanly`() {
        val upToDate = HomeViewModel.resolveInlineUpdateState(UpdateCheckOutcome.UpToDate, "1.2.0")
        assertEquals(InlineUpdateState.UpToDate("1.2.0"), upToDate)

        val release = LatestReleaseInfo(
            version = "1.3.0",
            tagName = "v1.3.0",
            title = "v1.3.0",
            changelog = "Faster",
            apkUrl = "https://example.com/app.apk",
            releaseUrl = "https://example.com/release"
        )
        val available = HomeViewModel.resolveInlineUpdateState(
            UpdateCheckOutcome.UpdateAvailable(release, "1.3.0"),
            "1.2.0"
        )
        assertEquals(InlineUpdateState.UpdateAvailable(release), available)

        val failed = HomeViewModel.resolveInlineUpdateState(UpdateCheckOutcome.Failed, "1.2.0")
        assertEquals(InlineUpdateState.Error, failed)

        val animAdded = StickerPack(
            identifier = "a1",
            name = "Cat Anim",
            publisher = "TG2WA",
            trayImageFile = "t.png",
            trayImagePath = "/tmp/t.png",
            imageDataVersion = "1",
            avoidCache = false,
            animatedStickerPack = true,
            sourceTelegramName = "a1",
            createdAt = 1L,
            stickers = emptyList(),
            isAddedToWhatsApp = true
        )
        val staticUnadded = animAdded.copy(
            identifier = "s1",
            name = "Dog Static",
            animatedStickerPack = false,
            sourceTelegramName = "s1",
            isAddedToWhatsApp = false
        )
        val groups = PackGroupHelper.groupPacks(listOf(animAdded, staticUnadded))
        assertEquals(2, HomeViewModel.filterGroupsByQueryAndChip(groups, "", PackFilter.ALL).size)
        assertEquals(1, HomeViewModel.filterGroupsByQueryAndChip(groups, "", PackFilter.ADDED).size)
        assertEquals(1, HomeViewModel.filterGroupsByQueryAndChip(groups, "", PackFilter.ANIMATED).size)
        assertEquals(1, HomeViewModel.filterGroupsByQueryAndChip(groups, "", PackFilter.STATIC).size)
    }

    @Test
    fun `ThemeMode resolves storage values and persists in ProxySettingsStore`() {
        assertEquals(ThemeMode.SYSTEM, ThemeMode.fromStorage(null))
        assertEquals(ThemeMode.SYSTEM, ThemeMode.fromStorage("unknown"))
        assertEquals(ThemeMode.DARK, ThemeMode.fromStorage("dark"))
        assertEquals(ThemeMode.LIGHT, ThemeMode.fromStorage("LIGHT"))

        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = ProxySettingsStore(context)
        assertEquals(ThemeMode.SYSTEM, store.getThemeMode())
        store.setThemeMode(ThemeMode.LIGHT)
        assertEquals(ThemeMode.LIGHT, store.getThemeMode())
        store.setThemeMode(ThemeMode.DARK)
        assertEquals(ThemeMode.DARK, store.getThemeMode())
        store.setThemeMode(ThemeMode.SYSTEM)
        assertEquals(ThemeMode.SYSTEM, store.getThemeMode())
    }

    @Test
    fun `static and animated WebP passthrough skips FFmpeg and preserves bytes`() = runBlocking {
        var ffmpegInvoked = false
        val failingRunner = FfmpegRunner {
            ffmpegInvoked = true
            FfmpegExecutionResult(false, 1, "Should not run on passthrough")
        }
        val staticConverter = StaticWebpConverter(failingRunner, tempFolder.root)
        val animConverter = WebmVideoConverter(failingRunner, tempFolder.root)

        val validStatic = TestMediaFixtures.writeStaticWebp(
            File(tempFolder.root, "in_static.webp"),
            width = 512,
            height = 512,
            size = 24_000
        )
        val outStatic = File(tempFolder.root, "out_static.webp")
        val staticRes = staticConverter.convert(validStatic, outStatic)
        assertTrue(staticRes.isSuccess)
        assertFalse(ffmpegInvoked)
        assertEquals(validStatic.readBytes().toList(), outStatic.readBytes().toList())

        val validAnim = TestMediaFixtures.writeAnimatedWebp(
            File(tempFolder.root, "in_anim.webp"),
            frameDurationsMs = listOf(80, 80, 80),
            targetSize = 150_000
        )
        val outAnim = File(tempFolder.root, "out_anim.webp")
        val animRes = animConverter.convert(validAnim, outAnim)
        assertTrue(animRes.isSuccess)
        assertFalse(ffmpegInvoked)
        assertEquals(validAnim.readBytes().toList(), outAnim.readBytes().toList())
    }

    @Test
    fun `streaming conversion preserves exact sticker order even when items arrive out of order`() = runBlocking {
        val permanentRoot = tempFolder.newFolder("stream_root")
        val inDir = tempFolder.newFolder("stream_in")
        val runner = FfmpegRunner { args ->
            val target = File(args.last())
            val b = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
            b.eraseColor(Color.GREEN)
            target.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
            b.recycle()
            FfmpegExecutionResult(true, 0, "")
        }
        val engine = ConversionEngine(
            staticWebpConverter = StaticWebpConverter(runner, tempFolder.root),
            webmVideoConverter = WebmVideoConverter(runner, tempFolder.root),
            tgsVectorConverter = TgsVectorConverter(tempFolder.root, runner),
            trayIconGenerator = TrayIconGenerator(tempFolder.root, runner),
            permanentStickersRoot = permanentRoot,
            conversionConcurrency = 3,
            staticConcurrency = 4,
            animatedConcurrency = 2
        )

        val inputs = (0..5).map { idx ->
            val file = TestMediaFixtures.writeStaticWebp(
                File(inDir, "src_$idx.webp"),
                width = 512,
                height = 512,
                size = 10_000 + idx * 1_000
            )
            DownloadedSticker(
                dto = TelegramStickerDto(
                    fileId = "id_$idx",
                    fileUniqueId = "u_$idx",
                    emoji = "😀",
                    isAnimated = false,
                    isVideo = false
                ),
                format = StickerFormat.STATIC_WEBP,
                file = file
            )
        }

        val channel = Channel<StreamedDownloadItem>(Channel.UNLIMITED)
        launch {
            for (idx in (0..5).reversed()) {
                if (idx == 2) delay(20)
                channel.send(StreamedDownloadItem(index = idx, downloaded = inputs[idx]))
            }
            channel.close()
        }

        val output = engine.convertAndPackageStreaming(
            tgName = "OrderStream",
            tgTitle = "Order Stream",
            totalStickerCount = 6,
            promoteMinorStaticUpfront = false,
            incomingChannel = channel,
            onConvertProgress = { _, _ -> },
            onValidating = {}
        )

        assertEquals(1, output.packs.size)
        val bundle = output.packs.single()
        assertEquals("Order Stream", bundle.pack.name)
        assertEquals(6, bundle.stickers.size)
        for (idx in 0..5) {
            val outSticker = File(bundle.stagedDir, "$idx.webp")
            assertEquals(10_000L + idx * 1_000L, outSticker.length())
        }
    }

    @Test
    fun `no-op updatePackMetadata and setSelectedStickers do not flip hasPendingChanges`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = androidx.room.Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val repo = StickerPackRepository(
            context = context,
            dao = db.stickerPackDao(),
            apiClient = ProxyApiClient(),
            conversionEngine = createEngine(tempFolder.newFolder("stickers_noop"))
        )
        val pack = StickerPackEntity(
            identifier = "noop_pack",
            name = "Clean Pack",
            publisher = "TG2WA Stickers",
            trayImageFile = "tray.png",
            animatedStickerPack = false,
            sourceTelegramName = "noop_pack",
            hasPendingChanges = false
        )
        val stickers = (0..3).map {
            StickerEntity(
                packIdentifier = "noop_pack",
                imageFileName = "$it.webp",
                emojis = "😀",
                isSelected = true
            )
        }
        db.stickerPackDao().insertPackWithStickers(pack, stickers)

        val before = repo.observeAllPacks().first { it.isNotEmpty() }.single()
        val currentSelectedIds = before.stickers.filter { it.isSelected }.map { it.id }.toSet()

        // Calling metadata update with unchanged title and publisher should be a no-op
        repo.updatePackMetadata("noop_pack", "Clean Pack", "TG2WA Stickers")
        // Calling sticker selection update with identical IDs should also be a no-op
        repo.setSelectedStickers("noop_pack", currentSelectedIds)

        val afterNoOp = repo.observeAllPacks().first { it.isNotEmpty() }.single()
        assertFalse(afterNoOp.hasPendingChanges)
        assertEquals("1", afterNoOp.imageDataVersion)

        // Changing selection flips hasPendingChanges to true and bumps version
        repo.setSelectedStickers("noop_pack", currentSelectedIds.drop(1).toSet())
        val afterRealChange = repo.observeAllPacks().first { it.single().hasPendingChanges }.single()
        assertTrue(afterRealChange.hasPendingChanges)
        assertEquals("2", afterRealChange.imageDataVersion)

        db.close()
    }

    @Test
    fun `VaultStickerScanner normalizes EXIF signatures and resolves WhatsApp folder paths`() {
        assertEquals(null, VaultStickerScanner.sanitizeSignatureLabel(null))
        assertEquals(null, VaultStickerScanner.sanitizeSignatureLabel("   \n\t\r  "))
        assertEquals(
            "Anas Stickers",
            VaultStickerScanner.sanitizeSignatureLabel("\n\n  Anas   \t Stickers \r\n")
        )
        assertEquals(
            "primary:Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Stickers",
            VaultStickerScanner.buildWhatsAppStickersDocumentPath(isBusiness = false)
        )
        assertEquals(
            "primary:Android/media/com.whatsapp.w4b/WhatsApp Business/Media/WhatsApp Business Stickers",
            VaultStickerScanner.buildWhatsAppStickersDocumentPath(isBusiness = true)
        )
    }

    @Test
    fun `VaultSelectionState transitions atomically across Select, Done, and single-action preview`() {
        val initial = VaultSelectionState()
        assertFalse(initial.isSelectionMode)
        assertTrue(initial.selectedIds.isEmpty())
        assertEquals(null, initial.singleActionItemId)

        // Single-item Quick Preview action never flips isSelectionMode or selectedIds
        val quickPreview = initial.startSingleAction("sticker_1")
        assertFalse(quickPreview.isSelectionMode)
        assertTrue(quickPreview.selectedIds.isEmpty())
        assertEquals("sticker_1", quickPreview.singleActionItemId)

        // Dismissing Quick Preview sheet clears singleActionItemId cleanly
        val dismissed = quickPreview.clearSingleAction()
        assertFalse(dismissed.isSelectionMode)
        assertEquals(null, dismissed.singleActionItemId)

        // Entering Select mode from top bar immediately enables selection mode with 0 selected
        val enteredEmpty = dismissed.enterSelectionMode()
        assertTrue(enteredEmpty.isSelectionMode)
        assertTrue(enteredEmpty.selectedIds.isEmpty())
        assertEquals(null, enteredEmpty.singleActionItemId)

        // Long-pressing a sticker enters selection mode and selects it atomically
        val longPressed = initial.enterSelectionMode(initialItemId = "sticker_2")
        assertTrue(longPressed.isSelectionMode)
        assertEquals(setOf("sticker_2"), longPressed.selectedIds)

        // Clearing selection keeps selection mode active, while Done exits completely
        val cleared = longPressed.clearSelectionOnly()
        assertTrue(cleared.isSelectionMode)
        assertTrue(cleared.selectedIds.isEmpty())

        // Ordered selection preserves tap insertion order across additions & removals
        val ordered = LinkedHashSet<String>().apply {
            add("sticker_3")
            add("sticker_1")
            add("sticker_2")
        }
        val stateWithOrder = VaultSelectionState(isSelectionMode = true, selectedIds = ordered)
        assertEquals(listOf("sticker_3", "sticker_1", "sticker_2"), stateWithOrder.selectedIds.toList())
        val afterRemove = LinkedHashSet(stateWithOrder.selectedIds).apply { remove("sticker_3") }
        assertEquals(listOf("sticker_1", "sticker_2"), afterRemove.toList())
    }

    @Test
    fun `ProxySettingsStore defaults crash reports OFF, developer notices ON, and persists privacy onboarding`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.getSharedPreferences("tg2wa_settings", Context.MODE_PRIVATE).edit().clear().commit()
        val store = ProxySettingsStore(context)

        assertFalse(store.isAutoCrashReportingEnabled())
        assertTrue(store.isDeveloperNoticesEnabled())
        assertFalse(store.isPrivacyOnboardingCompleted())

        // Simulate user toggling options in onboarding and continuing
        store.setAutoCrashReportingEnabled(true)
        store.setDeveloperNoticesEnabled(false)
        store.setPrivacyOnboardingCompleted(true)

        val reloaded = ProxySettingsStore(context)
        assertTrue(reloaded.isAutoCrashReportingEnabled())
        assertFalse(reloaded.isDeveloperNoticesEnabled())
        assertTrue(reloaded.isPrivacyOnboardingCompleted())
    }

    @Test
    fun `VaultStickerScanner sortItems orders by NEWEST, OLDEST, and SIGNATURE with missing signatures last`() {
        val dummyFile = tempFolder.newFile("dummy.webp")
        val items = listOf(
            VaultStickerItem(
                id = "no_sig_new",
                displayName = "a.webp",
                cachedFile = dummyFile,
                sourceUri = null,
                isAnimated = false,
                publisher = "   \n ",
                packName = null,
                packId = null,
                sizeBytes = 100L,
                lastModified = 3000L
            ),
            VaultStickerItem(
                id = "beta_old",
                displayName = "b.webp",
                cachedFile = dummyFile,
                sourceUri = null,
                isAnimated = false,
                publisher = "Beta Pack",
                packName = null,
                packId = null,
                sizeBytes = 100L,
                lastModified = 1000L
            ),
            VaultStickerItem(
                id = "alpha_mid",
                displayName = "c.webp",
                cachedFile = dummyFile,
                sourceUri = null,
                isAnimated = false,
                publisher = "alpha pack",
                packName = null,
                packId = null,
                sizeBytes = 100L,
                lastModified = 2000L
            )
        )

        val newest = VaultStickerScanner.sortItems(items, VaultSortOrder.NEWEST)
        assertEquals(listOf("no_sig_new", "alpha_mid", "beta_old"), newest.map { it.id })

        val oldest = VaultStickerScanner.sortItems(items, VaultSortOrder.OLDEST)
        assertEquals(listOf("beta_old", "alpha_mid", "no_sig_new"), oldest.map { it.id })

        val bySig = VaultStickerScanner.sortItems(items, VaultSortOrder.SIGNATURE)
        assertEquals(listOf("alpha_mid", "beta_old", "no_sig_new"), bySig.map { it.id })
    }

    @Test
    fun `BackupManager restoreBackup rejects entry-limit zip bomb and unsupported schemaVersion`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = AppDatabase.getInstance(context)
        val backupManager = BackupManager(context, db.stickerPackDao())

        // Unsupported schemaVersion
        val futureZipOut = ByteArrayOutputStream()
        ZipOutputStream(futureZipOut).use { zos ->
            val badManifest = Json.encodeToString(BackupManifest(schemaVersion = 99))
            zos.putNextEntry(ZipEntry(BackupManager.MANIFEST_FILE_NAME))
            zos.write(badManifest.toByteArray(Charsets.UTF_8))
            zos.closeEntry()
        }
        val schemaErr = backupManager.restoreBackup(ByteArrayInputStream(futureZipOut.toByteArray()))
        assertTrue(schemaErr.isFailure)

        // Exceeds MAX_RESTORE_ENTRIES
        val bombZipOut = ByteArrayOutputStream()
        ZipOutputStream(bombZipOut).use { zos ->
            val manifestBytes = Json.encodeToString(BackupManifest(schemaVersion = 1)).toByteArray(Charsets.UTF_8)
            zos.putNextEntry(ZipEntry(BackupManager.MANIFEST_FILE_NAME))
            zos.write(manifestBytes)
            zos.closeEntry()
            for (i in 0..BackupManager.MAX_RESTORE_ENTRIES) {
                zos.putNextEntry(ZipEntry("files/p/s_$i.txt"))
                zos.write(1)
                zos.closeEntry()
            }
        }
        val bombErr = backupManager.restoreBackup(ByteArrayInputStream(bombZipOut.toByteArray()))
        assertTrue(bombErr.isFailure)
        assertTrue(bombErr.exceptionOrNull() is SecurityException)
    }

    @Test
    fun `PackConversionWorker preserves localDir on OS stop and prunes expanded cache dirs`() {
        // OS stop/reschedule preserves localDir; terminal completion and explicit cancel clean up
        assertFalse(
            PackConversionWorker.shouldDeleteLocalDirOnExit(
                completedSuccessfully = false,
                shouldCleanupOnTerminalResult = true,
                isStopped = true,
                stopReason = WorkInfo.STOP_REASON_TIMEOUT,
                sdkInt = Build.VERSION_CODES.S
            )
        )
        assertTrue(
            PackConversionWorker.shouldDeleteLocalDirOnExit(
                completedSuccessfully = true,
                shouldCleanupOnTerminalResult = true,
                isStopped = true,
                stopReason = WorkInfo.STOP_REASON_TIMEOUT,
                sdkInt = Build.VERSION_CODES.S
            )
        )
        assertTrue(
            PackConversionWorker.shouldDeleteLocalDirOnExit(
                completedSuccessfully = false,
                shouldCleanupOnTerminalResult = false,
                isStopped = true,
                stopReason = WorkInfo.STOP_REASON_CANCELLED_BY_APP,
                sdkInt = Build.VERSION_CODES.S
            )
        )

        val now = 100_000_000L
        val oldTime = now - 7 * 3600_000L
        val freshTime = now - 1000L

        val fakeCache = tempFolder.newFolder("w_cache")
        val fakeFiles = tempFolder.newFolder("w_files")
        val staleTray = File(fakeCache, "tray_pick_1.png").apply { writeText("old"); setLastModified(oldTime) }
        val freshTray = File(fakeCache, "tray_pick_2.png").apply { writeText("new"); setLastModified(freshTime) }
        val stalePreview = File(fakeCache, "tg_preview/old.webp").apply {
            parentFile?.mkdirs(); writeText("old"); setLastModified(oldTime)
        }
        val staleVault = File(fakeCache, "vault_scan_cache/old.webp").apply {
            parentFile?.mkdirs(); writeText("old"); setLastModified(oldTime)
        }
        val staleExport = File(fakeCache, "media_export_tmp/old.gif").apply {
            parentFile?.mkdirs(); writeText("old"); setLastModified(oldTime)
        }
        val freshExport = File(fakeCache, "media_export_tmp/fresh.gif").apply {
            parentFile?.mkdirs(); writeText("new"); setLastModified(freshTime)
        }

        PackConversionWorker.cleanupStaleCacheDirs(fakeCache, fakeFiles, nowMs = now)

        assertFalse(staleTray.exists())
        assertTrue(freshTray.exists())
        assertFalse(stalePreview.exists())
        assertFalse(staleVault.exists())
        assertFalse(staleExport.exists())
        assertTrue(freshExport.exists())

        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = ProxySettingsStore(context)
        store.setProxyBaseUrl(BuildConfig.TG2WA_PROXY_BASE_URL)
        assertEquals(null, store.getCustomProxyBaseUrl())
        store.setProxyBaseUrl("https://custom.example.com")
        assertEquals("https://custom.example.com", store.getCustomProxyBaseUrl())
        val resetUrl = store.resetProxyBaseUrl()
        assertEquals(BuildConfig.TG2WA_PROXY_BASE_URL, resetUrl)
        assertEquals(null, store.getCustomProxyBaseUrl())
        assertEquals(BuildConfig.PROXY_BASE_URL, store.getProxyBaseUrl())
    }

    @Test
    fun `concurrent import guards, case-insensitive DAO lookup, semaphore isolation, and media chooser contract`() = runBlocking {
        // 1. ShareIntentParser rejects malformed URLs and raw arbitrary words
        val badLinkIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://t.me/addstickers/bad-name!"))
        assertTrue(ShareIntentParser.parse(badLinkIntent) is IncomingShareAction.InvalidTelegramLink)
        val rawWordIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, "hrhejrj")
        }
        assertTrue(ShareIntentParser.parse(rawWordIntent) is IncomingShareAction.InvalidTelegramLink)

        // 2. Duplicate / existing pack decision logic
        assertEquals(
            TelegramImportDecision.ALREADY_IMPORTING,
            HomeViewModel.evaluateTelegramImportDecision(
                isAlreadyImporting = true,
                existsInDatabase = true,
                forceReimport = true
            )
        )
        assertEquals(
            TelegramImportDecision.EXISTS_IN_DB,
            HomeViewModel.evaluateTelegramImportDecision(
                isAlreadyImporting = false,
                existsInDatabase = true,
                forceReimport = false
            )
        )
        assertEquals(
            TelegramImportDecision.PROCEED,
            HomeViewModel.evaluateTelegramImportDecision(
                isAlreadyImporting = false,
                existsInDatabase = true,
                forceReimport = true
            )
        )
        assertEquals(
            TelegramImportDecision.PROCEED,
            HomeViewModel.evaluateTelegramImportDecision(
                isAlreadyImporting = false,
                existsInDatabase = false,
                forceReimport = false
            )
        )

        // 3. Lowercased unique work names & distinct notification IDs
        assertEquals("tg_import_mypack_1", PackConversionWorker.telegramWorkName("  MyPack_1  "))
        assertEquals(
            PackConversionWorker.telegramWorkName("CatPack"),
            PackConversionWorker.telegramWorkName("catpack")
        )
        val idA = java.util.UUID.fromString("12345678-1111-2222-3333-abcdef012345")
        val idB = java.util.UUID.fromString("87654321-4444-5555-6666-fedcba543210")
        val notifA = PackConversionWorker.workerNotificationId(idA)
        val notifB = PackConversionWorker.workerNotificationId(idB)
        assertTrue(notifA > PackConversionWorker.NOTIFICATION_ID_BASE)
        assertTrue(notifB > PackConversionWorker.NOTIFICATION_ID_BASE)
        assertNotEquals(notifA, notifB)

        // 4. Case-insensitive Room DAO lookup by sourceTelegramName
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = AppDatabase.getInstance(context)
        val dao = db.stickerPackDao()
        withContext(Dispatchers.IO) {
            dao.insertPack(
                StickerPackEntity(
                    identifier = "ci_pack_1",
                    name = "Cat Pack",
                    publisher = "TG2WA",
                    trayImageFile = "tray.png",
                    imageDataVersion = "1",
                    avoidCache = false,
                    animatedStickerPack = false,
                    sourceTelegramName = "CatPack",
                    createdAt = System.currentTimeMillis()
                )
            )
            assertEquals(1, dao.getPackEntitiesBySourceTelegramName("catpack").size)
            assertEquals(1, dao.getPackEntitiesBySourceTelegramName("CATPACK").size)
            dao.deletePacksBySourceTelegramName("cAtPaCk")
            assertTrue(dao.getPackEntitiesBySourceTelegramName("CatPack").isEmpty())
        }

        // 5. ConversionSemaphore serializes concurrent permits and scopes cancellation to owner
        var activeCount = 0
        var maxActive = 0
        val cancelledSessionIds = mutableListOf<Long>()
        val job1 = launch(Dispatchers.Default) {
            ConversionSemaphore.withPermit("worker-1") {
                activeCount++
                if (activeCount > maxActive) maxActive = activeCount
                ConversionSemaphore.onSessionStarted(101L)
                delay(40)
                // Cancelling worker-2 must NOT touch worker-1's session
                ConversionSemaphore.cancelOwner("worker-2") { cancelledSessionIds.add(it) }
                assertTrue(cancelledSessionIds.isEmpty())
                // Cancelling worker-1 cancels ONLY 101L
                ConversionSemaphore.cancelOwner("worker-1") { cancelledSessionIds.add(it) }
                ConversionSemaphore.onSessionFinished(101L)
                activeCount--
            }
        }
        val job2 = launch(Dispatchers.Default) {
            delay(10)
            ConversionSemaphore.withPermit("worker-2") {
                activeCount++
                if (activeCount > maxActive) maxActive = activeCount
                delay(20)
                activeCount--
            }
        }
        job1.join()
        job2.join()
        assertEquals(1, maxActive)
        assertEquals(listOf(101L), cancelledSessionIds)
    }

    @Test
    fun `offline detection checks validated internet capabilities and maps network errors cleanly`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val shadowCm = Shadows.shadowOf(cm)

        // 1. Network with INTERNET only (not VALIDATED) -> offline / unvalidated
        val initialNetwork = cm.activeNetwork
        if (initialNetwork != null) {
            val unvalidatedCaps = ShadowNetworkCapabilities.newInstance()
            Shadows.shadowOf(unvalidatedCaps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            shadowCm.setNetworkCapabilities(initialNetwork, unvalidatedCaps)
            assertFalse(isNetworkAvailable(context))

            // 2. Validated INTERNET capability -> online
            val validatedCaps = ShadowNetworkCapabilities.newInstance()
            Shadows.shadowOf(validatedCaps).apply {
                addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            }
            shadowCm.setNetworkCapabilities(initialNetwork, validatedCaps)
            assertTrue(isNetworkAvailable(context))
        }

        // 3. Offline when no active network
        shadowCm.setDefaultNetworkActive(false)
        @Suppress("DEPRECATION")
        shadowCm.setActiveNetworkInfo(null)
        assertFalse(isNetworkAvailable(context))

        // 4. Network error mapping suppresses raw hostnames like tg2wa-proxy.onrender.com
        val expectedFriendly = context.getString(R.string.error_no_internet)
        assertEquals(
            "No internet connection. Please check your Wi-Fi or mobile data and try again.",
            expectedFriendly
        )

        val unknownHost = UnknownHostException(
            "Unable to resolve host \"tg2wa-proxy.onrender.com\": No address associated with hostname"
        )
        val connectEx = ConnectException("Failed to connect to tg2wa-proxy.onrender.com/1.2.3.4:443")
        val timeoutEx = SocketTimeoutException("failed to connect to tg2wa-proxy.onrender.com/1.2.3.4")
        val wrapped = IOException("Edge failover failed", unknownHost)

        for (err in listOf(unknownHost, connectEx, timeoutEx, wrapped)) {
            val mapped = resolveFriendlyNetworkError(context, err)
            assertEquals(expectedFriendly, mapped)
            val workerMsg = PackConversionWorker.resolveTelegramErrorMessage(context, err)
            assertEquals(expectedFriendly, workerMsg)
            assertFalse(workerMsg.contains("tg2wa-proxy.onrender.com"))
        }

        // Non-network, unknown errors fall back to the localized generic message rather than leaking raw exception text
        val nonNetwork = IllegalStateException("Unexpected parser bug")
        assertEquals(null, resolveFriendlyNetworkError(context, nonNetwork))
        assertEquals(
            context.getString(com.tg2wa.stickers.R.string.worker_conversion_failed),
            PackConversionWorker.resolveTelegramErrorMessage(context, nonNetwork)
        )
    }

    @Test
    fun `StickerOutlineProcessor insets full-bleed opaque sticker so border is visible on all sides`() {
        val fullBleed = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
        fullBleed.eraseColor(Color.BLUE)

        val outlined = com.tg2wa.stickers.domain.export.StickerOutlineProcessor.applyStickerOutline(
            source = fullBleed,
            strokeWidthPx = 12f,
            strokeColor = Color.WHITE
        )
        fullBleed.recycle()

        assertEquals(512, outlined.width)
        assertEquals(512, outlined.height)
        // Outer corner remains transparent after inward inset
        assertEquals(0, Color.alpha(outlined.getPixel(0, 0)))
        // Center remains opaque blue
        assertEquals(Color.BLUE, outlined.getPixel(256, 256))
        // White border pixels appear along the left edge inset region
        var leftWhiteCount = 0
        for (x in 1..25) {
            val px = outlined.getPixel(x, 256)
            if (Color.alpha(px) > 200 && Color.red(px) > 240 && Color.green(px) > 240 && Color.blue(px) > 240) {
                leftWhiteCount++
            }
        }
        assertTrue("Expected visible white outline along full-bleed left edge, found $leftWhiteCount", leftWhiteCount >= 5)
        outlined.recycle()
    }

    @Test
    fun `RemoteNotice action_url host allowlist, UriMediaCopier size cap cleanup, and low-RAM concurrency`() {
        // 1. Trusted HTTPS hosts allowed; HTTP, userinfo, and arbitrary domains rejected
        assertTrue(RemoteNotice.isAllowedNoticeActionUrl("https://github.com/AnasAbdullh/TG2WA-Stickers/releases"))
        assertTrue(RemoteNotice.isAllowedNoticeActionUrl("https://raw.githubusercontent.com/AnasAbdullh/TG2WA-Stickers/main/notice.json"))
        assertTrue(RemoteNotice.isAllowedNoticeActionUrl("https://t.me/tg2wa_bot"))
        assertTrue(RemoteNotice.isAllowedNoticeActionUrl("https://telegram.me/tg2wa_bot"))
        assertFalse(RemoteNotice.isAllowedNoticeActionUrl("http://github.com/AnasAbdullh"))
        assertFalse(RemoteNotice.isAllowedNoticeActionUrl("https://evil.example.com/phish"))
        assertFalse(RemoteNotice.isAllowedNoticeActionUrl("https://user:pass@github.com/test"))

        // 2. UriMediaCopier enforces maxBytes and cleans up partial destination file on failure
        val context = ApplicationProvider.getApplicationContext<Context>()
        val destDir = tempFolder.newFolder("copier_cap")
        val bigSrc = File(tempFolder.root, "oversized.bin").apply {
            writeBytes(ByteArray(2048) { 7 })
        }
        val rejected = UriMediaCopier.copySingleUri(
            context = context,
            uri = Uri.fromFile(bigSrc),
            destDir = destDir,
            prefix = "too_big",
            maxBytes = 1024L
        )
        assertEquals(null, rejected)
        assertTrue(destDir.listFiles()?.isEmpty() == true)

        val accepted = UriMediaCopier.copySingleUri(
            context = context,
            uri = Uri.fromFile(bigSrc),
            destDir = destDir,
            prefix = "ok_file",
            maxBytes = 4096L
        )
        assertEquals(2048L, accepted?.length())

        // 3. Low-RAM concurrency bounds
        assertEquals(1, ConversionEngine.defaultConversionConcurrency(isLowRam = true))
        assertEquals(2, ConversionEngine.defaultStaticConcurrency(isLowRam = true))
        assertEquals(1, ConversionEngine.defaultAnimatedConcurrency(isLowRam = true))
    }

    @Test
    fun `VaultStickerScanner persists and reloads cache manifest and detects diff changes`() {
        val cacheDir = tempFolder.newFolder("vault_cache_manifest")
        val file1 = File(cacheDir, "a1.webp").apply {
            writeBytes(TestMediaFixtures.buildStaticWebpBytes(512, 512, 4_000))
        }
        val file2 = File(cacheDir, "a2.webp").apply {
            writeBytes(TestMediaFixtures.buildStaticWebpBytes(512, 512, 5_000))
        }
        val treeUri = "content://com.android.externalstorage.documents/tree/primary%3AStickers"
        val items = listOf(
            VaultStickerItem(
                id = "uri_1",
                displayName = "s1.webp",
                cachedFile = file1,
                sourceUri = Uri.parse("content://doc/1"),
                isAnimated = false,
                publisher = "Anas",
                packName = "Pack 1",
                packId = "p1",
                sizeBytes = file1.length(),
                lastModified = 1000L
            ),
            VaultStickerItem(
                id = "uri_2",
                displayName = "s2.webp",
                cachedFile = file2,
                sourceUri = Uri.parse("content://doc/2"),
                isAnimated = true,
                publisher = null,
                packName = null,
                packId = null,
                sizeBytes = file2.length(),
                lastModified = 2000L
            )
        )

        VaultStickerScanner.saveCachedItems(cacheDir, treeUri, items)

        val reloaded = VaultStickerScanner.loadCachedItems(cacheDir, treeUri)
        assertEquals(2, reloaded.size)
        assertFalse(VaultStickerScanner.hasItemsChanged(items, reloaded))

        // Different folder URI does not reuse stale cache
        assertTrue(VaultStickerScanner.loadCachedItems(cacheDir, "content://other").isEmpty())

        // Adding, modifying, or removing items triggers diff update
        val modified = listOf(reloaded[0].copy(lastModified = 3000L), reloaded[1])
        assertTrue(VaultStickerScanner.hasItemsChanged(reloaded, modified))
        assertTrue(VaultStickerScanner.hasItemsChanged(reloaded, listOf(reloaded[0])))
    }

    @Test
    fun `LocalFileManagerGetContentContract uses ACTION_GET_CONTENT without EXTRA_MIME_TYPES and with Downloads initial URI`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val contract = LocalFileManagerGetContentContract()
        val intent = contract.createIntent(context, Unit)

        assertEquals(Intent.ACTION_GET_CONTENT, intent.action)
        assertTrue(intent.categories?.contains(Intent.CATEGORY_OPENABLE) == true)
        assertEquals("*/*", intent.type)
        assertFalse(intent.hasExtra(Intent.EXTRA_MIME_TYPES))
        assertEquals(true, intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false))
        assertEquals(false, intent.getBooleanExtra(Intent.EXTRA_LOCAL_ONLY, true))

        val initialUri = androidx.core.content.IntentCompat.getParcelableExtra(
            intent,
            android.provider.DocumentsContract.EXTRA_INITIAL_URI,
            Uri::class.java
        )
        assertEquals(
            android.provider.DocumentsContract.buildRootUri(
                "com.android.providers.downloads.documents",
                "downloads"
            ),
            initialUri
        )

        val u1 = Uri.parse("content://media/external/images/1")
        val u2 = Uri.parse("content://media/external/video/2")
        val singleResult = Intent().apply { data = u1 }
        assertEquals(listOf(u1), contract.parseResult(Activity.RESULT_OK, singleResult))

        val multiResult = Intent().apply {
            clipData = ClipData.newRawUri("media", u1).apply {
                addItem(ClipData.Item(u2))
            }
        }
        assertEquals(listOf(u1, u2), contract.parseResult(Activity.RESULT_OK, multiResult))
        assertTrue(contract.parseResult(Activity.RESULT_CANCELED, multiResult).isEmpty())
    }

    @Test
    fun `VaultStickerScanner in-memory cache and resolveInitialUiState prevent cold-start empty flash`() {
        VaultStickerScanner.clearInMemoryCache()
        val treeUri = "content://com.android.externalstorage.documents/tree/whatsapp"

        val coldState = com.tg2wa.stickers.ui.vault.WhatsAppVaultViewModel.resolveInitialUiState(treeUri)
        assertFalse(coldState.isCacheLoaded)
        assertTrue(coldState.items.isEmpty())

        val unlinkedState = com.tg2wa.stickers.ui.vault.WhatsAppVaultViewModel.resolveInitialUiState("")
        assertTrue(unlinkedState.isCacheLoaded)
        assertTrue(unlinkedState.items.isEmpty())

        val cacheDir = tempFolder.newFolder("vault_in_mem_cache")
        val f1 = File(cacheDir, "s1.webp").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val item1 = com.tg2wa.stickers.domain.vault.VaultStickerItem(
            id = "s1",
            displayName = "s1.webp",
            cachedFile = f1,
            sourceUri = null,
            isAnimated = false,
            publisher = "Test",
            packName = "Pack",
            packId = "p1",
            sizeBytes = 4L,
            lastModified = 1000L
        )
        VaultStickerScanner.saveCachedItems(cacheDir, treeUri, listOf(item1))

        val warmState = com.tg2wa.stickers.ui.vault.WhatsAppVaultViewModel.resolveInitialUiState(treeUri)
        assertTrue(warmState.isCacheLoaded)
        assertEquals(listOf("s1"), warmState.items.map { it.id })

        VaultStickerScanner.clearInMemoryCache()
    }

    @Test
    fun `importing fewer than 3 stickers or mixed types resolves to localized min-stickers error`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val root = tempFolder.newFolder("min_stickers_error_root")
        val engine = createEngine(root)
        val inputs = (0..1).map { idx ->
            val file = tempFolder.newFile("anim_only_$idx.webp").apply {
                writeBytes(com.tg2wa.stickers.domain.converter.TestMediaFixtures.buildAnimatedWebpBytes())
            }
            LocalMediaInput(file = file, kind = LocalMediaKind.ANIMATED_WEBP)
        }

        val thrown = runCatching {
            engine.convertAndPackageLocal(
                sourceKey = "too_few_local",
                packTitle = "Too Few",
                localInputs = inputs,
                onConvertProgress = { _, _ -> },
                onValidating = {}
            )
        }.exceptionOrNull()

        assertTrue(thrown is com.tg2wa.stickers.domain.converter.ConversionException)
        assertEquals(
            context.getString(com.tg2wa.stickers.R.string.error_pack_min_stickers_same_type),
            PackConversionWorker.resolveTelegramErrorMessage(context, thrown!!)
        )

        val arConfig = android.content.res.Configuration(context.resources.configuration).apply {
            setLocale(java.util.Locale("ar"))
        }
        val arContext = context.createConfigurationContext(arConfig)
        val arMessage = PackConversionWorker.resolveTelegramErrorMessage(arContext, thrown)
        assertEquals(
            arContext.getString(com.tg2wa.stickers.R.string.error_pack_min_stickers_same_type),
            arMessage
        )
        assertFalse(arMessage.contains("WhatsApp requires"))
        assertFalse(
            com.tg2wa.stickers.util.resolveResignErrorMessage(
                arContext,
                IllegalStateException("Internal SQLite error")
            ).contains("Internal SQLite error")
        )
    }

    private fun createEngine(root: File): ConversionEngine {
        val fakeRunner = FfmpegRunner { FfmpegExecutionResult(true, 0, "") }
        val tmp = tempFolder.newFolder("tmp_${System.nanoTime()}")
        return ConversionEngine(
            staticWebpConverter = StaticWebpConverter(fakeRunner, tmp),
            webmVideoConverter = WebmVideoConverter(fakeRunner, tmp),
            tgsVectorConverter = TgsVectorConverter(tmp, fakeRunner),
            trayIconGenerator = TrayIconGenerator(tmp, fakeRunner),
            permanentStickersRoot = root
        )
    }
}
