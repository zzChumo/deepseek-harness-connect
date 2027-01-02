package com.labteto.dshmobile.update

import android.content.Context
import com.labteto.dshmobile.R
import com.labteto.dshmobile.connection.HostsStore
import com.labteto.dshmobile.connection.RelayCredentialStore
import com.labteto.dshmobile.desktop.DesktopGraph
import com.labteto.dshmobile.desktop.DesktopPreferencesStore
import com.labteto.dshmobile.distribution.BackgroundChecks
import com.labteto.dshmobile.notify.DesktopNotificationBackend
import com.labteto.dshmobile.notify.DesktopNotificationPayload
import com.labteto.dshmobile.notify.DshNotifications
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
import java.util.concurrent.CopyOnWriteArrayList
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

        assertSame(
            DesktopGraph.get(UpdaterPrefs::class.java),
            DesktopGraph.get(DesktopUpdaterPrefs::class.java),
        )
        assertSame(
            DesktopGraph.get(BackgroundChecks::class.java),
            DesktopGraph.get(BackgroundUpdateCheck::class.java),
        )
        assertSame(
            DesktopGraph.get(DesktopBackgroundUpdateScheduler::class.java),
            DesktopGraph.get(DesktopBackgroundUpdateScheduler::class.java),
        )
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

    @Test
    fun `backgroundCheckDue honours daily cadence and clock rollback`() {
        val day = BackgroundUpdateCheck.INTERVAL_MS
        assertTrue(backgroundCheckDue(nowMs = 1_000L, lastRunMs = 0L))
        assertTrue(backgroundCheckDue(nowMs = 1_000L, lastRunMs = -5L))
        assertTrue(backgroundCheckDue(nowMs = 1_000L, lastRunMs = 2_000L))
        assertFalse(backgroundCheckDue(nowMs = 1_000L + day - 1L, lastRunMs = 1_000L))
        assertTrue(backgroundCheckDue(nowMs = 1_000L + day, lastRunMs = 1_000L))
    }

    @Test
    fun `DesktopUpdaterPrefs persists strings and longs atomically across reloads`() {
        val file = File(tempFolder.root, "nested/dsh_updater.properties")
        val writer = DesktopUpdaterPrefs(file)
        assertNull(writer.getString("missing"))
        assertEquals(0L, writer.getLong("missing"))

        writer.putLong(BackgroundUpdateCheck.KEY_LAST_RUN, 123_456_789L)
        writer.putString(BackgroundUpdateCheck.KEY_NOTIFIED, "0.28.0-Release")

        val reloaded = DesktopUpdaterPrefs(file)
        assertEquals(123_456_789L, reloaded.getLong(BackgroundUpdateCheck.KEY_LAST_RUN))
        assertEquals("0.28.0-Release", reloaded.getString(BackgroundUpdateCheck.KEY_NOTIFIED))

        reloaded.putString(BackgroundUpdateCheck.KEY_NOTIFIED, null)
        assertNull(DesktopUpdaterPrefs(file).getString(BackgroundUpdateCheck.KEY_NOTIFIED))
    }

    @Test
    fun `BackgroundUpdateCheck notifies once per version respects toggles dismissal cadence and retries after unreachable`() = runBlocking {
        val requests = AtomicInteger(0)
        var responseCode = 200
        var releaseTag = "v0.28.0-Release"

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/releases/latest") { exchange ->
            requests.incrementAndGet()
            val body = """
                {
                  "tag_name": "$releaseTag",
                  "html_url": "http://127.0.0.1/releases/tag/$releaseTag",
                  "body": "Release notes for $releaseTag",
                  "draft": false,
                  "prerelease": false,
                  "assets": []
                }
            """.trimIndent().toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(responseCode, if (responseCode == 200) body.size.toLong() else -1L)
            if (responseCode == 200) {
                exchange.responseBody.use { it.write(body) }
            } else {
                exchange.responseBody.close()
            }
        }
        server.start()
        val context = object : Context() {}
        val notifications = DshNotifications(context)
        val delivered = CopyOnWriteArrayList<DesktopNotificationPayload>()
        notifications.backend = object : DesktopNotificationBackend {
            override fun deliver(payload: DesktopNotificationPayload, onClick: (String?) -> Unit) {
                delivered.add(payload)
            }
        }
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val feed = UpdateFeed(
                latestReleaseUrl = "$base/releases/latest",
                releasesPageUrl = "$base/releases/fallback",
                policy = DownloadHostPolicy { url -> url.host == "127.0.0.1" },
            )
            val hostsStore = createTestHostsStore(tempFolder.newFile("bg-prefs.txt"))
            val checker = UpdateChecker(OkHttpClient(), hostsStore, UpdateFeedSource { feed })
            val prefs = DesktopUpdaterPrefs(File(tempFolder.root, "bg-updater.properties"))
            val bg = BackgroundUpdateCheck(hostsStore, checker, notifications, prefs)
            val t0 = 1_700_000_000_000L
            val day = BackgroundUpdateCheck.INTERVAL_MS

            // Default: updateNotifyEnabled is false -> no network request, no notification.
            bg.runIfDue(nowMs = t0, currentVersion = "0.27.3-Release")
            assertEquals(0, requests.get())
            assertTrue(delivered.isEmpty())

            // Enable notifications, disable updateCheckEnabled -> still no request.
            hostsStore.setSetting { it.copy(updateCheckEnabled = false, updateNotifyEnabled = true) }
            bg.runIfDue(nowMs = t0, currentVersion = "0.27.3-Release")
            assertEquals(0, requests.get())

            // Enable both, but unversioned dev build -> skipped cleanly.
            hostsStore.setSetting { it.copy(updateCheckEnabled = true, updateNotifyEnabled = true) }
            bg.runIfDue(nowMs = t0, currentVersion = UpdateChecker.DEV_VERSION)
            assertEquals(0, requests.get())

            // Server unreachable -> does not stamp KEY_LAST_RUN, so the next tick retries cleanly.
            responseCode = 500
            bg.runIfDue(nowMs = t0, currentVersion = "0.27.3-Release")
            assertEquals(1, requests.get())
            assertEquals(0L, prefs.getLong(BackgroundUpdateCheck.KEY_LAST_RUN))
            assertTrue(delivered.isEmpty())

            // Server recovers -> notifies once and populates checker.available for the update dialog.
            responseCode = 200
            bg.runIfDue(nowMs = t0 + 1_000L, currentVersion = "0.27.3-Release")
            assertEquals(2, requests.get())
            assertEquals(1, delivered.size)
            val notif = delivered.single()
            assertEquals(DshNotifications.CHANNEL_UPDATES, notif.channel)
            assertEquals(context.getString(R.string.notif_update_title, "0.28.0-Release"), notif.title)
            assertEquals(context.getString(R.string.notif_update_text), notif.text)
            assertEquals(context.getString(R.string.notif_open), notif.actionLabel)
            assertNull(notif.sessionId)
            assertEquals("0.28.0-Release", checker.available.value?.version)

            // Within 24h -> rate-limited, no extra HTTP request.
            bg.runIfDue(nowMs = t0 + 2_000L, currentVersion = "0.27.3-Release")
            assertEquals(2, requests.get())
            assertEquals(1, delivered.size)

            // After 24h, same version -> checks again but does NOT notify a second time.
            bg.runIfDue(nowMs = t0 + 1_000L + day, currentVersion = "0.27.3-Release")
            assertEquals(3, requests.get())
            assertEquals(1, delivered.size)

            // Next day, a newer version that the user already dismissed -> no notification.
            releaseTag = "v0.28.1-Release"
            hostsStore.setDismissedUpdate("0.28.1-Release")
            bg.runIfDue(nowMs = t0 + 1_000L + 2 * day, currentVersion = "0.27.3-Release")
            assertEquals(4, requests.get())
            assertEquals(1, delivered.size)

            // Next day, an undismissed newer version -> notifies once for the new release.
            releaseTag = "v0.29.0-Release"
            bg.runIfDue(nowMs = t0 + 1_000L + 3 * day, currentVersion = "0.27.3-Release")
            assertEquals(5, requests.get())
            assertEquals(2, delivered.size)
            assertEquals(context.getString(R.string.notif_update_title, "0.29.0-Release"), delivered[1].title)
        } finally {
            notifications.dispose()
            server.stop(0)
        }
    }

    @Test
    fun `DesktopBackgroundUpdateScheduler runs immediately when user enables update notifications`() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/releases/latest") { exchange ->
            val body = """
                {
                  "tag_name": "v0.28.0-Release",
                  "html_url": "http://127.0.0.1/releases/tag/v0.28.0-Release",
                  "body": "Notes",
                  "draft": false,
                  "prerelease": false,
                  "assets": []
                }
            """.trimIndent().toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, body.size.toLong())
            exchange.responseBody.use { it.write(body) }
        }
        server.start()
        val context = object : Context() {}
        val notifications = DshNotifications(context)
        val delivered = CopyOnWriteArrayList<DesktopNotificationPayload>()
        notifications.backend = object : DesktopNotificationBackend {
            override fun deliver(payload: DesktopNotificationPayload, onClick: (String?) -> Unit) {
                delivered.add(payload)
            }
        }
        val hostsStore = createTestHostsStore(tempFolder.newFile("sched-prefs.txt"))
        val base = "http://127.0.0.1:${server.address.port}"
        val feed = UpdateFeed(
            latestReleaseUrl = "$base/releases/latest",
            releasesPageUrl = "$base/releases/fallback",
            policy = DownloadHostPolicy { url -> url.host == "127.0.0.1" },
        )
        val checker = UpdateChecker(OkHttpClient(), hostsStore, UpdateFeedSource { feed })
        val prefs = DesktopUpdaterPrefs(File(tempFolder.root, "sched-updater.properties"))
        val bg = BackgroundUpdateCheck(hostsStore, checker, notifications, prefs)
        val scheduler = DesktopBackgroundUpdateScheduler(hostsStore, bg).apply {
            initialDelayMs = 0L
            pollIntervalMs = 60_000L
            currentVersionProvider = { "0.27.3-Release" }
        }
        try {
            scheduler.start()
            // Default setting has updateNotifyEnabled = false; enabling it triggers the check promptly.
            hostsStore.setSetting { it.copy(updateCheckEnabled = true, updateNotifyEnabled = true) }
            val deadline = System.currentTimeMillis() + 3_000L
            while (delivered.isEmpty() && System.currentTimeMillis() < deadline) {
                Thread.sleep(20L)
            }
            assertEquals(1, delivered.size)
            assertEquals(context.getString(R.string.notif_update_title, "0.28.0-Release"), delivered.single().title)
        } finally {
            scheduler.stop()
            notifications.dispose()
            server.stop(0)
        }
    }
}
