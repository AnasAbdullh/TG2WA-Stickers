package com.tg2wa.stickers.reporting

import com.tg2wa.stickers.data.remote.InvalidStickerPackException
import com.tg2wa.stickers.data.remote.ProxyApiException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

class CrashReportManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var server: MockWebServer
    private lateinit var client: OkHttpClient
    private val json = Json { ignoreUnknownKeys = true }

    @Before
    fun setUp() {
        CrashReportManager.clearDiagnostics()
        server = MockWebServer()
        server.start()
        client = OkHttpClient()
    }

    @After
    fun tearDown() {
        CrashReportManager.clearDiagnostics()
        runCatching { server.shutdown() }
    }

    private fun createManager(
        autoEnabled: () -> Boolean = { true },
        nowMs: () -> Long = { 1_000_000L }
    ): CrashReportManager = CrashReportManager(
        filesDir = tempFolder.root,
        okHttpClient = client,
        proxyBaseUrlProvider = { server.url("/").toString().trimEnd('/') },
        autoReportingEnabledProvider = autoEnabled,
        clientKey = "test-client-key",
        appVersion = "1.2.0",
        deviceModel = "Pixel 8",
        androidVersion = "14 (SDK 34)",
        nowMillis = nowMs,
        ioDispatcher = Dispatchers.IO
    )

    @Test
    fun diagnosticBuffer_keepsOnlyLast30Lines_andRedactsSensitiveData() {
        repeat(45) { idx ->
            CrashReportManager.recordDiagnostic(
                "Step $idx bot1234567:ABCDEFGHIJKLMNOPQRSTUVWXYZ_1234 path=/data/user/0/com.tg2wa.stickers/files/stickers/a.webp uri=content://media/external/file/99"
            )
        }

        val snapshot = CrashReportManager.snapshotDiagnostics()
        assertEquals(30, snapshot.size)
        assertTrue(snapshot.first().contains("Step 15"))
        assertTrue(snapshot.last().contains("Step 44"))
        snapshot.forEach { line ->
            assertFalse("Token leaked in log: $line", line.contains("ABCDEFGHIJKLMNOPQRSTUVWXYZ"))
            assertFalse("App file path leaked in log: $line", line.contains("/data/user/0/"))
            assertFalse("Content URI leaked in log: $line", line.contains("media/external/file/99"))
            assertTrue(line.contains("bot<REDACTED>"))
            assertTrue(line.contains("<app-path>"))
            assertTrue(line.contains("content://<REDACTED>"))
        }
    }

    @Test
    fun buildCrashPayload_truncatesStackTraceWithin2500CharsAndIncludesRecentLogs() {
        CrashReportManager.recordDiagnostic("Proxy /api/pack HTTP 200")
        CrashReportManager.recordDiagnostic("Worker start (mode=TELEGRAM)")

        val deepFrames = Array(150) { i ->
            StackTraceElement("com.tg2wa.stickers.TestClass$i", "runStep$i", "TestClass$i.kt", i + 10)
        }
        val hugeException = IllegalStateException(
            "Conversion failed for bot999888:ABCDEFGHIJKLMNOPQRSTUVWXYZ_SECRET_KEY /storage/emulated/0/Download/secret.webm"
        ).apply {
            stackTrace = deepFrames
        }

        val payload = createManager().buildCrashPayload(hugeException)
        assertEquals("CRASH", payload.type)
        assertEquals("1.2.0", payload.appVersion)
        assertEquals("Pixel 8", payload.deviceModel)
        assertEquals("14 (SDK 34)", payload.androidVersion)
        assertTrue(
            "Expected stackTrace <= 2500 chars but got ${payload.stackTrace.length}",
            payload.stackTrace.length <= CrashReportManager.MAX_STACK_TRACE_CHARS
        )
        assertTrue(payload.stackTrace.contains("IllegalStateException"))
        assertTrue(payload.stackTrace.contains("[Recent Logs]"))
        assertTrue(payload.stackTrace.contains("Worker start (mode=TELEGRAM)"))
        assertFalse(payload.stackTrace.contains("ABCDEFGHIJKLMNOPQRSTUVWXYZ_SECRET_KEY"))
        assertFalse(payload.stackTrace.contains("/storage/emulated/0/Download/secret.webm"))
    }

    @Test
    fun uploadPendingCrashIfNeeded_respectsToggleAndDeletesOn200Or429() = runBlocking {
        var autoEnabled = false
        val manager = createManager(autoEnabled = { autoEnabled })

        assertTrue(manager.writePendingCrash(RuntimeException("Fatal crash in worker")))
        assertTrue(manager.pendingCrashFile.exists())

        // Disabled -> should NOT upload or delete
        assertFalse(manager.uploadPendingCrashIfNeeded())
        assertEquals(0, server.requestCount)
        assertTrue(manager.pendingCrashFile.exists())

        // Server returns 500 -> should retain file for retry
        autoEnabled = true
        server.enqueue(MockResponse().setResponseCode(500).setBody("Internal Error"))
        assertFalse(manager.uploadPendingCrashIfNeeded())
        assertTrue(manager.pendingCrashFile.exists())
        val firstReq = server.takeRequest(2, TimeUnit.SECONDS)
        assertNotNull(firstReq)

        // Server returns 200 -> uploads JSON and deletes file
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"ok":true}"""))
        assertTrue(manager.uploadPendingCrashIfNeeded())
        assertFalse(manager.pendingCrashFile.exists())
        val secondReq = server.takeRequest(2, TimeUnit.SECONDS)
        assertNotNull(secondReq)
        assertEquals("/api/report-error", secondReq!!.path)
        assertEquals("POST", secondReq.method)
        assertEquals("test-client-key", secondReq.getHeader("X-TG2WA-Key"))
        val sentPayload = json.decodeFromString<ErrorReportPayload>(secondReq.body.readUtf8())
        assertEquals("CRASH", sentPayload.type)
        assertTrue(sentPayload.stackTrace.contains("Fatal crash in worker"))

        // Server returns 429 -> deletes file so startup does not retry indefinitely
        assertTrue(manager.writePendingCrash(RuntimeException("Second crash")))
        server.enqueue(MockResponse().setResponseCode(429).setBody("""{"ok":false}"""))
        assertTrue(manager.uploadPendingCrashIfNeeded())
        assertFalse(manager.pendingCrashFile.exists())
    }

    @Test
    fun reportHandledError_enforces10MinuteRateLimitAndRespectsOptOut() {
        var fakeTime = 5_000_000L
        var autoEnabled = false
        val manager = createManager(autoEnabled = { autoEnabled }, nowMs = { fakeTime })

        // Opted out -> nothing sent
        manager.reportHandledError("PackConversionWorker.TELEGRAM", IllegalArgumentException("bad input"))
        assertNull(server.takeRequest(250, TimeUnit.MILLISECONDS))

        // Enabled -> first report sent immediately in background
        autoEnabled = true
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"ok":true}"""))
        manager.reportHandledError("PackConversionWorker.TELEGRAM", IllegalStateException("ffmpeg failed"))
        val req1 = server.takeRequest(2, TimeUnit.SECONDS)
        assertNotNull(req1)
        val body1 = json.decodeFromString<ErrorReportPayload>(req1!!.body.readUtf8())
        assertEquals("CONVERSION_ERROR", body1.type)
        assertEquals("Context: PackConversionWorker.TELEGRAM", body1.userMessage)
        assertTrue(body1.stackTrace.contains("ffmpeg failed"))

        // Within 10 minutes -> dropped by local rate limiter
        fakeTime += 5 * 60 * 1000L
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"ok":true}"""))
        manager.reportHandledError("PackConversionWorker.LOCAL", IllegalStateException("second error"))
        assertNull(server.takeRequest(250, TimeUnit.MILLISECONDS))

        // Past 10 minutes -> allowed again
        fakeTime += 6 * 60 * 1000L
        manager.reportHandledError("PackConversionWorker.LOCAL", IllegalStateException("after cooldown"))
        val req2 = server.takeRequest(2, TimeUnit.SECONDS)
        assertNotNull(req2)
        val body2 = json.decodeFromString<ErrorReportPayload>(req2!!.body.readUtf8())
        assertTrue(body2.stackTrace.contains("after cooldown"))
    }

    @Test
    fun submitUserIssue_worksWhenAutoDisabled_andSurfacesRateLimitError() = runBlocking {
        CrashReportManager.recordDiagnostic("App started v1.2.0")
        val manager = createManager(autoEnabled = { false })

        // Empty note rejected without network call
        val emptyResult = manager.submitUserIssue("   ")
        assertTrue(emptyResult.isFailure)
        assertEquals(0, server.requestCount)

        // Valid issue succeeds even with auto-crash reporting toggled off
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"ok":true}"""))
        val okResult = manager.submitUserIssue("Animated pack stops at 80% bot123456:ABCDEFGH1234567890")
        assertTrue(okResult.isSuccess)
        val req = server.takeRequest(2, TimeUnit.SECONDS)
        assertNotNull(req)
        val payload = json.decodeFromString<ErrorReportPayload>(req!!.body.readUtf8())
        assertEquals("USER_ISSUE", payload.type)
        assertTrue(payload.userMessage.contains("bot<REDACTED>"))
        assertTrue(payload.stackTrace.contains("App started v1.2.0"))

        // HTTP 429 flagged cleanly as rate-limited
        server.enqueue(MockResponse().setResponseCode(429).setBody("""{"ok":false}"""))
        val limitedResult = manager.submitUserIssue("Another note")
        assertTrue(limitedResult.isFailure)
        val err = limitedResult.exceptionOrNull() as? ReportSendException
        assertNotNull(err)
        assertTrue(err!!.isRateLimited)
    }

    @Test
    fun submitUserIssue_attachesDiagnosticSnapshotAndLast20RingBufferLines() = runBlocking {
        repeat(28) { idx ->
            CrashReportManager.recordDiagnostic("Event #$idx")
        }
        val manager = createManager(autoEnabled = { false })
        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"ok":true}"""))

        val context = UserIssueDiagnosticContext(
            category = "WhatsApp Add",
            activeScreen = "Packs",
            savedPacksCount = 4,
            connectionMode = "Default Proxy",
            whatsappVariants = listOf("WhatsApp", "WhatsApp Business")
        )
        val result = manager.submitUserIssue("Add button did nothing", context)
        assertTrue(result.isSuccess)

        val req = server.takeRequest(2, TimeUnit.SECONDS)
        assertNotNull(req)
        val payload = json.decodeFromString<ErrorReportPayload>(req!!.body.readUtf8())
        assertEquals("USER_ISSUE", payload.type)
        assertTrue(payload.stackTrace.contains("[Diagnostic Snapshot]"))
        assertTrue(payload.stackTrace.contains("Category: WhatsApp Add"))
        assertTrue(payload.stackTrace.contains("Active Screen: Packs"))
        assertTrue(payload.stackTrace.contains("Saved Packs: 4"))
        assertTrue(payload.stackTrace.contains("Connection Mode: Default Proxy"))
        assertTrue(payload.stackTrace.contains("WhatsApp Variants: WhatsApp, WhatsApp Business"))
        assertTrue(payload.stackTrace.contains("Event #27"))
        assertTrue(payload.stackTrace.contains("Event #8"))
        assertFalse(payload.stackTrace.contains("Event #7"))
    }

    @Test
    fun isReportableError_ignoresValidationAndNetworkErrors_butReportsGenuineCrashes() {
        // Non-reportable: < 3 stickers, invalid URL, pack not found, network/cancellation
        assertFalse(
            CrashReportManager.isReportableError(
                IllegalStateException("Conversion failed: fewer than 3 valid WhatsApp-compliant stickers remained.")
            )
        )
        assertFalse(
            CrashReportManager.isReportableError(
                ProxyApiException("INVALID_PACK_NAME", "Invalid Telegram sticker pack link or name.")
            )
        )
        assertFalse(
            CrashReportManager.isReportableError(
                ProxyApiException("STICKER_SET_NOT_FOUND", "Pack not found")
            )
        )
        assertFalse(
            CrashReportManager.isReportableError(
                InvalidStickerPackException("STICKERSET_INVALID", "Sticker pack not found, deleted, or unsupported.")
            )
        )
        assertFalse(
            CrashReportManager.isReportableError(
                ProxyApiException("STICKERSET_INVALID", "Sticker pack not found, deleted, or unsupported.")
            )
        )
        assertFalse(CrashReportManager.isReportableError(CancellationException("Cancelled")))
        assertFalse(CrashReportManager.isReportableError(UnknownHostException("offline")))
        assertFalse(CrashReportManager.isReportableError(SocketTimeoutException("timeout")))
        assertFalse(CrashReportManager.isReportableError(ConnectException("refused")))

        // Reportable: real crashes, OOM, proxy 500, unexpected RuntimeException
        assertTrue(CrashReportManager.isReportableError(NullPointerException("unexpected null")))
        assertTrue(CrashReportManager.isReportableError(OutOfMemoryError("heap exhausted")))
        assertTrue(
            CrashReportManager.isReportableError(
                ProxyApiException("HTTP_500", "Proxy internal server error")
            )
        )
        assertTrue(CrashReportManager.isReportableError(RuntimeException("FFmpeg native crash")))
    }
}
