package com.labteto.dshmobile.desktop

import androidx.compose.ui.SystemTheme
import com.sun.jna.Memory
import com.sun.jna.Platform
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.WinReg
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.jetbrains.skiko.SystemTheme as SkikoSystemTheme
import org.jetbrains.skiko.currentSystemTheme

/**
 * Abstraction for reading and observing OS light/dark appearance changes without coupling
 * [DesktopSystemTheme] or unit tests to Win32 / D-Bus / `gsettings`.
 */
internal interface SystemThemeSource {
    fun current(): SystemTheme
    fun start(onChanged: (SystemTheme) -> Unit)
    fun stop()
}

internal const val PORTAL_DESKTOP_BUS = "org.freedesktop.portal.Desktop"
internal const val PORTAL_DESKTOP_PATH = "/org/freedesktop/portal/desktop"
internal const val PORTAL_SETTINGS_IFACE = "org.freedesktop.portal.Settings"
internal const val PORTAL_APPEARANCE_NAMESPACE = "org.freedesktop.appearance"
internal const val PORTAL_COLOR_SCHEME_KEY = "color-scheme"
private const val PORTAL_SETTING_CHANGED_MATCH =
    "type='signal',interface='$PORTAL_SETTINGS_IFACE',member='SettingChanged'," +
        "arg0='$PORTAL_APPEARANCE_NAMESPACE',arg1='$PORTAL_COLOR_SCHEME_KEY'"

private const val WINDOWS_PERSONALIZE_KEY =
    "Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize"
private const val WINDOWS_APPS_USE_LIGHT_THEME = "AppsUseLightTheme"

/**
 * Maps an XDG Desktop Portal `org.freedesktop.appearance` / `color-scheme` uint32 value.
 * Per the portal spec: `1` = prefer dark, `2` = prefer light, `0` = no preference (`Unknown`).
 */
internal fun parsePortalColorScheme(value: Long?): SystemTheme = when (value) {
    1L -> SystemTheme.Dark
    2L -> SystemTheme.Light
    else -> SystemTheme.Unknown
}

/**
 * Maps Windows `HKCU\...\Themes\Personalize\AppsUseLightTheme` (`0` = dark, `1` = light).
 */
internal fun parseWindowsAppsUseLightTheme(value: Int?): SystemTheme = when (value) {
    0 -> SystemTheme.Dark
    1 -> SystemTheme.Light
    else -> SystemTheme.Unknown
}

/**
 * Maps `gsettings get org.gnome.desktop.interface color-scheme` output as a one-shot fallback
 * when the freedesktop portal is unavailable on Linux.
 */
internal fun parseGsettingsColorScheme(output: String?): SystemTheme {
    val normalized = output?.trim()
        ?.trim('\'', '"')
        ?.trim()
        ?.lowercase()
        ?: return SystemTheme.Unknown
    return when (normalized) {
        "prefer-dark" -> SystemTheme.Dark
        "prefer-light", "default" -> SystemTheme.Light
        else -> SystemTheme.Unknown
    }
}

/**
 * True when a Windows `WM_SETTINGCHANGE` `lParam` string signals a theme / color-set change.
 */
internal fun isImmersiveColorSetChange(settingName: String?): Boolean =
    settingName?.equals("ImmersiveColorSet", ignoreCase = true) == true

internal fun skikoThemeToCompose(theme: SkikoSystemTheme): SystemTheme = when (theme) {
    SkikoSystemTheme.DARK -> SystemTheme.Dark
    SkikoSystemTheme.LIGHT -> SystemTheme.Light
    SkikoSystemTheme.UNKNOWN -> SystemTheme.Unknown
}

/**
 * Parses an `org.freedesktop.portal.Settings.Read` reply body, recursively unwrapping variants
 * (`v(v(u))` or `v(u)`) to the underlying `uint32`. Returns `null` if the reply is malformed.
 */
internal fun parsePortalReadReply(lib: LinuxDbus.LibDbus, reply: Pointer): SystemTheme? {
    val iter = Memory(LinuxDbus.DBUS_ITER_SIZE)
    if (lib.dbus_message_iter_init(reply, iter) == 0) return null
    val raw = LinuxDbus.readUnwrappedUint32(lib, iter) ?: return null
    return parsePortalColorScheme(raw)
}

/**
 * Parses an `org.freedesktop.portal.Settings.SettingChanged` signal (`ssv`), strictly verifying
 * `namespace == "org.freedesktop.appearance"` and `key == "color-scheme"` and recursively
 * unwrapping `DBUS_TYPE_VARIANT` to `DBUS_TYPE_UINT32`.
 * Returns `null` if the message is not a matching color-scheme change signal.
 */
internal fun parsePortalSettingChanged(lib: LinuxDbus.LibDbus, msg: Pointer): SystemTheme? {
    if (lib.dbus_message_is_signal(msg, PORTAL_SETTINGS_IFACE, "SettingChanged") == 0) return null
    val iter = Memory(LinuxDbus.DBUS_ITER_SIZE)
    if (lib.dbus_message_iter_init(msg, iter) == 0) return null
    val namespace = LinuxDbus.readString(lib, iter) ?: return null
    if (namespace != PORTAL_APPEARANCE_NAMESPACE) return null
    if (lib.dbus_message_iter_next(iter) == 0) return null
    val key = LinuxDbus.readString(lib, iter) ?: return null
    if (key != PORTAL_COLOR_SCHEME_KEY) return null
    if (lib.dbus_message_iter_next(iter) == 0) return null
    val raw = LinuxDbus.readUnwrappedUint32(lib, iter) ?: return null
    return parsePortalColorScheme(raw)
}

/**
 * Live desktop OS theme tracker.
 *
 * Compose Multiplatform / Skiko only reads the OS light/dark theme once into `LocalSystemTheme`'s
 * static default and registers no runtime listeners on either Windows or Linux (and Skiko on Linux
 * hardcodes `libdbus-1.so`, missing `libdbus-1.so.3`). Providing [state] via `LocalSystemTheme`
 * updates `DshTheme`, `WindowChrome`, `AppRoot`, and `WindowsWindowEffects` in the same frame.
 */
internal object DesktopSystemTheme {

    private val lock = Any()
    private val _state = MutableStateFlow(readSkikoThemeSafely())
    val state: StateFlow<SystemTheme> = _state.asStateFlow()

    @Volatile
    internal var sourceFactory: () -> SystemThemeSource = { createPlatformSystemThemeSource() }

    private var activeSource: SystemThemeSource? = null
    private var refreshExecutor: ExecutorService? = null

    fun start() {
        val source = synchronized(lock) {
            if (activeSource != null) return
            val created = sourceFactory()
            activeSource = created
            created
        }
        val initial = runCatching { source.current() }.getOrDefault(SystemTheme.Unknown)
        if (initial != SystemTheme.Unknown) {
            _state.value = initial
        }
        runCatching {
            source.start { theme ->
                _state.value = theme
            }
        }.onFailure {
            DesktopRuntime.logEvent("system theme listener start failed: ${it.javaClass.simpleName}: ${it.message}")
        }
    }

    fun stop() {
        val (source, executor) = synchronized(lock) {
            val s = activeSource
            val e = refreshExecutor
            activeSource = null
            refreshExecutor = null
            s to e
        }
        runCatching { source?.stop() }
        runCatching { executor?.shutdownNow() }
    }

    fun refreshFromPlatform() {
        val source = synchronized(lock) { activeSource } ?: return
        val next = runCatching { source.current() }.getOrDefault(SystemTheme.Unknown)
        if (next != SystemTheme.Unknown) {
            _state.value = next
        }
    }

    /** Non-blocking refresh entrypoint for Win32 `WndProc` (`WM_SETTINGCHANGE`). */
    fun refreshFromPlatformAsync() {
        val executor = synchronized(lock) {
            if (activeSource == null) return
            refreshExecutor ?: Executors.newSingleThreadExecutor { r ->
                Thread(r, "dsh-theme-refresh").apply { isDaemon = true }
            }.also { refreshExecutor = it }
        }
        runCatching {
            executor.execute { refreshFromPlatform() }
        }
    }

    internal fun resetForTest(initial: SystemTheme = SystemTheme.Unknown) {
        stop()
        _state.value = initial
    }

    private fun readSkikoThemeSafely(): SystemTheme =
        runCatching { skikoThemeToCompose(currentSystemTheme) }
            .getOrDefault(SystemTheme.Unknown)

    private fun createPlatformSystemThemeSource(): SystemThemeSource = when {
        Platform.isWindows() -> WindowsSystemThemeSource()
        Platform.isLinux() -> LinuxSystemThemeSource()
        else -> NoOpSystemThemeSource()
    }
}

private class NoOpSystemThemeSource : SystemThemeSource {
    override fun current(): SystemTheme =
        runCatching { skikoThemeToCompose(currentSystemTheme) }
            .getOrDefault(SystemTheme.Unknown)

    override fun start(onChanged: (SystemTheme) -> Unit) = Unit
    override fun stop() = Unit
}

private class WindowsSystemThemeSource : SystemThemeSource {
    override fun current(): SystemTheme = runCatching {
        if (!Advapi32Util.registryValueExists(
                WinReg.HKEY_CURRENT_USER,
                WINDOWS_PERSONALIZE_KEY,
                WINDOWS_APPS_USE_LIGHT_THEME,
            )
        ) {
            return@runCatching SystemTheme.Unknown
        }
        val value = Advapi32Util.registryGetIntValue(
            WinReg.HKEY_CURRENT_USER,
            WINDOWS_PERSONALIZE_KEY,
            WINDOWS_APPS_USE_LIGHT_THEME,
        )
        parseWindowsAppsUseLightTheme(value)
    }.onFailure {
        DesktopRuntime.logEvent("windows theme read failed: ${it.javaClass.simpleName}: ${it.message}")
    }.getOrDefault(SystemTheme.Unknown)

    override fun start(onChanged: (SystemTheme) -> Unit) = Unit
    override fun stop() = Unit
}

private class LinuxSystemThemeSource : SystemThemeSource {
    private val stopped = AtomicBoolean(false)

    @Volatile
    private var workerThread: Thread? = null

    override fun current(): SystemTheme = SystemTheme.Unknown

    override fun start(onChanged: (SystemTheme) -> Unit) {
        stopped.set(false)
        val initialReady = CountDownLatch(1)
        val thread = Thread({
            val lib = LinuxDbus.loadedLib
            if (lib == null) {
                DesktopRuntime.logEvent("libdbus-1 unavailable for theme tracking; trying gsettings once")
                tryGsettingsFallback()?.let(onChanged)
                initialReady.countDown()
                return@Thread
            }
            var conn: Pointer? = null
            try {
                conn = LinuxDbus.openSessionBus(
                    lib = lib,
                    matchRules = listOf(PORTAL_SETTING_CHANGED_MATCH),
                    logTag = "libdbus-theme",
                )
                if (conn == null) {
                    tryGsettingsFallback()?.let(onChanged)
                    initialReady.countDown()
                    return@Thread
                }
                val initial = readPortalColorScheme(lib, conn)
                if (initial != null) {
                    DesktopRuntime.logEvent("system theme initial portal=$initial")
                    onChanged(initial)
                } else {
                    tryGsettingsFallback()?.let { fallback ->
                        DesktopRuntime.logEvent("system theme initial gsettings=$fallback")
                        onChanged(fallback)
                    }
                }
                initialReady.countDown()

                while (!stopped.get()) {
                    val ok = lib.dbus_connection_read_write(conn, DBUS_POLL_TIMEOUT_MS) != 0
                    drainSignals(lib, conn, onChanged)
                    if (!ok || lib.dbus_connection_get_is_connected(conn) == 0) {
                        DesktopRuntime.logEvent("libdbus-theme session connection disconnected")
                        break
                    }
                }
            } catch (t: Throwable) {
                if (!stopped.get()) {
                    DesktopRuntime.logEvent(
                        "libdbus-theme loop failed: ${t.javaClass.simpleName}: ${t.message}",
                    )
                }
            } finally {
                initialReady.countDown()
                LinuxDbus.closeConnection(lib, conn)
            }
        }, "dsh-dbus-theme").apply {
            isDaemon = true
        }
        workerThread = thread
        thread.start()
        // Wait briefly for the initial portal read so the first Compose frame avoids a light->dark flash.
        runCatching { initialReady.await(INITIAL_READ_WAIT_MS, TimeUnit.MILLISECONDS) }
    }

    override fun stop() {
        stopped.set(true)
        val thread = workerThread
        workerThread = null
        if (thread != null && thread.isAlive && thread !== Thread.currentThread()) {
            thread.interrupt()
            runCatching { thread.join(STOP_JOIN_TIMEOUT_MS) }
        }
    }

    private fun readPortalColorScheme(lib: LinuxDbus.LibDbus, conn: Pointer): SystemTheme? {
        val msg = lib.dbus_message_new_method_call(
            PORTAL_DESKTOP_BUS,
            PORTAL_DESKTOP_PATH,
            PORTAL_SETTINGS_IFACE,
            "Read",
        ) ?: return null
        val err = Memory(LinuxDbus.DBUS_ERROR_SIZE)
        lib.dbus_error_init(err)
        var reply: Pointer? = null
        try {
            val iter = Memory(LinuxDbus.DBUS_ITER_SIZE)
            lib.dbus_message_iter_init_append(msg, iter)
            if (!LinuxDbus.appendString(lib, iter, PORTAL_APPEARANCE_NAMESPACE) ||
                !LinuxDbus.appendString(lib, iter, PORTAL_COLOR_SCHEME_KEY)
            ) {
                return null
            }
            reply = lib.dbus_connection_send_with_reply_and_block(conn, msg, PORTAL_READ_TIMEOUT_MS, err)
            if (reply == null || lib.dbus_error_is_set(err) != 0) {
                DesktopRuntime.logEvent("portal Settings.Read failed: ${LinuxDbus.readErrorMessage(err)}")
                return null
            }
            return parsePortalReadReply(lib, reply)
        } finally {
            if (reply != null) lib.dbus_message_unref(reply)
            lib.dbus_message_unref(msg)
            lib.dbus_error_free(err)
        }
    }

    private fun drainSignals(
        lib: LinuxDbus.LibDbus,
        conn: Pointer,
        onChanged: (SystemTheme) -> Unit,
    ) {
        while (!stopped.get()) {
            val msg = lib.dbus_connection_pop_message(conn) ?: break
            try {
                parsePortalSettingChanged(lib, msg)?.let { next ->
                    DesktopRuntime.logEvent("system theme changed portal=$next")
                    onChanged(next)
                }
            } finally {
                lib.dbus_message_unref(msg)
            }
        }
    }

    private fun tryGsettingsFallback(): SystemTheme? = runCatching {
        val process = ProcessBuilder(
            "gsettings",
            "get",
            "org.gnome.desktop.interface",
            "color-scheme",
        ).redirectErrorStream(true).start()
        val finished = process.waitFor(GSETTINGS_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        if (!finished) {
            process.destroyForcibly()
            DesktopRuntime.logEvent("gsettings color-scheme timed out")
            return@runCatching null
        }
        if (process.exitValue() != 0) return@runCatching null
        val output = process.inputStream.bufferedReader().readText()
        parseGsettingsColorScheme(output).takeIf { it != SystemTheme.Unknown }
    }.onFailure {
        DesktopRuntime.logEvent("gsettings color-scheme unavailable: ${it.javaClass.simpleName}: ${it.message}")
    }.getOrNull()

    private companion object {
        const val DBUS_POLL_TIMEOUT_MS = 250
        const val PORTAL_READ_TIMEOUT_MS = 1_500
        const val INITIAL_READ_WAIT_MS = 250L
        const val STOP_JOIN_TIMEOUT_MS = 350L
        const val GSETTINGS_TIMEOUT_SECONDS = 2L
    }
}
