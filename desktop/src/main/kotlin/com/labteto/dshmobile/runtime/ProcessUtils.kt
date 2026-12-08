package com.labteto.dshmobile.runtime

import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Shared subprocess execution, graceful/forcible process-tree shutdown, and app-install directory
 * discovery used across the desktop runtime, HiDPI detector, and speech locator.
 */
internal object ProcessUtils {

    /**
     * Runs [cmd] silently and returns trimmed stdout if the process exits with code 0, or null on
     * any error, non-zero exit, or timeout.
     */
    fun runSilently(
        cmd: List<String>,
        timeoutMs: Long? = null,
        mergeStderr: Boolean = true,
    ): String? = runCatching {
        val process = ProcessBuilder(cmd)
            .redirectErrorStream(mergeStderr)
            .start()
        if (timeoutMs != null) {
            val finished = process.waitFor(timeoutMs, TimeUnit.MILLISECONDS)
            if (!finished) {
                destroyTreeForcibly(process)
                return@runCatching null
            }
            if (process.exitValue() != 0) return@runCatching null
            process.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText().trim() }
        } else {
            val out = process.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText().trim() }
            if (process.waitFor() == 0) out else null
        }
    }.getOrNull()

    /** Terminates [process] and its descendants gracefully, escalating to forcible kill after [gracefulTimeoutMs]. */
    fun terminateTree(process: Process, gracefulTimeoutMs: Long = 1_500L) {
        terminateTree(process.toHandle(), gracefulTimeoutMs)
        if (process.isAlive) {
            runCatching { process.destroyForcibly() }
        }
    }

    /** Terminates [handle] and its descendants gracefully, escalating to forcible kill after [gracefulTimeoutMs]. */
    fun terminateTree(handle: ProcessHandle, gracefulTimeoutMs: Long = 1_500L) {
        if (!handle.isAlive) return
        runCatching { handle.descendants().forEach { child -> runCatching { child.destroy() } } }
        runCatching { handle.destroy() }
        val deadline = System.currentTimeMillis() + gracefulTimeoutMs
        while (handle.isAlive && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(50)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                break
            }
        }
        if (handle.isAlive) {
            runCatching { handle.descendants().forEach { child -> runCatching { child.destroyForcibly() } } }
            runCatching { handle.destroyForcibly() }
        }
    }

    /** Immediately destroys [process] and all descendants without waiting. */
    fun destroyTreeForcibly(process: Process) {
        runCatching { process.descendants().forEach { child -> runCatching { child.destroyForcibly() } } }
        runCatching { process.destroyForcibly() }
    }

    /** Best-effort app installation directory (parent of `lib/` containing the desktop jar). */
    fun appInstallDir(): File? = runCatching {
        val loc = ProcessUtils::class.java.protectionDomain?.codeSource?.location?.toURI() ?: return@runCatching null
        val jarOrDir = File(loc)
        val libDir = if (jarOrDir.isFile) jarOrDir.parentFile else jarOrDir
        if (libDir?.name == "lib") libDir.parentFile else libDir
    }.getOrNull()
}
