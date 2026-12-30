package com.labteto.dshmobile.desktop

import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.ptr.ByteByReference
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.PointerByReference

/**
 * Shared JNA binding and message-marshaling helpers for `libdbus-1` on Linux desktops.
 *
 * Loads `dbus-1` first and falls back to `libdbus-1.so.3` because runtime-only distributions
 * frequently ship the versioned SONAME without the unversioned `-dev` symlink (which also causes
 * Skiko's built-in `SystemThemeHelper` to fail its initial theme probe).
 *
 * Used by both `LinuxDbusNotificationClient` and `DesktopSystemTheme`.
 */
internal object LinuxDbus {

    const val DBUS_BUS_SESSION: Int = 0
    const val DBUS_TYPE_BYTE: Int = 'y'.code
    const val DBUS_TYPE_INT32: Int = 'i'.code
    const val DBUS_TYPE_UINT32: Int = 'u'.code
    const val DBUS_TYPE_STRING: Int = 's'.code
    const val DBUS_TYPE_ARRAY: Int = 'a'.code
    const val DBUS_TYPE_VARIANT: Int = 'v'.code
    const val DBUS_TYPE_DICT_ENTRY: Int = 'e'.code

    const val DBUS_ERROR_SIZE: Long = 128L
    const val DBUS_ITER_SIZE: Long = 256L

    interface LibDbus : Library {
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
        fun dbus_message_iter_recurse(iter: Pointer, sub: Pointer)
        fun dbus_message_iter_get_basic(iter: Pointer, value: Pointer)
        fun dbus_message_iter_next(iter: Pointer): Int
    }

    val loadedLib: LibDbus? by lazy {
        runCatching { Native.load("dbus-1", LibDbus::class.java) }.getOrNull()
            ?: runCatching { Native.load("libdbus-1.so.3", LibDbus::class.java) }.getOrNull()
    }

    /**
     * Opens a private session-bus connection with `exit_on_disconnect(0)` immediately applied
     * so a restarted session bus can never terminate the JVM via `_exit(1)`.
     */
    fun openSessionBus(
        lib: LibDbus,
        matchRules: List<String> = emptyList(),
        logTag: String = "libdbus",
    ): Pointer? {
        val err = Memory(DBUS_ERROR_SIZE)
        lib.dbus_error_init(err)
        try {
            val conn = lib.dbus_bus_get_private(DBUS_BUS_SESSION, err)
            if (conn == null || lib.dbus_error_is_set(err) != 0) {
                DesktopRuntime.logEvent("$logTag session bus connect failed: ${readErrorMessage(err)}")
                closeConnection(lib, conn)
                return null
            }
            // Critical: never let libdbus call _exit(1) if the session bus restarts.
            lib.dbus_connection_set_exit_on_disconnect(conn, 0)
            for (rule in matchRules) {
                lib.dbus_bus_add_match(conn, rule, err)
                if (lib.dbus_error_is_set(err) != 0) {
                    DesktopRuntime.logEvent("$logTag add_match failed ($rule): ${readErrorMessage(err)}")
                    lib.dbus_error_free(err)
                    lib.dbus_error_init(err)
                }
            }
            return conn
        } finally {
            lib.dbus_error_free(err)
        }
    }

    fun closeConnection(lib: LibDbus, conn: Pointer?) {
        if (conn == null) return
        runCatching { lib.dbus_connection_close(conn) }
        runCatching { lib.dbus_connection_unref(conn) }
    }

    fun appendString(lib: LibDbus, iter: Pointer, value: String): Boolean {
        val bytes = value.toByteArray(Charsets.UTF_8)
        val buf = Memory((bytes.size + 1).toLong())
        if (bytes.isNotEmpty()) buf.write(0, bytes, 0, bytes.size)
        buf.setByte(bytes.size.toLong(), 0)
        val ref = PointerByReference(buf)
        return lib.dbus_message_iter_append_basic(iter, DBUS_TYPE_STRING, ref.pointer) != 0
    }

    fun appendUint32(lib: LibDbus, iter: Pointer, value: Int): Boolean {
        val ref = IntByReference(value)
        return lib.dbus_message_iter_append_basic(iter, DBUS_TYPE_UINT32, ref.pointer) != 0
    }

    fun appendInt32(lib: LibDbus, iter: Pointer, value: Int): Boolean {
        val ref = IntByReference(value)
        return lib.dbus_message_iter_append_basic(iter, DBUS_TYPE_INT32, ref.pointer) != 0
    }

    fun appendByte(lib: LibDbus, iter: Pointer, value: Byte): Boolean {
        val ref = ByteByReference(value)
        return lib.dbus_message_iter_append_basic(iter, DBUS_TYPE_BYTE, ref.pointer) != 0
    }

    fun readString(lib: LibDbus, iter: Pointer): String? {
        if (lib.dbus_message_iter_get_arg_type(iter) != DBUS_TYPE_STRING) return null
        val ref = PointerByReference()
        lib.dbus_message_iter_get_basic(iter, ref.pointer)
        return ref.value?.getString(0, "UTF-8")
    }

    /**
     * Recursively unwraps any number of `DBUS_TYPE_VARIANT` containers (up to [maxDepth]) until
     * a `DBUS_TYPE_UINT32` value is reached, returning it as an unsigned [Long] or `null`.
     */
    fun readUnwrappedUint32(lib: LibDbus, iter: Pointer, maxDepth: Int = 4): Long? {
        var depth = 0
        var current = iter
        while (depth <= maxDepth) {
            when (lib.dbus_message_iter_get_arg_type(current)) {
                DBUS_TYPE_UINT32 -> {
                    val out = IntByReference()
                    lib.dbus_message_iter_get_basic(current, out.pointer)
                    return out.value.toLong() and 0xFFFF_FFFFL
                }
                DBUS_TYPE_VARIANT -> {
                    val sub = Memory(DBUS_ITER_SIZE)
                    lib.dbus_message_iter_recurse(current, sub)
                    current = sub
                    depth++
                }
                else -> return null
            }
        }
        return null
    }

    fun readErrorMessage(err: Pointer): String {
        // DBusError begins with `const char *name; const char *message;`.
        val name = err.getPointer(0)?.getString(0, "UTF-8").orEmpty()
        val msg = err.getPointer(Native.POINTER_SIZE.toLong())?.getString(0, "UTF-8").orEmpty()
        return listOf(name, msg).filter { it.isNotBlank() }.joinToString(": ").ifEmpty { "unknown" }
    }
}
