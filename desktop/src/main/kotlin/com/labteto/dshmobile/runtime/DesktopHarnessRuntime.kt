package com.labteto.dshmobile.runtime

import com.labteto.dshmobile.connection.LoopbackSignIn
import com.labteto.dshmobile.desktop.DesktopRuntime
import com.labteto.dshmobile.termux.StartSignIn
import com.labteto.dshmobile.ui.screens.connect.BuiltInHarness
import java.io.File
import java.net.HttpURLConnection
import java.util.ArrayDeque
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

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
    @Volatile private var activeDownloadConn: HttpURLConnection? = null
    @Volatile private var lastPort: Int = PortGuard.DEFAULT_PORT
    @Volatile private var servedPort: Int? = null
    @Volatile private var installed: InstalledRuntime? = null
    private val lifecycleMutex = Mutex()
    private val preservedUserDataDir: File get() = File(runtimeDir, "preserved-user-data")

    private val logLock = Any()
    private val logBuffer = ArrayDeque<String>(600)
    private val logFile: File get() = File(runtimeDir, "harness.log")
    private val pidFile: File get() = File(runtimeDir, "dsh.pid")
    private val instanceFile: File get() = File(runtimeDir, "instance.json")
    @Volatile private var adoptedHandle: ProcessHandle? = null

    @Volatile private var adoptionJob: Job? = null
    @Volatile private var cachedStorage: RuntimeStorageUsage? = null
    @Volatile private var cachedStorageAtMs: Long = 0L

    init {
        Runtime.getRuntime().addShutdownHook(Thread({ stopBlocking() }, "dsh-harness-shutdown"))
        adoptionJob = scope.launch(Dispatchers.IO) {
            runtimeDir.mkdirs()
            if (adoptRunningHarness()) {
                // A running local harness was already there; it is now under this app's control.
            } else {
                cleanupStale()
                detectExistingInstall()?.let { record ->
                    installed = record
                    if (_runtime.value is RuntimeState.NotInstalled) {
                        _runtime.value = RuntimeState.Stopped(record)
                    }
                }
            }
        }
    }

    val currentPort: Int get() = lastPort

    fun servedThisProcess(port: Int): Boolean = servedPort == port

    private fun abortInFlightBlockingWork() {
        runCatching { activeDownloadConn?.disconnect() }
        activeDownloadConn = null
        provisioningProcess?.let { p ->
            runCatching { p.descendants().forEach { it.destroyForcibly() } }
            runCatching { p.destroyForcibly() }
        }
        process?.stop()
    }

    override fun setUp(port: Int) {
        val prev = activeJob
        prev?.cancel()
        lastPort = port
        _settingUp.value = true
        activeJob = scope.launch(Dispatchers.IO) {
            abortInFlightBlockingWork()
            prev?.join()
            lifecycleMutex.withLock {
                try {
                    adoptionJob?.join()
                    currentCoroutineContext().ensureActive()
                    if (_runtime.value is RuntimeState.Running) {
                        appendLog("local harness: already running; set-up not needed")
                        return@withLock
                    }
                    runtimeDir.mkdirs()
                    val record = ensureInstalled() ?: return@withLock
                    currentCoroutineContext().ensureActive()
                    cachedStorage = null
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
    }

    override fun start(port: Int) {
        val prev = activeJob
        prev?.cancel()
        lastPort = port
        activeJob = scope.launch(Dispatchers.IO) {
            abortInFlightBlockingWork()
            prev?.join()
            lifecycleMutex.withLock {
                try {
                    adoptionJob?.join()
                    currentCoroutineContext().ensureActive()
                    if (_runtime.value is RuntimeState.Running) {
                        appendLog("local harness: already running; start ignored")
                        return@withLock
                    }
                    runtimeDir.mkdirs()
                    val record = installed ?: detectExistingInstall()?.also { installed = it }
                    if (record == null) {
                        // Nothing installed yet: run the set-up flow instead of failing silently.
                        _settingUp.value = true
                        val freshlyInstalled = ensureInstalled() ?: return@withLock
                        currentCoroutineContext().ensureActive()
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
    }

    private suspend fun startInternal(port: Int, record: InstalledRuntime) {
        currentCoroutineContext().ensureActive()
        cleanupStale(port)
        currentCoroutineContext().ensureActive()
        if (!PortGuard.isPortFree(port)) {
            // A harness left behind by an earlier run (or started outside the app) holds the port:
            // take it over instead of failing, so Stop / Restart work again.
            if (tryAdoptOnPort(port)) return
            appendLog("local harness: port $port is already in use by another program")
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
            onStopHook = { if (isLinux) killChrootHarness() },
        )
        process = runner
        appendLog("---- starting local harness on port $port")
        DesktopRuntime.logEvent("local harness: launching ${command.joinToString(" ")}")

        val outcome = runner.start(
            onStarted = { pid -> writePidFile(pid) },
            onExitAfterReady = { code, tail ->
                runCatching { pidFile.delete() }
                if (_runtime.value is RuntimeState.Running) {
                    appendLog("---- harness exited unexpectedly (code=$code)")
                    _runtime.value = RuntimeState.Failed(RuntimeFailure.Crashed(code, tail.takeLast(4000)), record)
                }
            },
        )
        if (!currentCoroutineContext().isActive || runner.wasStopped) {
            runner.stop()
            throw CancellationException("harness start cancelled")
        }
        when (outcome) {
            is HarnessProcess.Outcome.Ready -> {
                val actualPort = if (outcome.port in 1..65535) outcome.port else port
                appendLog("---- harness ready on 127.0.0.1:$actualPort; signing in")
                val signIn = loopbackSignIn.signIn(outcome.launchLine, actualPort)
                appendLog("---- sign-in result: $signIn")
                servedPort = actualPort
                val childPid = runner.pid
                if (isLinux) {
                    val chrootPid = chrootPidFile()?.takeIf { it.isFile }?.readText()?.trim()?.toLongOrNull()
                    if (chrootPid != null && chrootPid > 0L) {
                        writePidFile(chrootPid)
                        writeInstanceFile(chrootPid, actualPort, record.harnessVersion)
                    }
                } else if (childPid != null && childPid > 0L) {
                    writePidFile(childPid)
                    writeInstanceFile(childPid, actualPort, record.harnessVersion)
                }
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

    private val stopLock = Any()

    override fun stop() {
        adoptionJob?.cancel()
        val prev = activeJob
        prev?.cancel()
        activeJob = scope.launch(Dispatchers.IO) {
            abortInFlightBlockingWork()
            prev?.join()
            lifecycleMutex.withLock {
                stopInternal()
            }
        }
    }

    /** Synchronous shutdown used when the main window closes or the JVM shuts down. */
    fun stopBlocking() {
        adoptionJob?.cancel()
        activeJob?.cancel()
        abortInFlightBlockingWork()
        stopInternal()
    }

    private fun stopInternal() = synchronized(stopLock) {
        val record = installed
        if (record != null) _runtime.value = RuntimeState.Stopping(lastPort, record)
        if (isLinux) killChrootHarness()
        process?.stop()
        process = null
        provisioningProcess?.let { p ->
            runCatching { p.descendants().forEach { it.destroyForcibly() } }
            runCatching { p.destroyForcibly() }
        }
        provisioningProcess = null
        adoptedHandle?.let { h ->
            if (h.isAlive) {
                runCatching { h.descendants().forEach { it.destroy() } }
                runCatching { h.destroy() }
                val deadline = System.currentTimeMillis() + 1_500L
                while (h.isAlive && System.currentTimeMillis() < deadline) Thread.sleep(50)
                if (h.isAlive) {
                    runCatching { h.descendants().forEach { it.destroyForcibly() } }
                    runCatching { h.destroyForcibly() }
                }
            }
        }
        adoptedHandle = null
        runCatching { pidFile.delete() }
        runCatching { instanceFile.delete() }
        _settingUp.value = false
        _runtime.value = if (record != null) RuntimeState.Stopped(record) else RuntimeState.NotInstalled
    }

    private fun writePidFile(pid: Long) {
        runCatching {
            runtimeDir.mkdirs()
            pidFile.writeText(pid.toString())
        }
    }

    private fun writeInstanceFile(pid: Long, port: Int, harnessVersion: String) {
        runCatching {
            runtimeDir.mkdirs()
            instanceFile.writeText("""{"pid":$pid,"port":$port,"harnessVersion":"$harnessVersion"}""")
        }
    }

    private data class InstanceInfo(val pid: Long, val port: Int, val harnessVersion: String)

    private fun readInstanceInfo(): InstanceInfo? {
        if (!instanceFile.isFile) return null
        return runCatching {
            val text = instanceFile.readText()
            val pid = Regex(""""pid"\s*:\s*(\d+)""").find(text)?.groupValues?.get(1)?.toLongOrNull()
                ?: return@runCatching null
            val port = Regex(""""port"\s*:\s*(\d+)""").find(text)?.groupValues?.get(1)?.toIntOrNull()
                ?: PortGuard.DEFAULT_PORT
            val ver = Regex(""""harnessVersion"\s*:\s*"([^"]*)"""").find(text)?.groupValues?.get(1) ?: "unknown"
            InstanceInfo(pid, port, ver)
        }.getOrNull()
    }

    /** Every pid we have recorded for a harness we started: chroot dsh, instance.json, dsh.pid. */
    private fun recordedHarnessPids(): List<Long> = buildList {
        chrootPidFile()?.takeIf { it.isFile }?.readText()?.trim()?.toLongOrNull()
            ?.takeIf { it > 0L }?.let { add(it) }
        readInstanceInfo()?.pid?.takeIf { it > 0L }?.let { add(it) }
        pidFile.takeIf { it.isFile }?.readText()?.trim()?.toLongOrNull()
            ?.takeIf { it > 0L }?.let { add(it) }
    }.distinct()

    /**
     * Verifies [handle] is actually a DSH harness process rather than an unrelated Node.js server.
     *
     * OpenJDK on Windows leaves `ProcessHandle.info().arguments()` empty, so we accept either:
     *  - full command line (POSIX `arguments()` or Windows `Win32_Process.CommandLine`) containing `dsh`,
     *  - a `node.exe` binary located inside this app's own [runtimeDir], or
     *  - a `node` process whose PID came from our own recorded `dsh.pid` / `instance.json` when
     *    PowerShell WMI lookup is unavailable.
     */
    private fun matchesHarnessCmdLine(text: String): Boolean {
        if (text.contains("@deepseek-ai/dsh", ignoreCase = true)) return true
        if (text.contains("dsh-harness", ignoreCase = true)) return true
        if (Regex("""(^|[\s/\\])dsh(\.js|\.cmd|\.exe)?\s+web\b""", RegexOption.IGNORE_CASE).containsMatchIn(text)) return true
        val hasNode = text.contains("node", ignoreCase = true)
        val hasEntry = text.contains("lib/bin.js", ignoreCase = true) ||
            text.contains("lib\\bin.js", ignoreCase = true) ||
            text.contains("bin/dsh.js", ignoreCase = true) ||
            text.contains("bin\\dsh.js", ignoreCase = true)
        return hasNode && hasEntry
    }

    private fun isVerifiedHarnessProcess(handle: ProcessHandle, fromRecordedPid: Boolean): Boolean {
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
        if (isWindows) {
            val winCmdLine = runSilently(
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

    /**
     * Adopts the harness process [pid] (already listening on [port]) so this app can Stop and
     * Restart it. Refuses to adopt any process that does not verify as a DSH harness.
     */
    private fun adoptProcess(pid: Long, port: Int, info: InstanceInfo?, fromRecordedPid: Boolean): Boolean {
        if (pid <= 0L) return false
        val handle = ProcessHandle.of(pid).orElse(null) ?: return false
        if (!handle.isAlive) return false
        if (!isVerifiedHarnessProcess(handle, fromRecordedPid)) {
            appendLog("local harness: pid $pid is not a DSH harness process; not adopting it")
            return false
        }
        val effectivePort = if (port in 1..65535) port else lastPort
        val record = detectExistingInstall() ?: InstalledRuntime(
            releaseId = if (isLinux) "desktop-chroot" else "desktop",
            sequence = 0,
            harnessVersion = info?.harnessVersion ?: "unknown",
            nodeVersion = NodeDownloader.NODE_VERSION,
            baseId = if (isLinux) "chroot" else "desktop",
            harnessId = if (isLinux) "chroot" else "desktop",
        )
        adoptedHandle = handle
        installed = record
        servedPort = effectivePort
        lastPort = effectivePort
        writePidFile(pid)
        writeInstanceFile(pid, effectivePort, record.harnessVersion)
        appendLog("local harness: adopted running harness pid=$pid port=$effectivePort (v${record.harnessVersion})")
        _runtime.value = RuntimeState.Running(
            port = effectivePort,
            harnessVersion = record.harnessVersion,
            sinceEpochMs = System.currentTimeMillis(),
            signIn = StartSignIn.NO_TOKEN,
            installed = record,
        )
        handle.onExit().thenRun {
            if (adoptedHandle?.pid() == handle.pid()) {
                adoptedHandle = null
                runCatching { pidFile.delete() }
                runCatching { instanceFile.delete() }
                if (_runtime.value is RuntimeState.Running) {
                    appendLog("---- adopted harness exited (pid=$pid)")
                    _runtime.value = RuntimeState.Failed(
                        RuntimeFailure.Crashed(null, "Adopted local harness exited unexpectedly"),
                        record,
                    )
                }
            }
        }
        return true
    }

    /**
     * Adopts a local harness that is already running (e.g. left by an abnormal exit or started
     * externally) so the app regains Stop / Restart control instead of reporting the port as taken.
     *
     * Tries every pid we recorded first, then falls back to whatever process is listening on the
     * harness port (which is how a harness left by an older build is recovered).
     */
    private fun adoptRunningHarness(): Boolean {
        val info = readInstanceInfo()
        val port = info?.port?.takeIf { it in 1..65535 } ?: lastPort
        for (pid in recordedHarnessPids()) {
            if (adoptProcess(pid, port, info, fromRecordedPid = true)) return true
        }
        return tryAdoptOnPort(port)
    }

    /** Finds the process listening on [port] and adopts it when it is a harness. */
    private fun tryAdoptOnPort(port: Int): Boolean {
        if (port !in 1..65535) return false
        if (PortGuard.isPortFree(port)) return false
        val pid = findPidListeningOnPort(port) ?: return false
        return adoptProcess(pid, port, readInstanceInfo(), fromRecordedPid = false)
    }

    /** The pid listening on 127.0.0.1:[port], via netstat on Windows and ss/lsof on Linux. */
    private fun findPidListeningOnPort(port: Int): Long? {
        if (isWindows) {
            val out = runSilently(listOf("netstat", "-ano", "-p", "TCP")) ?: return null
            for (line in out.lineSequence()) {
                val cols = line.trim().split(Regex("\\s+"))
                if (cols.size < 5) continue
                if (!cols[0].equals("TCP", ignoreCase = true)) continue
                if (!cols[1].endsWith(":$port")) continue
                if (!cols[3].equals("LISTENING", ignoreCase = true)) continue
                val pid = cols[4].toLongOrNull()
                if (pid != null && pid > 0L) return pid
            }
            return null
        }
        val ss = runSilently(listOf("ss", "-ltnp")) ?: ""
        if (ss.isNotEmpty()) {
            for (line in ss.lineSequence()) {
                if (!line.contains(":$port ")) continue
                Regex("pid=(\\d+)").find(line)?.groupValues?.get(1)?.toLongOrNull()
                    ?.takeIf { it > 0L }?.let { return it }
            }
        }
        val lsof = runSilently(listOf("lsof", "-t", "-iTCP:$port", "-sTCP:LISTEN")) ?: return null
        return lsof.lineSequence().mapNotNull { it.trim().toLongOrNull() }.firstOrNull { it > 0L }
    }

    /**
     * Stops a stale local harness left behind by a previous run (matching upstream's
     * `HarnessSupervisor.cleanupStale`), guarding against PID reuse by checking its command line.
     */
    private fun cleanupStale(portToFree: Int? = null) {
        val activePid = process?.pid
        val adoptedPid = adoptedHandle?.pid()
        val candidates = buildList {
            if (pidFile.isFile) add(pidFile)
            if (isLinux) chrootPidFile()?.takeIf { it.isFile }?.let { add(it) }
        }
        var stoppedAny = false
        for (file in candidates) {
            val pid = runCatching { file.readText().trim().toLongOrNull() }.getOrNull()
            if (pid != null && pid > 0L && pid != activePid && pid != adoptedPid) {
                val handle = ProcessHandle.of(pid).orElse(null)
                if (handle != null && handle.isAlive) {
                    if (isVerifiedHarnessProcess(handle, fromRecordedPid = true)) {
                        appendLog("local harness: stopping stale process from previous run (pid=$pid)")
                        runCatching { handle.descendants().forEach { it.destroy() } }
                        runCatching { handle.destroy() }
                        val deadline = System.currentTimeMillis() + 1_500L
                        while (handle.isAlive && System.currentTimeMillis() < deadline) {
                            Thread.sleep(50)
                        }
                        if (handle.isAlive) {
                            runCatching { handle.descendants().forEach { it.destroyForcibly() } }
                            runCatching { handle.destroyForcibly() }
                        }
                        stoppedAny = true
                    }
                }
            }
            runCatching { file.delete() }
        }
        if (stoppedAny && portToFree != null) {
            val deadline = System.currentTimeMillis() + 1_500L
            while (!PortGuard.isPortFree(portToFree) && System.currentTimeMillis() < deadline) {
                Thread.sleep(50)
            }
        }
    }

    override fun restart() {
        val prev = activeJob
        prev?.cancel()
        activeJob = scope.launch(Dispatchers.IO) {
            abortInFlightBlockingWork()
            prev?.join()
            lifecycleMutex.withLock {
                adoptionJob?.join()
                stopInternal()
                val record = installed ?: detectExistingInstall()?.also { installed = it }
                if (record != null) startInternal(lastPort, record)
            }
        }
    }

    fun cancelSetUp() {
        val prev = activeJob
        prev?.cancel()
        _settingUp.value = false
        val record = installed
        _runtime.value = if (record != null) RuntimeState.Stopped(record) else RuntimeState.NotInstalled
        activeJob = scope.launch(Dispatchers.IO) {
            abortInFlightBlockingWork()
            if (isLinux) killChrootHarness()
            prev?.join()
            lifecycleMutex.withLock {
                provisioningProcess = null
                process = null
                _settingUp.value = false
                val rec = installed
                _runtime.value = if (rec != null) RuntimeState.Stopped(rec) else RuntimeState.NotInstalled
            }
        }
    }

    fun uninstall(keepUserData: Boolean): Boolean {
        val prev = activeJob
        prev?.cancel()
        activeJob = scope.launch(Dispatchers.IO) {
            abortInFlightBlockingWork()
            prev?.join()
            lifecycleMutex.withLock {
                stopInternal()
                val rootfs = File(runtimeDir, "rootfs")
                var removedOk = true
                if (isLinux && rootfs.exists()) {
                    val (uid, gid) = currentUidGid()
                    val script = ChrootProvisioning.uninstallScript(
                        rootfs = rootfs,
                        preservedUserDataDir = preservedUserDataDir,
                        keepUserData = keepUserData,
                        uid = uid,
                        gid = gid,
                    )
                    val (code, tail) = runStreaming(listOf("pkexec", "sh", "-c", script), "uninstall")
                    if (code != 0 || rootfs.exists()) {
                        removedOk = false
                        appendLog("local harness: chroot uninstall failed (exit $code): ${tail.takeLast(1000)}")
                        val rec = installed ?: detectExistingInstall()?.also { installed = it }
                        _runtime.value = RuntimeState.Failed(
                            RuntimeFailure.LaunchFailed("rootfs uninstall failed (exit $code)"),
                            rec,
                        )
                    }
                }
                if (!removedOk) return@withLock
                installed = null
                cachedStorage = null
                if (keepUserData) {
                    File(runtimeDir, "node_modules").deleteRecursively()
                    File(runtimeDir, "bin").deleteRecursively()
                    File(runtimeDir, "node").deleteRecursively()
                    if (!isLinux) rootfs.deleteRecursively()
                } else {
                    runtimeDir.deleteRecursively()
                    runtimeDir.mkdirs()
                }
                _runtime.value = RuntimeState.NotInstalled
            }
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
            if (!logFile.isFile) return@runCatching ""
            val maxBytes = 64 * 1024L
            java.io.RandomAccessFile(logFile, "r").use { raf ->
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

    /** Computed on [Dispatchers.IO] with a 10s cache so walking `node_modules` never freezes the UI. */
    suspend fun storageUsage(): RuntimeStorageUsage = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val existing = cachedStorage
        if (existing != null && now - cachedStorageAtMs < 10_000L) {
            return@withContext existing
        }
        val layers = dirSize(File(runtimeDir, "node_modules")) +
            dirSize(File(runtimeDir, "node")) +
            dirSize(File(runtimeDir, "rootfs"))
        val logs = if (logFile.isFile) logFile.length() else 0L
        RuntimeStorageUsage(
            layersBytes = layers,
            userDataBytes = 0L,
            cacheBytes = 0L,
            logBytes = logs,
        ).also {
            cachedStorage = it
            cachedStorageAtMs = System.currentTimeMillis()
        }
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

    private suspend fun ensureInstalled(): InstalledRuntime? {
        if (isLinux) return ensureChrootInstalled()
        return ensureWindowsInstalled()
    }

    private suspend fun ensureWindowsInstalled(): InstalledRuntime? {
        currentCoroutineContext().ensureActive()
        runtimeDir.mkdirs()
        val initProgress = DownloadProgress(layer = "base", layerIndex = 0, layerCount = 2, bytesDone = 0, bytesTotal = 0)
        _lastDownload.value = initProgress
        _runtime.value = RuntimeState.Downloading(initProgress)

        val ctx = currentCoroutineContext()
        val node = NodeDownloader.resolveNode(
            runtimeDir = runtimeDir,
            onLog = ::appendLog,
            onProgress = { done, total ->
                if (ctx.isActive) {
                    val p = DownloadProgress(layer = "base", layerIndex = 0, layerCount = 2, bytesDone = done, bytesTotal = total)
                    _lastDownload.value = p
                    _runtime.value = RuntimeState.Downloading(p)
                }
            },
            isCancelled = { !ctx.isActive },
            onConnection = { activeDownloadConn = it },
        )
        ctx.ensureActive()
        if (node == null) {
            appendLog("local harness: Node.js not found and download failed")
            _runtime.value = RuntimeState.Failed(RuntimeFailure.LaunchFailed("Node.js not found"), null)
            return null
        }

        val nodeExe = NodeDownloader.nodeExecPath(node)
        val env = NodeDownloader.envWithNode(nodeExe)

        if (findDshEntryJs() == null) {
            appendLog("local harness: installing @deepseek-ai/dsh@latest under ${runtimeDir.absolutePath}")
            _runtime.value = RuntimeState.Unpacking(
                UnpackProgress(layer = "harness", layerIndex = 1, layerCount = 2, entriesDone = 0, entriesTotal = 0, bytesDone = 0),
            )
            val registries = listOf<String?>(null, NodeDownloader.NPM_MIRROR_REGISTRY)
            var lastCode = -1
            var lastTail = ""
            for ((attempt, registry) in registries.withIndex()) {
                ctx.ensureActive()
                if (attempt > 0) {
                    appendLog("local harness: retrying npm install via mirror $registry")
                    // Give Windows file handles a moment to release, then clear partial node_modules.
                    kotlinx.coroutines.delay(800)
                    ctx.ensureActive()
                    runCatching { File(runtimeDir, "node_modules").deleteRecursively() }
                }
                val npmCmd = NodeDownloader.npmInstallCommand(nodeExe, runtimeDir, "@deepseek-ai/dsh@latest", registry = registry)
                appendLog("local harness: npm install -> ${npmCmd.joinToString(" ")}")
                val (code, tail) = runStreaming(npmCmd, "npm", extraEnv = env)
                ctx.ensureActive()
                lastCode = code
                lastTail = tail
                if (code == 0 && findDshEntryJs() != null) break
            }
            ctx.ensureActive()
            if (lastCode != 0 || findDshEntryJs() == null) {
                appendLog("local harness: npm install failed (exit $lastCode)")
                _runtime.value = RuntimeState.Failed(
                    RuntimeFailure.LaunchFailed("npm install failed (exit $lastCode)\n${lastTail.takeLast(2000)}"),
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

    private suspend fun ensureChrootInstalled(): InstalledRuntime? {
        currentCoroutineContext().ensureActive()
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
        val script = ChrootProvisioning.script(
            rootfs = rootfs,
            uid = uid,
            gid = gid,
            nodeVersion = NodeDownloader.NODE_VERSION,
            preservedUserDataDir = preservedUserDataDir,
        )
        val (code, tail) = runStreaming(listOf("pkexec", "sh", "-c", script), "rootfs")
        currentCoroutineContext().ensureActive()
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
        val file = chrootPidFile()?.takeIf { it.isFile } ?: return
        val pid = runCatching { file.readText().trim().toLongOrNull() }.getOrNull()
        if (pid != null && pid > 0L) {
            val handle = ProcessHandle.of(pid).orElse(null)
            if (handle != null && handle.isAlive && isVerifiedHarnessProcess(handle, fromRecordedPid = true)) {
                appendLog("local harness: stopping chroot harness pid $pid")
                runCatching { ProcessBuilder("kill", pid.toString()).start().waitFor() }
                val deadline = System.currentTimeMillis() + 1_500L
                while (handle.isAlive && System.currentTimeMillis() < deadline) {
                    try {
                        Thread.sleep(50)
                    } catch (_: InterruptedException) {
                        Thread.currentThread().interrupt()
                        break
                    }
                }
                if (handle.isAlive) {
                    runCatching { handle.descendants().forEach { it.destroyForcibly() } }
                    runCatching { handle.destroyForcibly() }
                    runCatching { ProcessBuilder("kill", "-9", pid.toString()).start().waitFor() }
                }
            } else if (handle != null && handle.isAlive) {
                appendLog("local harness: skipping kill for non-harness pid $pid (stale pid file)")
            }
        }
        runCatching { file.delete() }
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
