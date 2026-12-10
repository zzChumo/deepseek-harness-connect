package com.labteto.dshmobile.runtime

import com.labteto.dshmobile.desktop.DesktopRuntime
import java.io.File
import java.io.RandomAccessFile
import java.util.ArrayDeque

/**
 * Thread-safe bounded ring buffer + persistent `harness.log` file with automatic size rotation so
 * long-running local harness sessions cannot grow disk usage unboundedly.
 */
internal class HarnessLogBuffer(
    private val runtimeDir: File,
    private val maxInMemoryLines: Int = 500,
    private val maxLogFileBytes: Long = 2L * 1024L * 1024L,
) {
    private val lock = Any()
    private val buffer = ArrayDeque<String>(maxInMemoryLines + 64)
    private val logFile: File get() = File(runtimeDir, "harness.log")

    fun append(line: String) {
        DesktopRuntime.logEvent(line)
        synchronized(lock) {
            if (buffer.size >= maxInMemoryLines) buffer.removeFirst()
            buffer.addLast(line)
            runCatching {
                runtimeDir.mkdirs()
                if (logFile.isFile && logFile.length() >= maxLogFileBytes) {
                    val rotated = File(runtimeDir, "harness.log.prev")
                    rotated.delete()
                    logFile.renameTo(rotated)
                }
                logFile.appendText("$line\n")
            }
        }
    }

    fun tail(lines: Int): String {
        val fromMem = synchronized(lock) {
            if (buffer.isEmpty()) null else buffer.toList().takeLast(lines).joinToString("\n")
        }
        if (!fromMem.isNullOrBlank()) return fromMem
        return runCatching {
            if (!logFile.isFile) return@runCatching ""
            val maxBytes = 64 * 1024L
            RandomAccessFile(logFile, "r").use { raf ->
                val len = raf.length()
                val start = (len - maxBytes).coerceAtLeast(0L)
                raf.seek(start)
                val buf = ByteArray((len - start).toInt())
                raf.readFully(buf)
                val text = String(buf, Charsets.UTF_8)
                val trimmed = if (start > 0L) text.substringAfter('\n', text) else text
                trimmed.lines().takeLast(lines).joinToString("\n")
            }
        }.getOrDefault("")
    }

    fun logBytes(): Long = if (logFile.isFile) logFile.length() else 0L
}
