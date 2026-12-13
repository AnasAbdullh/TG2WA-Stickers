package com.tg2wa.stickers.data.remote

import com.tg2wa.stickers.BuildConfig
import com.tg2wa.stickers.data.remote.dto.TelegramStickerDto
import kotlinx.coroutines.test.runTest
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

class ProxyApiClientTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `parsePackName handles addstickers, addemoji, share text, and raw names`() {
        assertEquals("JihadiAziz", ProxyApiClient.parsePackName("https://t.me/addstickers/JihadiAziz"))
        assertEquals("Animals_Pack", ProxyApiClient.parsePackName("http://telegram.me/addstickers/Animals_Pack?start=1"))
        assertEquals("CoolStickers", ProxyApiClient.parsePackName("t.me/addstickers/CoolStickers/"))
        assertEquals("EmojiPack1", ProxyApiClient.parsePackName("https://t.me/addemoji/EmojiPack1"))
        assertEquals("Emoji_Two", ProxyApiClient.parsePackName("telegram.me/addemoji/Emoji_Two?ref=share"))
        assertEquals("CuteCats", ProxyApiClient.parsePackName("Check out these stickers! https://t.me/addstickers/CuteCats"))
        assertEquals("TgCats", ProxyApiClient.parsePackName("tg://addstickers?set=TgCats"))
        assertEquals("Raw_Pack_1", ProxyApiClient.parsePackName("Raw_Pack_1"))
        assertNull(ProxyApiClient.parsePackName("https://t.me/addstickers/bad-name!"))
        assertNull(ProxyApiClient.parsePackName("https://t.me/someuser"))
        assertNull(ProxyApiClient.parsePackName(""))
    }

    @Test
    fun `parseStrictPackLink accepts Telegram links and rejects malformed or raw words`() {
        assertEquals("JihadiAziz", ProxyApiClient.parseStrictPackLink("https://t.me/addstickers/JihadiAziz"))
        assertEquals("Animals_Pack", ProxyApiClient.parseStrictPackLink("http://telegram.me/addstickers/Animals_Pack?start=1"))
        assertEquals("CoolStickers", ProxyApiClient.parseStrictPackLink("t.me/addstickers/CoolStickers/"))
        assertEquals("EmojiPack1", ProxyApiClient.parseStrictPackLink("https://t.me/addemoji/EmojiPack1"))
        assertEquals("CuteCats", ProxyApiClient.parseStrictPackLink("Check out these stickers! https://t.me/addstickers/CuteCats"))
        assertEquals("TgCats", ProxyApiClient.parseStrictPackLink("tg://addstickers?set=TgCats"))
        assertEquals("Emoji_Two", ProxyApiClient.parseStrictPackLink("tg://addemoji?domain=x&set=Emoji_Two&ref=share"))

        assertNull(ProxyApiClient.parseStrictPackLink(""))
        assertNull(ProxyApiClient.parseStrictPackLink("   "))
        assertNull(ProxyApiClient.parseStrictPackLink("ab"))
        assertNull(ProxyApiClient.parseStrictPackLink("hrhejrj"))
        assertNull(ProxyApiClient.parseStrictPackLink("Raw_Pack_1"))
        assertNull(ProxyApiClient.parseStrictPackLink("https://t.me/addstickers/bad-name!"))
        assertNull(ProxyApiClient.parseStrictPackLink("tg://addstickers?set=bad-name!"))
        assertNull(ProxyApiClient.parseStrictPackLink("https://fake-t.me/addstickers/Animals"))
        assertNull(ProxyApiClient.parseStrictPackLink("https://t.me/somechannel"))
        assertNull(ProxyApiClient.parseStrictPackLink("https://example.com"))
    }

    @Test
    fun `isValidProxyBaseUrl enforces HTTPS except local dev hosts`() {
        assertEquals("https://tg2wa-proxy.onrender.com", BuildConfig.PROXY_BASE_URL)
        assertTrue(ProxyApiClient.isValidProxyBaseUrl("https://tg2wa-proxy.onrender.com"))
        assertTrue(ProxyApiClient.isValidProxyBaseUrl("http://localhost:8787"))
        assertTrue(ProxyApiClient.isValidProxyBaseUrl("http://10.0.2.2:8787"))
        assertFalse(ProxyApiClient.isValidProxyBaseUrl("http://example.com"))
        assertFalse(ProxyApiClient.isValidProxyBaseUrl("not-a-url"))
    }

   @Test
    fun `defaultOkHttpClient and defaultEdgeOkHttpClient configure Render fallback and fast Cloudflare edge timeouts`() {
        val fallback = ProxyApiClient.defaultOkHttpClient()
        assertEquals(32, fallback.dispatcher.maxRequests)
        assertEquals(16, fallback.dispatcher.maxRequestsPerHost)
        assertEquals(15_000, fallback.connectTimeoutMillis)
        assertEquals(60_000, fallback.readTimeoutMillis)
        assertEquals(30_000, fallback.writeTimeoutMillis)

        val edge = ProxyApiClient.defaultEdgeOkHttpClient(fallback)
        assertEquals(ProxyApiClient.EDGE_CALL_TIMEOUT_MS.toInt(), edge.callTimeoutMillis)
        assertEquals(ProxyApiClient.EDGE_CONNECT_TIMEOUT_MS.toInt(), edge.connectTimeoutMillis)
        assertEquals(ProxyApiClient.EDGE_READ_TIMEOUT_MS.toInt(), edge.readTimeoutMillis)
        assertEquals(ProxyApiClient.EDGE_WRITE_TIMEOUT_MS.toInt(), edge.writeTimeoutMillis)
        assertFalse(edge.retryOnConnectionFailure)
        assertEquals(5, ProxyApiClient.DEFAULT_DOWNLOAD_CONCURRENCY)
        assertTrue(ProxyApiClient.isTransientStatus(504, null))

        assertTrue(BuildConfig.TG2WA_PROXY_BASE_URL.isNotBlank())
        assertTrue(BuildConfig.TG2WA_CF_WORKER_URL.isNotBlank())
    }

    @Test
    fun `createResilientDns tries System DNS first, falls back to Cloudflare then Google DoH, and rejects sinkholes`() {
        val sysIp = InetAddress.getByAddress(byteArrayOf(18, 20, 30, 40))
        val cfIp = InetAddress.getByAddress(byteArrayOf(104, 21, 10, 10))
        val googleIp = InetAddress.getByAddress(byteArrayOf(104, 21, 10, 20))
        val loopbackIp = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))

        val calls = mutableListOf<String>()
        val dns = ProxyApiClient.createResilientDns(
            providers = listOf(
                "SystemDNS" to object : Dns {
                    override fun lookup(hostname: String): List<InetAddress> {
                        calls += "sys:$hostname"
                        return when (hostname) {
                            "render-proxy.onrender.com" -> listOf(sysIp)
                            "sinkhole.workers.dev" -> listOf(loopbackIp)
                            else -> throw UnknownHostException("ISP blocked")
                        }
                    }
                },
                "CloudflareDoH" to object : Dns {
                    override fun lookup(hostname: String): List<InetAddress> {
                        calls += "cf:$hostname"
                        if (hostname == "cf-ok.workers.dev") return listOf(cfIp)
                        throw UnknownHostException("1.1.1.1 blocked")
                    }
                },
                "GoogleDoH" to object : Dns {
                    override fun lookup(hostname: String): List<InetAddress> {
                        calls += "google:$hostname"
                        if (hostname == "bothfail.example") throw UnknownHostException("8.8.8.8 blocked")
                        return listOf(googleIp)
                    }
                }
            ),
            systemDns = object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    calls += "local:$hostname"
                    return listOf(loopbackIp)
                }
            }
        )

        // Unblocked Render host resolves immediately via System DNS without hitting DoH
        assertEquals(listOf(sysIp), dns.lookup("render-proxy.onrender.com"))
        assertFalse(calls.contains("cf:render-proxy.onrender.com"))

        // Blocked by System DNS -> Cloudflare resolves
        assertEquals(listOf(cfIp), dns.lookup("cf-ok.workers.dev"))

        // Sinkhole (127.0.0.1) + Cloudflare failure -> Google DoH resolves
        assertEquals(listOf(googleIp), dns.lookup("sinkhole.workers.dev"))

        // localhost short-circuits directly to systemDns
        assertEquals(listOf(loopbackIp), dns.lookup("localhost"))
        assertFalse(calls.contains("sys:localhost"))
        assertFalse(calls.contains("cf:localhost"))
    }

    @Test
    fun `fetchStickerSet parses normalized proxy response and sends optional client key`() = runTest {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "name": "TestPack",
                      "title": "Test Pack",
                      "sticker_type": "regular",
                      "stickers": [
                        {
                          "file_id": "CAACAgQAAxk123",
                          "file_unique_id": "AgAD123",
                          "emoji": "🔥",
                          "is_animated": false,
                          "is_video": true,
                          "width": 512,
                          "height": 512
                        }
                      ]
                    }
                    """.trimIndent()
                )
        )
        server.start()
        try {
            val client = ProxyApiClient(clientKey = "secret_key")
            val pack = client.fetchStickerSet("https://t.me/addemoji/TestPack", server.url("/").toString())
            assertEquals("TestPack", pack.name)
            assertEquals("Test Pack", pack.title)
            assertEquals(1, pack.stickers.size)
            assertEquals(true, pack.stickers[0].isVideo)
            val recorded = server.takeRequest()
            assertEquals("/api/pack?name=TestPack", recorded.path)
            assertEquals("secret_key", recorded.getHeader("X-TG2WA-Key"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `downloadStickerFile retries transient 502 and omits empty client key`() = runTest {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(502).setBody("""{"error":"TELEGRAM_API_ERROR"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("webpbytes"))
        server.start()
        try {
            val client = ProxyApiClient(clientKey = "")
            val out = File(tempFolder.root, "0.webp")
            client.downloadStickerFile("CAACAgQAAxk123", out, server.url("/").toString())
            assertEquals("webpbytes", out.readText())
            val firstReq = server.takeRequest()
            assertEquals("/api/file?file_id=CAACAgQAAxk123", firstReq.path)
            assertNull(firstReq.getHeader("X-TG2WA-Key"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `downloadPackFilesParallel tolerates partial single-sticker 404 failures`() = runTest {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(200).setBody("ok1"))
        server.enqueue(MockResponse().setResponseCode(404).setBody("""{"error":"FILE_NOT_FOUND"}"""))
        server.enqueue(MockResponse().setResponseCode(200).setBody("ok3"))
        server.enqueue(MockResponse().setResponseCode(200).setBody("ok4"))
        server.start()
        try {
            val client = ProxyApiClient()
            val stickers = (1..4).map { idx ->
                TelegramStickerDto(
                    fileId = "CAACAgQAAxk00$idx",
                    fileUniqueId = "uniq$idx",
                    emoji = "😀",
                    isAnimated = false,
                    isVideo = false
                )
            }
            val result = client.downloadPackFilesParallel(
                stickers = stickers,
                tempDir = tempFolder.root,
                baseUrl = server.url("/").toString(),
                concurrency = 1
            )
            assertEquals(3, result.downloaded.size)
            assertEquals(1, result.failedCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `routing uses direct Telegram Bot API when customBotToken is non-blank and proxy when blank`() = runTest {
        val proxyUrl = ProxyApiClient.buildPackRequestUrl(
            baseUrl = "https://tg2wa-proxy.onrender.com",
            packName = "MyPack",
            botToken = ""
        )
        assertEquals("https://tg2wa-proxy.onrender.com/api/pack?name=MyPack", proxyUrl.toString())

        val directUrl = ProxyApiClient.buildPackRequestUrl(
            baseUrl = "https://tg2wa-proxy.onrender.com",
            packName = "MyPack",
            botToken = "12345:ABC_TOKEN"
        )
        assertEquals(
            "https://api.telegram.org/bot12345:ABC_TOKEN/getStickerSet?name=MyPack",
            directUrl.toString()
        )
        assertEquals(
            "https://api.telegram.org/bot12345:ABC_TOKEN/getFile?file_id=FILE_1",
            ProxyApiClient.buildGetFileRequestUrl("12345:ABC_TOKEN", "FILE_1").toString()
        )
        assertEquals(
            "https://api.telegram.org/file/bot12345:ABC_TOKEN/stickers/s0.webp",
            ProxyApiClient.buildDirectFileDownloadUrl("12345:ABC_TOKEN", "stickers/s0.webp").toString()
        )

        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "ok": true,
                      "result": {
                        "name": "DirectPack",
                        "title": "Direct Title",
                        "sticker_type": "regular",
                        "stickers": [
                          {
                            "file_id": "CAAC_DIRECT_1",
                            "file_unique_id": "u1",
                            "emoji": "🚀",
                            "is_animated": false,
                            "is_video": false,
                            "width": 512,
                            "height": 512
                          }
                        ]
                      }
                    }
                    """.trimIndent()
                )
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody("""{"ok":true,"result":{"file_id":"CAAC_DIRECT_1","file_path":"stickers/s0.webp"}}""")
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody("direct_webp_bytes"))
        server.start()
        try {
            val client = ProxyApiClient(
                clientKey = "should_not_be_sent_to_telegram",
                telegramApiOrigin = server.url("/").toString()
            )
            val pack = client.fetchStickerSet(
                packName = "DirectPack",
                baseUrl = "https://unused-proxy.example",
                botToken = "999:CUSTOM_TOK"
            )
            assertEquals("DirectPack", pack.name)
            assertEquals("Direct Title", pack.title)
            assertEquals("🚀", pack.stickers.single().emoji)

            val req1 = server.takeRequest()
            assertEquals("/bot999:CUSTOM_TOK/getStickerSet?name=DirectPack", req1.path)
            assertNull(req1.getHeader("X-TG2WA-Key"))

            val out = File(tempFolder.root, "direct.webp")
            client.downloadStickerFile(
                fileId = "CAAC_DIRECT_1",
                destFile = out,
                baseUrl = "https://unused-proxy.example",
                botToken = "999:CUSTOM_TOK"
            )
            assertEquals("direct_webp_bytes", out.readText())
            assertEquals("/bot999:CUSTOM_TOK/getFile?file_id=CAAC_DIRECT_1", server.takeRequest().path)
            assertEquals("/file/bot999:CUSTOM_TOK/stickers/s0.webp", server.takeRequest().path)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `fetchStickerSet throws InvalidStickerPackException on 404 STICKERSET_INVALID`() = runTest {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(404)
                .setBody(
                    """{"ok":false,"code":"STICKERSET_INVALID","error":"Sticker pack not found, deleted, or unsupported."}"""
                )
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(400)
                .setBody(
                    """{"ok":false,"error_code":400,"description":"Bad Request: sticker set name invalid"}"""
                )
        )
        server.start()
        try {
            val client = ProxyApiClient(
                clientKey = "",
                telegramApiOrigin = server.url("/").toString()
            )
            var thrownProxy: Throwable? = null
            try {
                client.fetchStickerSet("MissingPack", baseUrl = server.url("/").toString())
            } catch (t: Throwable) {
                thrownProxy = t
            }
            assertTrue("Expected InvalidStickerPackException, got $thrownProxy", thrownProxy is InvalidStickerPackException)
            assertEquals("STICKERSET_INVALID", (thrownProxy as InvalidStickerPackException).errorCode)

            var thrownDirect: Throwable? = null
            try {
                client.fetchStickerSet("MissingPack", botToken = "999:CUSTOM_TOK")
            } catch (t: Throwable) {
                thrownDirect = t
            }
            assertTrue("Expected InvalidStickerPackException for direct bot API, got $thrownDirect", thrownDirect is InvalidStickerPackException)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `fetchStickerSet and downloadStickerFile retry 503 and 429 honoring Retry-After`() = runTest {
        assertEquals(3_000L, ProxyApiClient.parseRetryAfterMs("3"))
        assertEquals(15_000L, ProxyApiClient.parseRetryAfterMs("999"))
        assertNull(ProxyApiClient.parseRetryAfterMs("invalid"))

        val server = MockWebServer()
        // Attempt 1: 503 cold start; Attempt 2: 429 with Retry-After: 0; Attempt 3: 200 OK
        server.enqueue(MockResponse().setResponseCode(503).setBody("""{"error":"SERVICE_UNAVAILABLE"}"""))
        server.enqueue(
            MockResponse()
                .setResponseCode(429)
                .addHeader("Retry-After", "0")
                .setBody("""{"error":"RATE_LIMITED"}""")
        )
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .setBody(
                    """
                    {
                      "name": "RetryPack",
                      "title": "Retry Pack",
                      "sticker_type": "regular",
                      "stickers": []
                    }
                    """.trimIndent()
                )
        )
        // Download 429 Retry-After: 0 -> 200 OK
        server.enqueue(
            MockResponse()
                .setResponseCode(429)
                .addHeader("Retry-After", "0")
                .setBody("""{"error":"RATE_LIMITED"}""")
        )
        server.enqueue(MockResponse().setResponseCode(200).setBody("ok_after_429"))
        server.start()
        try {
            val client = ProxyApiClient(clientKey = "")
            val pack = client.fetchStickerSet("RetryPack", server.url("/").toString())
            assertEquals("RetryPack", pack.name)

            val out = File(tempFolder.root, "retry429.webp")
            client.downloadStickerFile("CAACAgQAAxk429", out, server.url("/").toString())
            assertEquals("ok_after_429", out.readText())
            assertEquals(5, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `smart routing uses Cloudflare edge first and sticks to Cloudflare on success`() = runTest {
        val edgeServer = MockWebServer()
        val renderServer = MockWebServer()
        val packJson = """{"name":"EdgePack","title":"Edge Pack","sticker_type":"regular","stickers":[]}"""
        edgeServer.enqueue(MockResponse().setResponseCode(200).setBody(packJson))
        edgeServer.enqueue(MockResponse().setResponseCode(200).setBody("edge_file_bytes"))
        edgeServer.enqueue(MockResponse().setResponseCode(200).setBody(packJson))
        edgeServer.start()
        renderServer.start()
        try {
            val router = SmartProxyRouter(
                edgeBaseUrl = edgeServer.url("/").toString(),
                fallbackBaseUrl = renderServer.url("/").toString()
            )
            val client = ProxyApiClient(
                okHttpClient = OkHttpClient(),
                edgeOkHttpClient = OkHttpClient(),
                router = router,
                clientKey = ""
            )

            val p1 = client.fetchStickerSet("EdgePack")
            assertEquals("EdgePack", p1.name)
            assertEquals(ProxyBackend.CLOUDFLARE_EDGE, router.activeBackendSnapshot())

            val fileOut = File(tempFolder.root, "edge.webp")
            client.downloadStickerFile("CAACAgQAAxkEDGE", fileOut)
            assertEquals("edge_file_bytes", fileOut.readText())

            val p2 = client.fetchStickerSet("EdgePack")
            assertEquals("EdgePack", p2.name)

            assertEquals(3, edgeServer.requestCount)
            assertEquals(0, renderServer.requestCount)
        } finally {
            edgeServer.shutdown()
            renderServer.shutdown()
        }
    }

    @Test
    fun `smart routing fails over from blocked or timed-out Cloudflare to Render and caches fallback for 15 minutes`() = runTest {
        val edgeServer = MockWebServer()
        val renderServer = MockWebServer()
        val fakeNow = AtomicLong(1_000_000L)
        val packJson = """{"name":"FallbackPack","title":"Fallback Pack","sticker_type":"regular","stickers":[]}"""

        // First CF probe times out; second CF probe (after cooldown expires) returns 403 -> third succeeds
        edgeServer.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
        edgeServer.enqueue(MockResponse().setResponseCode(403).setBody("Forbidden"))
        edgeServer.enqueue(MockResponse().setResponseCode(200).setBody(packJson))
        edgeServer.start()

        renderServer.enqueue(MockResponse().setResponseCode(200).setBody(packJson))
        renderServer.enqueue(MockResponse().setResponseCode(200).setBody("render_file_bytes"))
        renderServer.enqueue(MockResponse().setResponseCode(200).setBody(packJson))
        renderServer.enqueue(MockResponse().setResponseCode(200).setBody(packJson))
        renderServer.start()
        try {
            val router = SmartProxyRouter(
                edgeBaseUrl = edgeServer.url("/").toString(),
                fallbackBaseUrl = renderServer.url("/").toString(),
                cooldownMs = 15 * 60 * 1000L,
                nowMillis = { fakeNow.get() }
            )
            val shortEdgeClient = OkHttpClient.Builder()
                .connectTimeout(250, TimeUnit.MILLISECONDS)
                .readTimeout(250, TimeUnit.MILLISECONDS)
                .build()
            val client = ProxyApiClient(
                okHttpClient = OkHttpClient(),
                edgeOkHttpClient = shortEdgeClient,
                router = router,
                clientKey = ""
            )

            // Probe 1 times out on edge -> seamlessly succeeds on Render & enters 15-min cooldown
            val p1 = client.fetchStickerSet("FallbackPack")
            assertEquals("FallbackPack", p1.name)
            assertEquals(ProxyBackend.RENDER_FALLBACK, router.activeBackendSnapshot())
            assertTrue(router.isInCooldownSnapshot())
            assertEquals(1, edgeServer.requestCount)
            assertEquals(1, renderServer.requestCount)

            // Inside cooldown (10 min later): downloads and new packs go straight to Render without probing edge
            fakeNow.addAndGet(10 * 60 * 1000L)
            val out = File(tempFolder.root, "fallback.webp")
            client.downloadStickerFile("CAACAgQAAxkFB", out)
            assertEquals("render_file_bytes", out.readText())
            val p2 = client.fetchStickerSet("FallbackPack")
            assertEquals("FallbackPack", p2.name)
            assertEquals(1, edgeServer.requestCount)
            assertEquals(3, renderServer.requestCount)

            // Past 15-minute cooldown: probes edge again, gets 403 block, fails over to Render & re-enters cooldown
            fakeNow.addAndGet(5 * 60 * 1000L + 1L)
            val p3 = client.fetchStickerSet("FallbackPack")
            assertEquals("FallbackPack", p3.name)
            assertEquals(2, edgeServer.requestCount)
            assertEquals(4, renderServer.requestCount)
            assertTrue(router.isInCooldownSnapshot())
        } finally {
            edgeServer.shutdown()
            renderServer.shutdown()
        }
    }

    @Test
    fun `network change resets cooldown immediately so Cloudflare edge is retried`() = runTest {
        val edgeServer = MockWebServer()
        val renderServer = MockWebServer()
        val fakeNow = AtomicLong(2_000_000L)
        val packJson = """{"name":"NetPack","title":"Net Pack","sticker_type":"regular","stickers":[]}"""

        edgeServer.enqueue(MockResponse().setResponseCode(502).setBody("Bad Gateway"))
        edgeServer.enqueue(MockResponse().setResponseCode(200).setBody(packJson))
        edgeServer.start()

        renderServer.enqueue(MockResponse().setResponseCode(200).setBody(packJson))
        renderServer.start()
        try {
            val router = SmartProxyRouter(
                edgeBaseUrl = edgeServer.url("/").toString(),
                fallbackBaseUrl = renderServer.url("/").toString(),
                cooldownMs = 15 * 60 * 1000L,
                nowMillis = { fakeNow.get() }
            )
            val tracker = NetworkResetTracker { router.resetCooldown() }
            val client = ProxyApiClient(
                okHttpClient = OkHttpClient(),
                edgeOkHttpClient = OkHttpClient(),
                router = router,
                clientKey = ""
            )

            // Edge fails with 502 -> Render serves pack & starts cooldown
            assertEquals("NetPack", client.fetchStickerSet("NetPack").name)
            assertTrue(router.isInCooldownSnapshot())
            assertEquals(1, edgeServer.requestCount)
            assertEquals(1, renderServer.requestCount)

            // Initial network callback observation should not spuriously reset cooldown
            assertFalse(tracker.onNetworkSignature("net1:vpn=false:wifi=true:cell=false"))
            assertTrue(router.isInCooldownSnapshot())

            // Switching to cellular / toggling VPN resets cooldown immediately
            assertTrue(tracker.onNetworkSignature("net1:vpn=true:wifi=true:cell=false"))
            assertFalse(router.isInCooldownSnapshot())

            // Next request immediately tries Cloudflare edge again even though only 1s elapsed
            fakeNow.addAndGet(1_000L)
            assertEquals("NetPack", client.fetchStickerSet("NetPack").name)
            assertEquals(ProxyBackend.CLOUDFLARE_EDGE, router.activeBackendSnapshot())
            assertEquals(2, edgeServer.requestCount)
            assertEquals(1, renderServer.requestCount)
        } finally {
            edgeServer.shutdown()
            renderServer.shutdown()
        }
    }

    @Test
    fun `custom user proxy URL bypasses automatic smart edge routing and disables failover`() = runTest {
        val edgeServer = MockWebServer()
        val renderServer = MockWebServer()
        val customServer = MockWebServer()
        val packJson = """{"name":"CustomPack","title":"Custom Pack","sticker_type":"regular","stickers":[]}"""

        customServer.enqueue(MockResponse().setResponseCode(200).setBody(packJson))
        customServer.enqueue(MockResponse().setResponseCode(200).setBody("custom_file_bytes"))
        customServer.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":"FORBIDDEN"}"""))
        edgeServer.start()
        renderServer.start()
        customServer.start()
        try {
            val router = SmartProxyRouter(
                edgeBaseUrl = edgeServer.url("/").toString(),
                fallbackBaseUrl = renderServer.url("/").toString()
            )
            val client = ProxyApiClient(
                okHttpClient = OkHttpClient(),
                edgeOkHttpClient = OkHttpClient(),
                router = router,
                customProxyUrlProvider = { customServer.url("/").toString() },
                clientKey = ""
            )

            assertEquals("CustomPack", client.fetchStickerSet("CustomPack").name)
            val out = File(tempFolder.root, "custom.webp")
            client.downloadStickerFile("CAACAgQAAxkCUSTOM", out)
            assertEquals("custom_file_bytes", out.readText())

            // Even on 403 from custom URL, no automatic switching to Render or Cloudflare occurs
            var thrown: Throwable? = null
            try {
                client.fetchStickerSet("BlockedCustom")
            } catch (t: Throwable) {
                thrown = t
            }
            assertTrue(thrown is ProxyApiException)
            assertEquals(3, customServer.requestCount)
            assertEquals(0, edgeServer.requestCount)
            assertEquals(0, renderServer.requestCount)
        } finally {
            edgeServer.shutdown()
            renderServer.shutdown()
            customServer.shutdown()
        }
    }
}
