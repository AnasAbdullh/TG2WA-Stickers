package com.tg2wa.stickers

import android.app.Application
import android.content.Context
import android.os.Build
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.gif.AnimatedImageDecoder
import coil3.gif.GifDecoder
import com.tg2wa.stickers.data.local.AppDatabase
import com.tg2wa.stickers.data.remote.ProxyApiClient
import com.tg2wa.stickers.data.repository.StickerPackRepository
import com.tg2wa.stickers.domain.converter.ConversionEngine
import com.tg2wa.stickers.domain.converter.FFmpegKitRunner
import com.tg2wa.stickers.domain.converter.StaticWebpConverter
import com.tg2wa.stickers.domain.converter.TgsVectorConverter
import com.tg2wa.stickers.domain.converter.TrayIconGenerator
import com.tg2wa.stickers.domain.converter.WebmVideoConverter
import com.tg2wa.stickers.update.SharedPreferencesUpdatePreferences
import com.tg2wa.stickers.update.UpdateChecker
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

    companion object {
        private const val KEY_PROXY_URL = "proxy_base_url"
    }
}

class AppContainer(context: Context) {
    private val appContext = context.applicationContext
    val database: AppDatabase = AppDatabase.getInstance(appContext)
    val proxySettings: ProxySettingsStore = ProxySettingsStore(appContext)
    private val httpClient: OkHttpClient = ProxyApiClient.defaultOkHttpClient()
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

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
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
