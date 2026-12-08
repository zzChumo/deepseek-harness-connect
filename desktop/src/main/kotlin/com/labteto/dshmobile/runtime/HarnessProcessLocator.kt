package com.labteto.dshmobile.runtime

import com.sun.jna.Platform
import java.io.File

/**
 * Locates and verifies already-running local DSH harness processes across Windows and Linux so the
 * desktop app can adopt or safely clean up stale instances without ever touching unrelated Node
 * processes.
 */
internal object HarnessProcessLocator {

    private val DSH_WEB_CMD_REGEX = Regex("""(^|[\s/\\])dsh(\.js|\.cmd|\.exe)?\s+web\b""", RegexOption.IGNORE_CASE)
    private val WHITESPACE_REGEX = Regex("""\s+""")
    private val SS_PID_REGEX = Regex("""pid=(\d+)""")

    /** Returns true if [text] looks like a DSH harness invocation (`@deepseek-ai/dsh`, `dsh web`, etc.). */
    fun matchesHarnessCmdLine(text: String): Boolean {
        if (text.contains("@deepseek-ai/dsh", ignoreCase = true)) return true
        if (text.contains("dsh-harness", ignoreCase = true)) return true
        if (DSH_WEB_CMD_REGEX.containsMatchIn(text)) return true
        val hasNode = text.contains("node", ignoreCase = true)
        val hasEntry = text.contains("lib/bin.js", ignoreCase = true) ||
            text.contains("lib\\bin.js", ignoreCase = true) ||
            text.contains("bin/dsh.js", ignoreCase = true) ||
            text.contains("bin\\dsh.js", ignoreCase = true)
        return hasNode && hasEntry
    }

    /**
     * Verifies [handle] is actually a DSH harness process rather than an unrelated Node.js server.
     *
     * OpenJDK on Windows leaves `ProcessHandle.info().arguments()` empty, so we accept either:
     *  - full command line (POSIX `arguments()` or Windows `Win32_Process.CommandLine`) matching DSH,
     *  - a `node.exe` binary located inside this app's own [runtimeDir], or
     *  - a `node` process whose PID came from our own recorded `dsh.pid` / `instance.json` when
     *    PowerShell WMI lookup is unavailable.
     */
    fun isVerifiedHarnessProcess(
        handle: ProcessHandle,
        runtimeDir: File,
        fromRecordedPid: Boolean,
    ): Boolean {
        if (handle.pid() == ProcessHandle.current().pid()) return false
        val cmd = handle.info().command().orElse("")
        val argsOpt = handle.info().arguments()
        if (argsOpt.isPresent) {
            val full = "$cmd ${argsOpt.get().joinToString(" ")}"
            return matchesHarnessCmdLine(full)
        }
        if (cmd.isNotBlank()) {
            val runtimeCanonical = runCatching { runtimeDir.canonicalPath }.getOrDefault(runtimeDir.absolutePath)
            val cmdCanonical = runCatching { File(cmd).canonicalPath }.getOrDefault(cmd)
            val fileName = File(cmdCanonical).name.lowercase()
            if (cmdCanonical.startsWith(runtimeCanonical, ignoreCase = true) &&
                (fileName == "node" || fileName == "node.exe" || fileName == "dsh" || fileName == "dsh.exe")
            ) {
                return true
            }
        }
        val cmdName = File(cmd).name.lowercase()
        if (cmdName != "node" && cmdName != "node.exe" && cmdName != "dsh" && cmdName != "dsh.exe") return false
        if (Platform.isWindows()) {
            val winCmdLine = ProcessUtils.runSilently(
                listOf(
                    "powershell", "-NoProfile", "-NonInteractive", "-Command",
                    "(Get-CimInstance Win32_Process -Filter \"ProcessId=${handle.pid()}\").CommandLine",
                ),
            )
            if (!winCmdLine.isNullOrBlank()) {
                return matchesHarnessCmdLine(winCmdLine)
            }
        }
        return fromRecordedPid
    }

    /** Parses Windows `netstat -ano -p TCP` output for the PID listening on [port]. */
    fun parseNetstatListeningPid(output: String, port: Int): Long? {
        for (line in output.lineSequence()) {
            val cols = line.trim().split(WHITESPACE_REGEX)
            if (cols.size < 5) continue
            if (!cols[0].equals("TCP", ignoreCase = true)) continue
            if (!cols[1].endsWith(":$port")) continue
            if (!cols[3].equals("LISTENING", ignoreCase = true)) continue
            val pid = cols[4].toLongOrNull()
            if (pid != null && pid > 0L) return pid
        }
        return null
    }

    /** Parses Linux `ss -ltnp` output for the PID listening on [port]. */
    fun parseSsListeningPid(output: String, port: Int): Long? {
        if (output.isBlank()) return null
        val portPattern = Regex(":$port\\s")
        for (line in output.lineSequence()) {
            if (!portPattern.containsMatchIn(line)) continue
            SS_PID_REGEX.find(line)?.groupValues?.get(1)?.toLongOrNull()
                ?.takeIf { it > 0L }?.let { return it }
        }
        return null
    }

    /** The PID listening on 127.0.0.1:[port], via `netstat` on Windows and `ss`/`lsof` on Linux. */
    fun findPidListeningOnPort(port: Int): Long? {
        if (Platform.isWindows()) {
            val out = ProcessUtils.runSilently(listOf("netstat", "-ano", "-p", "TCP")) ?: return null
            return parseNetstatListeningPid(out, port)
        }
        val ss = ProcessUtils.runSilently(listOf("ss", "-ltnp")) ?: ""
        parseSsListeningPid(ss, port)?.let { return it }
        val lsof = ProcessUtils.runSilently(listOf("lsof", "-t", "-iTCP:$port", "-sTCP:LISTEN")) ?: return null
        return lsof.lineSequence().mapNotNull { it.trim().toLongOrNull() }.firstOrNull { it > 0L }
    }
}
