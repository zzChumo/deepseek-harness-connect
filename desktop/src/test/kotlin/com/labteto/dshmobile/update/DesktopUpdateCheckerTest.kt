package com.labteto.dshmobile.update

import android.content.Context
import com.labteto.dshmobile.connection.HostsStore
import com.labteto.dshmobile.connection.RelayCredentialStore
import com.labteto.dshmobile.desktop.DesktopGraph
import com.labteto.dshmobile.desktop.DesktopPreferencesStore
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger

class DesktopUpdateCheckerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `downstream update feed points at zzChumo deepseek-harness-connect`() {
        val feed = UpdateFeed.GitHub
        assertEquals(
            "https://api.github.com/repos/zzChumo/deepseek-harness-connect/releases/latest",
            feed.latestReleaseUrl,
        )
        assertEquals(
            "https://github.com/zzChumo/deepseek-harness-connect/releases/latest",
            feed.releasesPageUrl,
        )
        assertTrue(feed.policy.allowsUrl(feed.latestReleaseUrl))
        assertTrue(feed.policy.allowsUrl(feed.releasesPageUrl))
        assertTrue(
            feed.policy.allowsUrl(
                "https://github.com/zzChumo/deepseek-harness-connect/releases/download/v0.26.0-Alpha/SHA256SUMS-0.26.0-Alpha.txt",
            ),
        )
        assertFalse(feed.policy.allowsUrl("http://api.github.com/repos/zzChumo/deepseek-harness-connect/releases/latest"))
        assertFalse(feed.policy.allowsUrl("https://evil.example.com/releases/latest"))
        assertFalse(feed.policy.allowsUrl("https://user:pass@github.com/zzChumo/deepseek-harness-connect/releases/latest"))
    }

    @Test
    fun `isNewerVersion handles semver and downstream pre-release stages`() {
        assertTrue(isNewerVersion("v0.25.3-Release", "0.25.2-Release"))
        assertTrue(isNewerVersion("0.26.0-Release", "0.26.0-Alpha"))
        assertTrue(isNewerVersion("0.26.0-Pre_Release", "0.26.0-Beta"))
        assertTrue(isNewerVersion("0.2.1", "unknown"))

        assertFalse(isNewerVersion("v0.25.3-Release", "0.25.3-Release"))
        assertFalse(isNewerVersion("v0.25.3-Release", "0.26.0-Alpha"))
        assertFalse(isNewerVersion("0.2.0-rc.1", "0.2.0"))
        assertFalse(isNewerVersion("0.2.0+build.7", "0.2.0"))
        assertFalse(isNewerVersion("nightly", "0.26.0-Alpha"))
        assertFalse(isNewerVersion("", "0.26.0-Alpha"))
    }

    @Test
    fun `DesktopGraph resolves singleton UpdateChecker`() {
        val first = DesktopGraph.get(UpdateChecker::class.java)
        val second = DesktopGraph.get(UpdateChecker::class.java)
        assertSame(first, second)
    }

    @Test
    fun `checkNow, checkOnce, and dismiss flow against local release server`() = runBlocking {
        val requests = AtomicInteger(0)
        var responseCode = 200
        var responseBody = """
            {
              "tag_name": "v0.26.0-Release",
              "html_url": "http://127.0.0.1/releases/tag/v0.26.0-Release",
              "body": "  What's new in 0.26.0  ",
              "draft": false,
              "prerelease": false,
              "assets": [
                {
                  "name": "SHA256SUMS-0.26.0-Release.txt",
                  "browser_download_url": "http://127.0.0.1/SHA256SUMS-0.26.0-Release.txt",
                  "size": 315
                }
              ]
            }
        """.trimIndent()

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/releases/latest") { exchange ->
            requests.incrementAndGet()
            val bytes = responseBody.toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(responseCode, if (responseCode == 200) bytes.size.toLong() else -1L)
            if (responseCode == 200) {
                exchange.responseBody.use { it.write(bytes) }
            } else {
                exchange.responseBody.close()
            }
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val feed = UpdateFeed(
                latestReleaseUrl = "$base/releases/latest",
                releasesPageUrl = "$base/releases/fallback",
                policy = DownloadHostPolicy { url -> url.host == "127.0.0.1" },
            )
            val hostsStore = createTestHostsStore(tempFolder.newFile("prefs.txt"))
            val checker = UpdateChecker(OkHttpClient(), hostsStore, UpdateFeedSource { feed })

            // Unversioned dev build skips automatic startup check, but honours manual checkNow.
            checker.checkOnce("0.0.0-dev")
            assertEquals(0, requests.get())

            val manualOutcome = checker.checkNow("0.26.0-Alpha")
            assertTrue(manualOutcome is UpdateChecker.CheckOutcome.Available)
            val available = (manualOutcome as UpdateChecker.CheckOutcome.Available).update
            assertEquals("0.26.0-Release", available.version)
            assertEquals("http://127.0.0.1/releases/tag/v0.26.0-Release", available.url)
            assertEquals("What's new in 0.26.0", available.notes)
            assertEquals("SHA256SUMS-0.26.0-Release.txt", available.checksums?.name)
            assertNotNull(checker.available.value)
            assertNotNull(checker.latest.value)

            // Dismissing clears `available`, keeps `latest`, and suppresses checkOnce until manual recheck.
            checker.dismiss("0.26.0-Release")
            assertNull(checker.available.value)
            assertNotNull(checker.latest.value)

            checker.checkOnce("0.26.0-Alpha")
            assertNull(checker.available.value)
            assertEquals(2, requests.get())

            // Already running the latest version reports UpToDate and clears prior state.
            val upToDate = checker.checkNow("0.26.0-Release")
            assertEquals(UpdateChecker.CheckOutcome.UpToDate("0.26.0-Release"), upToDate)
            assertNull(checker.available.value)
            assertNull(checker.latest.value)

            // Untrusted html_url falls back to feed.releasesPageUrl.
            responseBody = """
                {
                  "tag_name": "v0.26.1-Release",
                  "html_url": "https://untrusted.example.com/phishing",
                  "body": ""
                }
            """.trimIndent()
            val sanitized = checker.checkNow("0.26.0-Release") as UpdateChecker.CheckOutcome.Available
            assertEquals(feed.releasesPageUrl, sanitized.update.url)
            assertNull(sanitized.update.notes)

            // Server errors map to Unreachable.
            responseCode = 500
            assertEquals(UpdateChecker.CheckOutcome.Unreachable, checker.checkNow("0.26.0-Release"))
        } finally {
            server.stop(0)
        }
    }

    private fun createTestHostsStore(prefsFile: File): HostsStore {
        val dataStore = DesktopPreferencesStore(prefsFile)
        return HostsStore(dataStore, RelayCredentialStore(dataStore), object : Context() {})
    }
}
