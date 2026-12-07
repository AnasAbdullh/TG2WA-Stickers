package com.tg2wa.stickers.update

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private class InMemoryUpdatePreferences(
    private var ignored: String? = null,
    private var dismissedBannerTag: String? = null,
    private var dismissedNoticeId: String? = null
) : UpdatePreferences {
    override fun getIgnoredVersion(): String? = ignored
    override fun setIgnoredVersion(version: String) {
        ignored = SemVerComparator.normalize(version)
    }

    override fun getDismissedBannerTag(): String? = dismissedBannerTag
    override fun setDismissedBannerTag(tagName: String) {
        dismissedBannerTag = tagName.trim()
    }

    override fun getDismissedNoticeId(): String? = dismissedNoticeId
    override fun setDismissedNoticeId(noticeId: String) {
        dismissedNoticeId = noticeId.trim()
    }
}

class SemVerComparatorTest {

    @Test
    fun comparesSemanticVersionsCorrectly() {
        assertTrue(SemVerComparator.isNewerVersion("1.1.0", "1.0.0"))
        assertTrue(SemVerComparator.isNewerVersion("v1.0.10", "1.0.2"))
        assertTrue(SemVerComparator.isNewerVersion("1.0.10", "1.0.2"))
        assertEquals(0, SemVerComparator.compare("1.0.0", "v1.0.0"))
        assertFalse(SemVerComparator.isNewerVersion("v1.0.0", "1.0.0"))
        assertFalse(SemVerComparator.isNewerVersion("1.0.2", "1.0.10"))
    }

    @Test
    fun respectsIgnoredVersionForAutoChecks() {
        assertTrue(
            SemVerComparator.shouldAutoNotify(
                remoteVersion = "1.1.0",
                localVersion = "1.0.0",
                ignoredVersion = null
            )
        )
        assertFalse(
            SemVerComparator.shouldAutoNotify(
                remoteVersion = "v1.1.0",
                localVersion = "1.0.0",
                ignoredVersion = "1.1.0"
            )
        )
        assertTrue(
            SemVerComparator.shouldAutoNotify(
                remoteVersion = "1.2.0",
                localVersion = "1.0.0",
                ignoredVersion = "1.1.0"
            )
        )
    }

    @Test
    fun skipsDraftPrereleaseAndAssetLessReleasesAndRespectsIgnoredFlag() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val payload = """
                [
                  {
                    "tag_name": "v1.5.0",
                    "name": "Draft 1.5.0",
                    "draft": true,
                    "prerelease": false,
                    "body": "Draft release",
                    "html_url": "https://github.com/AnasAbdullh/TG2WA-Stickers/releases/tag/v1.5.0",
                    "assets": [
                      {"name": "TG2WA-Stickers-v1.5.0-arm64-v8a.apk", "browser_download_url": "https://example.com/1.5.0-arm64.apk"}
                    ]
                  },
                  {
                    "tag_name": "v1.4.0",
                    "name": "Tag Without APK Yet",
                    "draft": false,
                    "prerelease": false,
                    "body": "Still uploading APKs",
                    "html_url": "https://github.com/AnasAbdullh/TG2WA-Stickers/releases/tag/v1.4.0",
                    "assets": [
                      {"name": "checksums.txt", "browser_download_url": "https://example.com/checksums.txt"}
                    ]
                  },
                  {
                    "tag_name": "v1.3.1",
                    "name": "TG2WA v1.3.1",
                    "draft": false,
                    "prerelease": false,
                    "body": "## What's New\n- **Faster** export",
                    "html_url": "https://github.com/AnasAbdullh/TG2WA-Stickers/releases/tag/v1.3.1",
                    "assets": [
                      {"name": "TG2WA-Stickers-v1.3.1-arm64-v8a.apk", "browser_download_url": "https://github.com/AnasAbdullh/TG2WA-Stickers/releases/download/v1.3.1/TG2WA-Stickers-v1.3.1-arm64-v8a.apk"},
                      {"name": "TG2WA-Stickers-v1.3.1-armeabi-v7a.apk", "browser_download_url": "https://objects.githubusercontent.com/github-production-release-asset/1.3.1-arm32.apk"}
                    ]
                  }
                ]
            """.trimIndent()
            server.enqueue(MockResponse().setResponseCode(200).setBody(payload))
            server.enqueue(MockResponse().setResponseCode(200).setBody(payload))
            server.enqueue(MockResponse().setResponseCode(200).setBody(payload))
            server.enqueue(MockResponse().setResponseCode(502))

            val prefs = InMemoryUpdatePreferences()
            val checker = UpdateChecker(
                okHttpClient = OkHttpClient(),
                updatePreferences = prefs,
                releasesApiUrl = server.url("/releases").toString(),
                localVersionName = "1.3.0",
                supportedAbisProvider = { arrayOf("arm64-v8a", "armeabi-v7a") },
                localeLanguageProvider = { "en" }
            )

            val first = checker.checkForUpdates(ignoreIgnoredPreference = false)
            assertTrue(first is UpdateCheckOutcome.UpdateAvailable)
            val available = first as UpdateCheckOutcome.UpdateAvailable
            assertEquals("1.3.1", available.normalizedVersion)
            assertEquals("https://github.com/AnasAbdullh/TG2WA-Stickers/releases/download/v1.3.1/TG2WA-Stickers-v1.3.1-arm64-v8a.apk", available.release.apkUrl)
            assertEquals("64-bit (arm64-v8a)", available.release.abiLabel)

            checker.ignoreVersion("v1.3.1")
            assertEquals(UpdateCheckOutcome.Ignored, checker.checkForUpdates(ignoreIgnoredPreference = false))
            assertTrue(checker.checkForUpdates(ignoreIgnoredPreference = true) is UpdateCheckOutcome.UpdateAvailable)
            assertEquals(UpdateCheckOutcome.Failed, checker.checkForUpdates(ignoreIgnoredPreference = false))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun selectsAbiSpecificApkAndNeverServesArm64To32BitDevices() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val bothAbisPayload = """
                [
                  {
                    "tag_name": "v1.4.0",
                    "name": "v1.4.0",
                    "body": "Bug fixes",
                    "html_url": "https://github.com/AnasAbdullh/TG2WA-Stickers/releases/tag/v1.4.0",
                    "assets": [
                      {"name": "TG2WA-Stickers-v1.4.0-arm64-v8a.apk", "browser_download_url": "https://github.com/AnasAbdullh/TG2WA-Stickers/releases/download/v1.4.0/arm64.apk"},
                      {"name": "TG2WA-Stickers-v1.4.0-armeabi-v7a.apk", "browser_download_url": "https://objects.githubusercontent.com/releases/arm32.apk"}
                    ]
                  }
                ]
            """.trimIndent()
            val arm64OnlyPayload = """
                [
                  {
                    "tag_name": "v1.4.0",
                    "name": "v1.4.0",
                    "body": "64-bit only so far",
                    "html_url": "https://github.com/AnasAbdullh/TG2WA-Stickers/releases/tag/v1.4.0",
                    "assets": [
                      {"name": "TG2WA-Stickers-v1.4.0-arm64-v8a.apk", "browser_download_url": "https://github.com/AnasAbdullh/TG2WA-Stickers/releases/download/v1.4.0/arm64.apk"}
                    ]
                  }
                ]
            """.trimIndent()
            server.enqueue(MockResponse().setResponseCode(200).setBody(bothAbisPayload))
            server.enqueue(MockResponse().setResponseCode(200).setBody(arm64OnlyPayload))

            val checker32Bit = UpdateChecker(
                okHttpClient = OkHttpClient(),
                updatePreferences = InMemoryUpdatePreferences(),
                releasesApiUrl = server.url("/releases").toString(),
                localVersionName = "1.3.0",
                supportedAbisProvider = { arrayOf("armeabi-v7a", "armeabi") },
                localeLanguageProvider = { "en" }
            )

            val matched32 = checker32Bit.checkForUpdates()
            assertTrue(matched32 is UpdateCheckOutcome.UpdateAvailable)
            val rel32 = (matched32 as UpdateCheckOutcome.UpdateAvailable).release
            assertEquals("https://objects.githubusercontent.com/releases/arm32.apk", rel32.apkUrl)
            assertEquals("32-bit (armeabi-v7a)", rel32.abiLabel)

            // When only arm64-v8a exists, 32-bit device must NOT receive the arm64-v8a APK
            val skippedArm64Only = checker32Bit.checkForUpdates()
            assertEquals(UpdateCheckOutcome.UpToDate, skippedArm64Only)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun extractsLocalizedReleaseNotesAndStripsMarkdown() {
        val bilingualBody = """
            ### What's New
            - **WhatsApp Vault** added
            - Export `PNG`, `GIF`, and `MP4`

            ---

            ### النسخة العربية
            - إضافة **خزنة واتساب**
            - تصدير `PNG` و`GIF` و`MP4`
        """.trimIndent()

        val enNotes = ReleaseNotesFormatter.format(bilingualBody, "v1.3.0", "en")
        assertTrue(enNotes.contains("What's New"))
        assertTrue(enNotes.contains("• WhatsApp Vault added"))
        assertFalse(enNotes.contains("النسخة العربية"))
        assertFalse(enNotes.contains("**"))
        assertFalse(enNotes.contains("`"))
        assertFalse(enNotes.contains("---"))

        val arNotes = ReleaseNotesFormatter.format(bilingualBody, "v1.3.0", "ar")
        assertTrue(arNotes.contains("النسخة العربية"))
        assertTrue(arNotes.contains("• إضافة خزنة واتساب"))
        assertFalse(arNotes.contains("What's New"))
    }

    @Test
    fun remoteNoticeFetcherRespectsActiveFlagLocaleAndDismissal() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val activeJson = """
                {
                  "id": "notice_2",
                  "active": true,
                  "type": "warning",
                  "title_en": "Proxy Maintenance",
                  "title_ar": "صيانة الوسيط",
                  "body_en": "Brief downtime tonight.",
                  "body_ar": "توقف مؤقت الليلة.",
                  "action_url": "https://github.com/AnasAbdullh/TG2WA-Stickers"
                }
            """.trimIndent()
            val inactiveJson = """
                {
                  "id": "notice_3",
                  "active": false,
                  "type": "info",
                  "title_en": "Hidden",
                  "title_ar": "مخفي",
                  "body_en": "Hidden",
                  "body_ar": "مخفي",
                  "action_url": ""
                }
            """.trimIndent()

            server.enqueue(MockResponse().setResponseCode(200).setBody(activeJson))
            server.enqueue(MockResponse().setResponseCode(200).setBody(activeJson))
            server.enqueue(MockResponse().setResponseCode(200).setBody(inactiveJson))
            server.enqueue(MockResponse().setResponseCode(404))

            val prefs = InMemoryUpdatePreferences()
            val fetcher = RemoteNoticeFetcher(
                okHttpClient = OkHttpClient(),
                updatePreferences = prefs,
                noticeUrl = server.url("/notice.json").toString()
            )

            val first = fetcher.fetchActiveNotice()
            assertEquals("notice_2", first?.id)
            assertEquals("Proxy Maintenance", first?.localizedTitle("en"))
            assertEquals("صيانة الوسيط", first?.localizedTitle("ar"))
            assertEquals("Brief downtime tonight.", first?.localizedBody("en"))
            assertEquals("توقف مؤقت الليلة.", first?.localizedBody("ar"))

            fetcher.dismissNotice("notice_2")
            assertTrue(fetcher.isDismissed("notice_2"))
            assertNull(fetcher.fetchActiveNotice())
            assertNull(fetcher.fetchActiveNotice())
            assertNull(fetcher.fetchActiveNotice())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun rejectsNonGitHubAndInsecureApkDownloadUrls() = runTest {
        assertTrue(
            ReleaseAbiSelector.isAllowedApkDownloadUrl(
                "https://github.com/AnasAbdullh/TG2WA-Stickers/releases/download/v1.3.0/app.apk"
            )
        )
        assertTrue(
            ReleaseAbiSelector.isAllowedApkDownloadUrl(
                "https://objects.githubusercontent.com/github-production-release-asset/app.apk"
            )
        )
        assertFalse(ReleaseAbiSelector.isAllowedApkDownloadUrl("http://github.com/app.apk"))
        assertFalse(ReleaseAbiSelector.isAllowedApkDownloadUrl("https://evil.example/app.apk"))
        assertFalse(ReleaseAbiSelector.isAllowedApkDownloadUrl("https://github.com@evil.example/app.apk"))

        val server = MockWebServer()
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """
                [
                  {
                    "tag_name": "v1.9.0",
                    "name": "Untrusted Host Release",
                    "body": "Notes",
                    "html_url": "https://github.com/AnasAbdullh/TG2WA-Stickers/releases/tag/v1.9.0",
                    "assets": [
                      {"name": "TG2WA-Stickers-v1.9.0-arm64-v8a.apk", "browser_download_url": "https://evil.example/malware.apk"}
                    ]
                  }
                ]
                """.trimIndent()
            )
        )
        server.start()
        try {
            val checker = UpdateChecker(
                okHttpClient = OkHttpClient(),
                updatePreferences = InMemoryUpdatePreferences(),
                releasesApiUrl = server.url("/releases").toString(),
                localVersionName = "1.3.0",
                supportedAbisProvider = { arrayOf("arm64-v8a") }
            )
            assertEquals(UpdateCheckOutcome.UpToDate, checker.checkForUpdates())
        } finally {
            server.shutdown()
        }
    }
}
