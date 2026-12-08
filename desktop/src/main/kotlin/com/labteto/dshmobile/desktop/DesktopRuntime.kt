package com.labteto.dshmobile.desktop

import android.content.Intent
import android.content.SharedPreferences
import java.io.File
import java.net.URI
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap

/**
 * The process-wide desktop environment: where the app keeps its data, and the handful of Android
 * facilities whose Windows equivalents live here rather than in a shim.
 *
 * App data goes to `%APPDATA%\DSH Connect\` on Windows (the same place the installer's uninstall
 * entry leaves alone) and to `~/.dsh-connect/` when running from a Linux build for development.
 */
object DesktopRuntime {

    val appDataDir: File by lazy { resolveDataDir() }
    val cacheDir: File by lazy { File(appDataDir, "cache").apply { mkdirs() } }

    private val preferences = ConcurrentHashMap<String, SharedPreferences>()

    fun sharedPreferences(name: String): SharedPreferences =
        preferences.getOrPut(name) { FileSharedPreferences(File(appDataDir, "prefs").apply { mkdirs() }, name) }

    private val resolver = android.content.ContentResolver()

    fun contentResolver(): android.content.ContentResolver = resolver

    /** Android services (clipboard, vibrator, NSD) have no desktop counterpart worth returning. */
    fun systemService(name: String): Any? = null

    /** ACTION_VIEW http(s) links open in the host browser; nothing else is delivered anywhere. */
    fun openIntent(intent: Intent) {
        val url = intent.data?.toString() ?: return
        if (intent.action == Intent.ACTION_VIEW && (url.startsWith("http://") || url.startsWith("https://"))) {
            runCatching { java.awt.Desktop.getDesktop().browse(URI(url)) }
        }
    }

    /**
     * Surfacing crashes matters more on Windows than on a phone: the launcher is `javaw`, which has
     * no console, so an uncaught exception would otherwise vanish without a trace. The handler
     * writes a crash log next to the app data and (when a display exists) shows the first lines of
     * the stack in a dialog, so a broken build is reportable instead of mysterious.
     */
    fun installExceptionHandlers() {
        val handler = { thread: Thread, error: Throwable -> reportCrash(thread.name, error) }
        Thread.setDefaultUncaughtExceptionHandler(handler)
        if (!java.awt.GraphicsEnvironment.isHeadless()) {
            System.setProperty("sun.awt.exception.handler", "com.labteto.dshmobile.desktop.AwtExceptionHandler")
        }
    }

    /** General diagnostic event log (connection handshake steps, mux sockets, failures). */
    fun logEvent(message: String) = appendLog("app.log", message)

    fun logStartup(message: String) = appendLog("app.log", message)

    private fun appendLog(fileName: String, message: String) {
        runCatching {
            val dir = File(appDataDir, "logs")
            dir.mkdirs()
            File(dir, fileName).appendText("${java.time.Instant.now()} $message\n")
        }
    }

    /** One line per click handler the app runs; capped so a chatty app cannot grow it forever. */
    private val clickCounter = java.util.concurrent.atomic.AtomicInteger(0)

    fun logClick(source: String) {
        if (clickCounter.incrementAndGet() > 512) return
        runCatching {
            File(appDataDir, "logs").mkdirs()
            val pointer = if (java.awt.GraphicsEnvironment.isHeadless()) "headless"
                else java.awt.MouseInfo.getPointerInfo()?.location?.let { "${it.x},${it.y}" } ?: "?"
            File(appDataDir, "logs/clicks.log").appendText(
                "${java.time.Instant.now()} pointer=$pointer source=$source\n"
            )
        }
    }

    /** Capped network timing log; the file is what explains a "slow connect" on a machine with no console. */
    private val netLines = java.util.concurrent.atomic.AtomicInteger(0)

    fun logNet(line: String) {
        if (netLines.incrementAndGet() > 2000) return
        runCatching {
            File(appDataDir, "logs").mkdirs()
            File(appDataDir, "logs/net.log").appendText("${java.time.Instant.now()} $line\n")
        }
    }

    /** Logs every outgoing request with its duration, so a slow first connect is attributable. */
    fun networkLogger(): okhttp3.Interceptor = okhttp3.Interceptor { chain ->
        val started = System.nanoTime()
        val request = chain.request()
        try {
            val response = chain.proceed(request)
            logNet("${request.method} ${request.url} -> ${response.code} in ${(System.nanoTime() - started) / 1_000_000}ms")
            response
        } catch (error: java.io.IOException) {
            logNet(
                "${request.method} ${request.url} -> FAILED ${error.javaClass.simpleName}: ${error.message} " +
                    "after ${(System.nanoTime() - started) / 1_000_000}ms"
            )
            throw error
        }
    }

    fun reportCrash(threadName: String, error: Throwable) {
        val logDir = File(appDataDir, "logs").apply { mkdirs() }
        val trace = error.stackTraceToString()
        runCatching {
            File(logDir, "crash.log").appendText(
                "\n==== ${java.time.Instant.now()} thread=$threadName ====\n$trace\n"
            )
            File(logDir, "app.log").appendText(
                "${java.time.Instant.now()} crash in thread $threadName: ${error.message}\n$trace\n"
            )
        }
        if (!java.awt.GraphicsEnvironment.isHeadless()) {
            runCatching {
                javax.swing.JOptionPane.showMessageDialog(
                    null,
                    trace.take(2400),
                    "DSH Connect crashed",
                    javax.swing.JOptionPane.ERROR_MESSAGE,
                )
            }
        }
    }

    private fun resolveDataDir(): File {
        val appData = System.getenv("APPDATA")
        val dir = if (appData.isNullOrBlank()) {
            File(System.getProperty("user.home"), ".dsh-connect")
        } else {
            File(appData, "DSH Connect")
        }
        dir.mkdirs()
        return dir
    }
}

/**
 * A `SharedPreferences` backed by one properties file. The app uses these for small screen-level
 * caches (drafts, theme mirror), never for data that has to survive a reinstall.
 */
private class FileSharedPreferences(prefsDir: File, name: String) : SharedPreferences {
    private val file = File(prefsDir, "$name.properties")
    private val lock = Any()
    private val values = Properties().apply {
        if (file.isFile) runCatching { file.inputStream().use { load(it) } }
    }

    fun commitNow() {
        runCatching { file.outputStream().use { values.store(it, null) } }
    }

    override fun getString(key: String, defValue: String?): String? = values.getProperty(key) ?: defValue
    override fun getStringSet(key: String, defValues: Set<String>?): Set<String>? =
        values.getProperty("$key#set")?.split('\u0000')?.toSet() ?: defValues

    override fun getInt(key: String, defValue: Int): Int = values.getProperty("$key#int")?.toIntOrNull() ?: defValue
    override fun getLong(key: String, defValue: Long): Long = values.getProperty("$key#long")?.toLongOrNull() ?: defValue
    override fun getFloat(key: String, defValue: Float): Float = values.getProperty("$key#float")?.toFloatOrNull() ?: defValue
    override fun getBoolean(key: String, defValue: Boolean): Boolean =
        values.getProperty("$key#bool")?.toBooleanStrictOrNull() ?: defValue

    override fun contains(key: String): Boolean = synchronized(lock) {
        values.containsKey(key) || values.keys.any { it.toString().startsWith("$key#") }
    }
    override val all: Map<String, *>
        get() = synchronized(lock) {
            values.entries.associate { it.key.toString() to it.value }
        }

    override fun edit(): SharedPreferences.Editor = EditorImpl()

    private inner class EditorImpl : SharedPreferences.Editor {
        private val pending = LinkedHashMap<String, String?>()
        private var clearFirst = false

        override fun putString(key: String, value: String?): SharedPreferences.Editor { pending[key] = value; return this }
        override fun putStringSet(key: String, values: Set<String>?): SharedPreferences.Editor {
            pending["$key#set"] = values?.joinToString("\u0000"); return this
        }
        override fun putInt(key: String, value: Int): SharedPreferences.Editor { pending["$key#int"] = value.toString(); return this }
        override fun putLong(key: String, value: Long): SharedPreferences.Editor { pending["$key#long"] = value.toString(); return this }
        override fun putFloat(key: String, value: Float): SharedPreferences.Editor { pending["$key#float"] = value.toString(); return this }
        override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor { pending["$key#bool"] = value.toString(); return this }
        override fun remove(key: String): SharedPreferences.Editor { pending[key] = null; return this }
        override fun clear(): SharedPreferences.Editor { clearFirst = true; return this }

        override fun commit(): Boolean = applyNow()
        override fun apply() { applyNow() }

        private fun applyNow(): Boolean = synchronized(lock) {
            if (clearFirst) values.clear()
            for ((key, value) in pending) {
                if (value == null) {
                    values.keys.remove(key)
                    values.keys.removeIf { it.toString().startsWith("$key#") }
                } else {
                    values.setProperty(key, value)
                }
            }
            pending.clear()
            clearFirst = false
            commitNow()
            true
        }
    }
}
