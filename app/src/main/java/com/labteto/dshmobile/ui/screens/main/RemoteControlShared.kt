package com.labteto.dshmobile.ui.screens.main

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import com.labteto.dshmobile.R
import com.labteto.dshmobile.connection.AppSettings
import com.labteto.dshmobile.core.wire.dto.PluginInventorySnapshot
import com.labteto.dshmobile.termux.HarnessControl
import com.labteto.dshmobile.termux.TermuxPaths
import com.labteto.dshmobile.ui.components.DsButton
import com.labteto.dshmobile.ui.components.DsButtonSize
import com.labteto.dshmobile.ui.components.DsButtonVariant
import com.labteto.dshmobile.ui.components.ToggleRow
import com.labteto.dshmobile.ui.screens.connect.LoopbackStatus
import com.labteto.dshmobile.ui.screens.connect.harnessFailureCommand
import com.labteto.dshmobile.ui.screens.connect.harnessFailureMessage
import com.labteto.dshmobile.ui.screens.settings.PluginsSheet
import com.labteto.dshmobile.ui.theme.DsSpacing
import com.labteto.dshmobile.ui.theme.DsTheme
import com.labteto.dshmobile.ui.theme.DsType

/**
 * Sidebar remote bar switches shared by the Remote Control sheet and App Settings.
 *
 * [showDividers] renders hairline separators between rows for bordered card groups while
 * keeping the Settings card layout divider-free.
 */
@Composable
internal fun RemoteBarPrefSwitches(
    settings: AppSettings,
    onUpdate: ((AppSettings) -> AppSettings) -> Unit,
    showDividers: Boolean = false,
) {
    val colors = DsTheme.colors
    ToggleRow(
        label = stringResource(R.string.remote_pref_pin_bar),
        checked = settings.remoteBarInSidebar,
        hint = stringResource(R.string.remote_pref_pin_bar_hint),
        onChange = { onUpdate { it.copy(remoteBarInSidebar = !it.remoteBarInSidebar) } },
    )
    if (showDividers) HorizontalDivider(color = colors.borderL1)
    ToggleRow(
        label = stringResource(R.string.remote_pref_compact_bar),
        checked = settings.remoteBarCompact,
        hint = stringResource(R.string.remote_pref_compact_bar_hint),
        enabled = settings.remoteBarInSidebar,
        onChange = { onUpdate { it.copy(remoteBarCompact = !it.remoteBarCompact) } },
    )
    if (showDividers) HorizontalDivider(color = colors.borderL1)
    ToggleRow(
        label = stringResource(R.string.remote_pref_confirm_disconnect),
        checked = settings.confirmDisconnect,
        hint = stringResource(R.string.remote_pref_confirm_disconnect_hint),
        onChange = { onUpdate { it.copy(confirmDisconnect = !it.confirmDisconnect) } },
    )
}

/**
 * Shared Termux permission flow, failure readout, and Start/Stop/Open Termux/OK button row used
 * by both the Remote Control sheet and App Settings Termux cards.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TermuxHarnessControls(
    control: HarnessControl,
    loopback: LoopbackStatus,
    hasPermission: () -> Boolean,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onOpenTermux: () -> Unit,
    onAcknowledge: () -> Unit,
) {
    val colors = DsTheme.colors
    // Which button opened the permission dialog; saveable so it survives configuration changes.
    var pendingStop by rememberSaveable { mutableStateOf(false) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            if (pendingStop) onStop() else onStart()
        }
    }

    (control as? HarnessControl.Failed)?.let { failed ->
        Text(harnessFailureMessage(failed.reason), style = DsType.caption11, color = colors.warnLabel)
        harnessFailureCommand(failed.reason)?.let { command ->
            Text(command, style = DsType.mdCode, color = colors.warnLabel)
        }
    }
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(DsSpacing.small),
        verticalArrangement = Arrangement.spacedBy(DsSpacing.xsmall),
    ) {
        val busy = control.busy
        when (loopback) {
            is LoopbackStatus.Down -> DsButton(
                text = stringResource(R.string.connect_loopback_start),
                onClick = {
                    if (hasPermission()) onStart()
                    else {
                        pendingStop = false
                        permissionLauncher.launch(TermuxPaths.PERMISSION)
                    }
                },
                enabled = !busy,
                variant = DsButtonVariant.Outline,
                size = DsButtonSize.Small,
            )
            LoopbackStatus.Unknown -> Unit
            else -> DsButton(
                text = stringResource(R.string.connect_loopback_stop),
                onClick = {
                    if (hasPermission()) onStop()
                    else {
                        pendingStop = true
                        permissionLauncher.launch(TermuxPaths.PERMISSION)
                    }
                },
                enabled = !busy,
                variant = DsButtonVariant.Outline,
                size = DsButtonSize.Small,
            )
        }
        DsButton(
            text = stringResource(R.string.connect_loopback_open_termux),
            onClick = onOpenTermux,
            variant = DsButtonVariant.Ghost,
            size = DsButtonSize.Small,
        )
        if (control is HarnessControl.Failed) {
            DsButton(
                text = stringResource(R.string.common_ok),
                onClick = onAcknowledge,
                variant = DsButtonVariant.Ghost,
                size = DsButtonSize.Small,
            )
        }
    }
}

/**
 * Opens the plugin manager screen when available, falling back to the read-only [PluginsSheet]
 * when the connected Harness does not expose plugin management.
 */
@Composable
internal fun PluginManagementDestination(
    pluginManagementAvailable: Boolean?,
    plugins: PluginInventorySnapshot?,
    onClose: () -> Unit,
    onDraftOpened: () -> Unit,
) {
    if (pluginManagementAvailable == false) {
        plugins?.let { PluginsSheet(it, onDismiss = onClose) }
    } else {
        PluginManagerScreen(onClose = onClose, onDraftOpened = onDraftOpened)
    }
}
