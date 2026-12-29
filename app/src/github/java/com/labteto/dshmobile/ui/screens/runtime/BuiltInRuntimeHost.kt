package com.labteto.dshmobile.ui.screens.runtime

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.labteto.dshmobile.R
import com.labteto.dshmobile.connection.ConnectStage
import com.labteto.dshmobile.runtime.BuiltInHarnessHost
import com.labteto.dshmobile.runtime.BuiltInHarnessState
import com.labteto.dshmobile.runtime.RuntimeAction
import com.labteto.dshmobile.runtime.RuntimeState
import com.labteto.dshmobile.ui.components.StateDotState

/** Status dot mapping shared by the Settings entry and the Remote Control sheet card. */
fun runtimeStateDot(runtime: RuntimeState): StateDotState = when (runtime) {
    is RuntimeState.Running -> StateDotState.Done
    is RuntimeState.Failed -> StateDotState.Error
    is RuntimeState.Stopped, RuntimeState.NotInstalled, is RuntimeState.NotSupported -> StateDotState.Idle
    else -> StateDotState.Running
}

/** Localized one-line status summary shared by the Settings entry and the Remote Control sheet card. */
@Composable
fun runtimeStatusText(runtime: RuntimeState, port: Int): String = when (runtime) {
    RuntimeState.NotInstalled -> stringResource(R.string.runtime_status_not_set_up)
    is RuntimeState.Running -> stringResource(R.string.runtime_card_running, port.toString())
    is RuntimeState.Stopped -> stringResource(R.string.runtime_status_stopped)
    is RuntimeState.Starting -> stringResource(R.string.runtime_card_starting)
    is RuntimeState.Stopping -> stringResource(R.string.runtime_card_stopping)
    is RuntimeState.Updating -> stringResource(R.string.runtime_card_updating)
    is RuntimeState.Failed -> stringResource(R.string.runtime_status_needs_attention)
    else -> stringResource(R.string.runtime_card_setting_up)
}

/**
 * Saveable modal page state and [RuntimeAction] dispatcher shared by [BuiltInSettingsEntry]
 * and `remoteLocalHarnessSection`.
 */
@Stable
class BuiltInRuntimePagesState internal constructor(
    setupOpenInitial: Boolean,
    controlsOpenInitial: Boolean,
    controlsAtLogInitial: Boolean,
    private val saveSetupOpen: (Boolean) -> Unit,
    private val saveControlsOpen: (Boolean) -> Unit,
    private val saveControlsAtLog: (Boolean) -> Unit,
) {
    var setupOpen by mutableStateOf(setupOpenInitial)
        private set
    var controlsOpen by mutableStateOf(controlsOpenInitial)
        private set
    var controlsAtLog by mutableStateOf(controlsAtLogInitial)
        private set

    fun openSetup() {
        setupOpen = true
        saveSetupOpen(true)
    }

    fun closeSetup() {
        setupOpen = false
        saveSetupOpen(false)
    }

    fun openControls(atLog: Boolean = false) {
        if (atLog) {
            controlsAtLog = true
            saveControlsAtLog(true)
        }
        controlsOpen = true
        saveControlsOpen(true)
    }

    fun closeControls() {
        controlsOpen = false
        controlsAtLog = false
        saveControlsOpen(false)
        saveControlsAtLog(false)
    }

    fun switchFromControlsToSetup() {
        controlsOpen = false
        setupOpen = true
        saveControlsOpen(false)
        saveSetupOpen(true)
    }

    fun handleAction(
        action: RuntimeAction,
        host: BuiltInHarnessHost,
        context: Context,
        onStart: () -> Unit,
        onStop: () -> Unit,
        onRestart: () -> Unit,
        onSetUp: () -> Unit,
    ) {
        when (action) {
            RuntimeAction.SetUp, RuntimeAction.ShowProgress -> openSetup()
            RuntimeAction.Start, RuntimeAction.RetryStart -> onStart()
            RuntimeAction.Stop -> onStop()
            RuntimeAction.Restart -> onRestart()
            RuntimeAction.RetryInstall -> {
                if (!host.isMetered()) onSetUp()
                openSetup()
            }
            RuntimeAction.FreeSpace -> RuntimeSystem.openStorageSettings(context)
            RuntimeAction.UpdateApp -> host.updateApp { RuntimeSystem.openAppUpdate(context) }
            RuntimeAction.OpenControls -> openControls()
            RuntimeAction.ShowLog -> openControls(atLog = true)
            RuntimeAction.Connect, RuntimeAction.UseOtherPort -> openControls()
        }
    }
}

@Composable
fun rememberBuiltInRuntimePages(): BuiltInRuntimePagesState {
    var setupOpen by rememberSaveable { mutableStateOf(false) }
    var controlsOpen by rememberSaveable { mutableStateOf(false) }
    var controlsAtLog by rememberSaveable { mutableStateOf(false) }
    return remember {
        BuiltInRuntimePagesState(
            setupOpenInitial = setupOpen,
            controlsOpenInitial = controlsOpen,
            controlsAtLogInitial = controlsAtLog,
            saveSetupOpen = { setupOpen = it },
            saveControlsOpen = { controlsOpen = it },
            saveControlsAtLog = { controlsAtLog = it },
        )
    }
}

/** Hosts [RuntimeSetupPage] and [RuntimeControlPage] for a [BuiltInRuntimePagesState]. */
@Composable
fun BuiltInRuntimePages(
    pages: BuiltInRuntimePagesState,
    host: BuiltInHarnessHost,
    state: BuiltInHarnessState,
    context: Context,
    port: Int,
    autoStart: Boolean,
    onAutoStartChange: (Boolean) -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onRestart: () -> Unit,
    onSetUp: () -> Unit,
    onUninstall: (Boolean) -> Unit,
) {
    val dispatch: (RuntimeAction) -> Unit = { action ->
        pages.handleAction(
            action = action,
            host = host,
            context = context,
            onStart = onStart,
            onStop = onStop,
            onRestart = onRestart,
            onSetUp = onSetUp,
        )
    }
    if (pages.setupOpen) {
        RuntimeSetupPage(
            host = host,
            state = state,
            connectStage = ConnectStage.Idle,
            onSetUp = onSetUp,
            onConnect = pages::closeSetup,
            canConnect = false,
            onAction = dispatch,
            onClose = pages::closeSetup,
        )
    }
    if (pages.controlsOpen) {
        RuntimeControlPage(
            host = host,
            port = port,
            autoStart = autoStart,
            onAutoStartChange = onAutoStartChange,
            onStart = onStart,
            onStop = onStop,
            onRestart = onRestart,
            onSetUp = pages::switchFromControlsToSetup,
            onAction = dispatch,
            onClose = pages::closeControls,
            onUninstall = onUninstall,
            scrollToLog = pages.controlsAtLog,
        )
    }
}
