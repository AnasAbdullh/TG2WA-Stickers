package com.tg2wa.stickers.data.remote

import com.tg2wa.stickers.BuildConfig
import com.tg2wa.stickers.data.remote.dto.TelegramStickerDto
import kotlinx.coroutines.test.runTest
import okhttp3.Dns
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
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
        assertEquals("Raw_Pack_1", ProxyApiClient.parsePackName("Raw_Pack_1"))
        assertNull(ProxyApiClient.parsePackName("https://t.me/someuser"))
        assertNull(ProxyApiClient.parsePackName(""))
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
    fun `defaultOkHttpClient configures high-concurrency Dispatcher, 65s readTimeout, and DoH`() {
        val client = ProxyApiClient.defaultOkHttpClient()
        assertEquals(32, client.dispatcher.maxRequests)
        assertEquals(16, client.dispatcher.maxRequestsPerHost)
        assertEquals(65_000, client.readTimeoutMillis)
        assertEquals(12, ProxyApiClient.DEFAULT_DOWNLOAD_CONCURRENCY)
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
}
