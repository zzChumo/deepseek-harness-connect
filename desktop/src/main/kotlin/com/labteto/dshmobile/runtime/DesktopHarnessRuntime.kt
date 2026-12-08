package com.labteto.dshmobile.runtime

import com.labteto.dshmobile.connection.LoopbackSignIn
import com.labteto.dshmobile.desktop.DesktopRuntime
import com.labteto.dshmobile.termux.StartSignIn
import com.labteto.dshmobile.ui.screens.connect.BuiltInHarness
import com.sun.jna.Platform
import java.io.File
import java.net.HttpURLConnection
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
 * locally without root privileges on both Windows and Linux (system Node >= 24.9.0 -> bundled Node
 * -> downloaded Node 24, running `lib/bin.js` directly with no shell or chroot wrapper).
 *
 * Persistence lives in [HarnessInstanceStore], external process discovery in [HarnessProcessLocator],
 * log buffering/rotation in [HarnessLogBuffer], and Node/npm provisioning in [HarnessProvisioner].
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

    private val instanceStore = HarnessInstanceStore(runtimeDir)
    private val logBuffer = HarnessLogBuffer(runtimeDir)
    private val provisioner = HarnessProvisioner(
        runtimeDir = runtimeDir,
        onLog = logBuffer::append,
        onProvisioningProcess = { provisioningProcess = it },
        onDownloadConnection = { activeDownloadConn = it },
    )

    @Volatile private var process: HarnessProcess? = null
    @Volatile private var activeJob: Job? = null
    @Volatile private var provisioningProcess: Process? = null
    @Volatile private var activeDownloadConn: HttpURLConnection? = null
    @Volatile private var lastPort: Int = PortGuard.DEFAULT_PORT
    @Volatile private var servedPort: Int? = null
    @Volatile private var installed: InstalledRuntime? = null
    @Volatile private var adoptedHandle: ProcessHandle? = null
    @Volatile private var adoptionJob: Job? = null
    @Volatile private var cachedStorage: RuntimeStorageUsage? = null
    @Volatile private var cachedStorageAtMs: Long = 0L

    private val lifecycleMutex = Mutex()
    private val stopLock = Any()
    private val preservedUserDataDir: File get() = File(runtimeDir, "preserved-user-data")

    init {
        Runtime.getRuntime().addShutdownHook(Thread({ stopBlocking() }, "dsh-harness-shutdown"))
        adoptionJob = scope.launch(Dispatchers.IO) {
            runtimeDir.mkdirs()
            if (!adoptRunningHarness()) {
                cleanupStale()
                provisioner.detectExistingInstall()?.let { record ->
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
        provisioningProcess?.let { ProcessUtils.destroyTreeForcibly(it) }
        process?.stop()
    }

    /**
     * Cancels any in-flight lifecycle operation, aborts blocking network/subprocess calls, waits for
     * the previous job to finish, and executes [block] serialized under [lifecycleMutex].
     */
    private fun launchExclusive(
        cancelAdoption: Boolean = false,
        block: suspend () -> Unit,
    ) {
        if (cancelAdoption) adoptionJob?.cancel()
        val prev = activeJob
        prev?.cancel()
        activeJob = scope.launch(Dispatchers.IO) {
            abortInFlightBlockingWork()
            prev?.join()
            lifecycleMutex.withLock { block() }
        }
    }

    override fun setUp(port: Int) {
        lastPort = port
        _settingUp.value = true
        launchExclusive {
            try {
                adoptionJob?.join()
                currentCoroutineContext().ensureActive()
                if (_runtime.value is RuntimeState.Running) {
                    logBuffer.append("local harness: already running; set-up not needed")
                    return@launchExclusive
                }
                runtimeDir.mkdirs()
                val record = ensureInstalled() ?: return@launchExclusive
                currentCoroutineContext().ensureActive()
                cachedStorage = null
                installed = record
                _runtime.value = RuntimeState.Stopped(record)
                startInternal(port, record)
            } catch (_: CancellationException) {
                logBuffer.append("---- set-up cancelled")
                val rec = installed
                _runtime.value = if (rec != null) RuntimeState.Stopped(rec) else RuntimeState.NotInstalled
            } finally {
                _settingUp.value = false
            }
        }
    }

    override fun start(port: Int) {
        lastPort = port
        launchExclusive {
            try {
                adoptionJob?.join()
                currentCoroutineContext().ensureActive()
                if (_runtime.value is RuntimeState.Running) {
                    logBuffer.append("local harness: already running; start ignored")
                    return@launchExclusive
                }
                runtimeDir.mkdirs()
                val record = installed ?: provisioner.detectExistingInstall()?.also { installed = it }
                if (record == null) {
                    // Nothing installed yet: run the set-up flow instead of failing silently.
                    _settingUp.value = true
                    val freshlyInstalled = ensureInstalled() ?: return@launchExclusive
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

    private suspend fun ensureInstalled(): InstalledRuntime? = provisioner.ensureLocalNodeInstalled(
        onDownloadProgress = { progress ->
            _lastDownload.value = progress
            _runtime.value = RuntimeState.Downloading(progress)
        },
        onUnpacking = { unpack ->
            _runtime.value = RuntimeState.Unpacking(unpack)
        },
        onFailed = { failure ->
            _runtime.value = RuntimeState.Failed(failure, null)
        },
    )

    private suspend fun startInternal(port: Int, record: InstalledRuntime) {
        currentCoroutineContext().ensureActive()
        cleanupStale(port)
        currentCoroutineContext().ensureActive()
        if (!PortGuard.isPortFree(port)) {
            // A harness left behind by an earlier run (or started outside the app) holds the port:
            // take it over instead of failing, so Stop / Restart work again.
            if (tryAdoptOnPort(port)) return
            logBuffer.append("local harness: port $port is already in use by another program")
            _runtime.value = RuntimeState.Failed(RuntimeFailure.PortInUse(port), record)
            return
        }
        _runtime.value = RuntimeState.Starting(port, record)
        val spec = provisioner.harnessCommand(port)
        if (spec == null) {
            logBuffer.append("local harness: cannot build launch command (node or dsh missing)")
            _runtime.value = RuntimeState.Failed(RuntimeFailure.LaunchFailed("node or dsh missing"), record)
            return
        }
        val (command, extraEnv) = spec
        val runner = HarnessProcess(
            command = command,
            workDir = runtimeDir,
            extraEnv = extraEnv,
            onOutputLine = logBuffer::append,
        )
        process = runner
        logBuffer.append("---- starting local harness on port $port")
        DesktopRuntime.logEvent("local harness: launching ${command.joinToString(" ")}")

        val outcome = runner.start(
            onStarted = { pid -> instanceStore.writePid(pid) },
            onExitAfterReady = { code, tail ->
                instanceStore.deletePid()
                if (_runtime.value is RuntimeState.Running) {
                    logBuffer.append("---- harness exited unexpectedly (code=$code)")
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
                logBuffer.append("---- harness ready on 127.0.0.1:$actualPort; signing in")
                val signIn = loopbackSignIn.signIn(outcome.launchLine, actualPort)
                logBuffer.append("---- sign-in result: $signIn")
                servedPort = actualPort
                val childPid = runner.pid
                if (childPid != null && childPid > 0L) {
                    instanceStore.writePid(childPid)
                    instanceStore.writeInstance(HarnessInstanceInfo(childPid, actualPort, record.harnessVersion))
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
                logBuffer.append("---- exited before ready (code=${outcome.code})")
                _runtime.value = RuntimeState.Failed(
                    RuntimeFailure.ExitedBeforeReady(outcome.code, outcome.tail.takeLast(4000)),
                    record,
                )
            }
            is HarnessProcess.Outcome.TimedOut -> {
                logBuffer.append("---- timed out waiting for readiness line")
                _runtime.value = RuntimeState.Failed(
                    RuntimeFailure.ReadyTimeout(outcome.tail.takeLast(4000)),
                    record,
                )
            }
            is HarnessProcess.Outcome.LaunchFailed -> {
                logBuffer.append("---- launch failed: ${outcome.detail}")
                _runtime.value = RuntimeState.Failed(
                    RuntimeFailure.LaunchFailed(outcome.detail),
                    record,
                )
            }
        }
    }

    override fun stop() {
        launchExclusive(cancelAdoption = true) { stopInternal() }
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
        process?.stop()
        process = null
        provisioningProcess?.let { ProcessUtils.destroyTreeForcibly(it) }
        provisioningProcess = null
        adoptedHandle?.let { ProcessUtils.terminateTree(it, gracefulTimeoutMs = 1_500L) }
        adoptedHandle = null
        instanceStore.clearAll()
        _settingUp.value = false
        _runtime.value = if (record != null) RuntimeState.Stopped(record) else RuntimeState.NotInstalled
    }

    override fun restart() {
        launchExclusive {
            adoptionJob?.join()
            stopInternal()
            val record = installed ?: provisioner.detectExistingInstall()?.also { installed = it }
            if (record != null) startInternal(lastPort, record)
        }
    }

    fun cancelSetUp() {
        _settingUp.value = false
        val record = installed
        _runtime.value = if (record != null) RuntimeState.Stopped(record) else RuntimeState.NotInstalled
        launchExclusive {
            provisioningProcess = null
            process = null
            _settingUp.value = false
            val rec = installed
            _runtime.value = if (rec != null) RuntimeState.Stopped(rec) else RuntimeState.NotInstalled
        }
    }

    fun uninstall(keepUserData: Boolean): Boolean {
        launchExclusive {
            stopInternal()
            val rootfs = File(runtimeDir, "rootfs")
            var removedOk = true
            // Clean up any legacy root-owned chroot rootfs left behind by older Linux builds.
            if (Platform.isLinux() && rootfs.exists()) {
                runCatching { rootfs.deleteRecursively() }
                if (rootfs.exists()) {
                    val (uid, gid) = provisioner.currentUidGid()
                    val script = ChrootProvisioning.uninstallScript(
                        rootfs = rootfs,
                        preservedUserDataDir = preservedUserDataDir,
                        keepUserData = keepUserData,
                        uid = uid,
                        gid = gid,
                    )
                    val (code, tail) = provisioner.runStreaming(listOf("pkexec", "sh", "-c", script), "uninstall")
                    if (code != 0 || rootfs.exists()) {
                        removedOk = false
                        logBuffer.append("local harness: legacy rootfs uninstall failed (exit $code): ${tail.takeLast(1000)}")
                        val rec = installed ?: provisioner.detectExistingInstall()?.also { installed = it }
                        _runtime.value = RuntimeState.Failed(
                            RuntimeFailure.LaunchFailed("rootfs uninstall failed (exit $code)"),
                            rec,
                        )
                    }
                }
            }
            if (!removedOk) return@launchExclusive
            installed = null
            cachedStorage = null
            if (keepUserData) {
                File(runtimeDir, "node_modules").deleteRecursively()
                File(runtimeDir, "bin").deleteRecursively()
                File(runtimeDir, "node").deleteRecursively()
                if (!Platform.isLinux()) rootfs.deleteRecursively()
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

    fun logTail(lines: Int): String = logBuffer.tail(lines)

    /** Computed on [Dispatchers.IO] with a 10s cache so walking `node_modules` never freezes the UI. */
    suspend fun storageUsage(): RuntimeStorageUsage = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val existing = cachedStorage
        if (existing != null && now - cachedStorageAtMs < 10_000L) {
            return@withContext existing
        }
        val layers = provisioner.dirSize(File(runtimeDir, "node_modules")) +
            provisioner.dirSize(File(runtimeDir, "node")) +
            provisioner.dirSize(File(runtimeDir, "rootfs"))
        RuntimeStorageUsage(
            layersBytes = layers,
            userDataBytes = 0L,
            cacheBytes = 0L,
            logBytes = logBuffer.logBytes(),
        ).also {
            cachedStorage = it
            cachedStorageAtMs = System.currentTimeMillis()
        }
    }

    // ---- adoption & stale cleanup -----------------------------------------------------------

    private fun adoptProcess(
        pid: Long,
        port: Int,
        info: HarnessInstanceInfo?,
        fromRecordedPid: Boolean,
    ): Boolean {
        if (pid <= 0L) return false
        val handle = ProcessHandle.of(pid).orElse(null) ?: return false
        if (!handle.isAlive) return false
        if (!HarnessProcessLocator.isVerifiedHarnessProcess(handle, runtimeDir, fromRecordedPid)) {
            logBuffer.append("local harness: pid $pid is not a DSH harness process; not adopting it")
            return false
        }
        val effectivePort = if (port in 1..65535) port else lastPort
        val record = provisioner.detectExistingInstall() ?: InstalledRuntime(
            releaseId = "desktop",
            sequence = 0,
            harnessVersion = info?.harnessVersion ?: "unknown",
            nodeVersion = NodeDownloader.NODE_VERSION,
            baseId = "desktop",
            harnessId = "desktop",
        )
        adoptedHandle = handle
        installed = record
        servedPort = effectivePort
        lastPort = effectivePort
        instanceStore.writePid(pid)
        instanceStore.writeInstance(HarnessInstanceInfo(pid, effectivePort, record.harnessVersion))
        logBuffer.append("local harness: adopted running harness pid=$pid port=$effectivePort (v${record.harnessVersion})")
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
                instanceStore.clearAll()
                if (_runtime.value is RuntimeState.Running) {
                    logBuffer.append("---- adopted harness exited (pid=$pid)")
                    _runtime.value = RuntimeState.Failed(
                        RuntimeFailure.Crashed(null, "Adopted local harness exited unexpectedly"),
                        record,
                    )
                }
            }
        }
        return true
    }

    private fun adoptRunningHarness(): Boolean {
        val info = instanceStore.readInstance()
        val port = info?.port?.takeIf { it in 1..65535 } ?: lastPort
        for (pid in instanceStore.recordedPids()) {
            if (adoptProcess(pid, port, info, fromRecordedPid = true)) return true
        }
        return tryAdoptOnPort(port)
    }

    private fun tryAdoptOnPort(port: Int): Boolean {
        if (port !in 1..65535) return false
        if (PortGuard.isPortFree(port)) return false
        val pid = HarnessProcessLocator.findPidListeningOnPort(port) ?: return false
        return adoptProcess(pid, port, instanceStore.readInstance(), fromRecordedPid = false)
    }

    private fun cleanupStale(portToFree: Int? = null) {
        val activePid = process?.pid
        val adoptedPid = adoptedHandle?.pid()
        val pid = instanceStore.readPid()
        var stoppedAny = false
        if (pid != null && pid > 0L && pid != activePid && pid != adoptedPid) {
            val handle = ProcessHandle.of(pid).orElse(null)
            if (handle != null && handle.isAlive &&
                HarnessProcessLocator.isVerifiedHarnessProcess(handle, runtimeDir, fromRecordedPid = true)
            ) {
                logBuffer.append("local harness: stopping stale process from previous run (pid=$pid)")
                ProcessUtils.terminateTree(handle, gracefulTimeoutMs = 1_500L)
                stoppedAny = true
            }
            instanceStore.deletePid()
        }
        if (stoppedAny && portToFree != null) {
            val deadline = System.currentTimeMillis() + 1_500L
            while (!PortGuard.isPortFree(portToFree) && System.currentTimeMillis() < deadline) {
                Thread.sleep(50)
            }
        }
    }

    private fun desktopReleaseInfo(): RuntimeReleaseInfo = RuntimeReleaseInfo(
        releaseId = "desktop-node",
        harnessVersion = installed?.harnessVersion ?: "latest",
        layers = listOf(
            ReleaseLayerPlan("base", downloadBytes = 30L * 1024 * 1024, unpackedBytes = 100L * 1024 * 1024, entries = 1),
            ReleaseLayerPlan("harness", downloadBytes = 15L * 1024 * 1024, unpackedBytes = 60L * 1024 * 1024, entries = 1),
        ),
    )
}
