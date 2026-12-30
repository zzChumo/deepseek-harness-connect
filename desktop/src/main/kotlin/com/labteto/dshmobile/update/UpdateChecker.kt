package com.labteto.dshmobile.update

import com.labteto.dshmobile.connection.HostsStore
import com.labteto.dshmobile.desktop.DesktopRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import javax.inject.Inject
import javax.inject.Singleton

/** Subset of a GitHub release response needed by desktop update checks. */
@Serializable
private data class GithubRelease(
    @SerialName("tag_name") val tagName: String = "",
    @SerialName("html_url") val htmlUrl: String = "",
    val body: String? = null,
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    val assets: List<GithubAsset> = emptyList(),
)

@Serializable
private data class GithubAsset(
    val name: String = "",
    @SerialName("browser_download_url") val downloadUrl: String = "",
    val size: Long = -1,
)

/** One file attached to a release, by the name GitHub lists it under. */
data class ReleaseAsset(val name: String, val url: String, val size: Long = -1)

/** A release newer than the running build. */
data class AvailableUpdate(
    val version: String,
    val url: String,
    val apk: ReleaseAsset? = null,
    val checksums: ReleaseAsset? = null,
    val notes: String? = null,
)

internal const val MAX_NOTES_CHARS = 6_000

/** Release notes as the dialog shows them: trimmed, empty as null, and cut at [MAX_NOTES_CHARS]. */
internal fun trimNotes(body: String?): String? {
    val text = body?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return if (text.length > MAX_NOTES_CHARS) text.take(MAX_NOTES_CHARS).trimEnd() + "\n\n…" else text
}

/**
 * Is [candidate] a later version than [current]?
 *
 * Compares numeric `major.minor.patch...` first, ignoring a leading `v` and any `+build` metadata.
 * When numeric cores match, compares suffix stage (`Release` / no suffix > `Pre_Release` / `rc` >
 * `Beta` > `Alpha` > `dev`), so a downstream pre-release (`0.26.0-Alpha`) sees `0.26.0-Release`
 * as an upgrade while `0.26.0-rc.1` is never offered over `0.26.0`.
 */
internal fun isNewerVersion(candidate: String, current: String): Boolean {
    fun stripMeta(value: String): String = value.trim().removePrefix("v").substringBefore('+')
    fun numericParts(core: String): List<Int> =
        core.substringBefore('-').split('.').map { it.trim().toIntOrNull() ?: 0 }

    fun stageRank(clean: String): Int {
        val suffix = clean.substringAfter('-', "").trim().lowercase()
        return when {
            suffix.isEmpty() || suffix == "release" -> 4
            suffix.startsWith("pre_release") || suffix.startsWith("pre-release") ||
                suffix.startsWith("prerelease") || suffix.startsWith("rc") -> 3
            suffix.startsWith("beta") -> 2
            suffix.startsWith("alpha") -> 1
            else -> 0
        }
    }

    val cleanCandidate = stripMeta(candidate)
    val cleanCurrent = stripMeta(current)
    val a = numericParts(cleanCandidate)
    val b = numericParts(cleanCurrent)
    if (a.all { it == 0 }) return false
    for (i in 0 until maxOf(a.size, b.size)) {
        val left = a.getOrElse(i) { 0 }
        val right = b.getOrElse(i) { 0 }
        if (left != right) return left > right
    }
    return stageRank(cleanCandidate) > stageRank(cleanCurrent)
}

/**
 * Desktop counterpart of upstream's `UpdateChecker`, checking downstream GitHub Releases at
 * `zzChumo/deepseek-harness-connect`.
 */
@Singleton
class UpdateChecker @Inject constructor(
    private val client: OkHttpClient,
    private val hostsStore: HostsStore,
    private val feeds: UpdateFeedSource,
) {
    private val json = Json { ignoreUnknownKeys = true }

    private val _available = MutableStateFlow<AvailableUpdate?>(null)
    val available: StateFlow<AvailableUpdate?> = _available.asStateFlow()

    private val _latest = MutableStateFlow<AvailableUpdate?>(null)
    val latest: StateFlow<AvailableUpdate?> = _latest.asStateFlow()

    @Volatile
    private var lastAutoCheckAt = 0L

    /**
     * Automatic check on launch/resume. Honours `updateCheckEnabled`, respects the 6-hour interval,
     * and skips unversioned `0.0.0-dev` local/smoke builds so they do not trigger unsolicited popups.
     */
    suspend fun checkOnce(currentVersion: String) {
        if (currentVersion == DEV_VERSION) return
        val now = System.currentTimeMillis()
        if (now - lastAutoCheckAt < AUTO_CHECK_INTERVAL_MS) return
        val settings = runCatching { hostsStore.settingsOnce() }.getOrNull() ?: return
        if (!settings.updateCheckEnabled) return
        lastAutoCheckAt = now
        if (check(currentVersion, ignoreDismissed = false) == CheckOutcome.Unreachable) lastAutoCheckAt = 0L
    }

    /** Manual check from Settings → About. Runs immediately regardless of auto-check/dismiss state. */
    suspend fun checkNow(currentVersion: String): CheckOutcome = check(currentVersion, ignoreDismissed = true)

    /**
     * Daily background check driven by [BackgroundUpdateCheck]: respects dismissed releases without
     * touching the foreground [AUTO_CHECK_INTERVAL_MS] rate limit.
     */
    suspend fun checkInBackground(currentVersion: String): CheckOutcome = check(currentVersion, ignoreDismissed = false)

    private suspend fun check(currentVersion: String, ignoreDismissed: Boolean): CheckOutcome {
        val feed = feeds.current()
        val release = fetchLatest(feed) ?: return CheckOutcome.Unreachable
        val version = release.tagName.trim().removePrefix("v")
        if (version.isEmpty() || !isNewerVersion(version, currentVersion)) {
            _available.value = null
            _latest.value = null
            return CheckOutcome.UpToDate(version.ifEmpty { currentVersion })
        }
        val checksums = release.assets
            .map { ReleaseAsset(it.name, it.downloadUrl, it.size) }
            .firstOrNull {
                feed.policy.allowsUrl(it.url) &&
                    it.name.startsWith("SHA256SUMS", ignoreCase = true) &&
                    it.name.endsWith(".txt", ignoreCase = true)
            }
        val pageUrl = release.htmlUrl.takeIf { feed.policy.allowsUrl(it) } ?: feed.releasesPageUrl
        val update = AvailableUpdate(version, pageUrl, apk = null, checksums = checksums, notes = trimNotes(release.body))
        _latest.value = update
        if (!ignoreDismissed) {
            val dismissed = runCatching { hostsStore.settingsOnce().dismissedUpdate }.getOrNull()
            if (dismissed == version) return CheckOutcome.Dismissed(version)
        }
        _available.value = update
        return CheckOutcome.Available(update)
    }

    /** Stop offering [version] automatically until a newer release appears. */
    suspend fun dismiss(version: String) {
        _available.value = null
        runCatching { hostsStore.setDismissedUpdate(version) }
    }

    private suspend fun fetchLatest(feed: UpdateFeed): GithubRelease? = withContext(Dispatchers.IO) {
        if (!feed.policy.allowsUrl(feed.latestReleaseUrl)) return@withContext null
        val request = Request.Builder()
            .url(feed.latestReleaseUrl)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", "DSH-Connect")
            .get()
            .build()
        runCatching {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    DesktopRuntime.logEvent("update check HTTP ${response.code}")
                    return@use null
                }
                val body = response.body?.string() ?: return@use null
                json.decodeFromString(GithubRelease.serializer(), body).takeIf { !it.draft }
            }
        }.onFailure {
            DesktopRuntime.logEvent("update check failed: ${it.javaClass.simpleName}")
        }.getOrNull()
    }

    sealed interface CheckOutcome {
        data class Available(val update: AvailableUpdate) : CheckOutcome
        data class UpToDate(val latest: String) : CheckOutcome
        data class Dismissed(val version: String) : CheckOutcome
        data object Unreachable : CheckOutcome
    }

    internal companion object {
        const val AUTO_CHECK_INTERVAL_MS = 6L * 60 * 60 * 1000
        const val DEV_VERSION = "0.0.0-dev"
    }
}
