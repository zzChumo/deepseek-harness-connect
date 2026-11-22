package com.labteto.dshmobile.runtime

import com.labteto.dshmobile.connection.LoopbackSignIn
import com.labteto.dshmobile.desktop.DesktopRuntime
import com.labteto.dshmobile.ui.screens.connect.BuiltInHarness
import java.io.File
import java.util.ArrayDeque
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * The desktop local harness: a `BuiltInHarness` that provisions and runs `@deepseek-ai/dsh`
 * locally on both Windows (system Node -> bundled Node -> downloaded Node 24, running `lib/bin.js`
 * directly with no `cmd.exe` wrapper) and Linux (`pkexec` + `debootstrap` chroot rootfs).
 */
class DesktopHarnessRuntime(
    private val runtimeDir: File,
    private val loopbackSignIn: LoopbackSignIn,
) : BuiltInHarness {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _runtime = MutableStateFlow<RuntimeState>(RuntimeState.NotInstalled)
    private val _settingUp = MutableStateFlow(false)
    private val _lastDownload = MutableStateFlow<DownloadProgress?>(null)
    private val _outcome = MutableStateFlow<UpdateOutcome?>(null)

    val lastDownload: StateFlow<DownloadProgress?> = _lastDownload

    override val state: StateFlow<BuiltInHarnessState> = combine(
        _runtime,
        _settingUp,
        _lastDownload,
        _outcome,
    ) { runtime, settingUp, lastDl, outcome ->
        BuiltInHarnessState(
            runtime = runtime,
            release = desktopReleaseInfo(),
            settingUp = settingUp,
            lastDownload = lastDl,
            outcome = outcome,
        )
    }.stateIn(scope, SharingStarted.Eagerly, BuiltInHarnessState(RuntimeState.NotInstalled, release = desktopReleaseInfo()))

    @Volatile private var process: HarnessProcess? = null
    @Volatile private var activeJob: Job? = null
    @Volatile private var provisioningProcess: Process? = null
    @Volatile private var lastPort: Int = PortGuard.DEFAULT_PORT
    @Volatile private var servedPort: Int? = null
    @Volatile private var installed: InstalledRuntime? = null

    private val logLock = Any()
    private val logBuffer = ArrayDeque<String>(600)
    private val logFile: File get() = File(runtimeDir, "harness.log")

    init {
        runtimeDir.mkdirs()
        detectExistingInstall()?.let { record ->
            installed = record
            _runtime.value = RuntimeState.Stopped(record)
        }
    }

    val currentPort: Int get() = lastPort

    fun servedThisProcess(port: Int): Boolean =
        servedPort == port && _runtime.value is RuntimeState.Running

    override fun setUp(port: Int) {
        activeJob?.cancel()
        lastPort = port
        _settingUp.value = true
        activeJob = scope.launch {
            try {
                runtimeDir.mkdirs()
                val record = ensureInstalled() ?: return@launch
                installed = record
                _runtime.value = RuntimeState.Stopped(record)
                startInternal(port, record)
            } catch (_: CancellationException) {
                appendLog("---- set-up cancelled")
                val rec = installed
                _runtime.value = if (rec != null) RuntimeState.Stopped(rec) else RuntimeState.NotInstalled
            } finally {
                _settingUp.value = false
            }
        }
    }

    override fun start(port: Int) {
        activeJob?.cancel()
        lastPort = port
        activeJob = scope.launch {
            try {
                runtimeDir.mkdirs()
                val record = installed ?: detectExistingInstall()?.also { installed = it }
                if (record == null) {
                    // Nothing installed yet: run the set-up flow instead of failing silently.
                    _settingUp.value = true
                    val freshlyInstalled = ensureInstalled() ?: return@launch
                    installed = freshlyInstalled
                    _runtime.value = RuntimeState.Stopped(freshlyInstalled)
                    startInternal(port, freshlyInstalled)
                } else {
                    startInternal(port, record)
                }
            } catch (_: CancellationException) {
                val rec = installed
                _runtime.value = if (rec != null) RuntimeState.Stopped(rec) else RuntimeState.NotInstalled
            } finally {
                _settingUp.value = false
            }
        }
    }

    private suspend fun startInternal(port: Int, record: InstalledRuntime) {
        if (!PortGuard.isPortFree(port)) {
            appendLog("local harness: port $port is already in use")
            _runtime.value = RuntimeState.Failed(RuntimeFailure.PortInUse(port), record)
            return
        }
        _runtime.value = RuntimeState.Starting(port, record)
        val spec = harnessCommand(port)
        if (spec == null) {
            appendLog("local harness: cannot build launch command (node or dsh missing)")
            _runtime.value = RuntimeState.Failed(RuntimeFailure.LaunchFailed("node or dsh missing"), record)
            return
        }
        val (command, extraEnv) = spec
        val runner = HarnessProcess(
            command = command,
            workDir = runtimeDir,
            extraEnv = extraEnv,
            onOutputLine = ::appendLog,
        )
        process = runner
        appendLog("---- starting local harness on port $port")
        DesktopRuntime.logEvent("local harness: launching ${command.joinToString(" ")}")

        when (val outcome = runner.start(onExitAfterReady = { code, tail ->
            servedPort = null
            if (_runtime.value is RuntimeState.Running) {
                appendLog("---- harness exited unexpectedly (code=$code)")
                _runtime.value = RuntimeState.Failed(RuntimeFailure.Crashed(code, tail.takeLast(4000)), record)
            }
        })) {
            is HarnessProcess.Outcome.Ready -> {
                val actualPort = if (outcome.port in 1..65535) outcome.port else port
                appendLog("---- harness ready on 127.0.0.1:$actualPort; signing in")
                val signIn = loopbackSignIn.signIn(outcome.launchLine, actualPort)
                appendLog("---- sign-in result: $signIn")
                servedPort = actualPort
                _runtime.value = RuntimeState.Running(
                    port = actualPort,
                    harnessVersion = record.harnessVersion,
                    sinceEpochMs = System.currentTimeMillis(),
                    signIn = signIn,
                    installed = record,
                )
            }
            is HarnessProcess.Outcome.Exited -> {
                appendLog("---- exited before ready (code=${outcome.code})")
                _runtime.value = RuntimeState.Failed(
                    RuntimeFailure.ExitedBeforeReady(outcome.code, outcome.tail.takeLast(4000)),
                    record,
                )
            }
            is HarnessProcess.Outcome.TimedOut -> {
                appendLog("---- timed out waiting for readiness line")
                _runtime.value = RuntimeState.Failed(
                    RuntimeFailure.ReadyTimeout(outcome.tail.takeLast(4000)),
                    record,
                )
            }
            is HarnessProcess.Outcome.LaunchFailed -> {
                appendLog("---- launch failed: ${outcome.detail}")
                _runtime.value = RuntimeState.Failed(
                    RuntimeFailure.LaunchFailed(outcome.detail),
                    record,
                )
            }
        }
    }

    override fun stop() {
        activeJob?.cancel()
        scope.launch {
            stopInternal()
        }
    }

    private fun stopInternal() {
        val record = installed
        if (record != null) _runtime.value = RuntimeState.Stopping(lastPort, record)
        servedPort = null
        if (isLinux) killChrootHarness()
        process?.stop()
        process = null
        provisioningProcess?.let { p ->
            runCatching { p.descendants().forEach { it.destroyForcibly() } }
            runCatching { p.destroyForcibly() }
        }
        provisioningProcess = null
        _settingUp.value = false
        _runtime.value = if (record != null) RuntimeState.Stopped(record) else RuntimeState.NotInstalled
    }

    override fun restart() {
        activeJob?.cancel()
        activeJob = scope.launch {
            stopInternal()
            val record = installed ?: detectExistingInstall()?.also { installed = it }
            if (record != null) startInternal(lastPort, record)
        }
    }

    fun cancelSetUp() {
        activeJob?.cancel()
        provisioningProcess?.let { p ->
            runCatching { p.descendants().forEach { it.destroyForcibly() } }
            runCatching { p.destroyForcibly() }
        }
        provisioningProcess = null
        process?.stop()
        process = null
        _settingUp.value = false
        val record = installed
        _runtime.value = if (record != null) RuntimeState.Stopped(record) else RuntimeState.NotInstalled
    }

    fun uninstall(keepUserData: Boolean): Boolean {
        activeJob?.cancel()
        scope.launch {
            stopInternal()
            installed = null
            if (keepUserData) {
                File(runtimeDir, "node_modules").deleteRecursively()
                File(runtimeDir, "bin").deleteRecursively()
                File(runtimeDir, "node").deleteRecursively()
                File(runtimeDir, "rootfs").deleteRecursively()
            } else {
                runtimeDir.deleteRecursively()
                runtimeDir.mkdirs()
            }
            _runtime.value = RuntimeState.NotInstalled
        }
        return true
    }

    fun dismissOutcome() {
        _outcome.value = null
    }

    fun logTail(lines: Int): String {
        val fromMem = synchronized(logLock) {
            if (logBuffer.isEmpty()) null else logBuffer.toList().takeLast(lines).joinToString("\n")
        }
        if (!fromMem.isNullOrBlank()) return fromMem
        return runCatching {
            if (logFile.isFile) logFile.readLines().takeLast(lines).joinToString("\n") else ""
        }.getOrDefault("")
    }

    fun storageUsage(): RuntimeStorageUsage {
        val layers = dirSize(File(runtimeDir, "node_modules")) +
            dirSize(File(runtimeDir, "node")) +
            dirSize(File(runtimeDir, "rootfs"))
        val logs = if (logFile.isFile) logFile.length() else 0L
        return RuntimeStorageUsage(
            layersBytes = layers,
            userDataBytes = 0L,
            cacheBytes = 0L,
            logBytes = logs,
        )
    }

    // ---- detection & provisioning -----------------------------------------------------------

    private fun detectExistingInstall(): InstalledRuntime? {
        if (isLinux) {
            val rootfs = chrootRootfs() ?: return null
            appendLog("local harness: found existing chroot rootfs at ${rootfs.absolutePath}")
            return chrootRecord()
        }
        val dshEntry = findDshEntryJs() ?: return null
        val node = NodeDownloader.findExistingNode(runtimeDir) ?: return null
        appendLog("local harness: found existing install (${dshEntry.absolutePath}, node=$node)")
        return InstalledRuntime(
            releaseId = "desktop",
            sequence = 0,
            harnessVersion = readInstalledDshVersion() ?: "installed",
            nodeVersion = runSilently(listOf(node, "--version"))?.removePrefix("v") ?: NodeDownloader.NODE_VERSION,
            baseId = "desktop",
            harnessId = "desktop",
        )
    }

    private fun ensureInstalled(): InstalledRuntime? {
        if (isLinux) return ensureChrootInstalled()
        return ensureWindowsInstalled()
    }

    private fun ensureWindowsInstalled(): InstalledRuntime? {
        runtimeDir.mkdirs()
        val initProgress = DownloadProgress(layer = "base", layerIndex = 0, layerCount = 2, bytesDone = 0, bytesTotal = 0)
        _lastDownload.value = initProgress
        _runtime.value = RuntimeState.Downloading(initProgress)

        val node = NodeDownloader.resolveNode(
            runtimeDir = runtimeDir,
            onLog = ::appendLog,
            onProgress = { done, total ->
                val p = DownloadProgress(layer = "base", layerIndex = 0, layerCount = 2, bytesDone = done, bytesTotal = total)
                _lastDownload.value = p
                _runtime.value = RuntimeState.Downloading(p)
            },
        )
        if (node == null) {
            appendLog("local harness: Node.js not found and download failed")
            _runtime.value = RuntimeState.Failed(RuntimeFailure.LaunchFailed("Node.js not found"), null)
            return null
        }

        val npm = NodeDownloader.resolveNpm(runtimeDir, node)
        val env = NodeDownloader.envWithNode(node)

        if (findDshEntryJs() == null) {
            appendLog("local harness: installing @deepseek-ai/dsh under ${runtimeDir.absolutePath}")
            _runtime.value = RuntimeState.Unpacking(
                UnpackProgress(layer = "harness", layerIndex = 1, layerCount = 2, entriesDone = 0, entriesTotal = 0, bytesDone = 0),
            )
            val npmCmd = if (isWindows && npm.endsWith(".cmd", ignoreCase = true)) {
                listOf("cmd", "/c", npm, "install", "--prefix", runtimeDir.absolutePath, "@deepseek-ai/dsh")
            } else {
                listOf(npm, "install", "--prefix", runtimeDir.absolutePath, "@deepseek-ai/dsh")
            }
            val (code, tail) = runStreaming(npmCmd, "npm", extraEnv = env)
            if (code != 0 || findDshEntryJs() == null) {
                appendLog("local harness: npm install failed (exit $code)")
                _runtime.value = RuntimeState.Failed(
                    RuntimeFailure.LaunchFailed("npm install failed (exit $code)\n${tail.takeLast(2000)}"),
                    null,
                )
                return null
            }
        }

        val harnessVersion = readInstalledDshVersion() ?: "latest"
        val nodeVersion = runSilently(listOf(node, "--version"))?.removePrefix("v") ?: NodeDownloader.NODE_VERSION
        return InstalledRuntime(
            releaseId = "desktop",
            sequence = 0,
            harnessVersion = harnessVersion,
            nodeVersion = nodeVersion,
            baseId = "desktop",
            harnessId = "desktop",
        )
    }

    private fun harnessCommand(port: Int): Pair<List<String>, Map<String, String>>? {
        if (isLinux) return chrootCommand(port)?.let { it to emptyMap() }
        val node = NodeDownloader.findExistingNode(runtimeDir) ?: return null
        val entryJs = findDshEntryJs() ?: return null
        val cmd = listOf(node, entryJs.absolutePath, "web", "--no-open", "--port", port.toString())
        return cmd to NodeDownloader.envWithNode(node)
    }

    /** Locate `@deepseek-ai/dsh`'s JS entry (`lib/bin.js`) in runtimeDir or app install dir. */
    private fun findDshEntryJs(): File? {
        val roots = buildList {
            add(runtimeDir)
            NodeDownloader.appInstallDir()?.let {
                add(it)
                it.parentFile?.let { parent -> add(parent) }
            }
        }
        for (root in roots) {
            val pkgDir = File(root, "node_modules/@deepseek-ai/dsh")
            val direct = File(pkgDir, "lib/bin.js")
            if (direct.isFile) return direct
            val alt = File(pkgDir, "bin/dsh.js")
            if (alt.isFile) return alt
        }
        return null
    }

    private fun readInstalledDshVersion(): String? {
        val pkgJson = findDshEntryJs()?.parentFile?.parentFile?.let { File(it, "package.json") } ?: return null
        if (!pkgJson.isFile) return null
        return runCatching {
            Regex(""""version"\s*:\s*"([^"]+)"""").find(pkgJson.readText())?.groupValues?.get(1)
        }.getOrNull()
    }

    // ---- linux chroot -----------------------------------------------------------------------

    private val isLinux: Boolean get() = System.getProperty("os.name", "").lowercase().contains("linux")
    private val isWindows: Boolean get() = System.getProperty("os.name", "").lowercase().contains("win")

    private fun chrootRootfs(): File? = sequenceOf(
        System.getenv("DSH_CHROOT_ROOT"),
        File(runtimeDir, "rootfs").absolutePath,
        "/opt/dsh-connect/rootfs",
    ).mapNotNull { it }
        .map { File(it) }
        .firstOrNull { root ->
            root.isDirectory && (
                File(root, "usr/local/bin/dsh").exists() ||
                    File(root, "opt/node/bin/dsh").exists() ||
                    File(root, "opt/dsh").isDirectory
                )
        }

    private fun ensureChrootInstalled(): InstalledRuntime? {
        chrootRootfs()?.let { existing ->
            appendLog("local harness: chroot rootfs at ${existing.absolutePath}")
            return chrootRecord()
        }
        runtimeDir.mkdirs()
        val rootfs = File(runtimeDir, "rootfs")
        appendLog("local harness: provisioning chroot rootfs at ${rootfs.absolutePath} (pkexec + debootstrap)")
        val p = DownloadProgress(layer = "base", layerIndex = 0, layerCount = 2, bytesDone = 0, bytesTotal = 0)
        _lastDownload.value = p
        _runtime.value = RuntimeState.Downloading(p)

        val (uid, gid) = currentUidGid()
        val (code, tail) = runStreaming(listOf("pkexec", "sh", "-c", rootfsScript(rootfs, uid, gid)), "rootfs")
        if (code != 0 || chrootRootfs() == null) {
            appendLog("local harness: rootfs provisioning failed (exit $code)")
            _runtime.value = RuntimeState.Failed(
                RuntimeFailure.LaunchFailed("rootfs provisioning failed (exit $code)\n${tail.takeLast(3000)}"),
                null,
            )
            return null
        }
        appendLog("local harness: rootfs ready")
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

    private fun rootfsScript(rootfs: File, uid: Int, gid: Int): String {
        val path = rootfs.absolutePath
        val node = NodeDownloader.NODE_VERSION
        return buildString {
            appendLine("set -eu")
            appendLine("export PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin")
            appendLine("export DEBIAN_FRONTEND=noninteractive")
            appendLine("if ! command -v debootstrap >/dev/null 2>&1 || ! command -v curl >/dev/null 2>&1 || ! command -v xz >/dev/null 2>&1; then")
            appendLine("  apt-get update -qq")
            appendLine("  apt-get install -y -qq debootstrap ca-certificates curl xz-utils")
            appendLine("fi")
            // Pick a suite whose debootstrap script actually exists on this host (works on both Debian & Ubuntu).
            appendLine("SUITE=''; MIRROR=''")
            appendLine("for s in trixie bookworm stable; do")
            appendLine("  if [ -f \"/usr/share/debootstrap/scripts/\$s\" ]; then SUITE=\"\$s\"; MIRROR='http://deb.debian.org/debian'; break; fi")
            appendLine("done")
            appendLine("if [ -z \"\$SUITE\" ]; then")
            appendLine("  for s in noble jammy focal; do")
            appendLine("    if [ -f \"/usr/share/debootstrap/scripts/\$s\" ]; then SUITE=\"\$s\"; MIRROR='http://archive.ubuntu.com/ubuntu'; break; fi")
            appendLine("  done")
            appendLine("fi")
            appendLine("if [ -z \"\$SUITE\" ]; then echo 'No supported debootstrap suite script found' >&2; exit 1; fi")
            appendLine("echo \"Using debootstrap suite=\$SUITE mirror=\$MIRROR\"")
            appendLine("rm -rf '$path'")
            appendLine("mkdir -p '$path'")
            appendLine("debootstrap --variant=minbase --include=ca-certificates,xz-utils,curl \"\$SUITE\" '$path' \"\$MIRROR\"")
            appendLine("cp -L /etc/resolv.conf '$path/etc/resolv.conf'")
            appendLine("tmp=\$(mktemp -d)")
            appendLine("curl -fsSL 'https://nodejs.org/dist/v$node/node-v$node-linux-x64.tar.xz' -o \"\$tmp/node.tar.xz\"")
            appendLine("tar -xJf \"\$tmp/node.tar.xz\" -C \"\$tmp\"")
            appendLine("mkdir -p '$path/opt/node'")
            appendLine("cp -a \"\$tmp/node-v$node-linux-x64/.\" '$path/opt/node/'")
            appendLine("rm -rf \"\$tmp\"")
            appendLine("chroot '$path' /usr/bin/env -i HOME=/root PATH=/opt/node/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin /bin/sh -c 'npm install -g --prefix /usr/local @deepseek-ai/dsh'")
            appendLine("if [ ! -e '$path/usr/local/bin/dsh' ] && [ -e '$path/opt/node/bin/dsh' ]; then ln -sf /opt/node/bin/dsh '$path/usr/local/bin/dsh'; fi")
            appendLine("mkdir -p '$path/root' '$path/workspaces'")
            appendLine("chown -R $uid:$gid '$path/root' '$path/workspaces'")
        }
    }

    private fun chrootCommand(port: Int): List<String>? {
        val rootfs = chrootRootfs() ?: return null
        val (uid, gid) = currentUidGid()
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
        appendLog("local harness: stopping chroot harness pid $pid")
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

    private fun desktopReleaseInfo(): RuntimeReleaseInfo = RuntimeReleaseInfo(
        releaseId = if (isLinux) "desktop-chroot" else "desktop-node",
        harnessVersion = installed?.harnessVersion ?: "latest",
        layers = listOf(
            ReleaseLayerPlan("base", downloadBytes = 30L * 1024 * 1024, unpackedBytes = 100L * 1024 * 1024, entries = 1),
            ReleaseLayerPlan("harness", downloadBytes = 15L * 1024 * 1024, unpackedBytes = 60L * 1024 * 1024, entries = 1),
        ),
    )

    private fun appendLog(line: String) {
        DesktopRuntime.logEvent(line)
        synchronized(logLock) {
            if (logBuffer.size >= 500) logBuffer.removeFirst()
            logBuffer.addLast(line)
        }
        runCatching {
            runtimeDir.mkdirs()
            logFile.appendText("$line\n")
        }
    }

    private fun runStreaming(
        cmd: List<String>,
        tag: String,
        extraEnv: Map<String, String> = emptyMap(),
    ): Pair<Int, String> {
        runtimeDir.mkdirs()
        return try {
            val pb = ProcessBuilder(cmd).directory(runtimeDir).redirectErrorStream(true)
            if (extraEnv.isNotEmpty()) pb.environment().putAll(extraEnv)
            val p = pb.start()
            provisioningProcess = p
            val tail = StringBuilder()
            p.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                var line = reader.readLine()
                while (line != null) {
                    appendLog("[$tag] $line")
                    synchronized(tail) {
                        tail.append(line).append('\n')
                        if (tail.length > 16_000) tail.delete(0, tail.length - 12_000)
                    }
                    line = reader.readLine()
                }
            }
            val code = p.waitFor()
            provisioningProcess = null
            code to tail.toString()
        } catch (e: Exception) {
            provisioningProcess = null
            appendLog("[$tag] failed: ${e.message}")
            -1 to (e.message ?: e.javaClass.simpleName)
        }
    }

    private fun runSilently(cmd: List<String>): String? = try {
        val p = ProcessBuilder(cmd).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText().trim()
        if (p.waitFor() == 0) out else null
    } catch (_: Exception) {
        null
    }

    private fun dirSize(dir: File): Long {
        if (!dir.exists()) return 0L
        if (dir.isFile) return dir.length()
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }
}
