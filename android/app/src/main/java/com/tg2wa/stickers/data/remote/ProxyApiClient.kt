package com.tg2wa.stickers.data.remote

import com.tg2wa.stickers.BuildConfig
import com.tg2wa.stickers.data.remote.dto.ProxyErrorDto
import com.tg2wa.stickers.data.remote.dto.TelegramApiEnvelope
import com.tg2wa.stickers.data.remote.dto.TelegramGetFileResult
import com.tg2wa.stickers.data.remote.dto.TelegramPackDto
import com.tg2wa.stickers.data.remote.dto.TelegramStickerDto
import com.tg2wa.stickers.domain.model.StickerFormat
import com.tg2wa.stickers.reporting.CrashReportManager
import com.tg2wa.stickers.util.AppLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.dnsoverhttps.DnsOverHttps
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class ProxyApiException(
    val errorCode: String,
    override val message: String
) : IOException(message)

data class DownloadedSticker(
    val dto: TelegramStickerDto,
    val format: StickerFormat,
    val file: File
)

data class ParallelDownloadResult(
    val downloaded: List<DownloadedSticker>,
    val failedCount: Int
)

data class StreamedDownloadItem(
    val index: Int,
    val downloaded: DownloadedSticker?
)

class ProxyApiClient(
    private val okHttpClient: OkHttpClient = defaultOkHttpClient(),
    private val json: Json = Json { ignoreUnknownKeys = true },
    private val clientKey: String = BuildConfig.PROXY_CLIENT_KEY,
    private val telegramApiOrigin: String = TELEGRAM_API_ORIGIN
) {

    suspend fun fetchStickerSet(
        packName: String,
        baseUrl: String = BuildConfig.PROXY_BASE_URL,
        botToken: String = ""
    ): TelegramPackDto = withContext(Dispatchers.IO) {
        val cleanName = parsePackName(packName)
            ?: throw ProxyApiException("INVALID_PACK_NAME", "Invalid Telegram sticker pack link or name.")

        val cleanToken = botToken.trim()
        if (cleanToken.isNotEmpty()) {
            val requestUrl = buildPackRequestUrl(
                baseUrl = baseUrl,
                packName = cleanName,
                botToken = cleanToken,
                telegramApiOrigin = telegramApiOrigin
            )
            val request = Request.Builder().url(requestUrl).get().build()
            return@withContext okHttpClient.newCall(request).execute().use { response ->
                CrashReportManager.recordDiagnostic("Telegram getStickerSet HTTP ${response.code}")
                val bodyStr = response.body?.string().orEmpty()
                val envelope = runCatching {
                    json.decodeFromString<TelegramApiEnvelope<TelegramPackDto>>(bodyStr)
                }.getOrNull()
                if (!response.isSuccessful || envelope == null || !envelope.ok || envelope.result == null) {
                    val code = when {
                        response.code == 401 || envelope?.errorCode == 401 -> "TELEGRAM_AUTH_FAILED"
                        response.code == 429 || envelope?.errorCode == 429 -> "RATE_LIMITED"
                        response.code == 400 || response.code == 404 || envelope?.errorCode == 400 ->
                            "STICKER_SET_NOT_FOUND"
                        else -> "TELEGRAM_API_ERROR"
                    }
                    val msg = when (code) {
                        "TELEGRAM_AUTH_FAILED" -> "Telegram rejected your custom bot token (401)."
                        "RATE_LIMITED" -> "Telegram rate limit reached. Please wait a moment and try again."
                        "STICKER_SET_NOT_FOUND" -> "Telegram sticker pack '$cleanName' was not found."
                        else -> envelope?.description ?: "Telegram API error (${response.code})"
                    }
                    throw ProxyApiException(code, msg)
                }
                envelope.result
            }
        }

        val requestUrl = buildPackRequestUrl(
            baseUrl = baseUrl,
            packName = cleanName,
            botToken = "",
            telegramApiOrigin = telegramApiOrigin
        )

        val request = buildRequest(requestUrl.toString())
        okHttpClient.newCall(request).execute().use { response ->
            CrashReportManager.recordDiagnostic("Proxy /api/pack HTTP ${response.code}")
            val bodyStr = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val err = runCatching { json.decodeFromString<ProxyErrorDto>(bodyStr) }.getOrNull()
                val code = err?.error ?: "HTTP_${response.code}"
                val msg = when (code) {
                    "STICKER_SET_NOT_FOUND" -> "Telegram sticker pack '$cleanName' was not found."
                    "RATE_LIMITED" -> "Telegram rate limit reached. Please wait a moment and try again."
                    "UNAUTHORIZED" -> "Worker rejected client key (401)."
                    else -> err?.message ?: "Proxy error (${response.code})"
                }
                throw ProxyApiException(code, msg)
            }
            json.decodeFromString<TelegramPackDto>(bodyStr)
        }
    }

    suspend fun downloadStickerFile(
        fileId: String,
        destFile: File,
        baseUrl: String = BuildConfig.PROXY_BASE_URL,
        maxAttempts: Int = 3,
        botToken: String = ""
    ): File = withContext(Dispatchers.IO) {
        val cleanToken = botToken.trim()
        if (cleanToken.isNotEmpty()) {
            return@withContext downloadDirectFromTelegram(
                fileId = fileId,
                destFile = destFile,
                botToken = cleanToken,
                maxAttempts = maxAttempts
            )
        }

        val requestUrl = buildProxyFileUrl(baseUrl = baseUrl, fileId = fileId)

        var lastError: Throwable? = null
        for (attempt in 1..maxAttempts) {
            try {
                val request = buildRequest(requestUrl.toString())
                okHttpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        CrashReportManager.recordDiagnostic("Proxy /api/file HTTP ${response.code}")
                        val errBody = response.body?.string().orEmpty()
                        val err = runCatching { json.decodeFromString<ProxyErrorDto>(errBody) }.getOrNull()
                        val code = err?.error ?: "DOWNLOAD_FAILED"
                        val ex = ProxyApiException(
                            code,
                            err?.message ?: "Failed to download sticker ($fileId): HTTP ${response.code}"
                        )
                        // Do not retry non-transient 4xx errors except 429 rate-limit
                        if (response.code in 400..499 && response.code != 429) {
                            throw ex
                        }
                        lastError = ex
                    } else {
                        val body = response.body
                            ?: throw ProxyApiException("EMPTY_BODY", "Empty response for $fileId")
                        destFile.parentFile?.mkdirs()
                        body.byteStream().use { input ->
                            destFile.outputStream().use { output ->
                                input.copyTo(output)
                            }
                        }
                        if (!destFile.exists() || destFile.length() == 0L) {
                            throw ProxyApiException("EMPTY_FILE", "Downloaded sticker file is empty: $fileId")
                        }
                        return@withContext destFile
                    }
                }
            } catch (e: ProxyApiException) {
                if (e.errorCode in NON_RETRYABLE_CODES || attempt == maxAttempts) throw e
                lastError = e
            } catch (e: IOException) {
                if (attempt == maxAttempts) throw e
                lastError = e
            }

            delay(300L * attempt)
        }
        throw lastError ?: ProxyApiException("DOWNLOAD_FAILED", "Failed to download sticker ($fileId)")
    }

    private suspend fun downloadDirectFromTelegram(
        fileId: String,
        destFile: File,
        botToken: String,
        maxAttempts: Int
    ): File {
        var lastError: Throwable? = null
        for (attempt in 1..maxAttempts) {
            try {
                val getFileUrl = buildGetFileRequestUrl(
                    botToken = botToken,
                    fileId = fileId,
                    telegramApiOrigin = telegramApiOrigin
                )
                val metaReq = Request.Builder().url(getFileUrl).get().build()
                val filePath = okHttpClient.newCall(metaReq).execute().use { metaResp ->
                    val metaStr = metaResp.body?.string().orEmpty()
                    val envelope = runCatching {
                        json.decodeFromString<TelegramApiEnvelope<TelegramGetFileResult>>(metaStr)
                    }.getOrNull()
                    if (!metaResp.isSuccessful || envelope == null || !envelope.ok) {
                        val code = when {
                            metaResp.code == 401 || envelope?.errorCode == 401 -> "TELEGRAM_AUTH_FAILED"
                            metaResp.code == 429 || envelope?.errorCode == 429 -> "RATE_LIMITED"
                            metaResp.code in listOf(400, 404) -> "FILE_NOT_FOUND"
                            else -> "TELEGRAM_API_ERROR"
                        }
                        val ex = ProxyApiException(
                            code,
                            envelope?.description ?: "Telegram getFile failed (${metaResp.code})"
                        )
                        if (code in NON_RETRYABLE_CODES || (metaResp.code in 400..499 && metaResp.code != 429)) {
                            throw ex
                        }
                        throw RetryableTelegramException(ex)
                    }
                    val path = envelope.result?.filePath?.trim().orEmpty()
                    if (path.isEmpty() || path.contains("..")) {
                        throw ProxyApiException("INVALID_FILE_PATH", "Telegram returned an invalid file path.")
                    }
                    path.trimStart('/')
                }

                val downloadUrl = buildDirectFileDownloadUrl(
                    botToken = botToken,
                    cleanPath = filePath,
                    telegramApiOrigin = telegramApiOrigin
                )
                val fileReq = Request.Builder().url(downloadUrl).get().build()
                okHttpClient.newCall(fileReq).execute().use { fileResp ->
                    if (!fileResp.isSuccessful) {
                        val ex = ProxyApiException(
                            if (fileResp.code == 404) "FILE_NOT_FOUND" else "DOWNLOAD_FAILED",
                            "Failed to download sticker file (HTTP ${fileResp.code})"
                        )
                        if (fileResp.code in 400..499 && fileResp.code != 429) {
                            throw ex
                        }
                        throw RetryableTelegramException(ex)
                    }
                    val body = fileResp.body
                        ?: throw ProxyApiException("EMPTY_BODY", "Empty response for $fileId")
                    destFile.parentFile?.mkdirs()
                    body.byteStream().use { input ->
                        destFile.outputStream().use { output ->
                            input.copyTo(output)
                        }
                    }
                    if (!destFile.exists() || destFile.length() == 0L) {
                        throw ProxyApiException("EMPTY_FILE", "Downloaded sticker file is empty: $fileId")
                    }
                    return destFile
                }
            } catch (e: RetryableTelegramException) {
                lastError = e.cause
                if (attempt == maxAttempts) throw e.cause
            } catch (e: ProxyApiException) {
                if (e.errorCode in NON_RETRYABLE_CODES || attempt == maxAttempts) throw e
                lastError = e
            } catch (e: IOException) {
                if (attempt == maxAttempts) throw e
                lastError = ProxyApiException("NETWORK_ERROR", "Network error downloading sticker")
            }

            delay(300L * attempt)
        }
        throw lastError ?: ProxyApiException("DOWNLOAD_FAILED", "Failed to download sticker ($fileId)")
    }

    private class RetryableTelegramException(override val cause: ProxyApiException) : RuntimeException(cause)

    suspend fun downloadPackFilesParallel(
        stickers: List<TelegramStickerDto>,
        tempDir: File,
        baseUrl: String = BuildConfig.PROXY_BASE_URL,
        concurrency: Int = DEFAULT_DOWNLOAD_CONCURRENCY,
        botToken: String = "",
        onProgress: suspend (completed: Int, total: Int) -> Unit = { _, _ -> }
    ): ParallelDownloadResult = coroutineScope {
        val semaphore = Semaphore(concurrency)
        val completed = AtomicInteger(0)
        val total = stickers.size

        val outcomes = stickers.mapIndexed { index, sticker ->
            async(Dispatchers.IO) {
                semaphore.withPermit {
                    val format = StickerFormat.fromTelegramFlags(
                        isAnimated = sticker.isAnimated,
                        isVideo = sticker.isVideo
                    )
                    val destFile = File(tempDir, "${index}.${format.extension}")
                    val downloaded = runCatching {
                        downloadStickerFile(sticker.fileId, destFile, baseUrl, botToken = botToken)
                        DownloadedSticker(dto = sticker, format = format, file = destFile)
                    }.onFailure {
                        destFile.delete()
                    }.getOrNull()

                    val done = completed.incrementAndGet()
                    onProgress(done, total)
                    downloaded
                }
            }
        }.awaitAll()

        val succeeded = outcomes.filterNotNull()
        val failedCount = outcomes.size - succeeded.size
        if (succeeded.isEmpty() && total > 0) {
            throw ProxyApiException("DOWNLOAD_FAILED", "Failed to download any stickers in this pack.")
        }
        ParallelDownloadResult(downloaded = succeeded, failedCount = failedCount)
    }

    suspend fun streamPackDownloads(
        stickers: List<TelegramStickerDto>,
        tempDir: File,
        baseUrl: String = BuildConfig.PROXY_BASE_URL,
        concurrency: Int = DEFAULT_DOWNLOAD_CONCURRENCY,
        botToken: String = "",
        channel: SendChannel<StreamedDownloadItem>,
        onProgress: suspend (completed: Int, total: Int) -> Unit = { _, _ -> }
    ): Int = coroutineScope {
        val semaphore = Semaphore(concurrency)
        val completed = AtomicInteger(0)
        val succeeded = AtomicInteger(0)
        val total = stickers.size

        try {
            stickers.mapIndexed { index, sticker ->
                async(Dispatchers.IO) {
                    semaphore.withPermit {
                        val format = StickerFormat.fromTelegramFlags(
                            isAnimated = sticker.isAnimated,
                            isVideo = sticker.isVideo
                        )
                        val destFile = File(tempDir, "${index}.${format.extension}")
                        val downloaded = runCatching {
                            downloadStickerFile(sticker.fileId, destFile, baseUrl, botToken = botToken)
                            DownloadedSticker(dto = sticker, format = format, file = destFile)
                        }.onFailure {
                            destFile.delete()
                        }.getOrNull()

                        if (downloaded != null) {
                            succeeded.incrementAndGet()
                        }
                        channel.send(StreamedDownloadItem(index = index, downloaded = downloaded))

                        val done = completed.incrementAndGet()
                        onProgress(done, total)
                    }
                }
            }.awaitAll()
        } finally {
            channel.close()
        }

        val okCount = succeeded.get()
        if (okCount == 0 && total > 0) {
            throw ProxyApiException("DOWNLOAD_FAILED", "Failed to download any stickers in this pack.")
        }
        total - okCount
    }

    private fun buildRequest(url: String): Request = Request.Builder()
        .url(url)
        .apply {
            if (clientKey.isNotBlank()) {
                header("X-TG2WA-Key", clientKey)
            }
        }
        .get()
        .build()

    companion object {
        const val DEFAULT_DOWNLOAD_CONCURRENCY = 12
        const val DNS_LOG_TAG = "TG2WA_DNS"
        const val TELEGRAM_API_ORIGIN = "https://api.telegram.org"

        private val NON_RETRYABLE_CODES = setOf(
            "INVALID_PROXY_URL",
            "INVALID_FILE_ID",
            "FILE_NOT_FOUND",
            "UNAUTHORIZED",
            "TELEGRAM_AUTH_FAILED"
        )

        fun buildPackRequestUrl(
            baseUrl: String,
            packName: String,
            botToken: String = "",
            telegramApiOrigin: String = TELEGRAM_API_ORIGIN
        ): HttpUrl {
            val cleanToken = botToken.trim()
            if (cleanToken.isNotEmpty()) {
                val origin = telegramApiOrigin.trim().trimEnd('/').toHttpUrlOrNull()
                    ?: throw ProxyApiException("INVALID_PROXY_URL", "Invalid Telegram API origin")
                return origin.newBuilder()
                    .addPathSegment("bot$cleanToken")
                    .addPathSegment("getStickerSet")
                    .addQueryParameter("name", packName)
                    .build()
            }
            val base = baseUrl.trim().trimEnd('/').toHttpUrlOrNull()
                ?: throw ProxyApiException("INVALID_PROXY_URL", "Invalid proxy base URL: $baseUrl")
            return base.newBuilder()
                .addPathSegments("api/pack")
                .addQueryParameter("name", packName)
                .build()
        }

        fun buildProxyFileUrl(baseUrl: String, fileId: String): HttpUrl {
            val base = baseUrl.trim().trimEnd('/').toHttpUrlOrNull()
                ?: throw ProxyApiException("INVALID_PROXY_URL", "Invalid proxy base URL: $baseUrl")
            return base.newBuilder()
                .addPathSegments("api/file")
                .addQueryParameter("file_id", fileId)
                .build()
        }

        fun buildGetFileRequestUrl(
            botToken: String,
            fileId: String,
            telegramApiOrigin: String = TELEGRAM_API_ORIGIN
        ): HttpUrl {
            val cleanToken = botToken.trim()
            val origin = telegramApiOrigin.trim().trimEnd('/').toHttpUrlOrNull()
                ?: throw ProxyApiException("INVALID_PROXY_URL", "Invalid Telegram API origin")
            return origin.newBuilder()
                .addPathSegment("bot$cleanToken")
                .addPathSegment("getFile")
                .addQueryParameter("file_id", fileId)
                .build()
        }

        fun buildDirectFileDownloadUrl(
            botToken: String,
            cleanPath: String,
            telegramApiOrigin: String = TELEGRAM_API_ORIGIN
        ): HttpUrl {
            val cleanToken = botToken.trim()
            val origin = telegramApiOrigin.trim().trimEnd('/').toHttpUrlOrNull()
                ?: throw ProxyApiException("INVALID_PROXY_URL", "Invalid Telegram API origin")
            return origin.newBuilder()
                .addPathSegment("file")
                .addPathSegment("bot$cleanToken")
                .addPathSegments(cleanPath.trimStart('/'))
                .build()
        }

        private val URL_REGEX =
            Regex("""(?:https?://)?(?:t\.me|telegram\.me)/(?:addstickers|addemoji)/([a-zA-Z0-9_]{1,64})(?:[/?#].*)?""")
        private val RAW_NAME_REGEX = Regex("""^[a-zA-Z0-9_]{1,64}$""")

        fun parsePackName(rawInput: String): String? {
            val trimmed = rawInput.trim()
            if (trimmed.isEmpty()) return null

            URL_REGEX.find(trimmed)?.groupValues?.getOrNull(1)?.let { return it }

            val tokens = trimmed.split(Regex("""\s+"""))
            for (token in tokens) {
                URL_REGEX.find(token)?.groupValues?.getOrNull(1)?.let { return it }
            }

            return trimmed.takeIf { RAW_NAME_REGEX.matches(it) }
        }

        fun isValidProxyBaseUrl(rawUrl: String): Boolean {
            val trimmed = rawUrl.trim().trimEnd('/')
            val parsed = trimmed.toHttpUrlOrNull() ?: return false
            return parsed.scheme.equals("https", ignoreCase = true) ||
                (parsed.scheme.equals("http", ignoreCase = true) &&
                    (parsed.host == "localhost" || parsed.host == "127.0.0.1" || parsed.host == "10.0.2.2"))
        }

        fun defaultOkHttpClient(): OkHttpClient {
            val dispatcher = Dispatcher().apply {
                maxRequests = 32
                maxRequestsPerHost = 16
            }
            val connectionPool = ConnectionPool(16, 5, TimeUnit.MINUTES)

            val bootstrapClient = OkHttpClient.Builder()
                .connectTimeout(2, TimeUnit.SECONDS)
                .readTimeout(2, TimeUnit.SECONDS)
                .writeTimeout(2, TimeUnit.SECONDS)
                .build()

            val cloudflareDoh = buildDohProvider(
                bootstrapClient = bootstrapClient,
                url = "https://1.1.1.1/dns-query",
                "1.1.1.1",
                "1.0.0.1"
            )
            val googleDoh = buildDohProvider(
                bootstrapClient = bootstrapClient,
                url = "https://dns.google/dns-query",
                "8.8.8.8",
                "8.8.4.4"
            )

            val resilientDns = createResilientDns(
                providers = listOf(
                    "SystemDNS" to Dns.SYSTEM,
                    "CloudflareDoH(1.1.1.1)" to cloudflareDoh,
                    "GoogleDoH(8.8.8.8)" to googleDoh
                )
            )

            return OkHttpClient.Builder()
                .dns(resilientDns)
                .dispatcher(dispatcher)
                .connectionPool(connectionPool)
                .connectTimeout(20, TimeUnit.SECONDS)
                .readTimeout(65, TimeUnit.SECONDS)
                .writeTimeout(20, TimeUnit.SECONDS)
                .build()
        }

        private fun buildDohProvider(
            bootstrapClient: OkHttpClient,
            url: String,
            vararg bootstrapIps: String
        ): DnsOverHttps = DnsOverHttps.Builder()
            .client(bootstrapClient)
            .url(url.toHttpUrl())
            .bootstrapDnsHosts(bootstrapIps.map { InetAddress.getByName(it) })
            .build()

        internal fun createResilientDns(
            providers: List<Pair<String, Dns>>,
            systemDns: Dns = Dns.SYSTEM
        ): Dns = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                if (hostname.equals("localhost", ignoreCase = true) ||
                    hostname == "127.0.0.1" ||
                    hostname == "::1"
                ) {
                    return systemDns.lookup(hostname)
                }

                var lastError: Throwable? = null
                for ((providerName, provider) in providers) {
                    try {
                        val resolved = provider.lookup(hostname)
                            .filter { !it.isAnyLocalAddress && !it.isLoopbackAddress }
                        if (resolved.isNotEmpty()) {
                            AppLog.d(
                                DNS_LOG_TAG,
                                "$providerName resolved $hostname -> ${resolved.joinToString { it.hostAddress ?: "?" }}"
                            )
                            return resolved
                        }
                        AppLog.w(DNS_LOG_TAG, "$providerName returned empty/sinkhole addresses for $hostname")
                    } catch (t: Throwable) {
                        lastError = t
                        AppLog.w(
                            DNS_LOG_TAG,
                            "$providerName failed for $hostname (${t.javaClass.simpleName}: ${t.message})",
                            t
                        )
                    }
                }

                throw lastError ?: java.net.UnknownHostException("Unable to resolve host \"$hostname\"")
            }
        }
    }
}
