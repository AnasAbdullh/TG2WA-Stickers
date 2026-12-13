package com.tg2wa.stickers.update

import android.content.Context
import android.os.Build
import com.tg2wa.stickers.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Locale
import java.util.concurrent.TimeUnit

enum class DeviceApkAbi(val label: String) {
    ARM64_V8A("64-bit (arm64-v8a)"),
    ARMEABI_V7A("32-bit (armeabi-v7a)")
}

@Serializable
data class GitHubAssetDto(
    val name: String = "",
    @SerialName("browser_download_url") val browserDownloadUrl: String = ""
)

@Serializable
data class GitHubReleaseDto(
    @SerialName("tag_name") val tagName: String = "",
    val name: String = "",
    val body: String = "",
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    @SerialName("html_url") val htmlUrl: String = "",
    val assets: List<GitHubAssetDto> = emptyList()
)

@Serializable
data class LatestReleaseInfo(
    val version: String = "",
    val tagName: String = "",
    val title: String = "",
    val changelog: String = "",
    val apkUrl: String = "",
    val releaseUrl: String = "",
    val abiLabel: String = ""
) {
    val resolvedVersion: String
        get() = SemVerComparator.normalize(tagName.ifBlank { version })

    val resolvedTagName: String
        get() = tagName.ifBlank { if (resolvedVersion.isNotBlank()) "v$resolvedVersion" else "" }

    val downloadTargetUrl: String
        get() = apkUrl.ifBlank { releaseUrl }
}

@Serializable
data class RemoteNotice(
    val id: String = "",
    val active: Boolean = false,
    val type: String = "info",
    val notify: Boolean = false,
    @SerialName("title_en") val titleEn: String = "",
    @SerialName("title_ar") val titleAr: String = "",
    @SerialName("body_en") val bodyEn: String = "",
    @SerialName("body_ar") val bodyAr: String = "",
    @SerialName("action_url") val actionUrl: String = ""
) {
    fun localizedTitle(languageCode: String = Locale.getDefault().language): String {
        val isArabic = languageCode.lowercase(Locale.ROOT).startsWith("ar")
        return if (isArabic) {
            titleAr.trim().ifBlank { titleEn.trim() }
        } else {
            titleEn.trim().ifBlank { titleAr.trim() }
        }
    }

    fun localizedBody(languageCode: String = Locale.getDefault().language): String {
        val isArabic = languageCode.lowercase(Locale.ROOT).startsWith("ar")
        return if (isArabic) {
            bodyAr.trim().ifBlank { bodyEn.trim() }
        } else {
            bodyEn.trim().ifBlank { bodyAr.trim() }
        }
    }

    val safeActionUrl: String
        get() = actionUrl.trim().takeIf { isAllowedNoticeActionUrl(it) }.orEmpty()

    companion object {
        private val TRUSTED_ACTION_HOSTS = setOf(
            "github.com",
            "raw.githubusercontent.com",
            "t.me",
            "telegram.me"
        )

        fun isAllowedNoticeActionUrl(url: String): Boolean {
            val parsed = url.trim().toHttpUrlOrNull() ?: return false
            if (!parsed.scheme.equals("https", ignoreCase = true)) return false
            if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return false
            val host = parsed.host.lowercase(Locale.ROOT)
            return host in TRUSTED_ACTION_HOSTS ||
                host.endsWith(".github.com")
        }
    }
}

interface UpdatePreferences {
    fun getIgnoredVersion(): String?
    fun setIgnoredVersion(version: String)
    fun getDismissedBannerTag(): String? = null
    fun setDismissedBannerTag(tagName: String) {}
    fun getDismissedNoticeId(): String? = null
    fun setDismissedNoticeId(noticeId: String) {}
    fun getNotifiedUpdateTag(): String? = null
    fun setNotifiedUpdateTag(tagName: String) {}
    fun getNotifiedNoticeId(): String? = null
    fun setNotifiedNoticeId(noticeId: String) {}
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

    override fun getDismissedBannerTag(): String? =
        prefs.getString(KEY_DISMISSED_BANNER_TAG, null)?.trim()?.takeIf { it.isNotEmpty() }

    override fun setDismissedBannerTag(tagName: String) {
        val cleaned = tagName.trim()
        if (cleaned.isEmpty()) return
        prefs.edit().putString(KEY_DISMISSED_BANNER_TAG, cleaned).apply()
    }

    override fun getDismissedNoticeId(): String? =
        prefs.getString(KEY_DISMISSED_NOTICE_ID, null)?.trim()?.takeIf { it.isNotEmpty() }

    override fun setDismissedNoticeId(noticeId: String) {
        val cleaned = noticeId.trim()
        if (cleaned.isEmpty()) return
        prefs.edit().putString(KEY_DISMISSED_NOTICE_ID, cleaned).apply()
    }

    override fun getNotifiedUpdateTag(): String? =
        prefs.getString(KEY_NOTIFIED_UPDATE_TAG, null)?.trim()?.takeIf { it.isNotEmpty() }

    override fun setNotifiedUpdateTag(tagName: String) {
        val cleaned = tagName.trim()
        if (cleaned.isEmpty()) return
        prefs.edit().putString(KEY_NOTIFIED_UPDATE_TAG, cleaned).apply()
    }

    override fun getNotifiedNoticeId(): String? =
        prefs.getString(KEY_NOTIFIED_NOTICE_ID, null)?.trim()?.takeIf { it.isNotEmpty() }

    override fun setNotifiedNoticeId(noticeId: String) {
        val cleaned = noticeId.trim()
        if (cleaned.isEmpty()) return
        prefs.edit().putString(KEY_NOTIFIED_NOTICE_ID, cleaned).apply()
    }

    companion object {
        const val PREFS_NAME = "tg2wa_updates"
        const val KEY_IGNORED_UPDATE_VERSION = "ignored_update_version"
        const val KEY_DISMISSED_BANNER_TAG = "dismissed_banner_tag"
        const val KEY_DISMISSED_NOTICE_ID = "dismissed_notice_id"
        const val KEY_NOTIFIED_UPDATE_TAG = "notified_update_tag"
        const val KEY_NOTIFIED_NOTICE_ID = "notified_notice_id"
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

object ReleaseNotesFormatter {
    private val arabicCharRegex = Regex("[\\u0600-\\u06FF]")
    private val horizontalRuleRegex = Regex("(?m)^\\s*[-*_]{3,}\\s*$")
    private val arabicSectionHeaderRegex = Regex(
        "(?im)^\\s*(?:#{1,6}\\s*)?(?:النسخة العربية|ما الجديد(?: في هذا الإصدار)?|العربية)\\s*:?\\s*$"
    )
    private val markdownHeadingPrefixRegex = Regex("(?m)^\\s*#{1,6}\\s+")
    private val markdownBulletRegex = Regex("(?m)^(\\s*)[-*]\\s+")

    fun format(
        rawBody: String,
        fallbackTitle: String,
        languageCode: String = Locale.getDefault().language
    ): String {
        val trimmedBody = rawBody.trim()
        if (trimmedBody.isEmpty()) {
            return cleanMarkdown(fallbackTitle)
        }
        val selectedSection = extractLocalizedSection(trimmedBody, languageCode)
        val cleaned = cleanMarkdown(selectedSection)
        return cleaned.ifBlank { cleanMarkdown(fallbackTitle) }
    }

    fun extractLocalizedSection(
        rawBody: String,
        languageCode: String
    ): String {
        val wantArabic = languageCode.lowercase(Locale.ROOT).startsWith("ar")

        // 1. Check for horizontal-rule separated bilingual sections (e.g. EN --- AR)
        val ruleSections = rawBody.split(horizontalRuleRegex)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (ruleSections.size >= 2) {
            val arabicSections = ruleSections.filter { arabicCharRegex.containsMatchIn(it) }
            val englishSections = ruleSections.filter { !arabicCharRegex.containsMatchIn(it) }
            if (arabicSections.isNotEmpty() && englishSections.isNotEmpty()) {
                return if (wantArabic) {
                    arabicSections.joinToString("\n\n")
                } else {
                    englishSections.joinToString("\n\n")
                }
            }
        }

        // 2. Check for explicit Arabic section header inside a combined body
        val headerMatch = arabicSectionHeaderRegex.find(rawBody)
        if (headerMatch != null) {
            val before = rawBody.substring(0, headerMatch.range.first).trim()
            val after = rawBody.substring(headerMatch.range.first).trim()
            if (before.isNotEmpty() && after.isNotEmpty()) {
                return if (wantArabic) after else before
            }
        }

        return rawBody
    }

    fun cleanMarkdown(input: String): String {
        return input
            .replace("\r\n", "\n")
            .replace(horizontalRuleRegex, "")
            .replace(markdownHeadingPrefixRegex, "")
            .replace(markdownBulletRegex, "$1• ")
            .replace("**", "")
            .replace("__", "")
            .replace("`", "")
            .replace(Regex("\n{3,}"), "\n\n")
            .trim()
    }
}

object ReleaseAbiSelector {
    fun detectDeviceAbi(supportedAbis: Array<String> = Build.SUPPORTED_ABIS): DeviceApkAbi {
        return if (supportedAbis.any { it.equals("arm64-v8a", ignoreCase = true) }) {
            DeviceApkAbi.ARM64_V8A
        } else {
            DeviceApkAbi.ARMEABI_V7A
        }
    }

    fun isAllowedApkDownloadUrl(url: String): Boolean {
        val parsed = url.trim().toHttpUrlOrNull() ?: return false
        if (!parsed.scheme.equals("https", ignoreCase = true)) return false
        if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return false
        val host = parsed.host.lowercase(Locale.ROOT)
        return host == "github.com" ||
            host.endsWith(".github.com") ||
            host == "objects.githubusercontent.com" ||
            host.endsWith(".githubusercontent.com")
    }

    fun selectApkAsset(
        assets: List<GitHubAssetDto>,
        deviceAbi: DeviceApkAbi
    ): GitHubAssetDto? {
        val apkAssets = assets.filter { asset ->
            asset.name.trim().endsWith(".apk", ignoreCase = true) &&
                isAllowedApkDownloadUrl(asset.browserDownloadUrl)
        }
        if (apkAssets.isEmpty()) return null

        val preferredToken = when (deviceAbi) {
            DeviceApkAbi.ARM64_V8A -> "arm64-v8a"
            DeviceApkAbi.ARMEABI_V7A -> "armeabi-v7a"
        }
        val exactMatch = apkAssets.firstOrNull {
            it.name.contains(preferredToken, ignoreCase = true)
        }
        if (exactMatch != null) return exactMatch

        // Universal APK fallback: never return an arm64-v8a APK to a 32-bit device
        return apkAssets.firstOrNull { asset ->
            val lower = asset.name.lowercase(Locale.ROOT)
            !lower.contains("arm64") &&
                !lower.contains("armeabi") &&
                !lower.contains("x86")
        }
    }
}

class UpdateChecker(
    private val okHttpClient: OkHttpClient,
    private val updatePreferences: UpdatePreferences,
    private val releasesApiUrl: String = GITHUB_RELEASES_API_URL,
    private val localVersionName: String = BuildConfig.VERSION_NAME,
    private val supportedAbisProvider: () -> Array<String> = { Build.SUPPORTED_ABIS },
    private val localeLanguageProvider: () -> String = { Locale.getDefault().language },
    private val json: Json = Json { ignoreUnknownKeys = true }
) {

    suspend fun checkForUpdates(
        ignoreIgnoredPreference: Boolean = false
    ): UpdateCheckOutcome = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url(releasesApiUrl)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "TG2WA-Stickers-Android")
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

                val releases = json.decodeFromString<List<GitHubReleaseDto>>(body)
                val deviceAbi = ReleaseAbiSelector.detectDeviceAbi(supportedAbisProvider())
                val lang = localeLanguageProvider()

                val bestCandidate = releases
                    .asSequence()
                    .filter { !it.draft && !it.prerelease }
                    .mapNotNull { dto ->
                        val normalized = SemVerComparator.normalize(dto.tagName.ifBlank { dto.name })
                        if (SemVerComparator.parseOrNull(normalized) == null) return@mapNotNull null
                        val matchedAsset = ReleaseAbiSelector.selectApkAsset(dto.assets, deviceAbi)
                            ?: return@mapNotNull null
                        Triple(dto, normalized, matchedAsset)
                    }
                    .maxWithOrNull(Comparator { a, b -> SemVerComparator.compare(a.second, b.second) })
                    ?: return@withContext UpdateCheckOutcome.UpToDate

                val (dto, remoteVersion, matchedAsset) = bestCandidate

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

                val safeReleaseUrl = dto.htmlUrl.trim()
                    .takeIf { ReleaseAbiSelector.isAllowedApkDownloadUrl(it) }
                    ?: GITHUB_RELEASES_WEB_URL

                val releaseInfo = LatestReleaseInfo(
                    version = remoteVersion,
                    tagName = dto.tagName.ifBlank { "v$remoteVersion" },
                    title = dto.name.trim(),
                    changelog = ReleaseNotesFormatter.format(
                        rawBody = dto.body,
                        fallbackTitle = dto.name,
                        languageCode = lang
                    ),
                    apkUrl = matchedAsset.browserDownloadUrl.trim(),
                    releaseUrl = safeReleaseUrl,
                    abiLabel = deviceAbi.label
                )

                UpdateCheckOutcome.UpdateAvailable(
                    release = releaseInfo,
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

    fun isBannerDismissed(tagName: String): Boolean {
        val dismissed = updatePreferences.getDismissedBannerTag() ?: return false
        return dismissed.equals(tagName.trim(), ignoreCase = true)
    }

    fun dismissBanner(tagName: String) {
        updatePreferences.setDismissedBannerTag(tagName)
    }

    fun isUpdateNotified(tagName: String): Boolean {
        val notified = updatePreferences.getNotifiedUpdateTag() ?: return false
        return notified.equals(tagName.trim(), ignoreCase = true)
    }

    fun markUpdateNotified(tagName: String) {
        updatePreferences.setNotifiedUpdateTag(tagName)
    }

    companion object {
        const val GITHUB_RELEASES_API_URL =
            "https://api.github.com/repos/AnasAbdullh/TG2WA-Stickers/releases?per_page=10"
        const val GITHUB_RELEASES_WEB_URL =
            "https://github.com/AnasAbdullh/TG2WA-Stickers/releases"
    }
}

class RemoteNoticeFetcher(
    private val okHttpClient: OkHttpClient,
    private val updatePreferences: UpdatePreferences,
    private val noticeUrl: String = DEFAULT_NOTICE_URL,
    private val json: Json = Json { ignoreUnknownKeys = true }
) {
    private val shortTimeoutClient: OkHttpClient by lazy {
        okHttpClient.newBuilder()
            .callTimeout(5, TimeUnit.SECONDS)
            .connectTimeout(4, TimeUnit.SECONDS)
            .readTimeout(4, TimeUnit.SECONDS)
            .build()
    }

    suspend fun fetchActiveNotice(): RemoteNotice? = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url(noticeUrl)
                .header("Cache-Control", "no-cache")
                .get()
                .build()

            shortTimeoutClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@withContext null
                val body = response.body?.string().orEmpty()
                if (body.isBlank()) return@withContext null

                val notice = json.decodeFromString<RemoteNotice>(body)
                if (!notice.active || notice.id.isBlank()) return@withContext null
                if (isDismissed(notice.id)) return@withContext null
                notice.copy(actionUrl = notice.safeActionUrl)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        }
    }

    fun isDismissed(noticeId: String): Boolean {
        val dismissed = updatePreferences.getDismissedNoticeId() ?: return false
        return dismissed.equals(noticeId.trim(), ignoreCase = true)
    }

    fun dismissNotice(noticeId: String) {
        updatePreferences.setDismissedNoticeId(noticeId)
    }

    fun isNoticeNotified(noticeId: String): Boolean {
        val notified = updatePreferences.getNotifiedNoticeId() ?: return false
        return notified.equals(noticeId.trim(), ignoreCase = true)
    }

    fun markNoticeNotified(noticeId: String) {
        updatePreferences.setNotifiedNoticeId(noticeId)
    }

    companion object {
        const val DEFAULT_NOTICE_URL =
            "https://raw.githubusercontent.com/AnasAbdullh/TG2WA-Stickers/main/notice.json"
    }
}
