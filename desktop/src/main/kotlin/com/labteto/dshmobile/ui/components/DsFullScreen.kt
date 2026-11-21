package com.labteto.dshmobile.ui.components

import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.window.Dialog
import com.labteto.dshmobile.ui.theme.DsTheme

/**
 * Desktop counterpart of the app's full-screen page window.
 *
 * Android had to hand-build a dialog window to draw edge-to-edge under the system bars. A desktop
 * window has no system bars to dodge, so the same API is a plain Compose Desktop dialog: full-size
 * content, themed surface, dismissed by Escape or the close gesture.
 */
@Composable
fun DsFullScreenDialog(
    onDismissRequest: () -> Unit,
    containerColor: Color = DsTheme.colors.bgBase,
    visibleState: MutableTransitionState<Boolean>? = null,
    onWindowReady: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    if (visibleState != null && !visibleState.currentState && !visibleState.targetState) return
    Dialog(onDismissRequest = onDismissRequest) {
        if (onWindowReady != null) {
            val ready by rememberUpdatedState(onWindowReady)
            LaunchedEffect(Unit) { ready() }
        }
        Surface(Modifier.fillMaxSize(), color = containerColor) {
            Column(Modifier.fillMaxSize(), content = content)
        }
    }
}

/** The shared window wrapper the app's dialogs/sheets go through; no insets to pass on desktop. */
@Composable
internal fun DsWindow(
    onDismissRequest: () -> Unit,
    dimBehind: Boolean,
    content: @Composable (WindowInsets) -> Unit,
) {
    Dialog(onDismissRequest = onDismissRequest) {
        Column(Modifier.fillMaxSize()) {
            content(WindowInsets(0, 0, 0, 0))
        }
    }
}
