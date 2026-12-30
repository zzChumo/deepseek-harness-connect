package com.labteto.dshmobile.update

import com.labteto.dshmobile.BuildConfig
import com.labteto.dshmobile.connection.HostsStore
import com.labteto.dshmobile.desktop.DesktopRuntime
import com.labteto.dshmobile.distribution.BackgroundChecks
import com.labteto.dshmobile.notify.DshNotifications
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Properties
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Small synchronous key-value store for updater flags (`background_check_at`, `notified_version`).
 * Mirrors upstream's `UpdaterPrefs` interface and stays injectable for unit tests.
 */
interface UpdaterPrefs {
    fun getString(key: String): String?
    fun putString(key: String, value: String?)
    fun getLong(key: String): Long
    fun putLong(key: String, value: Long)
}

/** File-backed [UpdaterPrefs] persisted under [DesktopRuntime.appDataDir] via atomic replacement. */
@Singleton
class DesktopUpdaterPrefs internal constructor(
    private val file: File,
) : UpdaterPrefs {

    @Inject
    constructor() : this(File(DesktopRuntime.appDataDir, "dsh_updater.properties"))

    private val lock = Any()
    private val props = Properties()

    init {
        loadLocked()
    }

    override fun getString(key: String): String? = synchronized(lock) {
        props.getProperty(key)
    }

    override fun putString(key: String, value: String?) = synchronized(lock) {
        if (value == null) props.remove(key) else props.setProperty(key, value)
        persistLocked()
    }

    override fun getLong(key: String): Long = synchronized(lock) {
        props.getProperty(key)?.toLongOrNull() ?: 0L
    }

    override fun putLong(key: String, value: Long) = synchronized(lock) {
        props.setProperty(key, value.toString())
        persistLocked()
    }

    private fun loadLocked() {
        if (!file.isFile) return
        runCatching {
            file.bufferedReader(Charsets.UTF_8).use { props.load(it) }
        }.onFailure {
            DesktopRuntime.logEvent("updater prefs load failed: ${it.javaClass.simpleName}: ${it.message}")
        }
    }

    private fun persistLocked() {
        runCatching {
            val parent = file.parentFile
            parent?.mkdirs()
            val tmp = File(parent ?: File("."), "${file.name}.tmp")
            tmp.bufferedWriter(Charsets.UTF_8).use { writer ->
                props.store(writer, null)
            }
            try {
                Files.move(
                    tmp.toPath(),
                    file.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } catch (_: Exception) {
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        }.onFailure {
            DesktopRuntime.logEvent("updater prefs save failed: ${it.javaClass.simpleName}: ${it.message}")
        }
    }
}

/**
 * Should the background check run now? Once a day at most, and never when the clock went
 * backwards past the last run (a changed time zone or a reset clock should not hold it off for a day).
 */
internal fun backgroundCheckDue(
    nowMs: Long,
    lastRunMs: Long,
    intervalMs: Long = BackgroundUpdateCheck.INTERVAL_MS,
): Boolean = lastRunMs <= 0 || nowMs < lastRunMs || nowMs - lastRunMs >= intervalMs

/**
 * Desktop counterpart of upstream's `BackgroundUpdateCheck`.
 *
 * Checks for a newer GitHub Release at most once a day when both "Check for updates" and
 * "Notify me about new app versions" are enabled, respects dismissed releases, skips unversioned
 * `0.0.0-dev` builds, and posts a system notification at most once per release.
 */
@Singleton
class BackgroundUpdateCheck @Inject constructor(
    private val hostsStore: HostsStore,
    private val checker: UpdateChecker,
    private val notifications: DshNotifications,
    private val prefs: UpdaterPrefs,
) : BackgroundChecks {

    private val runMutex = Mutex()

    override suspend fun runIfDue() = runIfDue(
        nowMs = System.currentTimeMillis(),
        currentVersion = BuildConfig.VERSION_NAME,
    )

    suspend fun runIfDue(
        nowMs: Long = System.currentTimeMillis(),
        currentVersion: String = BuildConfig.VERSION_NAME,
    ) = runMutex.withLock {
        if (currentVersion == UpdateChecker.DEV_VERSION) return@withLock
        val settings = runCatching { hostsStore.settingsOnce() }.getOrNull() ?: return@withLock
        if (!settings.updateCheckEnabled || !settings.updateNotifyEnabled) return@withLock
        if (!backgroundCheckDue(nowMs, prefs.getLong(KEY_LAST_RUN))) return@withLock

        val outcome = checker.checkInBackground(currentVersion)
        // Do not lock out checks for 24h when offline/unreachable; the next periodic tick retries.
        if (outcome == UpdateChecker.CheckOutcome.Unreachable) return@withLock
        prefs.putLong(KEY_LAST_RUN, nowMs)

        val update = (outcome as? UpdateChecker.CheckOutcome.Available)?.update ?: return@withLock
        if (prefs.getString(KEY_NOTIFIED) == update.version) return@withLock
        notifications.postUpdateAvailable(update.version)
        prefs.putString(KEY_NOTIFIED, update.version)
        DesktopRuntime.logEvent("background update notification posted version=${update.version}")
    }

    companion object {
        const val INTERVAL_MS = 24L * 60 * 60 * 1000
        internal const val KEY_LAST_RUN = "background_check_at"
        internal const val KEY_NOTIFIED = "notified_version"
    }
}

/**
 * Periodic desktop driver replacing Android's `KeepAliveWorker` hook for [BackgroundUpdateCheck].
 *
 * - Runs a lightweight 15-minute wake loop (actual network requests remain rate-limited to once
 *   per 24 hours by [BackgroundUpdateCheck]).
 * - Reacts immediately when the user turns on "Notify me about new app versions" in Settings.
 */
@Singleton
class DesktopBackgroundUpdateScheduler @Inject constructor(
    private val hostsStore: HostsStore,
    private val backgroundUpdateCheck: BackgroundUpdateCheck,
) {
    private val started = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    internal var initialDelayMs: Long = DEFAULT_INITIAL_DELAY_MS

    @Volatile
    internal var pollIntervalMs: Long = DEFAULT_POLL_INTERVAL_MS

    @Volatile
    internal var currentVersionProvider: () -> String = { BuildConfig.VERSION_NAME }

    fun start() {
        if (!started.compareAndSet(false, true)) return
        scope.launch {
            var initialized = false
            var prevEnabled = false
            try {
                hostsStore.settings
                    .map { it.updateCheckEnabled && it.updateNotifyEnabled }
                    .distinctUntilChanged()
                    .collect { enabled ->
                        val first = !initialized
                        initialized = true
                        val turnedOn = enabled && !prevEnabled
                        prevEnabled = enabled
                        if (enabled && (first || turnedOn)) {
                            if (first && initialDelayMs > 0L) {
                                delay(initialDelayMs)
                            }
                            runCatching {
                                backgroundUpdateCheck.runIfDue(currentVersion = currentVersionProvider())
                            }
                                .onFailure {
                                    DesktopRuntime.logEvent(
                                        "background update check failed: ${it.javaClass.simpleName}: ${it.message}",
                                    )
                                }
                        }
                    }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                DesktopRuntime.logEvent(
                    "background update settings watcher failed: ${t.javaClass.simpleName}: ${t.message}",
                )
            }
        }
        scope.launch {
            try {
                while (true) {
                    delay(pollIntervalMs)
                    runCatching {
                        backgroundUpdateCheck.runIfDue(currentVersion = currentVersionProvider())
                    }
                        .onFailure {
                            DesktopRuntime.logEvent(
                                "periodic background update check failed: ${it.javaClass.simpleName}: ${it.message}",
                            )
                        }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                DesktopRuntime.logEvent(
                    "periodic background update loop failed: ${t.javaClass.simpleName}: ${t.message}",
                )
            }
        }
    }

    fun stop() {
        scope.cancel()
    }

    companion object {
        private const val DEFAULT_INITIAL_DELAY_MS = 3_000L
        private const val DEFAULT_POLL_INTERVAL_MS = 15L * 60 * 1000
    }
}
