package com.tg2wa.stickers.update

import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private class InMemoryUpdatePreferences(
    private var ignored: String? = null
) : UpdatePreferences {
    override fun getIgnoredVersion(): String? = ignored
    override fun setIgnoredVersion(version: String) {
        ignored = SemVerComparator.normalize(version)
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
    fun updateCheckerSuppressesIgnoredAutoChecksButAllowsManualCheck() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            val payload = """
                {
                  "version": "1.2.0",
                  "tagName": "v1.2.0",
                  "title": "TG2WA v1.2.0",
                  "changelog": "- Faster conversion",
                  "apkUrl": "https://example.com/app-arm64-v8a-release.apk",
                  "releaseUrl": "https://example.com/release"
                }
            """.trimIndent()
            server.enqueue(MockResponse().setResponseCode(200).setBody(payload))
            server.enqueue(MockResponse().setResponseCode(200).setBody(payload))
            server.enqueue(MockResponse().setResponseCode(200).setBody(payload))
            server.enqueue(MockResponse().setResponseCode(502))

            val prefs = InMemoryUpdatePreferences()
            val checker = UpdateChecker(
                okHttpClient = OkHttpClient(),
                baseUrlProvider = { server.url("/").toString() },
                updatePreferences = prefs,
                localVersionName = "1.1.0",
                clientKey = ""
            )

            val first = checker.checkForUpdates(ignoreIgnoredPreference = false)
            assertTrue(first is UpdateCheckOutcome.UpdateAvailable)
            assertEquals("1.2.0", (first as UpdateCheckOutcome.UpdateAvailable).normalizedVersion)

            checker.ignoreVersion("v1.2.0")
            val autoIgnored = checker.checkForUpdates(ignoreIgnoredPreference = false)
            assertEquals(UpdateCheckOutcome.Ignored, autoIgnored)

            val manualBypass = checker.checkForUpdates(ignoreIgnoredPreference = true)
            assertTrue(manualBypass is UpdateCheckOutcome.UpdateAvailable)

            val failed = checker.checkForUpdates(ignoreIgnoredPreference = false)
            assertEquals(UpdateCheckOutcome.Failed, failed)
        } finally {
            server.shutdown()
        }
    }
}
