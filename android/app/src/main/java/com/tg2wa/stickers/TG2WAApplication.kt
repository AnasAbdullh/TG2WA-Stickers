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
import com.tg2wa.stickers.data.repository.StickerPackRepository
import com.tg2wa.stickers.domain.converter.ConversionEngine
import com.tg2wa.stickers.domain.converter.FFmpegKitRunner
import com.tg2wa.stickers.domain.converter.StaticWebpConverter
import com.tg2wa.stickers.domain.converter.TgsVectorConverter
import com.tg2wa.stickers.domain.converter.TrayIconGenerator
import com.tg2wa.stickers.domain.converter.WebmVideoConverter
import com.tg2wa.stickers.reporting.CrashReportManager
import com.tg2wa.stickers.ui.theme.ThemeMode
import com.tg2wa.stickers.update.SharedPreferencesUpdatePreferences
import com.tg2wa.stickers.update.UpdateChecker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.io.File

class ProxySettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("tg2wa_settings", Context.MODE_PRIVATE)

    fun getProxyBaseUrl(): String =
        prefs.getString(KEY_PROXY_URL, null)?.trim()?.takeIf { it.isNotEmpty() }
            ?: BuildConfig.PROXY_BASE_URL

    fun setProxyBaseUrl(url: String) {
        val cleaned = url.trim().trimEnd('/')
        if (cleaned.isEmpty()) {
            prefs.edit().remove(KEY_PROXY_URL).apply()
        } else {
            prefs.edit().putString(KEY_PROXY_URL, cleaned).apply()
        }
    }

    fun resetProxyBaseUrl(): String {
        prefs.edit().putString(KEY_PROXY_URL, DEFAULT_PROXY_URL).apply()
        return DEFAULT_PROXY_URL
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
        prefs.getBoolean(KEY_AUTO_CRASH_REPORTING, true)

    fun setAutoCrashReportingEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_CRASH_REPORTING, enabled).apply()
    }

    fun getThemeMode(): ThemeMode =
        ThemeMode.fromStorage(prefs.getString(KEY_THEME_MODE, null))

    fun setThemeMode(mode: ThemeMode) {
        prefs.edit().putString(KEY_THEME_MODE, mode.storageValue).apply()
    }

    companion object {
        private const val KEY_PROXY_URL = "proxy_base_url"
        private const val KEY_CUSTOM_BOT_TOKEN = "custom_bot_token"
        private const val KEY_AUTO_CRASH_REPORTING = "auto_crash_reporting_enabled"
        private const val KEY_THEME_MODE = "theme_mode"
        const val DEFAULT_PROXY_URL = "https://tg2wa-proxy.onrender.com"
    }
}

class AppContainer(context: Context) {
    private val appContext = context.applicationContext
    val database: AppDatabase = AppDatabase.getInstance(appContext)
    val backupManager: BackupManager = BackupManager(appContext, database.stickerPackDao())
    val proxySettings: ProxySettingsStore = ProxySettingsStore(appContext)
    val httpClient: OkHttpClient = ProxyApiClient.defaultOkHttpClient()
    val crashReportManager: CrashReportManager = CrashReportManager(
        filesDir = appContext.filesDir,
        okHttpClient = httpClient,
        proxyBaseUrlProvider = { proxySettings.getProxyBaseUrl() },
        autoReportingEnabledProvider = { proxySettings.isAutoCrashReportingEnabled() }
    )
    val apiClient: ProxyApiClient = ProxyApiClient(okHttpClient = httpClient)
    val updateChecker: UpdateChecker = UpdateChecker(
        okHttpClient = httpClient,
        baseUrlProvider = { proxySettings.getProxyBaseUrl() },
        updatePreferences = SharedPreferencesUpdatePreferences(appContext)
    )

    private val ffmpegRunner = FFmpegKitRunner()
    private val permanentStickersDir: File = File(appContext.filesDir, "stickers").apply { mkdirs() }
    private val tempFramesDir: File = File(appContext.cacheDir, "converter_tmp").apply { mkdirs() }

    val conversionEngine: ConversionEngine = ConversionEngine(
        staticWebpConverter = StaticWebpConverter(ffmpegRunner, tempFramesDir),
        webmVideoConverter = WebmVideoConverter(ffmpegRunner, tempFramesDir),
        tgsVectorConverter = TgsVectorConverter(tempFramesDir, ffmpegRunner),
        trayIconGenerator = TrayIconGenerator(tempFramesDir, ffmpegRunner),
        permanentStickersRoot = permanentStickersDir
    )

    val repository: StickerPackRepository = StickerPackRepository(
        context = appContext,
        dao = database.stickerPackDao(),
        apiClient = apiClient,
        conversionEngine = conversionEngine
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
        container.crashReportManager.installUncaughtExceptionHandler()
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
