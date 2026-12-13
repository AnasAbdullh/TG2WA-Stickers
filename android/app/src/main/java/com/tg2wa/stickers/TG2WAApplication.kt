package com.tg2wa.stickers

import android.app.Application
import android.content.Context
import android.os.Build
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.gif.AnimatedImageDecoder
import coil3.gif.GifDecoder
import com.tg2wa.stickers.data.backup.BackupManager
import com.tg2wa.stickers.data.local.AppDatabase
import com.tg2wa.stickers.data.remote.ProxyApiClient
import com.tg2wa.stickers.data.remote.SmartProxyRouter
import com.tg2wa.stickers.data.repository.StickerPackRepository
import com.tg2wa.stickers.domain.converter.ConversionEngine
import com.tg2wa.stickers.domain.converter.FFmpegKitRunner
import com.tg2wa.stickers.domain.converter.StaticWebpConverter
import com.tg2wa.stickers.domain.converter.TgsVectorConverter
import com.tg2wa.stickers.domain.converter.TrayIconGenerator
import com.tg2wa.stickers.domain.converter.WebmVideoConverter
import com.tg2wa.stickers.domain.export.StickerMediaExporter
import com.tg2wa.stickers.domain.metadata.StickerResignProcessor
import com.tg2wa.stickers.reporting.CrashReportManager
import com.tg2wa.stickers.ui.theme.ThemeMode
import com.tg2wa.stickers.update.RemoteNoticeFetcher
import com.tg2wa.stickers.update.SharedPreferencesUpdatePreferences
import com.tg2wa.stickers.update.UpdateChecker
import com.tg2wa.stickers.worker.UpdateNotificationWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.io.File

@Serializable
data class SavedTelegramPackRecord(
    val name: String,
    val title: String,
    val url: String,
    val stickerCount: Int,
    val savedAt: Long,
    val isEmojiPack: Boolean = false
)

class ProxySettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("tg2wa_settings", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    private val _defaultPublisherFlow = MutableStateFlow(getDefaultPublisherName())
    val defaultPublisherFlow: StateFlow<String> = _defaultPublisherFlow.asStateFlow()

    private val _whatsappVaultTreeUriFlow = MutableStateFlow(getWhatsappVaultTreeUri())
    val whatsappVaultTreeUriFlow: StateFlow<String> = _whatsappVaultTreeUriFlow.asStateFlow()

    private val _savedTelegramPacksFlow = MutableStateFlow(parseSavedTelegramPacks(getSavedTelegramPacksJson()))
    val savedTelegramPacksFlow: StateFlow<List<SavedTelegramPackRecord>> = _savedTelegramPacksFlow.asStateFlow()

    private val _developerNoticesEnabledFlow = MutableStateFlow(isDeveloperNoticesEnabled())
    val developerNoticesEnabledFlow: StateFlow<Boolean> = _developerNoticesEnabledFlow.asStateFlow()

    private val _privacyOnboardingCompletedFlow = MutableStateFlow(isPrivacyOnboardingCompleted())
    val privacyOnboardingCompletedFlow: StateFlow<Boolean> = _privacyOnboardingCompletedFlow.asStateFlow()

    fun getCustomProxyBaseUrl(): String? {
        val raw = prefs.getString(KEY_PROXY_URL, null)?.trim()?.trimEnd('/').orEmpty()
        if (raw.isEmpty() ||
            raw.equals(BuildConfig.TG2WA_PROXY_BASE_URL.trimEnd('/'), ignoreCase = true) ||
            raw.equals(BuildConfig.PROXY_BASE_URL.trimEnd('/'), ignoreCase = true)
        ) {
            return null
        }
        return raw
    }

    fun getProxyBaseUrl(): String =
        getCustomProxyBaseUrl() ?: BuildConfig.TG2WA_PROXY_BASE_URL

    fun setProxyBaseUrl(url: String) {
        val cleaned = url.trim().trimEnd('/')
        if (cleaned.isEmpty() ||
            cleaned.equals(BuildConfig.TG2WA_PROXY_BASE_URL.trimEnd('/'), ignoreCase = true) ||
            cleaned.equals(BuildConfig.PROXY_BASE_URL.trimEnd('/'), ignoreCase = true)
        ) {
            prefs.edit().remove(KEY_PROXY_URL).apply()
        } else {
            prefs.edit().putString(KEY_PROXY_URL, cleaned).apply()
        }
    }

    fun resetProxyBaseUrl(): String {
        prefs.edit().remove(KEY_PROXY_URL).apply()
        return BuildConfig.TG2WA_PROXY_BASE_URL
    }

    fun getCustomBotToken(): String =
        prefs.getString(KEY_CUSTOM_BOT_TOKEN, null)?.trim().orEmpty()

    fun setCustomBotToken(token: String) {
        val cleaned = token.trim()
        if (cleaned.isEmpty()) {
            prefs.edit().remove(KEY_CUSTOM_BOT_TOKEN).apply()
        } else {
            prefs.edit().putString(KEY_CUSTOM_BOT_TOKEN, cleaned).apply()
        }
    }

    fun isAutoCrashReportingEnabled(): Boolean =
        prefs.getBoolean(KEY_AUTO_CRASH_REPORTING, false)

    fun setAutoCrashReportingEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_CRASH_REPORTING, enabled).apply()
    }

    fun isDeveloperNoticesEnabled(): Boolean =
        prefs.getBoolean(KEY_DEVELOPER_NOTICES_ENABLED, true)

    fun setDeveloperNoticesEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_DEVELOPER_NOTICES_ENABLED, enabled).apply()
        _developerNoticesEnabledFlow.value = enabled
    }

    fun isPrivacyOnboardingCompleted(): Boolean =
        prefs.getBoolean(KEY_PRIVACY_ONBOARDING_COMPLETED, false)

    fun setPrivacyOnboardingCompleted(completed: Boolean) {
        prefs.edit().putBoolean(KEY_PRIVACY_ONBOARDING_COMPLETED, completed).apply()
        _privacyOnboardingCompletedFlow.value = completed
    }

    fun getThemeMode(): ThemeMode =
        ThemeMode.fromStorage(prefs.getString(KEY_THEME_MODE, null))

    fun setThemeMode(mode: ThemeMode) {
        prefs.edit().putString(KEY_THEME_MODE, mode.storageValue).apply()
    }

    fun getDefaultPublisherName(): String =
        prefs.getString(KEY_DEFAULT_PUBLISHER_NAME, null)?.trim().orEmpty()

    fun getEffectiveDefaultPublisher(): String =
        getDefaultPublisherName().ifBlank { DEFAULT_FALLBACK_PUBLISHER }

    fun setDefaultPublisherName(name: String) {
        val cleaned = name.trim().take(128)
        if (cleaned.isEmpty()) {
            prefs.edit().remove(KEY_DEFAULT_PUBLISHER_NAME).apply()
        } else {
            prefs.edit().putString(KEY_DEFAULT_PUBLISHER_NAME, cleaned).apply()
        }
        _defaultPublisherFlow.value = cleaned
    }

    fun getWhatsappVaultTreeUri(): String =
        prefs.getString(KEY_WHATSAPP_VAULT_TREE_URI, null)?.trim().orEmpty()

    fun setWhatsappVaultTreeUri(uriString: String) {
        val cleaned = uriString.trim()
        if (cleaned.isEmpty()) {
            prefs.edit().remove(KEY_WHATSAPP_VAULT_TREE_URI).apply()
        } else {
            prefs.edit().putString(KEY_WHATSAPP_VAULT_TREE_URI, cleaned).apply()
        }
        _whatsappVaultTreeUriFlow.value = cleaned
    }

    fun getSavedTelegramPacksJson(): String =
        prefs.getString(KEY_SAVED_TELEGRAM_PACKS_JSON, null)?.takeIf { it.isNotBlank() } ?: "[]"

    fun setSavedTelegramPacksJson(rawJson: String) {
        val parsed = parseSavedTelegramPacks(rawJson)
        val encoded = runCatching { json.encodeToString(parsed) }.getOrDefault("[]")
        prefs.edit().putString(KEY_SAVED_TELEGRAM_PACKS_JSON, encoded).apply()
        _savedTelegramPacksFlow.value = parsed
    }

    fun getSavedTelegramPacks(): List<SavedTelegramPackRecord> =
        parseSavedTelegramPacks(getSavedTelegramPacksJson())

    fun recordSavedTelegramPack(record: SavedTelegramPackRecord) {
        val cleanName = record.name.trim()
        if (cleanName.isEmpty()) return
        val existing = getSavedTelegramPacks().filterNot { it.name.equals(cleanName, ignoreCase = true) }
        val updated = (listOf(record.copy(name = cleanName)) + existing)
            .sortedByDescending { it.savedAt }
            .take(MAX_SAVED_TELEGRAM_PACKS)
        val encoded = runCatching { json.encodeToString(updated) }.getOrDefault("[]")
        prefs.edit().putString(KEY_SAVED_TELEGRAM_PACKS_JSON, encoded).apply()
        _savedTelegramPacksFlow.value = updated
    }

    fun removeSavedTelegramPack(name: String) {
        val updated = getSavedTelegramPacks().filterNot { it.name.equals(name.trim(), ignoreCase = true) }
        val encoded = runCatching { json.encodeToString(updated) }.getOrDefault("[]")
        prefs.edit().putString(KEY_SAVED_TELEGRAM_PACKS_JSON, encoded).apply()
        _savedTelegramPacksFlow.value = updated
    }

    fun clearSavedTelegramPacks() {
        prefs.edit().putString(KEY_SAVED_TELEGRAM_PACKS_JSON, "[]").apply()
        _savedTelegramPacksFlow.value = emptyList()
    }

    private fun parseSavedTelegramPacks(rawJson: String): List<SavedTelegramPackRecord> =
        runCatching {
            json.decodeFromString<List<SavedTelegramPackRecord>>(rawJson)
                .filter { it.name.isNotBlank() }
                .sortedByDescending { it.savedAt }
        }.getOrDefault(emptyList())

    companion object {
        private const val KEY_PROXY_URL = "proxy_base_url"
        private const val KEY_CUSTOM_BOT_TOKEN = "custom_bot_token"
        private const val KEY_AUTO_CRASH_REPORTING = "auto_crash_reporting_enabled"
        private const val KEY_DEVELOPER_NOTICES_ENABLED = "developer_notices_enabled"
        private const val KEY_PRIVACY_ONBOARDING_COMPLETED = "privacy_onboarding_completed"
        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_DEFAULT_PUBLISHER_NAME = "default_publisher_name"
        private const val KEY_WHATSAPP_VAULT_TREE_URI = "whatsapp_vault_tree_uri"
        private const val KEY_SAVED_TELEGRAM_PACKS_JSON = "saved_telegram_packs_json"
        private const val MAX_SAVED_TELEGRAM_PACKS = 50
        const val DEFAULT_PROXY_URL = "https://tg2wa-proxy.onrender.com"
        const val DEFAULT_FALLBACK_PUBLISHER = "TG2WA Stickers"
    }
}

class AppContainer(context: Context) {
    private val appContext = context.applicationContext
    val database: AppDatabase = AppDatabase.getInstance(appContext)
    val backupManager: BackupManager = BackupManager(appContext, database.stickerPackDao())
    val proxySettings: ProxySettingsStore = ProxySettingsStore(appContext)
    val proxyRouter: SmartProxyRouter = SmartProxyRouter()
    val httpClient: OkHttpClient = ProxyApiClient.defaultOkHttpClient()
    val crashReportManager: CrashReportManager = CrashReportManager(
        filesDir = appContext.filesDir,
        okHttpClient = httpClient,
        proxyBaseUrlProvider = { proxySettings.getCustomProxyBaseUrl() ?: proxyRouter.currentPreferredBaseUrl() },
        autoReportingEnabledProvider = { proxySettings.isAutoCrashReportingEnabled() }
    )
    val apiClient: ProxyApiClient = ProxyApiClient(
        okHttpClient = httpClient,
        router = proxyRouter,
        customProxyUrlProvider = { proxySettings.getCustomProxyBaseUrl() }
    )
    private val updatePreferences = SharedPreferencesUpdatePreferences(appContext)
    val updateChecker: UpdateChecker = UpdateChecker(
        okHttpClient = httpClient,
        updatePreferences = updatePreferences
    )
val remoteNoticeFetcher: RemoteNoticeFetcher = RemoteNoticeFetcher(
        okHttpClient = httpClient,
        updatePreferences = updatePreferences,
        noticeUrl = if (BuildConfig.DEBUG) {
            "https://raw.githubusercontent.com/AnasAbdullh/TG2WA-Stickers/main/notice-dev.json"
        } else {
            RemoteNoticeFetcher.DEFAULT_NOTICE_URL
        }
    )

    private val ffmpegRunner = FFmpegKitRunner()
    private val workerFfmpegRunner = FFmpegKitRunner(
        onSessionStarted = com.tg2wa.stickers.domain.converter.ConversionSemaphore::onSessionStarted,
        onSessionFinished = com.tg2wa.stickers.domain.converter.ConversionSemaphore::onSessionFinished
    )
    private val permanentStickersDir: File = File(appContext.filesDir, "stickers").apply { mkdirs() }
    private val tempFramesDir: File = File(appContext.cacheDir, "converter_tmp").apply { mkdirs() }
    private val staticWebpConverter = StaticWebpConverter(workerFfmpegRunner, tempFramesDir)
    private val webmVideoConverter = WebmVideoConverter(workerFfmpegRunner, tempFramesDir)
    private val tgsVectorConverter = TgsVectorConverter(tempFramesDir, workerFfmpegRunner)
    private val trayIconGenerator = TrayIconGenerator(tempFramesDir, workerFfmpegRunner)

    val resignProcessor: StickerResignProcessor = StickerResignProcessor(
        staticWebpConverter = StaticWebpConverter(ffmpegRunner, tempFramesDir),
        webmVideoConverter = WebmVideoConverter(ffmpegRunner, tempFramesDir),
        ffmpegRunner = ffmpegRunner,
        tempRootDir = tempFramesDir
    )

    val mediaExporter: StickerMediaExporter = StickerMediaExporter(
        context = appContext,
        ffmpegRunner = ffmpegRunner
    )

    private val isLowRamDevice: Boolean = ConversionEngine.isLowMemoryDevice(appContext)

    val conversionEngine: ConversionEngine = ConversionEngine(
        staticWebpConverter = staticWebpConverter,
        webmVideoConverter = webmVideoConverter,
        tgsVectorConverter = tgsVectorConverter,
        trayIconGenerator = trayIconGenerator,
        permanentStickersRoot = permanentStickersDir,
        conversionConcurrency = ConversionEngine.defaultConversionConcurrency(isLowRamDevice),
        staticConcurrency = ConversionEngine.defaultStaticConcurrency(isLowRamDevice),
        animatedConcurrency = ConversionEngine.defaultAnimatedConcurrency(isLowRamDevice),
        resignProcessor = resignProcessor
    )

    val repository: StickerPackRepository = StickerPackRepository(
        context = appContext,
        dao = database.stickerPackDao(),
        apiClient = apiClient,
        conversionEngine = conversionEngine,
        resignProcessor = resignProcessor,
        staticWebpConverter = staticWebpConverter,
        webmVideoConverter = webmVideoConverter,
        tgsVectorConverter = tgsVectorConverter
    )
}

class TG2WAApplication : Application(), SingletonImageLoader.Factory {

    lateinit var container: AppContainer
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        CrashReportManager.recordDiagnostic("App started v${BuildConfig.VERSION_NAME}")
        container = AppContainer(this)
        ProxyApiClient.registerNetworkChangeCallback(this, container.proxyRouter)
        container.crashReportManager.installUncaughtExceptionHandler()
        UpdateNotificationWorker.schedulePeriodic(this)
        if (container.proxySettings.isAutoCrashReportingEnabled() &&
            container.crashReportManager.pendingCrashFile.exists()
        ) {
            appScope.launch {
                container.crashReportManager.uploadPendingCrashIfNeeded()
            }
        }
    }

    override fun newImageLoader(context: PlatformContext): ImageLoader {
        return ImageLoader.Builder(context)
            .components {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    add(AnimatedImageDecoder.Factory())
                } else {
                    add(GifDecoder.Factory())
                }
            }
            .build()
    }
}
