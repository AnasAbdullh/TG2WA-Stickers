package com.tg2wa.stickers.data.remote

import android.content.Context
import android.content.SharedPreferences
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.tg2wa.stickers.BuildConfig
import com.tg2wa.stickers.data.remote.dto.ProxyErrorDto
import com.tg2wa.stickers.data.remote.dto.TelegramApiEnvelope
import com.tg2wa.stickers.data.remote.dto.TelegramGetFileResult
import com.tg2wa.stickers.data.remote.dto.TelegramPackDto
import com.tg2wa.stickers.data.remote.dto.TelegramStickerDto
import com.tg2wa.stickers.domain.model.StickerFormat
import com.tg2wa.stickers.reporting.CrashReportManager
import com.tg2wa.stickers.util.AppLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.SendChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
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
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

enum class ProxyBackend {
    CLOUDFLARE_EDGE,
    RENDER_FALLBACK
}

internal class EdgeFailoverException(
    val reason: String,
    cause: Throwable? = null
) : IOException(reason, cause)

class SmartProxyRouter(
    private val edgeBaseUrl: String = BuildConfig.TG2WA_CF_WORKER_URL,
    private val fallbackBaseUrl: String = BuildConfig.TG2WA_PROXY_BASE_URL,
    private val cooldownMs: Long = DEFAULT_COOLDOWN_MS,
    private val nowMillis: () -> Long = { System.currentTimeMillis() },
    private var prefs: SharedPreferences? = null
) {
    private val lock = Any()
    private var stickyBackend: ProxyBackend? = null
    private var edgeUnavailableUntilMs: Long = 0L

    fun bindPreferences(context: Context) {
        val sharedPrefs = runCatching {
            context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }.getOrNull() ?: return

        synchronized(lock) {
            prefs = sharedPrefs
            val savedUntil = sharedPrefs.getLong(KEY_EDGE_UNAVAILABLE_UNTIL_MS, 0L)
            val savedBackendName = sharedPrefs.getString(KEY_STICKY_BACKEND, null)
            val savedBackend = savedBackendName?.let { name ->
                ProxyBackend.values().firstOrNull { it.name == name }
            }
            val now = nowMillis()
            if (savedUntil > now) {
                edgeUnavailableUntilMs = savedUntil
                stickyBackend = ProxyBackend.RENDER_FALLBACK
            } else {
                if (savedUntil > 0L) {
                    clearPersistedStateLocked(sharedPrefs)
                }
                if (savedBackend == ProxyBackend.CLOUDFLARE_EDGE) {
                    stickyBackend = ProxyBackend.CLOUDFLARE_EDGE
                }
            }
        }
    }

    private fun clearPersistedStateLocked(sharedPrefs: SharedPreferences) {
        sharedPrefs.edit()
            .remove(KEY_EDGE_UNAVAILABLE_UNTIL_MS)
            .remove(KEY_STICKY_BACKEND)
            .apply()
    }

    fun isEdgeConfigured(): Boolean {
        val edge = edgeBaseUrl.trim().trimEnd('/')
        val fallback = fallbackBaseUrl.trim().trimEnd('/')
        return ProxyApiClient.isValidProxyBaseUrl(edge) &&
            !edge.equals(fallback, ignoreCase = true)
    }

    fun currentTarget(customBaseUrl: String? = null): Pair<ProxyBackend?, String> {
        val custom = customBaseUrl?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }
        if (custom != null) {
            return null to custom
        }
        val fallback = fallbackBaseUrl.trim().trimEnd('/')
        if (!isEdgeConfigured()) {
            return ProxyBackend.RENDER_FALLBACK to fallback
        }
        synchronized(lock) {
            val now = nowMillis()
            if (now < edgeUnavailableUntilMs) {
                return ProxyBackend.RENDER_FALLBACK to fallback
            }
            if (stickyBackend == ProxyBackend.RENDER_FALLBACK && now >= edgeUnavailableUntilMs) {
                stickyBackend = null
                prefs?.let { clearPersistedStateLocked(it) }
            }
            return ProxyBackend.CLOUDFLARE_EDGE to edgeBaseUrl.trim().trimEnd('/')
        }
    }

    fun currentPreferredBaseUrl(customBaseUrl: String? = null): String =
        currentTarget(customBaseUrl).second

    fun markEdgeSuccess() {
        synchronized(lock) {
            edgeUnavailableUntilMs = 0L
            stickyBackend = ProxyBackend.CLOUDFLARE_EDGE
            prefs?.edit()
                ?.putLong(KEY_EDGE_UNAVAILABLE_UNTIL_MS, 0L)
                ?.putString(KEY_STICKY_BACKEND, ProxyBackend.CLOUDFLARE_EDGE.name)
                ?.apply()
        }
    }

    fun markEdgeFailed() {
        synchronized(lock) {
            val until = nowMillis() + cooldownMs
            edgeUnavailableUntilMs = until
            stickyBackend = ProxyBackend.RENDER_FALLBACK
            prefs?.edit()
                ?.putLong(KEY_EDGE_UNAVAILABLE_UNTIL_MS, until)
                ?.putString(KEY_STICKY_BACKEND, ProxyBackend.RENDER_FALLBACK.name)
                ?.apply()
        }
    }

    fun resetCooldown() {
        synchronized(lock) {
            edgeUnavailableUntilMs = 0L
            if (stickyBackend == ProxyBackend.RENDER_FALLBACK) {
                stickyBackend = null
            }
            prefs?.let { clearPersistedStateLocked(it) }
        }
    }

    internal fun activeBackendSnapshot(): ProxyBackend? = synchronized(lock) { stickyBackend }

    internal fun isInCooldownSnapshot(): Boolean = synchronized(lock) {
        nowMillis() < edgeUnavailableUntilMs
    }

    companion object {
        const val DEFAULT_COOLDOWN_MS = 60 * 60 * 1000L
        private const val PREFS_NAME = "tg2wa_proxy_router"
        private const val KEY_EDGE_UNAVAILABLE_UNTIL_MS = "edge_unavailable_until_ms"
        private const val KEY_STICKY_BACKEND = "sticky_backend"
    }
}

internal class NetworkResetTracker(
    private val onNetworkChanged: () -> Unit
) {
    private val lock = Any()
    private var lastSignature: String? = null

    fun onNetworkSignature(signature: String): Boolean {
        val changed = synchronized(lock) {
            val prev = lastSignature
            lastSignature = signature
            prev != null && prev != signature
        }
        if (changed) {
            onNetworkChanged()
        }
        return changed
    }

    fun onActiveNetworkLost() {
        val hadActive = synchronized(lock) {
            val had = lastSignature != null
            lastSignature = null
            had
        }
        if (hadActive) {
            onNetworkChanged()
        }
    }
}

class ProxyApiException(
    val errorCode: String,
    override val message: String
) : IOException(message)

class InvalidStickerPackException(
    val errorCode: String = "STICKERSET_INVALID",
    override val message: String = "Sticker pack not found, deleted, or unsupported."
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
    private val edgeOkHttpClient: OkHttpClient = defaultEdgeOkHttpClient(okHttpClient),
    internal val router: SmartProxyRouter = SmartProxyRouter(),
    private val customProxyUrlProvider: () -> String? = { null },
    private val json: Json = Json { ignoreUnknownKeys = true },
    private val clientKey: String = BuildConfig.PROXY_CLIENT_KEY,
    private val telegramApiOrigin: String = TELEGRAM_API_ORIGIN
) {

    fun attachContext(context: Context) {
        router.bindPreferences(context)
    }

    internal fun resolveExplicitCustomUrl(callerBaseUrl: String): String? {
        val callerCleaned = callerBaseUrl.trim().trimEnd('/')
        if (callerCleaned.isNotEmpty()) return callerCleaned
        return customProxyUrlProvider()?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() }
    }

    private suspend fun <T> executeWithSmartRouting(
        explicitBaseUrl: String,
        block: suspend (client: OkHttpClient, resolvedBaseUrl: String, isEdgeProbe: Boolean) -> T
    ): T {
        val customUrl = resolveExplicitCustomUrl(explicitBaseUrl)
        if (customUrl != null) {
            return block(okHttpClient, customUrl, false)
        }

        val (backend, targetUrl) = router.currentTarget(customBaseUrl = null)
        if (backend == ProxyBackend.CLOUDFLARE_EDGE) {
            return try {
                val result = block(edgeOkHttpClient, targetUrl, true)
                router.markEdgeSuccess()
                result
            } catch (failover: EdgeFailoverException) {
                router.markEdgeFailed()
                CrashReportManager.recordDiagnostic("Edge -> Render failover (${failover.reason})")
                val fallbackUrl = router.currentTarget(customBaseUrl = null).second
                block(okHttpClient, fallbackUrl, false)
            }
        }
        return block(okHttpClient, targetUrl, false)
    }

    suspend fun fetchStickerSet(
        packName: String,
        baseUrl: String = AUTO_PROXY_URL,
        botToken: String = "",
        maxAttempts: Int = 3
    ): TelegramPackDto = withContext(Dispatchers.IO) {
        val cleanName = parsePackName(packName)
            ?: throw ProxyApiException("INVALID_PACK_NAME", "Invalid Telegram sticker pack link or name.")

        val cleanToken = botToken.trim()
        if (cleanToken.isNotEmpty()) {
            return@withContext fetchStickerSetDirectFromTelegram(cleanName, cleanToken, maxAttempts)
        }

        executeWithSmartRouting(baseUrl) { client, resolvedBaseUrl, isEdgeProbe ->
            fetchStickerSetFromProxy(
                cleanName = cleanName,
                baseUrl = resolvedBaseUrl,
                client = client,
                maxAttempts = if (isEdgeProbe) 1 else maxAttempts,
                isEdgeProbe = isEdgeProbe
            )
        }
    }

    private suspend fun fetchStickerSetDirectFromTelegram(
        cleanName: String,
        botToken: String,
        maxAttempts: Int
    ): TelegramPackDto {
        var lastError: Throwable? = null
        for (attempt in 1..maxAttempts) {
            var retryDelayMs: Long? = null
            try {
                val requestUrl = buildPackRequestUrl(
                    baseUrl = "",
                    packName = cleanName,
                    botToken = botToken,
                    telegramApiOrigin = telegramApiOrigin
                )
                val request = Request.Builder().url(requestUrl).get().build()
                okHttpClient.newCall(request).execute().use { response ->
                    CrashReportManager.recordDiagnostic("Telegram getStickerSet HTTP ${response.code}")
                    val bodyStr = response.body?.string().orEmpty()
                    val envelope = runCatching {
                        json.decodeFromString<TelegramApiEnvelope<TelegramPackDto>>(bodyStr)
                    }.getOrNull()
                    if (!response.isSuccessful || envelope == null || !envelope.ok || envelope.result == null) {
                        val descLower = envelope?.description?.lowercase().orEmpty()
                        val isInvalidSet = response.code == 400 ||
                            response.code == 404 ||
                            envelope?.errorCode == 400 ||
                            envelope?.errorCode == 404 ||
                            descLower.contains("stickerset_invalid") ||
                            descLower.contains("sticker set name invalid") ||
                            descLower.contains("sticker set not found")
                        if (isInvalidSet) {
                            throw InvalidStickerPackException(
                                errorCode = "STICKERSET_INVALID",
                                message = envelope?.description?.takeIf { it.isNotBlank() }
                                    ?: "Telegram sticker pack '$cleanName' was not found, deleted, or is unsupported."
                            )
                        }
                        val isRateLimited = response.code == 429 || envelope?.errorCode == 429
                        val code = when {
                            response.code == 401 || envelope?.errorCode == 401 -> "TELEGRAM_AUTH_FAILED"
                            isRateLimited -> "RATE_LIMITED"
                            else -> "TELEGRAM_API_ERROR"
                        }
                        val msg = when (code) {
                            "TELEGRAM_AUTH_FAILED" -> "Telegram rejected your custom bot token (401)."
                            "RATE_LIMITED" -> "Telegram rate limit reached. Please wait a moment and try again."
                            else -> envelope?.description ?: "Telegram API error (${response.code})"
                        }
                        val ex = ProxyApiException(code, msg)
                        if (isTransientStatus(response.code, envelope?.errorCode) && attempt < maxAttempts) {
                            lastError = ex
                            retryDelayMs = computeRetryDelayMs(response.code, response.header("Retry-After"), attempt)
                        } else {
                            throw ex
                        }
                    } else {
                        return envelope.result
                    }
                }
            } catch (e: InvalidStickerPackException) {
                throw e
            } catch (e: ProxyApiException) {
                throw e
            } catch (e: IOException) {
                if (e is CancellationException) throw e
                lastError = e
                if (attempt == maxAttempts) throw e
                retryDelayMs = 400L * attempt
            }

            retryDelayMs?.let { if (it > 0L) delay(it) }
        }
        throw lastError ?: ProxyApiException("TELEGRAM_API_ERROR", "Failed to fetch Telegram sticker pack.")
    }

    private suspend fun fetchStickerSetFromProxy(
        cleanName: String,
        baseUrl: String,
        client: OkHttpClient,
        maxAttempts: Int,
        isEdgeProbe: Boolean
    ): TelegramPackDto {
        val requestUrl = buildPackRequestUrl(
            baseUrl = baseUrl,
            packName = cleanName,
            botToken = "",
            telegramApiOrigin = telegramApiOrigin
        )
        var lastError: Throwable? = null
        for (attempt in 1..maxAttempts) {
            var retryDelayMs: Long? = null
            try {
                val request = buildRequest(requestUrl.toString())
                client.newCall(request).execute().use { response ->
                    CrashReportManager.recordDiagnostic("Proxy /api/pack HTTP ${response.code}")
                    val bodyStr = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        if (isEdgeProbe && isEdgeBlockOrServerFailure(response.code)) {
                            throw EdgeFailoverException("HTTP_${response.code}")
                        }
                        val err = runCatching { json.decodeFromString<ProxyErrorDto>(bodyStr) }.getOrNull()
                        val resolvedCode = err?.code?.takeIf { it.isNotBlank() }
                            ?: err?.error?.takeIf { it.isNotBlank() && !it.contains(' ') }
                            ?: "HTTP_${response.code}"
                        val isInvalidSet = response.code == 400 ||
                            response.code == 404 ||
                            resolvedCode == "STICKERSET_INVALID" ||
                            resolvedCode == "STICKER_SET_NOT_FOUND" ||
                            resolvedCode == "INVALID_PACK_NAME"
                        if (isInvalidSet) {
                            throw InvalidStickerPackException(
                                errorCode = resolvedCode,
                                message = err?.message?.takeIf { it.isNotBlank() }
                                    ?: err?.error?.takeIf { it.isNotBlank() }
                                    ?: "Sticker pack not found, deleted, or unsupported."
                            )
                        }
                        val msg = when (resolvedCode) {
                            "RATE_LIMITED" -> "Telegram rate limit reached. Please wait a moment and try again."
                            "UNAUTHORIZED" -> "Worker rejected client key (401)."
                            else -> err?.message?.takeIf { it.isNotBlank() }
                                ?: err?.error?.takeIf { it.isNotBlank() }
                                ?: "Proxy error (${response.code})"
                        }
                        val ex = ProxyApiException(resolvedCode, msg)
                        if (isTransientStatus(response.code, null) && attempt < maxAttempts) {
                            lastError = ex
                            retryDelayMs = computeRetryDelayMs(response.code, response.header("Retry-After"), attempt)
                        } else {
                            throw ex
                        }
                    } else {
                        return try {
                            json.decodeFromString<TelegramPackDto>(bodyStr)
                        } catch (se: SerializationException) {
                            if (isEdgeProbe) {
                                throw EdgeFailoverException("INVALID_EDGE_JSON", se)
                            }
                            throw se
                        }
                    }
                }
            } catch (e: EdgeFailoverException) {
                throw e
            } catch (e: InvalidStickerPackException) {
                throw e
            } catch (e: ProxyApiException) {
                throw e
            } catch (e: IOException) {
                if (e is CancellationException) throw e
                if (isEdgeProbe) {
                    throw EdgeFailoverException(e.javaClass.simpleName, e)
                }
                lastError = e
                if (attempt == maxAttempts) throw e
                retryDelayMs = 400L * attempt
            }

            retryDelayMs?.let { if (it > 0L) delay(it) }
        }
        throw lastError ?: ProxyApiException("PROXY_ERROR", "Failed to fetch Telegram sticker pack.")
    }

    suspend fun downloadStickerFile(
        fileId: String,
        destFile: File,
        baseUrl: String = AUTO_PROXY_URL,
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

        executeWithSmartRouting(baseUrl) { client, resolvedBaseUrl, isEdgeProbe ->
            downloadStickerFileFromProxy(
                fileId = fileId,
                destFile = destFile,
                baseUrl = resolvedBaseUrl,
                client = client,
                maxAttempts = if (isEdgeProbe) 1 else maxAttempts,
                isEdgeProbe = isEdgeProbe
            )
        }
    }

    private suspend fun downloadStickerFileFromProxy(
        fileId: String,
        destFile: File,
        baseUrl: String,
        client: OkHttpClient,
        maxAttempts: Int,
        isEdgeProbe: Boolean
    ): File {
        val requestUrl = buildProxyFileUrl(baseUrl = baseUrl, fileId = fileId)

        var lastError: Throwable? = null
        for (attempt in 1..maxAttempts) {
            var retryDelayMs: Long? = null
            try {
                val request = buildRequest(requestUrl.toString())
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        CrashReportManager.recordDiagnostic("Proxy /api/file HTTP ${response.code}")
                        if (isEdgeProbe && isEdgeBlockOrServerFailure(response.code)) {
                            throw EdgeFailoverException("FILE_HTTP_${response.code}")
                        }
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
                        retryDelayMs = computeRetryDelayMs(response.code, response.header("Retry-After"), attempt)
                    } else {
                        val contentType = response.header("Content-Type")?.lowercase(Locale.ROOT).orEmpty()
                        if (isEdgeProbe && contentType.contains("text/html")) {
                            throw EdgeFailoverException("FILE_HTML_BLOCK_PAGE")
                        }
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
                        return destFile
                    }
                }
            } catch (e: EdgeFailoverException) {
                throw e
            } catch (e: ProxyApiException) {
                if (e.errorCode in NON_RETRYABLE_CODES || attempt == maxAttempts) throw e
                lastError = e
            } catch (e: IOException) {
                if (e is CancellationException) throw e
                if (isEdgeProbe) {
                    throw EdgeFailoverException("FILE_${e.javaClass.simpleName}", e)
                }
                if (attempt == maxAttempts) throw e
                lastError = e
            }

            if (attempt < maxAttempts) {
                val waitMs = retryDelayMs ?: (300L * attempt)
                if (waitMs > 0L) delay(waitMs)
            }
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
            var retryDelayMs: Long? = null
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
                        throw RetryableTelegramException(
                            ex,
                            computeRetryDelayMs(metaResp.code, metaResp.header("Retry-After"), attempt)
                        )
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
                        throw RetryableTelegramException(
                            ex,
                            computeRetryDelayMs(fileResp.code, fileResp.header("Retry-After"), attempt)
                        )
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
                retryDelayMs = e.retryAfterMs
                if (attempt == maxAttempts) throw e.cause
            } catch (e: ProxyApiException) {
                if (e.errorCode in NON_RETRYABLE_CODES || attempt == maxAttempts) throw e
                lastError = e
            } catch (e: IOException) {
                if (e is CancellationException) throw e
                if (attempt == maxAttempts) throw e
                lastError = ProxyApiException("NETWORK_ERROR", "Network error downloading sticker")
            }

            if (attempt < maxAttempts) {
                val waitMs = retryDelayMs ?: (300L * attempt)
                if (waitMs > 0L) delay(waitMs)
            }
        }
        throw lastError ?: ProxyApiException("DOWNLOAD_FAILED", "Failed to download sticker ($fileId)")
    }

    private class RetryableTelegramException(
        override val cause: ProxyApiException,
        val retryAfterMs: Long? = null
    ) : RuntimeException(cause)

    suspend fun downloadPackFilesParallel(
        stickers: List<TelegramStickerDto>,
        tempDir: File,
        baseUrl: String = AUTO_PROXY_URL,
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
        baseUrl: String = AUTO_PROXY_URL,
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
        const val AUTO_PROXY_URL = ""
        const val DEFAULT_DOWNLOAD_CONCURRENCY = 5
        const val DNS_LOG_TAG = "TG2WA_DNS"
        const val TELEGRAM_API_ORIGIN = "https://api.telegram.org"

        const val EDGE_CALL_TIMEOUT_MS = 4_000L
        const val EDGE_CONNECT_TIMEOUT_MS = 2_500L
        const val EDGE_READ_TIMEOUT_MS = 3_500L
        const val EDGE_WRITE_TIMEOUT_MS = 10_000L

        const val FALLBACK_CONNECT_TIMEOUT_MS = 15_000L
        const val FALLBACK_READ_TIMEOUT_MS = 60_000L
        const val FALLBACK_WRITE_TIMEOUT_MS = 30_000L

        internal fun isEdgeBlockOrServerFailure(httpCode: Int): Boolean =
            httpCode == 403 || httpCode == 451 || httpCode in 500..599

        internal fun isTransientStatus(httpCode: Int, apiErrorCode: Int?): Boolean =
            httpCode == 429 || apiErrorCode == 429 ||
                httpCode == 502 || httpCode == 503 || httpCode == 504

        internal fun parseRetryAfterMs(headerValue: String?): Long? {
            val seconds = headerValue?.trim()?.toLongOrNull() ?: return null
            return seconds.coerceIn(0L, 15L) * 1000L
        }

        internal fun computeRetryDelayMs(
            httpCode: Int,
            retryAfterHeader: String?,
            attempt: Int
        ): Long = when (httpCode) {
            429 -> parseRetryAfterMs(retryAfterHeader) ?: (500L * attempt)
            502, 503, 504 -> 400L * attempt
            else -> 300L * attempt
        }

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

        private val URL_REGEX = Regex(
            """(?:^|(?<=[\s(\[<]))(?:https?://)?(?:www\.)?(?:t\.me|telegram\.me)/(?:addstickers|addemoji)/([a-zA-Z0-9_]{1,64})(?=$|[\s/?#)\]>])""",
            RegexOption.IGNORE_CASE
        )
        private val TG_SCHEME_REGEX = Regex(
            """(?:^|(?<=[\s(\[<]))tg://(?:addstickers|addemoji)\?(?:[^#\s]*&)?set=([a-zA-Z0-9_]{1,64})(?=$|[\s&#)\]>])""",
            RegexOption.IGNORE_CASE
        )
        private val RAW_NAME_REGEX = Regex("""^[a-zA-Z0-9_]{1,64}$""")

        fun parseStrictPackLink(rawInput: String): String? =
            parsePackName(rawInput, allowRawSetName = false)

        fun parsePackName(rawInput: String, allowRawSetName: Boolean = true): String? {
            val trimmed = rawInput.trim()
            if (trimmed.isEmpty()) return null

            URL_REGEX.find(trimmed)?.groupValues?.getOrNull(1)?.let { return it }
            TG_SCHEME_REGEX.find(trimmed)?.groupValues?.getOrNull(1)?.let { return it }

            val tokens = trimmed.split(Regex("""\s+"""))
            for (token in tokens) {
                URL_REGEX.find(token)?.groupValues?.getOrNull(1)?.let { return it }
                TG_SCHEME_REGEX.find(token)?.groupValues?.getOrNull(1)?.let { return it }
            }

            return if (allowRawSetName) trimmed.takeIf { RAW_NAME_REGEX.matches(it) } else null
        }

        fun isValidProxyBaseUrl(rawUrl: String): Boolean {
            val trimmed = rawUrl.trim().trimEnd('/')
            val parsed = trimmed.toHttpUrlOrNull() ?: return false
            return parsed.scheme.equals("https", ignoreCase = true) ||
                (parsed.scheme.equals("http", ignoreCase = true) &&
                    (parsed.host == "localhost" || parsed.host == "127.0.0.1" || parsed.host == "10.0.2.2"))
        }

        fun defaultEdgeOkHttpClient(baseClient: OkHttpClient = defaultOkHttpClient()): OkHttpClient =
            baseClient.newBuilder()
                .callTimeout(EDGE_CALL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .connectTimeout(EDGE_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .readTimeout(EDGE_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .writeTimeout(EDGE_WRITE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .retryOnConnectionFailure(false)
                .build()

        fun registerNetworkChangeCallback(context: Context, router: SmartProxyRouter) {
            router.bindPreferences(context)
            val cm = runCatching {
                context.getSystemService(ConnectivityManager::class.java)
            }.getOrNull() ?: return
            val tracker = NetworkResetTracker {
                router.resetCooldown()
                CrashReportManager.recordDiagnostic("network: changed -> CF cooldown reset")
            }
            val callback = object : ConnectivityManager.NetworkCallback() {
                private fun buildSignature(network: Network, caps: NetworkCapabilities?): String {
                    val resolvedCaps = caps ?: runCatching { cm.getNetworkCapabilities(network) }.getOrNull()
                    val hasVpn = resolvedCaps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ?: false
                    val hasWifi = resolvedCaps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ?: false
                    val hasCell = resolvedCaps?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) ?: false
                    return "${network.networkHandle}:vpn=$hasVpn:wifi=$hasWifi:cell=$hasCell"
                }

                override fun onAvailable(network: Network) {
                    tracker.onNetworkSignature(buildSignature(network, null))
                }

                override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                    tracker.onNetworkSignature(buildSignature(network, networkCapabilities))
                }

                override fun onLost(network: Network) {
                    tracker.onActiveNetworkLost()
                }
            }
            runCatching {
                cm.registerDefaultNetworkCallback(callback)
            }
        }

        fun defaultOkHttpClient(): OkHttpClient {
            val dispatcher = Dispatcher().apply {
                maxRequests = 32
                maxRequestsPerHost = 16
            }
            val connectionPool = ConnectionPool(16, 5, TimeUnit.MINUTES)

            val bootstrapClient = OkHttpClient.Builder()
                .callTimeout(1500, TimeUnit.MILLISECONDS)
                .connectTimeout(1200, TimeUnit.MILLISECONDS)
                .readTimeout(1200, TimeUnit.MILLISECONDS)
                .writeTimeout(1200, TimeUnit.MILLISECONDS)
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
                    "GoogleDoH(8.8.8.8)" to googleDoh,
                    "CloudflareDoH(1.1.1.1)" to cloudflareDoh
                )
            )

            return OkHttpClient.Builder()
                .dns(resilientDns)
                .dispatcher(dispatcher)
                .connectionPool(connectionPool)
                .connectTimeout(FALLBACK_CONNECT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .readTimeout(FALLBACK_READ_TIMEOUT_MS, TimeUnit.MILLISECONDS)
                .writeTimeout(FALLBACK_WRITE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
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
