package com.labteto.dshmobile.runtime

import com.labteto.dshmobile.desktop.DesktopRuntime
import com.labteto.dshmobile.termux.StartSignIn
import com.labteto.dshmobile.ui.screens.connect.BuiltInHarness
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * The desktop local harness: a `BuiltInHarness` that provisions Node + `@deepseek-ai/dsh` under a
 * runtime directory and runs `dsh web` as a plain child process.
 *
 * Platform split is deliberately thin and lives in [harnessCommand] / [nodeBin]: Windows prefers
 * the system `node` (then a bundled one, then a downloaded one — the download leg is the next
 * slice), while Linux will later enter a chroot through `pkexec`. The state machine, the port guard
 * and the readiness watch are shared.
 */
class DesktopHarnessRuntime(
    private val runtimeDir: File,
) : BuiltInHarness {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _state = MutableStateFlow(BuiltInHarnessState(RuntimeState.NotInstalled))
    override val state: StateFlow<BuiltInHarnessState> = _state

    @Volatile private var process: HarnessProcess? = null
    @Volatile private var lastPort: Int = PortGuard.DEFAULT_PORT
    @Volatile private var installed: InstalledRuntime? = null

    override fun setUp(port: Int) {
        scope.launch {
            ensureInstalled()?.let {
                installed = it
                _state.value = BuiltInHarnessState(RuntimeState.Stopped(it))
                start(port)
            }
        }
    }

    override fun start(port: Int) {
        scope.launch {
            lastPort = port
            val record = installed
            if (record == null) {
                _state.value = BuiltInHarnessState(RuntimeState.Failed(RuntimeFailure.LaunchFailed("harness not installed"), null))
                return@launch
            }
            if (!PortGuard.isPortFree(port)) {
                DesktopRuntime.logEvent("local harness: port $port in use")
                _state.value = BuiltInHarnessState(RuntimeState.Failed(RuntimeFailure.PortInUse(port), record))
                return@launch
            }
            _state.value = BuiltInHarnessState(RuntimeState.Starting(port, record))
            val command = harnessCommand(port)
            if (command == null) {
                _state.value = BuiltInHarnessState(RuntimeState.Failed(RuntimeFailure.LaunchFailed("node or dsh missing"), record))
                return@launch
            }
            val runner = HarnessProcess(command, runtimeDir)
            process = runner
            DesktopRuntime.logEvent("local harness: launching ${command.joinToString(" ")}")
            when (val outcome = runner.start(onExitAfterReady = { code, tail ->
                if (_state.value.runtime is RuntimeState.Running) {
                    _state.value = BuiltInHarnessState(RuntimeState.Failed(RuntimeFailure.Crashed(code, tail), record))
                }
            })) {
                is HarnessProcess.Outcome.Ready -> {
                    val signIn = if (outcome.token != null) StartSignIn.SIGNED_IN else StartSignIn.NO_TOKEN
                    DesktopRuntime.logEvent("local harness: ready on ${outcome.port}")
                    _state.value = BuiltInHarnessState(
                        RuntimeState.Running(outcome.port, record.harnessVersion, System.currentTimeMillis(), signIn, record),
                    )
                }
                is HarnessProcess.Outcome.Exited ->
                    _state.value = BuiltInHarnessState(RuntimeState.Failed(RuntimeFailure.ExitedBeforeReady(outcome.code, outcome.tail), record))
                is HarnessProcess.Outcome.TimedOut ->
                    _state.value = BuiltInHarnessState(RuntimeState.Failed(RuntimeFailure.ReadyTimeout(outcome.tail), record))
                is HarnessProcess.Outcome.LaunchFailed ->
                    _state.value = BuiltInHarnessState(RuntimeState.Failed(RuntimeFailure.LaunchFailed(outcome.detail), record))
            }
        }
    }

    override fun stop() {
        scope.launch {
            process?.stop()
            process = null
            val record = installed
            _state.value = BuiltInHarnessState(if (record != null) RuntimeState.Stopped(record) else RuntimeState.NotInstalled)
        }
    }

    override fun restart() {
        scope.launch {
            val record = installed
            if (record != null) start(lastPort)
        }
    }

    // ---- provisioning -----------------------------------------------------------------------

    /** Locate the system's node, then a bundled one. Returns a command-usable name or path. */
    private fun nodeBin(): String? {
        if (runSilently(listOf("node", "--version")) != null) return "node"
        if (runSilently(listOf("node.exe", "--version")) != null) return "node.exe"
        val candidates = listOf(
            File(runtimeDir, "bin/node"), File(runtimeDir, "bin/node.exe"),
            File(runtimeDir, "node/node"), File(runtimeDir, "node/node.exe"),
        )
        return candidates.firstOrNull { it.isFile }?.absolutePath
    }

    private fun ensureInstalled(): InstalledRuntime? {
        val node = nodeBin()
        if (node == null) {
            DesktopRuntime.logEvent("local harness: no node found")
            _state.value = BuiltInHarnessState(RuntimeState.Failed(RuntimeFailure.LaunchFailed("Node.js not found"), null))
            return null
        }
        val npm = if (isWindows) "npm.cmd" else "npm"
        val binDir = File(runtimeDir, "node_modules/.bin")
        val dsh = if (isWindows) File(binDir, "dsh.cmd") else File(binDir, "dsh")
        if (!dsh.exists()) {
            DesktopRuntime.logEvent("local harness: installing @deepseek-ai/dsh under $runtimeDir")
            val code = runBlockingProcess(listOf(npm, "install", "--prefix", runtimeDir.absolutePath, "@deepseek-ai/dsh"))
            if (code != 0) {
                DesktopRuntime.logEvent("local harness: npm install failed (exit $code)")
                _state.value = BuiltInHarnessState(RuntimeState.Failed(RuntimeFailure.LaunchFailed("npm install failed"), null))
                return null
            }
        }
        val harnessVersion = installedHarnessVersion() ?: "unknown"
        val nodeVersion = runSilently(listOf(node, "--version"))?.removePrefix("v") ?: "unknown"
        return InstalledRuntime(
            releaseId = "desktop",
            sequence = 0,
            harnessVersion = harnessVersion,
            nodeVersion = nodeVersion,
            baseId = "desktop",
            harnessId = "desktop",
        )
    }

    private fun harnessCommand(port: Int): List<String>? {
        val binDir = File(runtimeDir, "node_modules/.bin")
        val dsh = if (isWindows) File(binDir, "dsh.cmd") else File(binDir, "dsh")
        if (!dsh.exists()) return null
        val args = listOf("web", "--no-open", "--port", port.toString())
        return if (isWindows) listOf("cmd", "/c", dsh.absolutePath) + args
        else listOf(dsh.absolutePath) + args
    }

    private fun installedHarnessVersion(): String? {
        val out = runBlockingProcessCaptured(listOf(if (isWindows) "npm.cmd" else "npm", "list", "--prefix", runtimeDir.absolutePath, "--depth=0", "@deepseek-ai/dsh"))
        return Regex("""@deepseek-ai/dsh@([\w.\-+]+)""").find(out)?.groupValues?.get(1)
    }

    // ---- helpers ----------------------------------------------------------------------------

    private val isWindows: Boolean get() = System.getProperty("os.name", "").lowercase().contains("win")

    private fun runBlockingProcess(cmd: List<String>): Int = try {
        ProcessBuilder(cmd).directory(runtimeDir).inheritIO().start().waitFor()
    } catch (e: Exception) {
        DesktopRuntime.logEvent("local harness: process ${cmd.first()} failed: ${e.message}")
        -1
    }

    private fun runSilently(cmd: List<String>): String? = try {
        val p = ProcessBuilder(cmd).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText().trim()
        if (p.waitFor() == 0) out else null
    } catch (_: Exception) {
        null
    }

    private fun runBlockingProcessCaptured(cmd: List<String>): String = try {
        val p = ProcessBuilder(cmd).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor()
        out
    } catch (_: Exception) {
        ""
    }
}
