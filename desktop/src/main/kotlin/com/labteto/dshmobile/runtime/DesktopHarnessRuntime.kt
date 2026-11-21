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
 * Platform split lives in [harnessCommand] / [ensureInstalled]: Windows prefers the system `node`
 * (then a bundled one, then a download), while Linux enters a chroot rootfs through `pkexec` and
 * runs `dsh web` as the same user. The state machine, the port guard and the readiness watch are
 * shared.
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
                // Nothing installed yet: "Retry" after a failed set-up must run the set-up again
                // (on Linux that is the rootfs provisioning), not fail with "not installed".
                setUp(port)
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
            if (isLinux) killChrootHarness()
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

    /** System node first, then a bundled copy, then a download (Windows). */
    private fun nodeBin(): String? = NodeDownloader.resolveNode(runtimeDir)

    private fun ensureInstalled(): InstalledRuntime? {
        if (isLinux) return ensureChrootInstalled()
        val node = nodeBin()
        if (node == null) {
            DesktopRuntime.logEvent("local harness: no node found")
            _state.value = BuiltInHarnessState(RuntimeState.Failed(RuntimeFailure.LaunchFailed("Node.js not found"), null))
            return null
        }
        val npm = NodeDownloader.resolveNpm(runtimeDir, node)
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
        val harnessVersion = installedHarnessVersion(npm) ?: "unknown"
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
        if (isLinux) return chrootCommand(port)
        val binDir = File(runtimeDir, "node_modules/.bin")
        val dsh = if (isWindows) File(binDir, "dsh.cmd") else File(binDir, "dsh")
        if (!dsh.exists()) return null
        val args = listOf("web", "--no-open", "--port", port.toString())
        return if (isWindows) listOf("cmd", "/c", dsh.absolutePath) + args
        else listOf(dsh.absolutePath) + args
    }

    private fun installedHarnessVersion(npm: String): String? {
        val out = runBlockingProcessCaptured(listOf(npm, "list", "--prefix", runtimeDir.absolutePath, "--depth=0", "@deepseek-ai/dsh"))
        return Regex("""@deepseek-ai/dsh@([\w.\-+]+)""").find(out)?.groupValues?.get(1)
    }

    // ---- linux chroot -----------------------------------------------------------------------

    private val isLinux: Boolean get() = System.getProperty("os.name", "").lowercase().contains("linux")

    /** The chroot rootfs: env override, then the runtime dir, then the deb-installed location. */
    private fun chrootRootfs(): File? = sequenceOf(
        System.getenv("DSH_CHROOT_ROOT"),
        File(runtimeDir, "rootfs").absolutePath,
        "/opt/dsh-connect/rootfs",
    ).mapNotNull { it }
        .map { File(it) }
        .firstOrNull { root ->
            root.isDirectory && (File(root, "usr/local/bin/dsh").isFile || File(root, "opt/dsh").isDirectory)
        }

    private fun ensureChrootInstalled(): InstalledRuntime? {
        chrootRootfs()?.let { existing ->
            DesktopRuntime.logEvent("local harness: chroot rootfs at ${existing.absolutePath}")
            return chrootRecord()
        }
        // No rootfs yet: provision one with pkexec (polkit asks for the password) + debootstrap.
        val rootfs = File(runtimeDir, "rootfs")
        DesktopRuntime.logEvent("local harness: provisioning chroot rootfs at ${rootfs.absolutePath} (pkexec + debootstrap)")
        _state.value = BuiltInHarnessState(
            RuntimeState.Downloading(
                DownloadProgress(layer = "rootfs", layerIndex = 0, layerCount = 1, bytesDone = 0, bytesTotal = 0),
            ),
        )
        val (uid, gid) = currentUidGid()
        val (code, tail) = runStreaming(listOf("pkexec", "sh", "-c", rootfsScript(rootfs, uid, gid)), "rootfs")
        if (code != 0 || chrootRootfs() == null) {
            DesktopRuntime.logEvent("local harness: rootfs provisioning failed (exit $code)")
            _state.value = BuiltInHarnessState(
                RuntimeState.Failed(RuntimeFailure.LaunchFailed(tail.takeLast(4000)), null),
            )
            return null
        }
        DesktopRuntime.logEvent("local harness: rootfs ready")
        return chrootRecord()
    }

    private fun chrootRecord(): InstalledRuntime = InstalledRuntime(
        releaseId = "desktop-chroot",
        sequence = 0,
        harnessVersion = "chroot",
        nodeVersion = NodeDownloader.NODE_VERSION,
        baseId = "chroot",
        harnessId = "chroot",
    )

    /**
     * The one-time rootfs build, run as root through polkit. It installs debootstrap when missing,
     * builds a minbase trixie rootfs, drops the pinned Node in, installs `@deepseek-ai/dsh` into
     * `/usr/local` inside it, and hands `/root` + `/workspaces` to the invoking user so the
     * unprivileged `dsh web` can write there.
     */
    private fun rootfsScript(rootfs: File, uid: Int, gid: Int): String {
        val path = rootfs.absolutePath
        val node = NodeDownloader.NODE_VERSION
        return buildString {
            appendLine("set -eu")
            appendLine("export DEBIAN_FRONTEND=noninteractive")
            appendLine("if ! command -v debootstrap >/dev/null 2>&1; then")
            appendLine("  apt-get update -qq")
            appendLine("  apt-get install -y -qq debootstrap ca-certificates curl xz-utils")
            appendLine("fi")
            appendLine("rm -rf '$path'")
            appendLine("mkdir -p '$path'")
            appendLine("debootstrap --variant=minbase --include=ca-certificates,xz-utils,curl trixie '$path' http://deb.debian.org/debian")
            appendLine("cp -L /etc/resolv.conf '$path/etc/resolv.conf'")
            appendLine("tmp=\$(mktemp -d)")
            appendLine("curl -fsSL 'https://nodejs.org/dist/v$node/node-v$node-linux-x64.tar.xz' -o \"\$tmp/node.tar.xz\"")
            appendLine("tar -xJf \"\$tmp/node.tar.xz\" -C \"\$tmp\"")
            appendLine("mkdir -p '$path/opt/node'")
            appendLine("cp -a \"\$tmp/node-v$node-linux-x64/.\" '$path/opt/node/'")
            appendLine("rm -rf \"\$tmp\"")
            appendLine("chroot '$path' /usr/bin/env -i HOME=/root PATH=/opt/node/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin /bin/sh -c 'npm install -g --prefix /usr/local @deepseek-ai/dsh'")
            appendLine("mkdir -p '$path/root' '$path/workspaces'")
            appendLine("chown -R $uid:$gid '$path/root' '$path/workspaces'")
        }
    }

    /** Runs [cmd], streaming its output into the app log; returns (exit code, tail). */
    private fun runStreaming(cmd: List<String>, tag: String): Pair<Int, String> {
        return try {
            val process = ProcessBuilder(cmd).redirectErrorStream(true).start()
            val tail = StringBuilder()
            process.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                var line = reader.readLine()
                while (line != null) {
                    DesktopRuntime.logEvent("local harness[$tag]: $line")
                    synchronized(tail) { tail.append(line).append('\n') }
                    line = reader.readLine()
                }
            }
            process.waitFor() to tail.toString()
        } catch (e: Exception) {
            DesktopRuntime.logEvent("local harness[$tag]: failed: ${e.message}")
            -1 to (e.message ?: e.javaClass.simpleName)
        }
    }

    /**
     * Enter the rootfs through pkexec and run `dsh web` as the *same* user (`chroot --userspec`),
     * so the app can stop it by pid without holding root. The wrapper writes the child pid to
     * `/root/dsh.pid` inside the chroot (== `<rootfs>/root/dsh.pid` on the host), which
     * [killChrootHarness] reads back.
     */
    private fun chrootCommand(port: Int): List<String>? {
        val rootfs = chrootRootfs() ?: return null
        val (uid, gid) = currentUidGid()
        // The npm shim `dsh` starts with `#!/usr/bin/env node`, so node must be on PATH inside the
        // chroot; a clean env (not the app's) with /opt/node/bin first is what makes that hold.
        return listOf(
            "pkexec", "chroot", "--userspec=$uid:$gid", rootfs.absolutePath,
            "/usr/bin/env", "-i",
            "HOME=/root",
            "PATH=/opt/node/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
            "LANG=C.UTF-8", "TERM=dumb",
            "/bin/sh", "-c",
            "cd /root && echo \$\$ > /root/dsh.pid; exec dsh web --no-open --port $port",
        )
    }

    private fun chrootPidFile(): File? = chrootRootfs()?.let { File(it, "root/dsh.pid") }

    private fun killChrootHarness() {
        val pid = chrootPidFile()?.takeIf { it.isFile }?.readText()?.trim()?.toIntOrNull() ?: return
        DesktopRuntime.logEvent("local harness: stopping chroot harness pid $pid")
        runCatching { ProcessBuilder("kill", pid.toString()).start().waitFor() }
    }

    private fun currentUidGid(): Pair<Int, Int> {
        var uid = 1000
        var gid = 1000
        runCatching {
            File("/proc/self/status").readLines().forEach { line ->
                when {
                    line.startsWith("Uid:") -> uid = line.substringAfter("Uid:").trim().split(Regex("\\s+")).firstOrNull()?.toIntOrNull() ?: uid
                    line.startsWith("Gid:") -> gid = line.substringAfter("Gid:").trim().split(Regex("\\s+")).firstOrNull()?.toIntOrNull() ?: gid
                }
            }
        }
        return uid to gid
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
