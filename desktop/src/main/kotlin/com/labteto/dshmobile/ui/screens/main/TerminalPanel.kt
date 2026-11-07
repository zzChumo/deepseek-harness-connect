package com.labteto.dshmobile.ui.screens.main

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.labteto.dshmobile.data.SessionStore
import com.labteto.dshmobile.ui.theme.DsTheme
import com.labteto.dshmobile.ui.theme.DsType

/**
 * Desktop counterpart of the workspace terminal.
 *
 * The Android panel is a WebView running xterm.js over the harness's terminal attachment; the
 * approved Windows replacement is a JCEF browser view. Until that lands (it is the last, heaviest
 * approved item), the pane states the truth instead of drawing a dead terminal.
 */
@Composable
internal fun TerminalPanel(store: SessionStore, state: PanelState, modifier: Modifier) {
    Box(modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
        Text(
            "Terminal arrives with the JCEF step.",
            style = DsType.std14,
            color = DsTheme.colors.labelTertiary,
        )
    }
}
