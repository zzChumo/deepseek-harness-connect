package com.labteto.dshmobile.notify

import android.content.Context
import com.labteto.dshmobile.R
import com.labteto.dshmobile.desktop.DesktopRuntime
import dagger.hilt.android.qualifiers.ApplicationContext
import java.awt.EventQueue
import java.awt.GraphicsEnvironment
import java.awt.Image
import java.awt.SystemTray
import java.awt.TrayIcon
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.imageio.ImageIO
import javax.inject.Inject
import javax.inject.Singleton
import javax.swing.SwingUtilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** One desktop notification delivery request. */
internal data class DesktopNotificationPayload(
    val channel: String,
    val id: Int,
    val title: String,
    val text: String,
    val sessionId: String?,
    val actionLabel: String? = null,
)

/** Injectable delivery backend so tests can verify dispatch without invoking OS tools or AWT. */
internal interface DesktopNotificationBackend {
    fun deliver(payload: DesktopNotificationPayload, onClick: (String?) -> Unit)
    fun dispose() = Unit
}

internal fun notifySendUrgencyForChannel(channel: String): String = when (channel) {
    DshNotifications.CHANNEL_ACTION -> "critical"
    DshNotifications.CHANNEL_COMPLETIONS -> "normal"
    else -> "low"
}

internal fun gdbusUrgencyByteForChannel(channel: String): Int = when (channel) {
    DshNotifications.CHANNEL_ACTION -> 2
    DshNotifications.CHANNEL_COMPLETIONS -> 1
    else -> 0
}

internal fun trayMessageTypeForChannel(channel: String): TrayIcon.MessageType = when (channel) {
    DshNotifications.CHANNEL_ACTION -> TrayIcon.MessageType.WARNING
    DshNotifications.CHANNEL_CONNECTION -> TrayIcon.MessageType.NONE
    else -> TrayIcon.MessageType.INFO
}

/**
 * Escapes plain notification text for GNOME's notification body, which is rendered as Pango markup.
 * Windows system-tray text stays plain, so this is only applied in the Linux command builders.
 */
internal fun escapePangoMarkup(value: String): String =
    value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

/**
 * Escapes an arbitrary string as a GLib GVariant single-quoted string literal.
 */
internal fun formatGVariantString(value: String): String {
    val out = StringBuilder(value.length + 2)
    out.append('\'')
    for (ch in value) {
        when (ch) {
            '\\' -> out.append("\\\\")
            '\'' -> out.append("\\'")
            '\n' -> out.append("\\n")
            '\r' -> out.append("\\r")
            '\t' -> out.append("\\t")
            '\b' -> out.append("\\b")
            '\u000C' -> out.append("\\f")
            '\u000B' -> out.append("\\v")
            else -> out.append(ch)
        }
    }
    out.append('\'')
    return out.toString()
}

/**
 * Builds the `notify-send` command line for Linux desktops.
 * Always inserts `--` before [title] and [text] so messages beginning with `-` (such as shell
 * flags in bash approval prompts) are never parsed as options.
 */
internal fun buildNotifySendCommand(
    channel: String,
    title: String,
    text: String,
    iconPath: String? = null,
    appName: String = DshNotifications.APP_NAME,
): List<String> = buildList {
    add("notify-send")
    add("--app-name=$appName")
    add("--urgency=${notifySendUrgencyForChannel(channel)}")
    if (!iconPath.isNullOrBlank()) {
        add("--icon=$iconPath")
    }
    add("--")
    add(title)
    add(escapePangoMarkup(text))
}

/**
 * Builds the `gdbus call` command line for `org.freedesktop.Notifications.Notify` as a Linux
 * fallback when `notify-send` is unavailable. Always inserts `--` before the 8 method arguments
 * so `int32 -1` is never parsed as a CLI option.
 */
internal fun buildGdbusNotifyCommand(
    channel: String,
    title: String,
    text: String,
    iconPath: String? = null,
    appName: String = DshNotifications.APP_NAME,
): List<String> = listOf(
    "gdbus",
    "call",
    "--session",
    "--timeout",
    "5",
    "--dest",
    "org.freedesktop.Notifications",
    "--object-path",
    "/org/freedesktop/Notifications",
    "--method",
    "org.freedesktop.Notifications.Notify",
    "--",
    formatGVariantString(appName),
    "uint32 0",
    formatGVariantString(iconPath.orEmpty()),
    formatGVariantString(title),
    formatGVariantString(escapePangoMarkup(text)),
    "@as []",
    "@a{sv} {'urgency': <byte ${gdbusUrgencyByteForChannel(channel)}>}",
    "int32 -1",
)

/**
 * Desktop counterpart of upstream's `DshNotifications`.
 *
 * - Linux: prefers a persistent `libdbus-1` connection to `org.freedesktop.Notifications` (with a
 *   `"default"` action and `ActionInvoked` signal listener so clicking a notification restores the
 *   window and opens the target session); falls back to `notify-send` → `gdbus` → AWT [SystemTray]
 *   if `libdbus-1` or the session bus is unavailable.
 * - Windows (and other desktops): uses AWT [SystemTray] + [TrayIcon.displayMessage] (zero external
 *   dependencies, no console flash), restoring and focusing the window and opening the notified
 *   session on click.
 *
 * All platform failures are caught and logged to [DesktopRuntime.logEvent] so notifications can
 * never crash the app or fail in headless mode.
 */
@Singleton
class DshNotifications @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    internal var onNotificationClick: ((String?) -> Unit)? = null

    @Volatile
    internal var backend: DesktopNotificationBackend = PlatformDesktopNotificationBackend(ioScope)

    fun ensureChannels() = Unit

    fun canPost(): Boolean = true

    fun postSession(
        channel: String,
        id: Int,
        title: String,
        text: String,
        sessionId: String?,
        actionLabel: String? = null,
    ) {
        if (!canPost()) return
        dispatch(
            DesktopNotificationPayload(
                channel = channel,
                id = id,
                title = title,
                text = text,
                sessionId = sessionId,
                actionLabel = actionLabel,
            ),
        )
    }

    fun postUpdateAvailable(version: String) {
        if (!canPost()) return
        dispatch(
            DesktopNotificationPayload(
                channel = CHANNEL_UPDATES,
                id = UPDATE_NOTIFICATION_ID,
                title = context.getString(R.string.notif_update_title, version),
                text = context.getString(R.string.notif_update_text),
                sessionId = null,
                actionLabel = context.getString(R.string.notif_open),
            ),
        )
    }

    fun postRuntimeUpdate(id: Int, title: String, text: String) {
        if (!canPost()) return
        dispatch(
            DesktopNotificationPayload(
                channel = CHANNEL_RUNTIME_UPDATES,
                id = id,
                title = title,
                text = text,
                sessionId = null,
            ),
        )
    }

    /** Posts a visible test notification when the user taps the settings row. */
    fun postTestNotification() {
        ensureChannels()
        postSession(
            channel = CHANNEL_COMPLETIONS,
            id = TEST_NOTIFICATION_ID,
            title = context.getString(R.string.notif_test_title),
            text = context.getString(R.string.notif_test_text),
            sessionId = null,
        )
    }

    fun dispose() {
        runCatching { backend.dispose() }
            .onFailure { DesktopRuntime.logEvent("notification dispose failed: ${it.javaClass.simpleName}: ${it.message}") }
        runCatching { ioScope.cancel() }
    }

    private fun dispatch(payload: DesktopNotificationPayload) {
        val clickHandler: (String?) -> Unit = { sessionId -> onNotificationClick?.invoke(sessionId) }
        runCatching { backend.deliver(payload, clickHandler) }
            .onFailure { DesktopRuntime.logEvent("notification delivery failed: ${it.javaClass.simpleName}: ${it.message}") }
    }

    companion object {
        const val APP_NAME: String = "DSH Connect"
        const val CHANNEL_UPDATES: String = "updates"
        private const val UPDATE_NOTIFICATION_ID: Int = 0x0D5_0001
        const val TEST_NOTIFICATION_ID: Int = 0x0D5_0002
        const val CHANNEL_COMPLETIONS: String = "completions"
        const val CHANNEL_ACTION: String = "needs_action"
        const val CHANNEL_CONNECTION: String = "connection"
        const val CHANNEL_RUNTIME_UPDATES: String = "harness_updates"
        const val EXTRA_SESSION_ID: String = "dsh_session_id"

        /** Where a notification wants the app to open; [OPEN_RUNTIME_CONTROLS] is the only value so far. */
        const val EXTRA_OPEN: String = "dsh_open"
        const val OPEN_RUNTIME_CONTROLS: String = "runtime_controls"
    }
}

private data class LinuxCommandOutcome(
    val succeeded: Boolean,
    val output: String = "",
)

private class PlatformDesktopNotificationBackend(
    private val ioScope: CoroutineScope,
    private val isLinux: Boolean = System.getProperty("os.name", "").lowercase().contains("linux"),
) : DesktopNotificationBackend {

    private val trayLock = Any()
    private var trayIcon: TrayIcon? = null
    private val lastSessionId = AtomicReference<String?>(null)
    private val lastClickHandler = AtomicReference<((String?) -> Unit)?>(null)
    private val notifySendMissing = AtomicBoolean(false)
    private val gdbusMissing = AtomicBoolean(false)
    private val cachedIconPath: String? by lazy { cacheAppIconPng() }
    private val linuxDbusClient: LinuxDbusNotificationClient? =
        if (isLinux) LinuxDbusNotificationClient(ioScope) { cachedIconPath } else null

    @Volatile
    private var disposed = false

    override fun deliver(payload: DesktopNotificationPayload, onClick: (String?) -> Unit) {
        if (disposed) return
        lastSessionId.set(payload.sessionId)
        lastClickHandler.set(onClick)
        if (isLinux) {
            val fallback = { deliverLinuxCliFallback(payload) }
            val handedToDbus = linuxDbusClient?.tryDeliver(payload, onClick, fallback) == true
            if (!handedToDbus) {
                ioScope.launch { fallback() }
            }
        } else {
            trySystemTray(payload)
        }
    }

    private fun deliverLinuxCliFallback(payload: DesktopNotificationPayload) {
        if (disposed) return
        val notifySend = tryNotifySend(payload)
        if (notifySend.succeeded) {
            logBackend("notify-send", payload)
            return
        }
        val gdbus = tryGdbusNotify(payload)
        if (gdbus.succeeded) {
            logBackend("gdbus", payload, gdbus.output)
            return
        }
        trySystemTray(payload)
    }

    private fun logBackend(
        tool: String,
        payload: DesktopNotificationPayload,
        gdbusOutput: String? = null,
    ) {
        val result = gdbusOutput?.trim()?.takeIf { it.isNotEmpty() }?.let { " result=$it" }.orEmpty()
        DesktopRuntime.logEvent(
            "notification backend=$tool channel=${payload.channel} id=${payload.id} " +
                "session=${payload.sessionId.orEmpty()}$result",
        )
    }

    private fun tryNotifySend(payload: DesktopNotificationPayload): LinuxCommandOutcome {
        if (notifySendMissing.get()) return LinuxCommandOutcome(false)
        val cmd = buildNotifySendCommand(
            channel = payload.channel,
            title = payload.title,
            text = payload.text,
            iconPath = cachedIconPath,
        )
        return runLinuxCommand("notify-send", cmd, notifySendMissing)
    }

    private fun tryGdbusNotify(payload: DesktopNotificationPayload): LinuxCommandOutcome {
        if (gdbusMissing.get()) return LinuxCommandOutcome(false)
        val cmd = buildGdbusNotifyCommand(
            channel = payload.channel,
            title = payload.title,
            text = payload.text,
            iconPath = cachedIconPath,
        )
        return runLinuxCommand("gdbus", cmd, gdbusMissing)
    }

    private fun runLinuxCommand(
        toolName: String,
        cmd: List<String>,
        missingFlag: AtomicBoolean,
    ): LinuxCommandOutcome {
        val process = try {
            ProcessBuilder(cmd)
                .redirectErrorStream(true)
                .start()
        } catch (e: IOException) {
            if (missingFlag.compareAndSet(false, true)) {
                DesktopRuntime.logEvent("$toolName unavailable: ${e.javaClass.simpleName}: ${e.message}")
            }
            return LinuxCommandOutcome(false)
        } catch (e: Exception) {
            DesktopRuntime.logEvent("$toolName failed to start: ${e.javaClass.simpleName}: ${e.message}")
            return LinuxCommandOutcome(false)
        }
        return runCatching {
            val finished = process.waitFor(LINUX_NOTIFY_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            if (!finished) {
                process.destroyForcibly()
                DesktopRuntime.logEvent("$toolName timed out after ${LINUX_NOTIFY_TIMEOUT_SECONDS}s")
                return@runCatching LinuxCommandOutcome(false)
            }
            val exitCode = process.exitValue()
            val output = runCatching { process.inputStream.bufferedReader().readText().trim() }.getOrDefault("")
            if (exitCode != 0) {
                DesktopRuntime.logEvent(
                    "$toolName exited with $exitCode${if (output.isNotEmpty()) " (output ${output.length} chars)" else ""}",
                )
                return@runCatching LinuxCommandOutcome(false)
            }
            LinuxCommandOutcome(true, output)
        }.onFailure {
            DesktopRuntime.logEvent("$toolName failed: ${it.javaClass.simpleName}: ${it.message}")
        }.getOrDefault(LinuxCommandOutcome(false))
    }

    private fun trySystemTray(payload: DesktopNotificationPayload) {
        if (disposed) return
        val supported = runCatching {
            !GraphicsEnvironment.isHeadless() && SystemTray.isSupported()
        }.getOrDefault(false)
        if (!supported) {
            DesktopRuntime.logEvent("SystemTray unavailable; dropped notification id=${payload.id}")
            return
        }
        val show = {
            runCatching {
                if (disposed) return@runCatching
                val icon = ensureTrayIcon() ?: return@runCatching
                icon.displayMessage(payload.title, payload.text, trayMessageTypeForChannel(payload.channel))
                logBackend("SystemTray", payload)
            }.onFailure {
                DesktopRuntime.logEvent("SystemTray notification failed: ${it.javaClass.simpleName}: ${it.message}")
            }
        }
        if (EventQueue.isDispatchThread()) {
            show()
        } else {
            EventQueue.invokeLater { show() }
        }
    }

    private fun ensureTrayIcon(): TrayIcon? = synchronized(trayLock) {
        if (disposed) return null
        trayIcon?.let { return it }
        val image = loadAppIconImage() ?: return null
        val icon = TrayIcon(image, DshNotifications.APP_NAME).apply {
            isImageAutoSize = true
            addActionListener {
                lastClickHandler.get()?.invoke(lastSessionId.get())
            }
            addMouseListener(object : MouseAdapter() {
                override fun mouseClicked(e: MouseEvent) {
                    if (SwingUtilities.isLeftMouseButton(e)) {
                        lastClickHandler.get()?.invoke(lastSessionId.get())
                    }
                }
            })
        }
        return runCatching {
            SystemTray.getSystemTray().add(icon)
            trayIcon = icon
            icon
        }.onFailure {
            DesktopRuntime.logEvent("SystemTray.add failed: ${it.javaClass.simpleName}: ${it.message}")
        }.getOrNull()
    }

    override fun dispose() {
        disposed = true
        runCatching { linuxDbusClient?.dispose() }
        val iconToRemove = synchronized(trayLock) {
            val current = trayIcon
            trayIcon = null
            current
        } ?: return
        val remove = {
            runCatching {
                if (!GraphicsEnvironment.isHeadless() && SystemTray.isSupported()) {
                    SystemTray.getSystemTray().remove(iconToRemove)
                }
            }.onFailure {
                DesktopRuntime.logEvent("SystemTray.remove failed: ${it.javaClass.simpleName}: ${it.message}")
            }
        }
        if (EventQueue.isDispatchThread()) {
            remove()
        } else {
            // Wait synchronously on the EDT so shutdown does not exit before the Windows tray icon is removed.
            runCatching { EventQueue.invokeAndWait { remove() } }.onFailure { remove() }
        }
    }

    private fun loadAppIconImage(): Image? = runCatching {
        DshNotifications::class.java.getResourceAsStream(ICON_RESOURCE)?.use { stream ->
            ImageIO.read(stream)
        }
    }.onFailure {
        DesktopRuntime.logEvent("notification icon load failed: ${it.javaClass.simpleName}: ${it.message}")
    }.getOrNull()

    private fun cacheAppIconPng(): String? = runCatching {
        val target = File(DesktopRuntime.cacheDir, "dsh-connect-icon.png")
        if (target.isFile && target.length() > 0L) return@runCatching target.absolutePath
        val bytes = DshNotifications::class.java.getResourceAsStream(ICON_RESOURCE)?.use { it.readBytes() }
            ?: return@runCatching null
        target.parentFile?.mkdirs()
        target.writeBytes(bytes)
        target.absolutePath
    }.onFailure {
        DesktopRuntime.logEvent("notification icon cache failed: ${it.javaClass.simpleName}: ${it.message}")
    }.getOrNull()

    private companion object {
        const val ICON_RESOURCE = "/dsh-res/icon.png"
        const val LINUX_NOTIFY_TIMEOUT_SECONDS = 5L
    }
}
