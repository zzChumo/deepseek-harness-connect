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
 * credential the app signs in with via `LoopbackSignIn`.
 */
class HarnessProcess(
    private val command: List<String>,
    private val workDir: File,
    private val extraEnv: Map<String, String> = emptyMap(),
    private val readyTimeoutMs: Long = 240_000,
    private val onOutputLine: (String) -> Unit = {},
    private val onStopHook: () -> Unit = {},
) {

    sealed interface Outcome {
        data class Ready(val port: Int, val launchLine: String, val token: String?) : Outcome
        data class Exited(val code: Int?, val tail: String) : Outcome
        data class TimedOut(val tail: String) : Outcome
        data class LaunchFailed(val detail: String) : Outcome
    }

    private val processRef = AtomicReference<Process?>()
    private val stopped = AtomicBoolean(false)
    private val tail = StringBuilder()

    val pid: Long? get() = processRef.get()?.let { runCatching { it.pid() }.getOrNull() }
    val wasStopped: Boolean get() = stopped.get()

    fun start(
        onStarted: (pid: Long) -> Unit = {},
        onExitAfterReady: (code: Int?, tail: String) -> Unit = { _, _ -> },
    ): Outcome {
        workDir.mkdirs()
        val process = try {
            val pb = ProcessBuilder(command)
                .directory(workDir)
                .redirectErrorStream(true)
            if (extraEnv.isNotEmpty()) {
                pb.environment().putAll(extraEnv)
            }
            pb.start()
        } catch (e: Exception) {
            return Outcome.LaunchFailed(e.message ?: e.javaClass.simpleName)
        }
        processRef.set(process)
        runCatching {
            val childPid = process.pid()
            WindowsJobObject.assign(childPid)
            onStarted(childPid)
        }

        val ready = AtomicReference<Outcome.Ready?>(null)
        val exit = AtomicReference<Outcome.Exited?>(null)

        val reader = Thread {
            try {
                BufferedReader(InputStreamReader(process.inputStream, Charsets.UTF_8)).use { br ->
                    var line: String? = br.readLine()
                    while (line != null) {
                        val l = line
                        val parsed = HarnessLaunchLine.parse(l)
                        // The launch token is a credential: keep it out of every log and failure
                        // tail we surface. The raw line still goes to the sign-in exchange only.
                        val safeLine = if (parsed?.token != null) l.replace(parsed.token!!, "<token>") else l
                        synchronized(tail) {
                            tail.append(safeLine).append('\n')
                            if (tail.length > 16_000) tail.delete(0, tail.length - 12_000)
                        }
                        runCatching { onOutputLine(safeLine) }
                        if (ready.get() == null && parsed != null) {
                            val port = parsed.baseUrl.substringAfterLast(':').toIntOrNull() ?: 0
                            ready.set(Outcome.Ready(port, l, parsed.token))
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
        while (ready.get() == null && exit.get() == null && !stopped.get() && System.currentTimeMillis() < deadline) {
            if (!process.isAlive) {
                runCatching { reader.join(500) }
                val code = runCatching { process.exitValue() }.getOrNull()
                exit.set(Outcome.Exited(code, synchronized(tail) { tail.toString() }))
                break
            }
            try {
                Thread.sleep(50)
            } catch (_: InterruptedException) {
                stop()
                Thread.currentThread().interrupt()
                return Outcome.Exited(null, synchronized(tail) { tail.toString() })
            }
        }

        if (stopped.get() && ready.get() == null) {
            return Outcome.Exited(runCatching { process.exitValue() }.getOrNull(), synchronized(tail) { tail.toString() })
        }

        val readyOutcome = ready.get()
        if (readyOutcome != null) {
            Thread {
                runCatching { process.waitFor() }
                runCatching { reader.join(1000) }
                if (!stopped.get()) {
                    onExitAfterReady(runCatching { process.exitValue() }.getOrNull(), synchronized(tail) { tail.toString() })
                }
            }.also { it.isDaemon = true }.start()
            return readyOutcome
        }

        exit.get()?.let { return it }

        // Timed out before readiness: kill the child tree so it never leaks port 3080.
        val timedOutTail = synchronized(tail) { tail.toString() }
        stop()
        return Outcome.TimedOut(timedOutTail)
    }

    fun stop() {
        stopped.set(true)
        runCatching { onStopHook() }
        val process = processRef.get() ?: return
        // Terminate child processes too (Java 9+ ProcessHandle) so no orphan node.exe lingers.
        runCatching {
            process.descendants().forEach { child -> runCatching { child.destroy() } }
        }
        runCatching { process.destroy() }
        val deadline = System.currentTimeMillis() + 1500
        while (process.isAlive && System.currentTimeMillis() < deadline) {
            try {
                Thread.sleep(50)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                break
            }
        }
        if (process.isAlive) {
            runCatching {
                process.descendants().forEach { child -> runCatching { child.destroyForcibly() } }
            }
            runCatching { process.destroyForcibly() }
        }
    }
}
