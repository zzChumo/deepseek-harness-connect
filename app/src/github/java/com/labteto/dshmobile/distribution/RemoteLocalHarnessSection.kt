package com.labteto.dshmobile.distribution

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.labteto.dshmobile.R
import com.labteto.dshmobile.connection.AppSettings
import com.labteto.dshmobile.models.AccountRequest
import com.labteto.dshmobile.models.AccountStatus
import com.labteto.dshmobile.models.canSignIn
import com.labteto.dshmobile.runtime.RuntimeAction
import com.labteto.dshmobile.runtime.RuntimeState
import com.labteto.dshmobile.runtime.runtimeActionLabel
import com.labteto.dshmobile.termux.StartSignIn
import com.labteto.dshmobile.ui.components.DsButton
import com.labteto.dshmobile.ui.components.DsButtonSize
import com.labteto.dshmobile.ui.components.DsButtonVariant
import com.labteto.dshmobile.ui.components.DsCard
import com.labteto.dshmobile.ui.components.StateDot
import com.labteto.dshmobile.ui.screens.harnesssettings.AccountHostViewModel
import com.labteto.dshmobile.ui.screens.runtime.BuiltInControlsViewModel
import com.labteto.dshmobile.ui.screens.runtime.BuiltInRuntimePages
import com.labteto.dshmobile.ui.screens.runtime.rememberBuiltInRuntimePages
import com.labteto.dshmobile.ui.screens.runtime.runtimeStateDot
import com.labteto.dshmobile.ui.screens.runtime.runtimeStatusText
import com.labteto.dshmobile.ui.theme.DsSpacing
import com.labteto.dshmobile.ui.theme.DsTheme
import com.labteto.dshmobile.ui.theme.DsType

/**
 * Built-in harness quick controls inside the Remote Control sheet (GitHub distribution only):
 * live status plus one-tap Start, Stop, Restart, and entry to the full runtime controls page.
 * Returns whether the device supports the built-in harness.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun remoteLocalHarnessSection(
    settings: AppSettings,
    port: Int,
    onLeaveLoopback: () -> Unit,
    onSetAutoStart: (Boolean) -> Unit,
): Boolean {
    val host = hiltViewModel<BuiltInControlsViewModel>().host
    val accountMonitor = hiltViewModel<AccountHostViewModel>().monitor
    val state by host.state.collectAsStateWithLifecycle()
    val builtInAccounts by accountMonitor.builtIn.collectAsStateWithLifecycle()
    if (!state.supported) return false

    val colors = DsTheme.colors
    val context = LocalContext.current
    val runtime = state.runtime
    val runningPort = (runtime as? RuntimeState.Running)?.takeIf { it.signIn == StartSignIn.SIGNED_IN }?.port
    LaunchedEffect(runningPort) { if (runningPort != null) accountMonitor.probeBuiltIn(runningPort) }
    val accountStatus = if (runningPort != null) builtInAccounts[runningPort] ?: AccountStatus.Unknown else AccountStatus.Unknown
    val pages = rememberBuiltInRuntimePages()

    val start = { host.start(port) }
    val stop = {
        onLeaveLoopback()
        host.stop()
    }
    val restart = { host.restart() }
    val setUp = { host.setUp(port) }
    val uninstall: (Boolean) -> Unit = { keepUserData ->
        onLeaveLoopback()
        host.uninstall(keepUserData)
    }

    Column(verticalArrangement = Arrangement.spacedBy(DsSpacing.small)) {
        com.labteto.dshmobile.ui.components.SectionHeader(stringResource(R.string.connect_loopback_title))
        DsCard(verticalArrangement = Arrangement.spacedBy(DsSpacing.small)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StateDot(runtimeStateDot(runtime))
            Spacer(Modifier.width(DsSpacing.small))
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.runtime_card_title),
                    style = DsType.rowTitle,
                    color = colors.labelPrimary,
                )
                Text(
                    runtimeStatusText(runtime, port),
                    style = DsType.small13,
                    color = colors.labelTertiary,
                )
            }
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(DsSpacing.small),
            verticalArrangement = Arrangement.spacedBy(DsSpacing.xsmall),
        ) {
            val busy = runtime.busy
            when (runtime) {
                RuntimeState.NotInstalled -> {
                    DsButton(
                        text = runtimeActionLabel(RuntimeAction.SetUp),
                        onClick = pages::openSetup,
                        variant = DsButtonVariant.Outline,
                        size = DsButtonSize.Small,
                    )
                }
                is RuntimeState.Running -> {
                    if (runningPort != null && accountStatus.canSignIn) {
                        DsButton(
                            text = stringResource(R.string.acct_sign_in_deepseek),
                            onClick = {
                                accountMonitor.open(
                                    AccountRequest.BuiltIn(
                                        runningPort,
                                        autoStart = accountStatus == AccountStatus.SignedOut,
                                    ),
                                )
                            },
                            enabled = !busy,
                            variant = DsButtonVariant.Primary,
                            size = DsButtonSize.Small,
                        )
                    }
                    DsButton(
                        text = runtimeActionLabel(RuntimeAction.Restart),
                        onClick = restart,
                        enabled = !busy,
                        variant = DsButtonVariant.Outline,
                        size = DsButtonSize.Small,
                    )
                    DsButton(
                        text = runtimeActionLabel(RuntimeAction.Stop),
                        onClick = stop,
                        enabled = !busy,
                        variant = DsButtonVariant.Outline,
                        size = DsButtonSize.Small,
                    )
                    DsButton(
                        text = runtimeActionLabel(RuntimeAction.OpenControls),
                        onClick = { pages.openControls() },
                        variant = DsButtonVariant.Ghost,
                        size = DsButtonSize.Small,
                    )
                }
                is RuntimeState.Stopped, is RuntimeState.Failed -> {
                    DsButton(
                        text = runtimeActionLabel(RuntimeAction.Start),
                        onClick = start,
                        enabled = !busy,
                        variant = DsButtonVariant.Outline,
                        size = DsButtonSize.Small,
                    )
                    DsButton(
                        text = runtimeActionLabel(RuntimeAction.OpenControls),
                        onClick = { pages.openControls() },
                        variant = DsButtonVariant.Ghost,
                        size = DsButtonSize.Small,
                    )
                }
                else -> {
                    DsButton(
                        text = runtimeActionLabel(RuntimeAction.OpenControls),
                        onClick = { pages.openControls() },
                        variant = DsButtonVariant.Ghost,
                        size = DsButtonSize.Small,
                    )
                }
            }
        }
    }
    }

    BuiltInRuntimePages(
        pages = pages,
        host = host,
        state = state,
        context = context,
        port = port,
        autoStart = settings.autoStartBuiltInHarness,
        onAutoStartChange = onSetAutoStart,
        onStart = start,
        onStop = stop,
        onRestart = restart,
        onSetUp = setUp,
        onUninstall = uninstall,
    )

    return true
}
