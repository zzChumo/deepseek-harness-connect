package com.labteto.dshmobile.notify

import com.labteto.dshmobile.desktop.DesktopRuntime
import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.ByteByReference
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Tracks active Linux D-Bus notification IDs mapped to their click targets.
 *
 * Keeps a short grace cache for closed notifications so daemons that emit `NotificationClosed`
 * slightly before `ActionInvoked` still route clicks to the right session without unbounded growth.
 */
internal class NotificationClickRegistry(
    private val maxActive: Int = 64,
    private val maxRecentlyClosed: Int = 16,
    private val closedGraceMs: Long = 5_000L,
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    internal data class Entry(
        val sessionId: String?,
        val onClick: (String?) -> Unit,
    )

    private data class ClosedEntry(
        val entry: Entry,
        val closedAtMs: Long,
    )

    private val lock = Any()
    private val active = LinkedHashMap<Int, Entry>()
    private val recentlyClosed = LinkedHashMap<Int, ClosedEntry>()

    fun register(serverId: Int, sessionId: String?, onClick: (String?) -> Unit) {
        if (serverId == 0) return
        synchronized(lock) {
            recentlyClosed.remove(serverId)
            active.remove(serverId)
            active[serverId] = Entry(sessionId, onClick)
            while (active.size > maxActive) {
                val oldestKey = active.entries.firstOrNull()?.key ?: break
                active.remove(oldestKey)
            }
        }
    }

    fun consumeAction(serverId: Int): Entry? {
        if (serverId == 0) return null
        val now = nowMs()
        synchronized(lock) {
            active.remove(serverId)?.let { return it }
            pruneClosedLocked(now)
            val closed = recentlyClosed.remove(serverId) ?: return null
            return if (now - closed.closedAtMs in 0L..closedGraceMs) closed.entry else null
        }
    }

    fun markClosed(serverId: Int) {
        if (serverId == 0) return
        val now = nowMs()
        synchronized(lock) {
            pruneClosedLocked(now)
            val entry = active.remove(serverId) ?: return
            recentlyClosed[serverId] = ClosedEntry(entry, now)
            while (recentlyClosed.size > maxRecentlyClosed) {
                val oldestKey = recentlyClosed.entries.firstOrNull()?.key ?: break
                recentlyClosed.remove(oldestKey)
            }
        }
    }

    fun clear() {
        synchronized(lock) {
            active.clear()
            recentlyClosed.clear()
        }
    }

    private fun pruneClosedLocked(now: Long) {
        val it = recentlyClosed.entries.iterator()
        while (it.hasNext()) {
            val closedAt = it.next().value.closedAtMs
            if (now - closedAt !in 0L..closedGraceMs) {
                it.remove()
            }
        }
    }
}

/**
 * Persistent Linux freedesktop D-Bus (`org.freedesktop.Notifications`) notification client backed
 * by JNA `libdbus-1.so.3`.
 *
 * Compared to short-lived `notify-send` / `gdbus` invocations:
 * - Keeps a single persistent session-bus connection on a dedicated daemon thread, avoiding
 *   GNOME Shell #9334 disconnects and allowing `ActionInvoked` clicks to be received.
 * - Attaches the standard `"default"` action so clicking the notification banner brings the app
 *   to the foreground and opens the notified session.
 * - Falls back cleanly via `onFallback` when `libdbus-1` or the session bus is unavailable.
 */
internal class LinuxDbusNotificationClient(
    private val ioScope: CoroutineScope,
    private val cachedIconPath: () -> String?,
) {
    internal interface LibDbus : Library {
        fun dbus_error_init(error: Pointer)
        fun dbus_error_free(error: Pointer)
        fun dbus_error_is_set(error: Pointer): Int

        fun dbus_bus_get_private(type: Int, error: Pointer): Pointer?
        fun dbus_bus_add_match(connection: Pointer, rule: String, error: Pointer)

        fun dbus_connection_set_exit_on_disconnect(connection: Pointer, exitOnDisconnect: Int)
        fun dbus_connection_get_is_connected(connection: Pointer): Int
        fun dbus_connection_read_write(connection: Pointer, timeoutMilliseconds: Int): Int
        fun dbus_connection_pop_message(connection: Pointer): Pointer?
        fun dbus_connection_send_with_reply_and_block(
            connection: Pointer,
            message: Pointer,
            timeoutMilliseconds: Int,
            error: Pointer,
        ): Pointer?
        fun dbus_connection_close(connection: Pointer)
        fun dbus_connection_unref(connection: Pointer)

        fun dbus_message_new_method_call(
            busName: String?,
            path: String,
            iface: String?,
            method: String,
        ): Pointer?
        fun dbus_message_new_signal(path: String, iface: String, name: String): Pointer?
        fun dbus_message_is_signal(message: Pointer, iface: String, signalName: String): Int
        fun dbus_message_get_signature(message: Pointer): String?
        fun dbus_message_unref(message: Pointer)

        fun dbus_message_iter_init(message: Pointer, iter: Pointer): Int
        fun dbus_message_iter_init_append(message: Pointer, iter: Pointer)
        fun dbus_message_iter_append_basic(iter: Pointer, type: Int, value: Pointer): Int
        fun dbus_message_iter_open_container(
            iter: Pointer,
            type: Int,
            containedSignature: String?,
            sub: Pointer,
        ): Int
        fun dbus_message_iter_close_container(iter: Pointer, sub: Pointer): Int
        fun dbus_message_iter_get_arg_type(iter: Pointer): Int
        fun dbus_message_iter_get_basic(iter: Pointer, value: Pointer)
        fun dbus_message_iter_next(iter: Pointer): Int
    }

    internal data class ActionInvokedSignal(val id: Int, val actionKey: String)

    private data class PendingSend(
        val payload: DesktopNotificationPayload,
        val onClick: (String?) -> Unit,
        val onFallback: () -> Unit,
    )

    private val queue = ConcurrentLinkedQueue<PendingSend>()
    private val registry = NotificationClickRegistry()
    private val started = AtomicBoolean(false)
    private val unavailable = AtomicBoolean(false)

    @Volatile
    private var disposed = false

    @Volatile
    private var workerThread: Thread? = null

    /**
     * Enqueues [payload] for persistent D-Bus delivery. Returns `false` synchronously if libdbus
     * is already known to be unavailable or disposed; otherwise delivery runs on the dedicated
     * D-Bus thread and invokes [onFallback] if the bus call fails.
     */
    fun tryDeliver(
        payload: DesktopNotificationPayload,
        onClick: (String?) -> Unit,
        onFallback: () -> Unit,
    ): Boolean {
        if (disposed || unavailable.get()) return false
        val lib = loadedLib ?: run {
            if (unavailable.compareAndSet(false, true)) {
                DesktopRuntime.logEvent("libdbus-1 unavailable; falling back to CLI notifications")
            }
            return false
        }
        queue.add(PendingSend(payload, onClick, onFallback))
        ensureWorkerStarted(lib)
        return true
    }

    fun dispose() {
        disposed = true
        registry.clear()
        queue.clear()
        val thread = workerThread
        if (thread != null && thread.isAlive && thread !== Thread.currentThread()) {
            thread.interrupt()
            runCatching { thread.join(DISPOSE_JOIN_TIMEOUT_MS) }
        }
    }

    private fun ensureWorkerStarted(lib: LibDbus) {
        if (!started.compareAndSet(false, true)) return
        val thread = Thread({ runEventLoop(lib) }, "dsh-dbus-notify").apply {
            isDaemon = true
        }
        workerThread = thread
        thread.start()
    }

    private fun runEventLoop(lib: LibDbus) {
        var conn: Pointer? = null
        try {
            while (!disposed) {
                if (conn == null && queue.isNotEmpty()) {
                    conn = openSessionBus(lib)
                    if (conn == null) {
                        unavailable.set(true)
                        drainQueueToFallback()
                        return
                    }
                }
                while (!disposed) {
                    val req = queue.poll() ?: break
                    val activeConn = conn
                    if (activeConn == null || lib.dbus_connection_get_is_connected(activeConn) == 0) {
                        closeConnection(lib, activeConn)
                        conn = openSessionBus(lib)
                    }
                    val current = conn
                    if (current == null) {
                        invokeFallbackAsync(req)
                        continue
                    }
                    val serverId = sendNotify(lib, current, req.payload, cachedIconPath())
                    if (serverId != null) {
                        if (serverId != 0) {
                            registry.register(serverId, req.payload.sessionId, req.onClick)
                        }
                        DesktopRuntime.logEvent(
                            "notification backend=libdbus channel=${req.payload.channel} " +
                                "id=${req.payload.id} serverId=$serverId session=${req.payload.sessionId.orEmpty()}",
                        )
                    } else {
                        if (lib.dbus_connection_get_is_connected(current) == 0) {
                            closeConnection(lib, current)
                            conn = null
                        }
                        invokeFallbackAsync(req)
                    }
                }

                val activeConn = conn
                if (activeConn != null) {
                    val ok = lib.dbus_connection_read_write(activeConn, POLL_TIMEOUT_MS) != 0
                    drainIncomingSignals(lib, activeConn)
                    if (!ok || lib.dbus_connection_get_is_connected(activeConn) == 0) {
                        DesktopRuntime.logEvent("libdbus session connection disconnected")
                        closeConnection(lib, activeConn)
                        conn = null
                    }
                } else {
                    try {
                        Thread.sleep(IDLE_SLEEP_MS)
                    } catch (_: InterruptedException) {
                        // Wake up to check `disposed` or newly queued sends.
                    }
                }
            }
        } catch (t: Throwable) {
            if (!disposed) {
                DesktopRuntime.logEvent(
                    "libdbus notification loop failed: ${t.javaClass.simpleName}: ${t.message}",
                )
                unavailable.set(true)
                drainQueueToFallback()
            }
        } finally {
            closeConnection(lib, conn)
            started.set(false)
            if (!disposed && !unavailable.get() && queue.isNotEmpty()) {
                ensureWorkerStarted(lib)
            }
        }
    }

    private fun drainIncomingSignals(lib: LibDbus, conn: Pointer) {
        while (!disposed) {
            val msg = lib.dbus_connection_pop_message(conn) ?: break
            try {
                parseActionInvoked(lib, msg)?.let { signal ->
                    val entry = registry.consumeAction(signal.id)
                    if (entry != null) {
                        DesktopRuntime.logEvent(
                            "notification clicked backend=libdbus serverId=${signal.id} " +
                                "action=${signal.actionKey} session=${entry.sessionId.orEmpty()}",
                        )
                        ioScope.launch {
                            runCatching { entry.onClick(entry.sessionId) }
                                .onFailure {
                                    DesktopRuntime.logEvent(
                                        "notification click handler failed: ${it.javaClass.simpleName}: ${it.message}",
                                    )
                                }
                        }
                    }
                }
                parseNotificationClosed(lib, msg)?.let { closedId ->
                    registry.markClosed(closedId)
                }
            } finally {
                lib.dbus_message_unref(msg)
            }
        }
    }

    private fun drainQueueToFallback() {
        while (true) {
            val req = queue.poll() ?: break
            invokeFallbackAsync(req)
        }
    }

    private fun invokeFallbackAsync(req: PendingSend) {
        if (disposed) return
        ioScope.launch {
            if (!disposed) req.onFallback()
        }
    }

    companion object {
        private const val DBUS_BUS_SESSION = 0
        private const val DBUS_TYPE_BYTE = 'y'.code
        private const val DBUS_TYPE_INT32 = 'i'.code
        private const val DBUS_TYPE_UINT32 = 'u'.code
        private const val DBUS_TYPE_STRING = 's'.code
        private const val DBUS_TYPE_ARRAY = 'a'.code
        private const val DBUS_TYPE_VARIANT = 'v'.code
        private const val DBUS_TYPE_DICT_ENTRY = 'e'.code

        private const val NOTIFICATIONS_BUS = "org.freedesktop.Notifications"
        private const val NOTIFICATIONS_PATH = "/org/freedesktop/Notifications"
        private const val NOTIFICATIONS_IFACE = "org.freedesktop.Notifications"
        private const val ACTION_INVOKED_MATCH =
            "type='signal',interface='org.freedesktop.Notifications',member='ActionInvoked'"
        private const val NOTIFICATION_CLOSED_MATCH =
            "type='signal',interface='org.freedesktop.Notifications',member='NotificationClosed'"

        private const val DBUS_ERROR_SIZE = 128L
        private const val DBUS_ITER_SIZE = 256L
        private const val NOTIFY_REPLY_TIMEOUT_MS = 5_000
        private const val POLL_TIMEOUT_MS = 50
        private const val IDLE_SLEEP_MS = 100L
        private const val DISPOSE_JOIN_TIMEOUT_MS = 300L
        private const val DEFAULT_ACTION_KEY = "default"
        private const val DEFAULT_ACTION_LABEL = "Open"

        internal val loadedLib: LibDbus? by lazy {
            runCatching { Native.load("dbus-1", LibDbus::class.java) }.getOrNull()
                ?: runCatching { Native.load("libdbus-1.so.3", LibDbus::class.java) }.getOrNull()
        }

        private fun openSessionBus(lib: LibDbus): Pointer? {
            val err = Memory(DBUS_ERROR_SIZE)
            lib.dbus_error_init(err)
            try {
                val conn = lib.dbus_bus_get_private(DBUS_BUS_SESSION, err)
                if (conn == null || lib.dbus_error_is_set(err) != 0) {
                    DesktopRuntime.logEvent("libdbus session bus connect failed: ${readErrorMessage(err)}")
                    closeConnection(lib, conn)
                    return null
                }
                // Critical: never let libdbus call _exit(1) if the session bus restarts.
                lib.dbus_connection_set_exit_on_disconnect(conn, 0)
                lib.dbus_bus_add_match(conn, ACTION_INVOKED_MATCH, err)
                if (lib.dbus_error_is_set(err) != 0) {
                    DesktopRuntime.logEvent("libdbus add_match ActionInvoked failed: ${readErrorMessage(err)}")
                    lib.dbus_error_free(err)
                    lib.dbus_error_init(err)
                }
                lib.dbus_bus_add_match(conn, NOTIFICATION_CLOSED_MATCH, err)
                if (lib.dbus_error_is_set(err) != 0) {
                    DesktopRuntime.logEvent("libdbus add_match NotificationClosed failed: ${readErrorMessage(err)}")
                    lib.dbus_error_free(err)
                    lib.dbus_error_init(err)
                }
                return conn
            } finally {
                lib.dbus_error_free(err)
            }
        }

        private fun closeConnection(lib: LibDbus, conn: Pointer?) {
            if (conn == null) return
            runCatching { lib.dbus_connection_close(conn) }
            runCatching { lib.dbus_connection_unref(conn) }
        }

        internal fun buildNotifyMessage(
            lib: LibDbus,
            payload: DesktopNotificationPayload,
            iconPath: String?,
            appName: String = DshNotifications.APP_NAME,
        ): Pointer? {
            val msg = lib.dbus_message_new_method_call(
                NOTIFICATIONS_BUS,
                NOTIFICATIONS_PATH,
                NOTIFICATIONS_IFACE,
                "Notify",
            ) ?: return null
            val iter = Memory(DBUS_ITER_SIZE)
            lib.dbus_message_iter_init_append(msg, iter)

            val ok = appendString(lib, iter, appName) &&
                appendUint32(lib, iter, 0) &&
                appendString(lib, iter, iconPath.orEmpty()) &&
                appendString(lib, iter, payload.title) &&
                appendString(lib, iter, escapePangoMarkup(payload.text)) &&
                appendStringArray(
                    lib,
                    iter,
                    listOf(
                        DEFAULT_ACTION_KEY,
                        payload.actionLabel?.takeIf { it.isNotBlank() } ?: DEFAULT_ACTION_LABEL,
                    ),
                ) &&
                appendUrgencyHintDict(lib, iter, gdbusUrgencyByteForChannel(payload.channel).toByte()) &&
                appendInt32(lib, iter, -1)

            if (!ok) {
                lib.dbus_message_unref(msg)
                return null
            }
            return msg
        }

        private fun sendNotify(
            lib: LibDbus,
            conn: Pointer,
            payload: DesktopNotificationPayload,
            iconPath: String?,
        ): Int? {
            val msg = buildNotifyMessage(lib, payload, iconPath) ?: return null
            val err = Memory(DBUS_ERROR_SIZE)
            lib.dbus_error_init(err)
            var reply: Pointer? = null
            try {
                reply = lib.dbus_connection_send_with_reply_and_block(
                    conn,
                    msg,
                    NOTIFY_REPLY_TIMEOUT_MS,
                    err,
                )
                if (reply == null || lib.dbus_error_is_set(err) != 0) {
                    DesktopRuntime.logEvent("libdbus Notify failed: ${readErrorMessage(err)}")
                    return null
                }
                val iter = Memory(DBUS_ITER_SIZE)
                if (lib.dbus_message_iter_init(reply, iter) == 0) return 0
                if (lib.dbus_message_iter_get_arg_type(iter) != DBUS_TYPE_UINT32) return 0
                val out = IntByReference()
                lib.dbus_message_iter_get_basic(iter, out.pointer)
                return out.value
            } finally {
                if (reply != null) lib.dbus_message_unref(reply)
                lib.dbus_message_unref(msg)
                lib.dbus_error_free(err)
            }
        }

        internal fun parseActionInvoked(lib: LibDbus, msg: Pointer): ActionInvokedSignal? {
            if (lib.dbus_message_is_signal(msg, NOTIFICATIONS_IFACE, "ActionInvoked") == 0) return null
            val iter = Memory(DBUS_ITER_SIZE)
            if (lib.dbus_message_iter_init(msg, iter) == 0) return null
            if (lib.dbus_message_iter_get_arg_type(iter) != DBUS_TYPE_UINT32) return null
            val idRef = IntByReference()
            lib.dbus_message_iter_get_basic(iter, idRef.pointer)
            if (lib.dbus_message_iter_next(iter) == 0) return null
            if (lib.dbus_message_iter_get_arg_type(iter) != DBUS_TYPE_STRING) return null
            val actionRef = PointerByReference()
            lib.dbus_message_iter_get_basic(iter, actionRef.pointer)
            val actionKey = actionRef.value?.getString(0, "UTF-8") ?: return null
            return ActionInvokedSignal(idRef.value, actionKey)
        }

        internal fun parseNotificationClosed(lib: LibDbus, msg: Pointer): Int? {
            if (lib.dbus_message_is_signal(msg, NOTIFICATIONS_IFACE, "NotificationClosed") == 0) return null
            val iter = Memory(DBUS_ITER_SIZE)
            if (lib.dbus_message_iter_init(msg, iter) == 0) return null
            if (lib.dbus_message_iter_get_arg_type(iter) != DBUS_TYPE_UINT32) return null
            val idRef = IntByReference()
            lib.dbus_message_iter_get_basic(iter, idRef.pointer)
            return idRef.value
        }

        internal fun appendString(lib: LibDbus, iter: Pointer, value: String): Boolean {
            val bytes = value.toByteArray(Charsets.UTF_8)
            val buf = Memory((bytes.size + 1).toLong())
            if (bytes.isNotEmpty()) buf.write(0, bytes, 0, bytes.size)
            buf.setByte(bytes.size.toLong(), 0)
            val ref = PointerByReference(buf)
            return lib.dbus_message_iter_append_basic(iter, DBUS_TYPE_STRING, ref.pointer) != 0
        }

        internal fun appendUint32(lib: LibDbus, iter: Pointer, value: Int): Boolean {
            val ref = IntByReference(value)
            return lib.dbus_message_iter_append_basic(iter, DBUS_TYPE_UINT32, ref.pointer) != 0
        }

        internal fun appendInt32(lib: LibDbus, iter: Pointer, value: Int): Boolean {
            val ref = IntByReference(value)
            return lib.dbus_message_iter_append_basic(iter, DBUS_TYPE_INT32, ref.pointer) != 0
        }

        private fun appendByte(lib: LibDbus, iter: Pointer, value: Byte): Boolean {
            val ref = ByteByReference(value)
            return lib.dbus_message_iter_append_basic(iter, DBUS_TYPE_BYTE, ref.pointer) != 0
        }

        private fun appendStringArray(lib: LibDbus, iter: Pointer, values: List<String>): Boolean {
            val arrayIter = Memory(DBUS_ITER_SIZE)
            if (lib.dbus_message_iter_open_container(iter, DBUS_TYPE_ARRAY, "s", arrayIter) == 0) {
                return false
            }
            for (v in values) {
                if (!appendString(lib, arrayIter, v)) {
                    lib.dbus_message_iter_close_container(iter, arrayIter)
                    return false
                }
            }
            return lib.dbus_message_iter_close_container(iter, arrayIter) != 0
        }

        private fun appendUrgencyHintDict(lib: LibDbus, iter: Pointer, urgency: Byte): Boolean {
            val dictIter = Memory(DBUS_ITER_SIZE)
            if (lib.dbus_message_iter_open_container(iter, DBUS_TYPE_ARRAY, "{sv}", dictIter) == 0) {
                return false
            }
            val entryIter = Memory(DBUS_ITER_SIZE)
            if (lib.dbus_message_iter_open_container(dictIter, DBUS_TYPE_DICT_ENTRY, null, entryIter) == 0) {
                lib.dbus_message_iter_close_container(iter, dictIter)
                return false
            }
            var ok = appendString(lib, entryIter, "urgency")
            if (ok) {
                val variantIter = Memory(DBUS_ITER_SIZE)
                if (lib.dbus_message_iter_open_container(entryIter, DBUS_TYPE_VARIANT, "y", variantIter) != 0) {
                    ok = appendByte(lib, variantIter, urgency)
                    ok = (lib.dbus_message_iter_close_container(entryIter, variantIter) != 0) && ok
                } else {
                    ok = false
                }
            }
            ok = (lib.dbus_message_iter_close_container(dictIter, entryIter) != 0) && ok
            ok = (lib.dbus_message_iter_close_container(iter, dictIter) != 0) && ok
            return ok
        }

        private fun readErrorMessage(err: Pointer): String {
            // DBusError begins with `const char *name; const char *message;`.
            val name = err.getPointer(0)?.getString(0, "UTF-8").orEmpty()
            val msg = err.getPointer(Native.POINTER_SIZE.toLong())?.getString(0, "UTF-8").orEmpty()
            return listOf(name, msg).filter { it.isNotBlank() }.joinToString(": ").ifEmpty { "unknown" }
        }
    }
}
