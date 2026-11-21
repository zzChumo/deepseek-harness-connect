package com.labteto.dshmobile.runtime

import com.labteto.dshmobile.core.wire.HarnessLaunchLine
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Runs one `dsh web` child process and watches its stdout for the startup line
 * (`dsh web: http://127.0.0.1:<port>?token=…`), which is both the readiness signal and the
 * credential the app signs in with. The line is parsed with the shared `HarnessLaunchLine`, so the
 * ANSI-stripping and URL tolerance are exactly the ones the phone's supervisor uses.
 *
 * Stopping is a plain `Process.destroy()` (SIGTERM) then `destroyForcibly()`; unlike proot, a
 * normal Node child terminates on SIGTERM, so no guest-process dance is needed here.
 */
class HarnessProcess(
    private val command: List<String>,
    private val workDir: File,
    private val readyTimeoutMs: Long = 240_000,
) {

    sealed interface Outcome {
        data class Ready(val port: Int, val token: String?) : Outcome
        data class Exited(val code: Int?, val tail: String) : Outcome
        data class TimedOut(val tail: String) : Outcome
        data class LaunchFailed(val detail: String) : Outcome
    }

    private val processRef = AtomicReference<Process?>()
    private val stopped = AtomicBoolean(false)
    private val tail = StringBuilder()

    fun start(onExitAfterReady: (code: Int?, tail: String) -> Unit = { _, _ -> }): Outcome {
        val process = try {
            ProcessBuilder(command).directory(workDir).redirectErrorStream(true).start()
        } catch (e: Exception) {
            return Outcome.LaunchFailed(e.message ?: e.javaClass.simpleName)
        }
        processRef.set(process)

        val ready = AtomicReference<Outcome.Ready?>(null)
        val exit = AtomicReference<Outcome.Exited?>(null)

        val reader = Thread {
            try {
                BufferedReader(InputStreamReader(process.inputStream, Charsets.UTF_8)).use { br ->
                    var line: String? = br.readLine()
                    while (line != null) {
                        synchronized(tail) { tail.append(line).append('\n') }
                        if (ready.get() == null) {
                            HarnessLaunchLine.parse(line)?.let { parsed ->
                                val port = parsed.baseUrl.substringAfterLast(':').toIntOrNull() ?: 0
                                ready.set(Outcome.Ready(port, parsed.token))
                            }
                        }
                        line = br.readLine()
                    }
                }
            } catch (_: Exception) {
            }
        }
        reader.isDaemon = true
        reader.start()

        val deadline = System.currentTimeMillis() + readyTimeoutMs
        while (ready.get() == null && exit.get() == null && System.currentTimeMillis() < deadline) {
            if (!process.isAlive) {
                exit.set(Outcome.Exited(runCatching { process.exitValue() }.getOrNull(), tail.toString()))
                break
            }
            Thread.sleep(50)
        }

        Thread {
            runCatching { process.waitFor() }
            if (ready.get() != null && !stopped.get()) {
                onExitAfterReady(runCatching { process.exitValue() }.getOrNull(), tail.toString())
            }
        }.also { it.isDaemon = true }.start()

        return ready.get() ?: exit.get() ?: Outcome.TimedOut(tail.toString())
    }

    fun stop() {
        stopped.set(true)
        val process = processRef.get() ?: return
        runCatching { process.destroy() }
        Thread.sleep(300)
        if (process.isAlive) runCatching { process.destroyForcibly() }
    }
}
