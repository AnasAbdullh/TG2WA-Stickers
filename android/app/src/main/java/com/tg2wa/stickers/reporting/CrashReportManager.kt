package com.tg2wa.stickers.reporting

import android.os.Build
import com.tg2wa.stickers.BuildConfig
import com.tg2wa.stickers.data.remote.InvalidStickerPackException
import com.tg2wa.stickers.data.remote.ProxyApiClient
import com.tg2wa.stickers.data.remote.ProxyApiException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.text.SimpleDateFormat
import java.util.ArrayDeque
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicBoolean

@Serializable
data class ErrorReportPayload(
    val type: String,
    val appVersion: String,
    val deviceModel: String,
    val androidVersion: String,
    val userMessage: String = "",
    val stackTrace: String = ""
)

data class UserIssueDiagnosticContext(
    val category: String? = null,
    val activeScreen: String = "Import",
    val savedPacksCount: Int = 0,
    val connectionMode: String = "Default Proxy",
    val whatsappVariants: List<String> = emptyList()
)

class ReportSendException(
    val isRateLimited: Boolean,
    message: String
) : IOException(message)

/**
 * Privacy-respecting crash, critical conversion error, and user issue reporter.
 *
 * Keeps at most 30 sanitized diagnostic lines in memory, installs a chained
 * [Thread.UncaughtExceptionHandler] writing pending crashes to [filesDir], and posts reports
 * to the configured proxy `/api/report-error` endpoint without blocking callers.
 */
class CrashReportManager(
    private val filesDir: File,
    private val okHttpClient: OkHttpClient,
    private val proxyBaseUrlProvider: () -> String,
    private val autoReportingEnabledProvider: () -> Boolean,
    private val clientKey: String = BuildConfig.PROXY_CLIENT_KEY,
    private val appVersion: String = BuildConfig.VERSION_NAME,
    private val deviceModel: String = defaultDeviceModel(),
    private val androidVersion: String = defaultAndroidVersion(),
    private val nowMillis: () -> Long = { System.currentTimeMillis() },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val json: Json = defaultJson
) {

    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val handledErrorLock = Any()
    private var lastHandledErrorSentAtMs: Long = Long.MIN_VALUE
    private val uncaughtHandlerInstalled = AtomicBoolean(false)

    val pendingCrashFile: File
        get() = File(filesDir, PENDING_CRASH_FILE_NAME)

    fun installUncaughtExceptionHandler() {
        if (!uncaughtHandlerInstalled.compareAndSet(false, true)) return
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        if (previous is TG2WAUncaughtHandler) return
        Thread.setDefaultUncaughtExceptionHandler(TG2WAUncaughtHandler(previous))
    }

    internal fun writePendingCrash(throwable: Throwable): Boolean = runCatching {
        filesDir.mkdirs()
        val payload = buildCrashPayload(throwable)
        val tmpFile = File(filesDir, "$PENDING_CRASH_FILE_NAME.tmp")
        tmpFile.writeText(json.encodeToString(payload), Charsets.UTF_8)
        if (!tmpFile.renameTo(pendingCrashFile)) {
            pendingCrashFile.writeText(json.encodeToString(payload), Charsets.UTF_8)
            tmpFile.delete()
        }
        true
    }.getOrDefault(false)

    internal fun buildCrashPayload(throwable: Throwable): ErrorReportPayload {
        val rawTrace = throwable.stackTraceToString()
        val details = buildDetailsBlock(
            rawStackTrace = rawTrace,
            diagnosticLines = snapshotDiagnostics()
        )
        return ErrorReportPayload(
            type = TYPE_CRASH,
            appVersion = appVersion,
            deviceModel = deviceModel,
            androidVersion = androidVersion,
            stackTrace = details
        )
    }

    /**
     * Checks for a pending crash written in a previous session and uploads it if auto reporting
     * is enabled. Returns true when a pending crash file is no longer present afterwards.
     */
    suspend fun uploadPendingCrashIfNeeded(): Boolean = withContext(ioDispatcher) {
        val file = pendingCrashFile
        if (!file.exists()) return@withContext true
        if (!autoReportingEnabledProvider()) return@withContext false

        val payload = runCatching {
            json.decodeFromString<ErrorReportPayload>(file.readText(Charsets.UTF_8))
        }.getOrElse {
            // Drop corrupt unparseable crash artifacts so startup does not spin forever
            file.delete()
            return@withContext true
        }

        val statusCode = sendReportRaw(payload)
        if (statusCode == 200 || statusCode == 429) {
            file.delete()
            return@withContext true
        }
        false
    }

    /**
     * Asynchronously reports a critical handled failure (e.g. conversion failure), subject to
     * user opt-in and a local 10-minute cooldown.
     */
    fun reportHandledError(contextTag: String, throwable: Throwable?, detail: String? = null) {
        if (!autoReportingEnabledProvider()) return
        if (throwable != null && !isReportableError(throwable)) return
        val now = nowMillis()
        synchronized(handledErrorLock) {
            if (lastHandledErrorSentAtMs != Long.MIN_VALUE &&
                now - lastHandledErrorSentAtMs < HANDLED_ERROR_COOLDOWN_MS
            ) {
                return
            }
            lastHandledErrorSentAtMs = now
        }

        val cleanContext = sanitize(contextTag).take(120)
        val rawTrace = buildString {
            if (!detail.isNullOrBlank()) {
                appendLine(detail.trim())
            }
            if (throwable != null) {
                append(throwable.stackTraceToString())
            }
        }
        val details = buildDetailsBlock(
            rawStackTrace = rawTrace,
            diagnosticLines = snapshotDiagnostics()
        )
        if (details.isBlank() && cleanContext.isBlank()) return

        val payload = ErrorReportPayload(
            type = TYPE_CONVERSION_ERROR,
            appVersion = appVersion,
            deviceModel = deviceModel,
            androidVersion = androidVersion,
            userMessage = if (cleanContext.isNotBlank()) "Context: $cleanContext" else "",
            stackTrace = details
        )

        scope.launch {
            sendReportRaw(payload)
        }
    }

    /**
     * Sends a manual user-submitted issue report regardless of the auto-crash setting.
     */
    suspend fun submitUserIssue(
        userMessage: String,
        diagnosticContext: UserIssueDiagnosticContext? = null
    ): Result<Unit> = withContext(ioDispatcher) {
        val cleanedNote = sanitize(userMessage.trim()).take(1000)
        if (cleanedNote.isBlank()) {
            return@withContext Result.failure(
                ReportSendException(isRateLimited = false, message = "Empty issue note")
            )
        }

        val logs = snapshotDiagnostics().takeLast(USER_ISSUE_SNAPSHOT_LINES)
        val snapshotHeader = diagnosticContext?.let { buildDiagnosticSnapshotHeader(it) }.orEmpty()
        val details = buildDetailsBlock(
            rawStackTrace = snapshotHeader,
            diagnosticLines = logs
        )

        val payload = ErrorReportPayload(
            type = TYPE_USER_ISSUE,
            appVersion = appVersion,
            deviceModel = deviceModel,
            androidVersion = androidVersion,
            userMessage = cleanedNote,
            stackTrace = details
        )

        val code = sendReportRaw(payload)
        when (code) {
            in 200..299 -> Result.success(Unit)
            429 -> Result.failure(
                ReportSendException(isRateLimited = true, message = "Rate limited (429)")
            )
            else -> Result.failure(
                ReportSendException(
                    isRateLimited = false,
                    message = "Failed to send report (status=${code ?: -1})"
                )
            )
        }
    }

    private fun buildDiagnosticSnapshotHeader(ctx: UserIssueDiagnosticContext): String {
        val cleanCategory = ctx.category?.let { sanitize(it).trim() }.takeUnless { it.isNullOrEmpty() } ?: "Unspecified"
        val cleanScreen = sanitize(ctx.activeScreen).trim().ifEmpty { "Unknown" }
        val cleanMode = sanitize(ctx.connectionMode).trim().ifEmpty { "Default Proxy" }
        val waText = if (ctx.whatsappVariants.isEmpty()) {
            "None detected"
        } else {
            ctx.whatsappVariants.joinToString(", ") { sanitize(it) }
        }
        return buildString {
            appendLine("[Diagnostic Snapshot]")
            appendLine("Category: $cleanCategory")
            appendLine("Active Screen: $cleanScreen")
            appendLine("Saved Packs: ${ctx.savedPacksCount}")
            appendLine("Connection Mode: $cleanMode")
            append("WhatsApp Variants: $waText")
        }
    }

    private fun sendReportRaw(payload: ErrorReportPayload): Int? {
        val baseUrl = proxyBaseUrlProvider().trim().trimEnd('/')
        if (!ProxyApiClient.isValidProxyBaseUrl(baseUrl)) return null
        val endpoint = baseUrl.toHttpUrlOrNull()
            ?.newBuilder()
            ?.addPathSegments("api/report-error")
            ?.build()
            ?: return null

        val bodyJson = json.encodeToString(payload)
        val requestBuilder = Request.Builder()
            .url(endpoint)
            .post(bodyJson.toRequestBody(JSON_MEDIA_TYPE))
            .header("Accept", "application/json")
        if (clientKey.isNotBlank()) {
            requestBuilder.header("X-TG2WA-Key", clientKey)
        }

        return runCatching {
            okHttpClient.newCall(requestBuilder.build()).execute().use { response ->
                response.code
            }
        }.getOrNull()
    }

    private inner class TG2WAUncaughtHandler(
        private val previous: Thread.UncaughtExceptionHandler?
    ) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(thread: Thread, throwable: Throwable) {
            writePendingCrash(throwable)
            previous?.uncaughtException(thread, throwable)
        }
    }

    companion object {
        const val MAX_STACK_TRACE_CHARS = 2500
        const val MAX_DIAGNOSTIC_LINES = 30
        const val USER_ISSUE_SNAPSHOT_LINES = 20
        const val HANDLED_ERROR_COOLDOWN_MS = 10 * 60 * 1000L
        const val PENDING_CRASH_FILE_NAME = "pending_crash_report.json"

        private const val TYPE_CRASH = "CRASH"
        private const val TYPE_CONVERSION_ERROR = "CONVERSION_ERROR"
        private const val TYPE_USER_ISSUE = "USER_ISSUE"
        private const val TRUNCATION_SUFFIX = "\n...[truncated]"
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        private val defaultJson = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        private val diagnosticLock = Any()
        private val diagnosticBuffer = ArrayDeque<String>(MAX_DIAGNOSTIC_LINES)
        private val timeFormat = SimpleDateFormat("HH:mm:ss.SSS", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }

        private val BOT_URL_TOKEN_REGEX = Regex("bot\\d{5,}:[A-Za-z0-9_-]{16,}")
        private val RAW_BOT_TOKEN_REGEX = Regex("\\b\\d{6,12}:[A-Za-z0-9_-]{24,}\\b")
        private val AUTH_HEADER_REGEX = Regex("(?i)(x-tg2wa-key|authorization)\\s*[:=]\\s*\\S+")
        private val URI_PATH_REGEX = Regex("(?i)(content|file)://[^\\s)\\]\"']+")
        private val APP_DATA_PATH_REGEX = Regex("/data/(?:user/\\d+|data)/[^\\s)\\]\"']+")
        private val STORAGE_PATH_REGEX = Regex("/storage/emulated/\\d+/[^\\s)\\]\"']+")
        private val WINDOWS_PATH_REGEX = Regex("[A-Za-z]:\\\\[^\\s)\\]\"']+")

        fun isReportableError(throwable: Throwable): Boolean {
            val chain = generateSequence(throwable) { it.cause }.take(12).toList()
            for (item in chain) {
                if (item is CancellationException) return false
                if (item is UnknownHostException ||
                    item is SocketTimeoutException ||
                    item is ConnectException
                ) {
                    return false
                }
                if (item is InvalidStickerPackException) return false
                if (item is ProxyApiException) {
                    val code = item.errorCode
                    val isNonReportableProxyCode = code == "INVALID_PACK_NAME" ||
                        code == "STICKER_SET_NOT_FOUND" ||
                        code == "STICKERSET_INVALID" ||
                        code == "RATE_LIMITED" ||
                        code == "TELEGRAM_AUTH_FAILED" ||
                        code == "UNAUTHORIZED" ||
                        code.startsWith("HTTP_4")
                    if (isNonReportableProxyCode) return false
                }
                if (item is IllegalStateException || item is IllegalArgumentException) {
                    val msg = item.message?.lowercase().orEmpty()
                    val isExpectedValidation = msg.contains("at least 3 valid") ||
                        msg.contains("fewer than 3 valid") ||
                        msg.contains("no convertible") ||
                        msg.contains("invalid telegram") ||
                        msg.contains("pack not found") ||
                        msg.contains("private") ||
                        msg.contains("whatsapp is not installed") ||
                        msg.contains("cancelled")
                    if (isExpectedValidation) return false
                }
            }
            return true
        }

        fun recordDiagnostic(event: String) {
            val cleaned = sanitize(event).replace('\n', ' ').replace('\r', ' ').trim()
            if (cleaned.isEmpty()) return
            val stampedLine = synchronized(diagnosticLock) {
                val ts = timeFormat.format(Date())
                val line = "[$ts] ${cleaned.take(200)}"
                while (diagnosticBuffer.size >= MAX_DIAGNOSTIC_LINES) {
                    diagnosticBuffer.removeFirst()
                }
                diagnosticBuffer.addLast(line)
                line
            }
            @Suppress("UNUSED_VARIABLE")
            val ignored = stampedLine
        }

        fun snapshotDiagnostics(): List<String> = synchronized(diagnosticLock) {
            diagnosticBuffer.toList()
        }

        fun clearDiagnostics() {
            synchronized(diagnosticLock) {
                diagnosticBuffer.clear()
            }
        }

        fun sanitize(text: String): String {
            if (text.isEmpty()) return ""
            return text
                .replace(BOT_URL_TOKEN_REGEX, "bot<REDACTED>")
                .replace(RAW_BOT_TOKEN_REGEX, "<REDACTED_TOKEN>")
                .replace(AUTH_HEADER_REGEX, "$1=<REDACTED>")
                .replace(URI_PATH_REGEX, "$1://<REDACTED>")
                .replace(APP_DATA_PATH_REGEX, "<app-path>")
                .replace(STORAGE_PATH_REGEX, "<storage-path>")
                .replace(WINDOWS_PATH_REGEX, "<win-path>")
        }

        internal fun buildDetailsBlock(
            rawStackTrace: String,
            diagnosticLines: List<String>,
            maxChars: Int = MAX_STACK_TRACE_CHARS
        ): String {
            val cleanStack = sanitize(rawStackTrace.trim())
            val cleanLogs = diagnosticLines
                .map { sanitize(it).trim() }
                .filter { it.isNotEmpty() }

            if (cleanStack.isEmpty() && cleanLogs.isEmpty()) return ""

            if (cleanLogs.isEmpty()) {
                return truncateToLimit(cleanStack, maxChars)
            }

            val logBudget = if (cleanStack.isEmpty()) {
                maxChars
            } else {
                minOf(800, maxChars / 3)
            }
            val logsSection = formatLogsWithinBudget(cleanLogs, logBudget)

            if (cleanStack.isEmpty()) {
                return logsSection
            }

            val separator = "\n\n"
            val stackBudget = (maxChars - logsSection.length - separator.length).coerceAtLeast(200)
            val truncatedStack = truncateToLimit(cleanStack, stackBudget)
            val combined = truncatedStack + separator + logsSection
            return truncateToLimit(combined, maxChars)
        }

        private fun formatLogsWithinBudget(lines: List<String>, maxChars: Int): String {
            val header = "[Recent Logs]\n"
            if (maxChars <= header.length + 10) return ""
            val bodyBudget = maxChars - header.length
            val selected = ArrayList<String>()
            var used = 0
            for (i in lines.indices.reversed()) {
                val line = lines[i]
                val extra = if (selected.isEmpty()) line.length else line.length + 1
                if (used + extra > bodyBudget) break
                selected.add(line)
                used += extra
            }
            if (selected.isEmpty()) {
                return header + lines.last().take(bodyBudget)
            }
            selected.reverse()
            return header + selected.joinToString("\n")
        }

        private fun truncateToLimit(text: String, maxChars: Int): String {
            if (text.length <= maxChars) return text
            if (maxChars <= TRUNCATION_SUFFIX.length) return text.take(maxChars)
            return text.take(maxChars - TRUNCATION_SUFFIX.length) + TRUNCATION_SUFFIX
        }

        private fun defaultDeviceModel(): String {
            val manufacturer = Build.MANUFACTURER?.trim().orEmpty()
            val model = Build.MODEL?.trim().orEmpty()
            return when {
                manufacturer.isEmpty() && model.isEmpty() -> "Android Device"
                model.startsWith(manufacturer, ignoreCase = true) -> model
                manufacturer.isEmpty() -> model
                else -> "$manufacturer $model"
            }
        }

        private fun defaultAndroidVersion(): String {
            val release = Build.VERSION.RELEASE?.trim().takeUnless { it.isNullOrEmpty() } ?: "unknown"
            return "$release (SDK ${Build.VERSION.SDK_INT})"
        }
    }
}
