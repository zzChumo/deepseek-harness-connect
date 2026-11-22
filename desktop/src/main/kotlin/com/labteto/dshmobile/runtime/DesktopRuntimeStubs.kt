package com.labteto.dshmobile.runtime

import com.labteto.dshmobile.connection.LoopbackSignIn
import com.labteto.dshmobile.desktop.DesktopRuntime
import com.labteto.dshmobile.ui.screens.connect.BuiltInHarness
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Desktop counterpart of Android's `BuiltInHarnessHost`.
 *
 * Exposes the exact API consumed by the reused upstream UI (`BuiltInHarnessCard`,
 * `BuiltInSettingsEntry`, `RuntimeSetupPage`, `RuntimeControlPage`, `BuiltInOverlay`,
 * `CommandChoice`, `SandboxNotice`), backed by [DesktopHarnessRuntime].
 */
class BuiltInHarnessHost @Inject constructor(
    loopbackSignIn: LoopbackSignIn,
) : BuiltInHarness {

    private val engine = DesktopHarnessRuntime(
        runtimeDir = File(DesktopRuntime.appDataDir, "runtime"),
        loopbackSignIn = loopbackSignIn,
    )

    override val state: StateFlow<BuiltInHarnessState> get() = engine.state
    val lastDownload: StateFlow<DownloadProgress?> get() = engine.lastDownload
    val port: Int get() = engine.currentPort

    override fun setUp(port: Int) = engine.setUp(port)
    override fun start(port: Int) = engine.start(port)
    override fun stop() = engine.stop()
    override fun restart() = engine.restart()
    fun stopBlocking() = engine.stopBlocking()

    fun cancelSetUp() = engine.cancelSetUp()
    fun refreshRelease(force: Boolean = false) = Unit
    suspend fun checkRelease(): RuntimeInstaller.CheckResult = RuntimeInstaller.CheckResult.UpToDate
    fun update(): Boolean = false
    fun cancelUpdate() = Unit
    fun goBack(): Boolean = false
    fun dismissOutcome() = engine.dismissOutcome()
    fun uninstall(keepUserData: Boolean): Boolean = engine.uninstall(keepUserData)
    suspend fun storageUsage(): RuntimeStorageUsage = engine.storageUsage()
    fun logTail(lines: Int): String = engine.logTail(lines)
    fun servedThisProcess(port: Int): Boolean = engine.servedThisProcess(port)
    fun isMetered(): Boolean = false
    fun updateApp(onNothingFound: () -> Unit) = onNothingFound()

    private val _notifyUpdates = MutableStateFlow(false)
    val notifyUpdates: StateFlow<Boolean> get() = _notifyUpdates
    fun setNotifyUpdates(enabled: Boolean) { _notifyUpdates.value = enabled }

    private val _autoInstallUpdates = MutableStateFlow(false)
    val autoInstallUpdates: StateFlow<Boolean> get() = _autoInstallUpdates
    fun setAutoInstallUpdates(enabled: Boolean) { _autoInstallUpdates.value = enabled }

    private val _holdWakeLock = MutableStateFlow(false)
    val holdWakeLock: StateFlow<Boolean> get() = _holdWakeLock
    fun setHoldWakeLock(enabled: Boolean) { _holdWakeLock.value = enabled }

    private val _modulePack = MutableStateFlow(true)
    val modulePack: StateFlow<Boolean> get() = _modulePack
    fun setModulePack(enabled: Boolean) { _modulePack.value = enabled }

    private val _commandPermission = MutableStateFlow(CommandPermission.DEFAULT)
    val commandPermission: StateFlow<CommandPermission> get() = _commandPermission
    fun setCommandPermission(choice: CommandPermission) { _commandPermission.value = choice }

    private val _startedWithCommandPermission = MutableStateFlow<CommandPermission?>(null)
    val startedWithCommandPermission: StateFlow<CommandPermission?> get() = _startedWithCommandPermission

    private val _commandPermissionExplained = MutableStateFlow(true)
    val commandPermissionExplained: StateFlow<Boolean> get() = _commandPermissionExplained
    fun markCommandPermissionExplained() { _commandPermissionExplained.value = true }
}

/** Minimal `RuntimeInstaller.CheckResult` surface consumed by upstream `RuntimeControlPage` and `BuiltInOverlay`. */
object RuntimeInstaller {
    sealed interface CheckResult {
        data class Refused(val failure: RuntimeFailure) : CheckResult
        data object UpToDate : CheckResult
        data class Available(val downloadBytes: Long = 0L) : CheckResult
    }
}

class RuntimeUpdates @Inject constructor() {
    fun onAppOpen() = Unit
    suspend fun checkNow(): RuntimeInstaller.CheckResult = RuntimeInstaller.CheckResult.UpToDate
}

enum class CommandPermission(val envValue: String, val presetId: String) {
    RunIt("full", "danger-full-access"),
    AskFirst("ask", "ask-commands"),
    ;
    companion object {
        val DEFAULT: CommandPermission = RunIt
    }
}

fun offersCommandPermissionRestart(
    runtime: RuntimeState,
    startedWith: CommandPermission?,
    chosen: CommandPermission,
): Boolean {
    val running = runtime as? RuntimeState.Running ?: return false
    if (!running.installed.commandPermissions) return false
    return startedWith != null && startedWith != chosen
}

fun sandboxNoticeTarget(
    onBuiltIn: Boolean,
    chosen: CommandPermission,
    offered: Collection<String>,
): String? = chosen.presetId.takeIf { onBuiltIn && it in offered }

fun nextPort(current: Int): Int = if (current >= 65535) 3080 else current + 1

fun termuxSectionStartsOpen(installed: Boolean): Boolean = false
