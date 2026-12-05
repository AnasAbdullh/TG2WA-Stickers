package com.tg2wa.stickers.update

import android.content.Context
import com.tg2wa.stickers.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

@Serializable
data class LatestReleaseInfo(
    val version: String = "",
    val tagName: String = "",
    val title: String = "",
    val changelog: String = "",
    val apkUrl: String = "",
    val releaseUrl: String = ""
) {
    val resolvedVersion: String
        get() = SemVerComparator.normalize(tagName.ifBlank { version })

    val resolvedTagName: String
        get() = tagName.ifBlank { if (resolvedVersion.isNotBlank()) "v$resolvedVersion" else "" }

    val downloadTargetUrl: String
        get() = apkUrl.ifBlank { releaseUrl }
}

interface UpdatePreferences {
    fun getIgnoredVersion(): String?
    fun setIgnoredVersion(version: String)
}

class SharedPreferencesUpdatePreferences(context: Context) : UpdatePreferences {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun getIgnoredVersion(): String? =
        prefs.getString(KEY_IGNORED_UPDATE_VERSION, null)
            ?.let(SemVerComparator::normalize)
            ?.takeIf { it.isNotEmpty() }

    override fun setIgnoredVersion(version: String) {
        val normalized = SemVerComparator.normalize(version)
        if (normalized.isEmpty()) return
        prefs.edit().putString(KEY_IGNORED_UPDATE_VERSION, normalized).apply()
    }

    companion object {
        const val PREFS_NAME = "tg2wa_updates"
        const val KEY_IGNORED_UPDATE_VERSION = "ignored_update_version"
    }
}

sealed interface UpdateCheckOutcome {
    data class UpdateAvailable(
        val release: LatestReleaseInfo,
        val normalizedVersion: String
    ) : UpdateCheckOutcome

    data object UpToDate : UpdateCheckOutcome
    data object Ignored : UpdateCheckOutcome
    data object Failed : UpdateCheckOutcome
}

class UpdateChecker(
    private val okHttpClient: OkHttpClient,
    private val baseUrlProvider: () -> String,
    private val updatePreferences: UpdatePreferences,
    private val localVersionName: String = BuildConfig.VERSION_NAME,
    private val clientKey: String = BuildConfig.PROXY_CLIENT_KEY,
    private val json: Json = Json { ignoreUnknownKeys = true }
) {

    suspend fun checkForUpdates(
        ignoreIgnoredPreference: Boolean = false
    ): UpdateCheckOutcome = withContext(Dispatchers.IO) {
        try {
            val base = baseUrlProvider().trim().trimEnd('/').toHttpUrlOrNull()
                ?: return@withContext UpdateCheckOutcome.Failed

            val requestUrl = base.newBuilder()
                .addPathSegments("api/latest-release")
                .build()

            val request = Request.Builder()
                .url(requestUrl)
                .apply {
                    if (clientKey.isNotBlank()) {
                        header("X-TG2WA-Key", clientKey)
                    }
                }
                .get()
                .build()

            okHttpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext UpdateCheckOutcome.Failed
                }
                val body = response.body?.string().orEmpty()
                if (body.isBlank()) {
                    return@withContext UpdateCheckOutcome.Failed
                }
                val release = json.decodeFromString<LatestReleaseInfo>(body)
                val remoteVersion = release.resolvedVersion
                if (SemVerComparator.parseOrNull(remoteVersion) == null) {
                    return@withContext UpdateCheckOutcome.Failed
                }
                if (!SemVerComparator.isNewerVersion(remoteVersion, localVersionName)) {
                    return@withContext UpdateCheckOutcome.UpToDate
                }
                if (!ignoreIgnoredPreference &&
                    !SemVerComparator.shouldAutoNotify(
                        remoteVersion = remoteVersion,
                        localVersion = localVersionName,
                        ignoredVersion = updatePreferences.getIgnoredVersion()
                    )
                ) {
                    return@withContext UpdateCheckOutcome.Ignored
                }
                UpdateCheckOutcome.UpdateAvailable(
                    release = release,
                    normalizedVersion = remoteVersion
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            UpdateCheckOutcome.Failed
        }
    }

    fun ignoreVersion(version: String) {
        updatePreferences.setIgnoredVersion(version)
    }
}
