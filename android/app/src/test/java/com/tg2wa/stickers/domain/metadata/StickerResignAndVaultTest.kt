package com.tg2wa.stickers.domain.metadata

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.tg2wa.stickers.ProxySettingsStore
import com.tg2wa.stickers.SavedTelegramPackRecord
import com.tg2wa.stickers.data.local.AppDatabase
import com.tg2wa.stickers.data.local.StickerEntity
import com.tg2wa.stickers.data.local.StickerPackEntity
import com.tg2wa.stickers.data.remote.ProxyApiClient
import com.tg2wa.stickers.data.repository.ReSignStickerInput
import com.tg2wa.stickers.data.repository.StickerPackRepository
import com.tg2wa.stickers.domain.converter.ConversionEngine
import com.tg2wa.stickers.domain.converter.FfmpegExecutionResult
import com.tg2wa.stickers.domain.converter.FfmpegRunner
import com.tg2wa.stickers.domain.converter.StaticWebpConverter
import com.tg2wa.stickers.domain.converter.TestMediaFixtures
import com.tg2wa.stickers.domain.converter.TgsVectorConverter
import com.tg2wa.stickers.domain.converter.TrayIconGenerator
import com.tg2wa.stickers.domain.converter.WebmVideoConverter
import com.tg2wa.stickers.domain.converter.WhatsAppValidationSpec
import com.tg2wa.stickers.domain.splitter.SplitCandidate
import com.tg2wa.stickers.domain.vault.VaultStickerScanner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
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
class StickerResignAndVaultTest {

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
    fun `scenario 7 - borderline 99_9 KB static and 499_9 KB animated stickers trigger fallback re-compression guard`() = runBlocking {
        // 102,300 bytes (~99.9 KiB): adding ~250 B EXIF crosses 102,400 byte WhatsApp limit
        val borderlineStatic = TestMediaFixtures.writeStaticWebp(
            File(tempFolder.root, "borderline_static.webp"),
            width = 512,
            height = 512,
            size = 102_300
        )
        // 511,900 bytes (~499.9 KiB): adding ~250 B EXIF crosses 512,000 byte WhatsApp limit
        val borderlineAnimated = TestMediaFixtures.writeAnimatedWebp(
            File(tempFolder.root, "borderline_anim.webp"),
            frameDurationsMs = listOf(80, 80, 80),
            targetSize = 511_900
        )

        var staticFallbackTriggered = false
        var animFallbackTriggered = false

        val runner = FfmpegRunner { args ->
            val out = File(args.last())
            val isAnim = args.any { it == "libwebp_anim" }
            if (isAnim) {
                animFallbackTriggered = true
                TestMediaFixtures.writeAnimatedWebp(out, frameDurationsMs = listOf(80, 80, 80), targetSize = 400_000)
            } else {
                staticFallbackTriggered = true
                TestMediaFixtures.writeStaticWebp(out, width = 512, height = 512, size = 50_000)
            }
            FfmpegExecutionResult(true, 0, "")
        }

        val processor = StickerResignProcessor(
            staticWebpConverter = StaticWebpConverter(runner, tempFolder.root),
            webmVideoConverter = WebmVideoConverter(runner, tempFolder.root),
            ffmpegRunner = runner,
            tempRootDir = tempFolder.root
        )

        val outStatic = File(tempFolder.root, "signed_static.webp")
        val staticRes = processor.writeMetadataWithGuard(
            sourceFile = borderlineStatic,
            outputFile = outStatic,
            meta = StickerMetadata("Border Static", "Anas", "bs_1"),
            isAnimated = false
        )
        assertTrue(staticRes.isSuccess)
        assertTrue(staticFallbackTriggered)
        assertTrue(outStatic.length() <= WhatsAppValidationSpec.STATIC_HARD_MAX_BYTES)
        assertEquals("Anas", WebpMetadataEditor.readMetadata(outStatic.readBytes())?.publisher)
        assertTrue(WhatsAppValidationSpec.isValidStaticStickerPostExif(outStatic))

        val outAnim = File(tempFolder.root, "signed_anim.webp")
        val animRes = processor.writeMetadataWithGuard(
            sourceFile = borderlineAnimated,
            outputFile = outAnim,
            meta = StickerMetadata("Border Anim", "Anas", "ba_1"),
            isAnimated = true
        )
        assertTrue(animRes.isSuccess)
        assertTrue(animFallbackTriggered)
        assertTrue(outAnim.length() <= WhatsAppValidationSpec.ANIMATED_HARD_MAX_BYTES)
        assertEquals("Anas", WebpMetadataEditor.readMetadata(outAnim.readBytes())?.publisher)
        assertTrue(WhatsAppValidationSpec.isValidAnimatedStickerPostExif(outAnim))
    }

    @Test
    fun `scenario 8 - scanning directory with nomedia, truncated webp, and non-webp files never crashes`() = runBlocking {
        val dir = tempFolder.newFolder("vault_dir")
        File(dir, ".nomedia").writeText("")
        File(dir, "truncated.webp").writeBytes("RIFF\u0020\u0000\u0000\u0000WEBP".toByteArray())
        File(dir, "random_jpg.webp").writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()))
        File(dir, "notes.txt").writeText("ignore me")

        val validStatic = TestMediaFixtures.buildStaticWebpBytes(512, 512, 4_000)
        val signedStatic = WebpMetadataEditor.writeMetadata(validStatic, StickerMetadata("Pack", "Anas", "p1"))
        File(dir, "good_static.webp").writeBytes(signedStatic)

        val validAnim = TestMediaFixtures.buildAnimatedWebpBytes(512, 512, listOf(80, 80), targetSize = 8_000)
        File(dir, "good_anim.webp").writeBytes(validAnim)

        val scanned = VaultStickerScanner.scanDirectory(dir)
        assertEquals(2, scanned.size)
        val byName = scanned.associateBy { it.displayName }
        assertFalse(byName["good_static.webp"]!!.isAnimated)
        assertEquals("Anas", byName["good_static.webp"]!!.publisher)
        assertTrue(byName["good_anim.webp"]!!.isAnimated)
        assertEquals(null, byName["good_anim.webp"]!!.publisher)
    }

    @Test
    fun `scenario 9 - enforces no mixed selection, min 3 for new pack, 1 to 2 for existing pack, and over-30 auto-split`() {
        // Mixed static + animated rejected
        val mixed = StickerResignValidator.validateSelection(
            selectedIsAnimatedFlags = listOf(false, true),
            mode = ResignDestinationMode.NEW_PACK
        )
        assertEquals(ResignValidationResult.Invalid(ResignInvalidReason.MIXED_TYPES), mixed)

        // 1-2 stickers blocked for New Pack
        val tooFewNew = StickerResignValidator.validateSelection(
            selectedIsAnimatedFlags = listOf(false, false),
            mode = ResignDestinationMode.NEW_PACK
        )
        assertEquals(ResignValidationResult.Invalid(ResignInvalidReason.TOO_FEW_FOR_NEW_PACK), tooFewNew)

        // 1-2 stickers succeed for Existing Pack when type matches & total <= 30
        val existingStatic = ExistingPackSummary(
            identifier = "exist_1",
            name = "Existing",
            animatedStickerPack = false,
            totalStickerCount = 28,
            selectedStickerCount = 28
        )
        val okExisting = StickerResignValidator.validateSelection(
            selectedIsAnimatedFlags = listOf(false, false),
            mode = ResignDestinationMode.EXISTING_PACK,
            targetPack = existingStatic
        )
        assertEquals(ResignValidationResult.Valid, okExisting)

        // Overflow > 30 rejected for existing pack
        val overExisting = StickerResignValidator.validateSelection(
            selectedIsAnimatedFlags = listOf(false, false, false),
            mode = ResignDestinationMode.EXISTING_PACK,
            targetPack = existingStatic
        )
        assertEquals(
            ResignValidationResult.Invalid(ResignInvalidReason.EXISTING_PACK_CAPACITY_EXCEEDED),
            overExisting
        )

        // Type mismatch rejected for existing pack
        val mismatchExisting = StickerResignValidator.validateSelection(
            selectedIsAnimatedFlags = listOf(true),
            mode = ResignDestinationMode.EXISTING_PACK,
            targetPack = existingStatic
        )
        assertEquals(
            ResignValidationResult.Invalid(ResignInvalidReason.TYPE_MISMATCH_EXISTING_PACK),
            mismatchExisting
        )

        // > 30 stickers auto-split cleanly (e.g. 31 -> 28 + 3, never < 3 trailing pack)
        val split31 = StickerResignValidator.splitForNewPacks(
            baseIdentifier = "vault_31",
            packTitle = "Vault Pack",
            items = (1..31).map { SplitCandidate(isAnimated = false, payload = "s$it") }
        )
        assertEquals(2, split31.chunks.size)
        assertEquals(listOf(28, 3), split31.chunks.map { it.items.size })
        assertTrue(split31.chunks.all { it.items.size in 3..30 })
    }

    @Test
    fun `scenario 10 - atomic re-sign keeps old pack intact if writing new pack fails mid-way`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = AppDatabase.getInstance(context)
        val dao = db.stickerPackDao()
        val permanentRoot = File(context.filesDir, "stickers").apply {
            deleteRecursively()
            mkdirs()
        }

        val runner = FfmpegRunner { args ->
            val target = File(args.last())
            TestMediaFixtures.writeStaticWebp(target, width = 512, height = 512, size = 20_000)
            FfmpegExecutionResult(true, 0, "")
        }
        val engine = createEngine(permanentRoot, runner)
        val staticConverter = StaticWebpConverter(runner, tempFolder.root)
        val resignProcessor = StickerResignProcessor(
            staticWebpConverter = staticConverter,
            webmVideoConverter = WebmVideoConverter(runner, tempFolder.root),
            ffmpegRunner = runner,
            tempRootDir = tempFolder.root
        )
        val repo = StickerPackRepository(
            context = context,
            dao = dao,
            apiClient = ProxyApiClient(),
            conversionEngine = engine,
            resignProcessor = resignProcessor,
            staticWebpConverter = staticConverter
        )

        // Seed old pack with 3 stickers on disk, then delete 3rd file so re-sign fails mid-way
        val oldId = "atomic_old_pack"
        val oldDir = File(permanentRoot, oldId).apply { mkdirs() }
        File(oldDir, "tray.png").writeBytes(TestMediaFixtures.buildPngBytes(96, 96, 1_500))
        File(oldDir, "0.webp").writeBytes(TestMediaFixtures.buildStaticWebpBytes(512, 512, 8_000))
        File(oldDir, "1.webp").writeBytes(TestMediaFixtures.buildStaticWebpBytes(512, 512, 8_000))
        // 2.webp intentionally missing to trigger mid-way failure!

        withContext(Dispatchers.IO) {
            dao.insertPackWithStickers(
                StickerPackEntity(
                    identifier = oldId,
                    name = "Original Pack",
                    publisher = "Old Author",
                    trayImageFile = "tray.png",
                    animatedStickerPack = false,
                    sourceTelegramName = oldId
                ),
                listOf(
                    StickerEntity(packIdentifier = oldId, imageFileName = "0.webp", emojis = "😀"),
                    StickerEntity(packIdentifier = oldId, imageFileName = "1.webp", emojis = "😀"),
                    StickerEntity(packIdentifier = oldId, imageFileName = "2.webp", emojis = "😀")
                )
            )
        }

        val failResult = repo.resignExistingPacks(
            packIdentifiers = listOf(oldId),
            newName = "Re-Signed Pack",
            newPublisher = "New Author",
            replaceOldPack = true
        )
        assertTrue(failResult.isFailure)

        // Old pack MUST still exist in Room and on disk!
        val stillExists = withContext(Dispatchers.IO) { dao.getPackWithStickers(oldId) }
        assertNotNull(stillExists)
        assertEquals("Old Author", stillExists!!.pack.publisher)
        assertTrue(File(oldDir, "0.webp").exists())
        assertEquals(1, withContext(Dispatchers.IO) { dao.getAllPacksWithStickers().size })

        // Now restore 2.webp and verify atomic replacement succeeds and cleans old pack
        File(oldDir, "2.webp").writeBytes(TestMediaFixtures.buildStaticWebpBytes(512, 512, 8_000))
        val successResult = repo.resignExistingPacks(
            packIdentifiers = listOf(oldId),
            newName = "Re-Signed Pack",
            newPublisher = "New Author",
            replaceOldPack = true
        )
        assertTrue(successResult.isSuccess)
        val created = successResult.getOrThrow().single()
        assertEquals("New Author", created.publisher)
        assertEquals(null, withContext(Dispatchers.IO) { dao.getPackWithStickers(oldId) })
        assertFalse(oldDir.exists())
        assertTrue(File(permanentRoot, "${created.identifier}/0.webp").exists())
        assertEquals(
            "New Author",
            WebpMetadataEditor.readMetadata(File(permanentRoot, "${created.identifier}/0.webp").readBytes())?.publisher
        )
    }

    @Test
    fun `scenario 11 - read-only SAF delete failure leaves newly created pack intact and usable`() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = AppDatabase.getInstance(context)
        val dao = db.stickerPackDao()
        val permanentRoot = File(context.filesDir, "stickers").apply {
            deleteRecursively()
            mkdirs()
        }

        val runner = FfmpegRunner { args ->
            val target = File(args.last())
            val bmp = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.CYAN)
            target.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bmp.recycle()
            FfmpegExecutionResult(true, 0, "")
        }
        val engine = createEngine(permanentRoot, runner)
        val repo = StickerPackRepository(context, dao, ProxyApiClient(), engine)

        val srcDir = tempFolder.newFolder("vault_inputs")
        val inputs = (1..3).map { idx ->
            val f = File(srcDir, "v_$idx.webp")
            val bmp = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888)
            bmp.eraseColor(Color.RED)
            // write valid static WebP bytes
            f.writeBytes(TestMediaFixtures.buildStaticWebpBytes(512, 512, 8_000))
            bmp.recycle()
            ReSignStickerInput(file = f, isAnimated = false)
        }

        val created = repo.createReSignedPacksFromWebpFiles(
            packTitle = "Vault Pack",
            publisher = "Anas Studio",
            inputs = inputs
        ).getOrThrow()
        assertEquals(1, created.size)

        // Simulate read-only SAF URIs where delete fails/throws SecurityException
        val safOutcome = VaultStickerScanner.deleteSafDocumentsSafely(
            context = context,
            uris = listOf(
                Uri.parse("content://com.android.externalstorage.documents/document/1"),
                Uri.parse("content://com.android.externalstorage.documents/document/2")
            ),
            deleteDocumentFn = { _, _ -> throw SecurityException("Read-only SAF URI") }
        )
        assertEquals(0, safOutcome.deletedCount)
        assertEquals(2, safOutcome.failedCount)

        // Simulate mixed SAF deletion where index 0 fails, index 1 succeeds, index 2 fails
        val uri0 = Uri.parse("content://com.android.externalstorage.documents/document/0")
        val uri1 = Uri.parse("content://com.android.externalstorage.documents/document/1")
        val uri2 = Uri.parse("content://com.android.externalstorage.documents/document/2")
        val partialOutcome = VaultStickerScanner.deleteSafDocumentsSafely(
            context = context,
            uris = listOf(uri0, uri1, uri2),
            deleteDocumentFn = { _, uri -> uri == uri1 }
        )
        assertEquals(1, partialOutcome.deletedCount)
        assertEquals(2, partialOutcome.failedCount)
        assertEquals(setOf(uri1), partialOutcome.deletedUris)

        // Newly created pack remains intact and usable in Room & disk
        val stored = withContext(Dispatchers.IO) { dao.getPackWithStickers(created.single().identifier) }
        assertNotNull(stored)
        assertEquals(3, stored!!.stickers.size)
        assertTrue(File(permanentRoot, "${created.single().identifier}/0.webp").exists())
    }

    @Test
    fun `proxySettingsStore persists defaultPublisherName with TG2WA Stickers fallback, vault URI, and saved packs`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = ProxySettingsStore(context)
        store.setDefaultPublisherName("")
        assertEquals("", store.getDefaultPublisherName())
        assertEquals("TG2WA Stickers", store.getEffectiveDefaultPublisher())

        store.setDefaultPublisherName("Anas Abdullah")
        assertEquals("Anas Abdullah", store.getDefaultPublisherName())
        assertEquals("Anas Abdullah", store.getEffectiveDefaultPublisher())

        store.setWhatsappVaultTreeUri("content://com.android.externalstorage.documents/tree/primary%3AAndroid%2Fmedia")
        assertTrue(store.getWhatsappVaultTreeUri().contains("externalstorage"))

        store.recordSavedTelegramPack(
            SavedTelegramPackRecord(
                name = "CatsPack",
                title = "Cute Cats",
                url = "https://t.me/addstickers/CatsPack",
                stickerCount = 24,
                savedAt = 1000L
            )
        )
        assertEquals(1, store.getSavedTelegramPacks().size)
        assertEquals("CatsPack", store.getSavedTelegramPacks().first().name)
        store.removeSavedTelegramPack("CatsPack")
        assertEquals(0, store.getSavedTelegramPacks().size)
    }

    @Test
    fun `scenario 12 - 1-2 vault stickers auto-pad static and 2-frame animated placeholders for new pack and add cleanly to existing pack`() = runBlocking {
        // Validator allows 1-2 when allowUnderMinWithPadding = true, still rejects empty and mixed
        assertEquals(
            ResignValidationResult.Valid,
            StickerResignValidator.validateSelection(
                selectedIsAnimatedFlags = listOf(false),
                mode = ResignDestinationMode.NEW_PACK,
                allowUnderMinWithPadding = true
            )
        )
        assertEquals(
            ResignValidationResult.Valid,
            StickerResignValidator.validateSelection(
                selectedIsAnimatedFlags = listOf(true, true),
                mode = ResignDestinationMode.NEW_PACK,
                allowUnderMinWithPadding = true
            )
        )
        assertEquals(
            ResignValidationResult.Invalid(ResignInvalidReason.MIXED_TYPES),
            StickerResignValidator.validateSelection(
                selectedIsAnimatedFlags = listOf(false, true),
                mode = ResignDestinationMode.NEW_PACK,
                allowUnderMinWithPadding = true
            )
        )

        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = AppDatabase.getInstance(context)
        val dao = db.stickerPackDao()
        val permanentRoot = File(context.filesDir, "stickers").apply {
            deleteRecursively()
            mkdirs()
        }

        val runner = FfmpegRunner { args ->
            val target = File(args.last())
            if (args.any { it == "libwebp_anim" }) {
                TestMediaFixtures.writeAnimatedWebp(target, frameDurationsMs = listOf(500, 500), targetSize = 16_000)
            } else if (args.any { it == "libwebp" }) {
                TestMediaFixtures.writeStaticWebp(target, width = 512, height = 512, size = 12_000)
            } else {
                val bmp = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.MAGENTA)
                target.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bmp.recycle()
            }
            FfmpegExecutionResult(true, 0, "")
        }
        val engine = createEngine(permanentRoot, runner)
        val staticConverter = StaticWebpConverter(runner, tempFolder.root)
        val resignProcessor = StickerResignProcessor(
            staticWebpConverter = staticConverter,
            webmVideoConverter = WebmVideoConverter(runner, tempFolder.root),
            ffmpegRunner = runner,
            tempRootDir = tempFolder.root
        )
        val repo = StickerPackRepository(
            context = context,
            dao = dao,
            apiClient = ProxyApiClient(),
            conversionEngine = engine,
            resignProcessor = resignProcessor,
            staticWebpConverter = staticConverter
        )

        val srcDir = tempFolder.newFolder("pad_inputs")
        val staticOne = File(srcDir, "s1.webp").apply {
            writeBytes(TestMediaFixtures.buildStaticWebpBytes(512, 512, 8_000))
        }
        val animOne = File(srcDir, "a1.webp").apply {
            writeBytes(TestMediaFixtures.buildAnimatedWebpBytes(512, 512, listOf(80, 80), targetSize = 12_000))
        }
        val animTwo = File(srcDir, "a2.webp").apply {
            writeBytes(TestMediaFixtures.buildAnimatedWebpBytes(512, 512, listOf(80, 80), targetSize = 12_000))
        }

        // 1 static sticker -> padded to 3 valid static stickers
        val staticPack = repo.createReSignedPacksFromWebpFiles(
            packTitle = "Single Static",
            publisher = "Anas",
            inputs = listOf(ReSignStickerInput(file = staticOne, isAnimated = false)),
            allowUnderMinWithPadding = true
        ).getOrThrow().single()
        assertFalse(staticPack.animatedStickerPack)
        val staticStored = withContext(Dispatchers.IO) { dao.getPackWithStickers(staticPack.identifier) }!!
        assertEquals(3, staticStored.stickers.size)
        for (s in staticStored.stickers) {
            val f = File(permanentRoot, "${staticPack.identifier}/${s.imageFileName}")
            assertTrue(WhatsAppValidationSpec.isValidStaticStickerPostExif(f))
        }

        // 2 animated stickers -> padded to 3 valid animated stickers (zero static fillers)
        val animPack = repo.createReSignedPacksFromWebpFiles(
            packTitle = "Two Animated",
            publisher = "Anas",
            inputs = listOf(
                ReSignStickerInput(file = animOne, isAnimated = true),
                ReSignStickerInput(file = animTwo, isAnimated = true)
            ),
            allowUnderMinWithPadding = true
        ).getOrThrow().single()
        assertTrue(animPack.animatedStickerPack)
        val animStored = withContext(Dispatchers.IO) { dao.getPackWithStickers(animPack.identifier) }!!
        assertEquals(3, animStored.stickers.size)
        for (s in animStored.stickers) {
            val f = File(permanentRoot, "${animPack.identifier}/${s.imageFileName}")
            assertTrue(WhatsAppValidationSpec.isValidAnimatedStickerPostExif(f))
        }

        // Appending 1 sticker to an existing pack adds directly with ZERO filler stickers (3 -> 4)
        repo.appendStickersToExistingPack(
            packIdentifier = staticPack.identifier,
            inputs = listOf(ReSignStickerInput(file = staticOne, isAnimated = false))
        ).getOrThrow()
        val afterAppend = withContext(Dispatchers.IO) { dao.getPackWithStickers(staticPack.identifier) }!!
        assertEquals(4, afterAppend.stickers.size)
    }

    private fun createEngine(root: File, runner: FfmpegRunner): ConversionEngine {
        val tmp = tempFolder.newFolder("eng_tmp_${System.nanoTime()}")
        return ConversionEngine(
            staticWebpConverter = StaticWebpConverter(runner, tmp),
            webmVideoConverter = WebmVideoConverter(runner, tmp),
            tgsVectorConverter = TgsVectorConverter(tmp, runner),
            trayIconGenerator = TrayIconGenerator(tmp, runner),
            permanentStickersRoot = root
        )
    }
}
