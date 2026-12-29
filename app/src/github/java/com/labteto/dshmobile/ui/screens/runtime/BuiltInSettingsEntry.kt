package com.labteto.dshmobile.ui.screens.runtime

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.labteto.dshmobile.R
import com.labteto.dshmobile.runtime.BuiltInHarnessHost
import com.labteto.dshmobile.runtime.RuntimeState
import com.labteto.dshmobile.ui.components.DsIcons
import com.labteto.dshmobile.ui.components.StateDot
import com.labteto.dshmobile.ui.components.clickable
import com.labteto.dshmobile.ui.components.rememberDsHaptics
import com.labteto.dshmobile.ui.theme.DsShapes
import com.labteto.dshmobile.ui.theme.DsSpacing
import com.labteto.dshmobile.ui.theme.DsTheme
import com.labteto.dshmobile.ui.theme.DsType

/**
 * Settings' "Harness on this phone": one row with the built-in harness's state that opens its
 * control page (and, before it is set up, the set-up page). Only where the built-in harness can run.
 */
@Composable
internal fun BuiltInSettingsEntry(
    host: BuiltInHarnessHost,
    port: Int,
    autoStart: Boolean,
    onAutoStartChange: (Boolean) -> Unit,
    onStart: () -> Unit,
    onStop: () -> Unit,
    onRestart: () -> Unit,
    onSetUp: () -> Unit,
    onUninstall: (Boolean) -> Unit,
) {
    val colors = DsTheme.colors
    val haptics = rememberDsHaptics()
    val context = LocalContext.current
    val state by host.state.collectAsStateWithLifecycle()
    val pages = rememberBuiltInRuntimePages()
    if (!state.supported) return

    val runtime = state.runtime
    Section(stringResource(R.string.settings_termux)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(DsShapes.row)
                .clickable(role = Role.Button) {
                    haptics.tap()
                    if (state.installed == null && !runtime.busy && runtime !is RuntimeState.Failed) pages.openSetup() else pages.openControls()
                }
                .heightIn(min = 64.dp)
                .padding(vertical = DsSpacing.small),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StateDot(runtimeStateDot(runtime), size = 8.dp)
            Spacer(Modifier.width(DsSpacing.medium))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(stringResource(R.string.runtime_card_title), style = DsType.std14, color = colors.labelPrimary)
                Text(
                    runtimeStatusText(runtime, port),
                    style = DsType.small13,
                    color = colors.labelTertiary,
                )
            }
            if (state.updateWorthShowing) {
                UpdateBadge(onClick = { pages.openControls() })
                Spacer(Modifier.width(DsSpacing.small))
            }
            Icon(DsIcons.ChevronRight, contentDescription = null, tint = colors.labelTertiary, modifier = Modifier.size(18.dp))
        }
    }

    BuiltInRuntimePages(
        pages = pages,
        host = host,
        state = state,
        context = context,
        port = port,
        autoStart = autoStart,
        onAutoStartChange = onAutoStartChange,
        onStart = onStart,
        onStop = onStop,
        onRestart = onRestart,
        onSetUp = onSetUp,
        onUninstall = onUninstall,
    )
}
