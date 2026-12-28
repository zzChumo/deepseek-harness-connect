package com.labteto.dshmobile.desktop

import android.content.Intent
import android.content.SharedPreferences
import java.awt.BorderLayout
import java.awt.Dialog
import java.awt.EventQueue
import java.awt.FlowLayout
import java.awt.Font
import java.awt.Frame
import java.awt.GraphicsEnvironment
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.io.File
import java.net.URI
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.BorderFactory
import javax.swing.JButton
import javax.swing.JDialog
import javax.swing.JLabel
import javax.swing.JPanel
import javax.swing.JScrollPane
import javax.swing.JTextArea
import javax.swing.WindowConstants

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

    private val logStore = DesktopLogStore { File(appDataDir, "logs") }
    private val shutdownHookRegistered = AtomicBoolean(false)
    private val crashDialogOpen = AtomicBoolean(false)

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
        if (shutdownHookRegistered.compareAndSet(false, true)) {
            runCatching {
                Runtime.getRuntime().addShutdownHook(Thread({ logStore.syncOpened() }, "dsh-log-flush"))
            }
        }
    }

    /** General diagnostic event log (connection handshake steps, mux sockets, failures). */
    fun logEvent(message: String) = logStore.append("app.log", "${java.time.Instant.now()} $message\n")

    fun logStartup(message: String) = logStore.append("app.log", "${java.time.Instant.now()} $message\n", sync = true)

    /** One line per click handler the app runs; capped so a chatty app cannot grow it forever. */
    private val clickCounter = java.util.concurrent.atomic.AtomicInteger(0)

    fun logClick(source: String) {
        if (clickCounter.incrementAndGet() > 512) return
        runCatching {
            val pointer = if (java.awt.GraphicsEnvironment.isHeadless()) "headless"
                else java.awt.MouseInfo.getPointerInfo()?.location?.let { "${it.x},${it.y}" } ?: "?"
            logStore.append("clicks.log", "${java.time.Instant.now()} pointer=$pointer source=$source\n")
        }
    }

    /** Capped network timing log; the file is what explains a "slow connect" on a machine with no console. */
    private val netLines = java.util.concurrent.atomic.AtomicInteger(0)

    fun logNet(line: String) {
        if (netLines.incrementAndGet() > 2000) return
        logStore.append("net.log", "${java.time.Instant.now()} $line\n")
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

    fun reportCrash(
        threadName: String,
        error: Throwable,
        onDialogClosed: (() -> Unit)? = null,
    ) {
        val trace = error.stackTraceToString()
        logStore.append("crash.log", "\n==== ${java.time.Instant.now()} thread=$threadName ====\n$trace\n", sync = true)
        logStore.append("app.log", "${java.time.Instant.now()} crash in thread $threadName: ${error.message}\n$trace\n", sync = true)
        if (GraphicsEnvironment.isHeadless()) {
            onDialogClosed?.invoke()
            return
        }
        // Keep logging cascading exceptions, but never stack a second modal crash dialog on top.
        if (!crashDialogOpen.compareAndSet(false, true)) return

        val crashLogPath = File(appDataDir, "logs/crash.log").absolutePath
        val showDialog: () -> Unit = {
            try {
                runCatching { showCrashDialog(trace, crashLogPath) }
            } finally {
                crashDialogOpen.set(false)
                onDialogClosed?.invoke()
            }
        }
        if (EventQueue.isDispatchThread()) {
            showDialog()
        } else {
            EventQueue.invokeLater(showDialog)
        }
    }

    private fun showCrashDialog(trace: String, crashLogPath: String) {
        val dialog = JDialog(null as Frame?, "DSH Connect crashed", Dialog.ModalityType.APPLICATION_MODAL)
        dialog.defaultCloseOperation = WindowConstants.DISPOSE_ON_CLOSE

        val textArea = JTextArea(trace, 20, 76).apply {
            isEditable = false
            lineWrap = false
            font = Font(Font.MONOSPACED, Font.PLAIN, 12)
            caretPosition = 0
        }
        val copyButton = JButton("Copy").apply {
            addActionListener {
                runCatching {
                    Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(trace), null)
                    text = "Copied"
                }
            }
        }
        val closeButton = JButton("Close").apply {
            addActionListener { dialog.dispose() }
        }
        val buttons = JPanel(FlowLayout(FlowLayout.RIGHT, 8, 0)).apply {
            add(copyButton)
            add(closeButton)
        }
        val root = JPanel(BorderLayout(0, 8)).apply {
            border = BorderFactory.createEmptyBorder(12, 12, 12, 12)
            add(JLabel("Crash log saved to: $crashLogPath"), BorderLayout.NORTH)
            add(JScrollPane(textArea), BorderLayout.CENTER)
            add(buttons, BorderLayout.SOUTH)
        }
        dialog.contentPane = root
        dialog.rootPane.defaultButton = closeButton
        dialog.pack()
        dialog.setLocationRelativeTo(null)
        dialog.isVisible = true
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
 * Serialized UTF-8 log writer that recovers from unclean shutdowns on filesystems such as ext4
 * (which can leave trailing `0x00` bytes after a sudden power loss), rotates oversized logs on
 * startup, and strips stray NUL characters before writing.
 */
internal class DesktopLogStore(
    private val maxBytes: Long = DEFAULT_MAX_BYTES,
    private val logDirProvider: () -> File,
) {
    private val lock = Any()
    private val prepared = HashSet<String>()

    fun append(fileName: String, text: String, sync: Boolean = false) {
        val sanitized = if (text.indexOf('\u0000') >= 0) text.replace("\u0000", "") else text
        val bytes = sanitized.toByteArray(Charsets.UTF_8)
        if (bytes.isEmpty()) return
        synchronized(lock) {
            runCatching {
                val dir = logDirProvider().apply { mkdirs() }
                val file = File(dir, fileName)
                if (prepared.add(fileName)) {
                    prepareFileLocked(dir, file, fileName)
                }
                FileChannel.open(
                    file.toPath(),
                    StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE,
                    StandardOpenOption.APPEND,
                ).use { channel ->
                    val buf = ByteBuffer.wrap(bytes)
                    while (buf.hasRemaining()) {
                        channel.write(buf)
                    }
                    if (sync) {
                        channel.force(false)
                    }
                }
            }
        }
    }

    fun syncOpened() {
        synchronized(lock) {
            if (prepared.isEmpty()) return
            val dir = runCatching { logDirProvider() }.getOrNull() ?: return
            for (fileName in prepared) {
                runCatching {
                    val file = File(dir, fileName)
                    if (!file.isFile) return@runCatching
                    FileChannel.open(file.toPath(), StandardOpenOption.WRITE).use { channel ->
                        channel.force(false)
                    }
                }
            }
        }
    }

    private fun prepareFileLocked(dir: File, file: File, fileName: String) {
        if (!file.isFile) return
        stripTrailingNulsLocked(file)
        if (file.length() > maxBytes) {
            val backup = File(dir, "$fileName.1")
            runCatching {
                Files.move(file.toPath(), backup.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }.onFailure {
                backup.delete()
                file.renameTo(backup)
            }
        }
    }

    private fun stripTrailingNulsLocked(file: File) {
        FileChannel.open(file.toPath(), StandardOpenOption.READ, StandardOpenOption.WRITE).use { channel ->
            val size = channel.size()
            if (size <= 0L) return
            val chunk = ByteArray(4096)
            var pos = size
            var cleanEnd = 0L
            while (pos > 0L) {
                val toRead = minOf(chunk.size.toLong(), pos).toInt()
                val start = pos - toRead
                val buf = ByteBuffer.wrap(chunk, 0, toRead)
                var readTotal = 0
                while (readTotal < toRead) {
                    val n = channel.read(buf, start + readTotal)
                    if (n <= 0) break
                    readTotal += n
                }
                var nonZeroIdx = -1
                for (i in readTotal - 1 downTo 0) {
                    if (chunk[i] != 0.toByte()) {
                        nonZeroIdx = i
                        break
                    }
                }
                if (nonZeroIdx >= 0) {
                    cleanEnd = start + nonZeroIdx + 1
                    break
                }
                pos = start
            }
            if (cleanEnd < size) {
                channel.truncate(cleanEnd)
                if (cleanEnd > 0L) {
                    val lastByte = ByteBuffer.allocate(1)
                    if (channel.read(lastByte, cleanEnd - 1) == 1 && lastByte.get(0) != '\n'.code.toByte()) {
                        channel.write(ByteBuffer.wrap(byteArrayOf('\n'.code.toByte())), cleanEnd)
                    }
                }
                channel.force(true)
            }
        }
    }

    companion object {
        const val DEFAULT_MAX_BYTES: Long = 5L * 1024 * 1024
    }
}
