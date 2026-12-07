package com.labteto.dshmobile.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.currentCompositionLocalContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.window.Dialog
import com.labteto.dshmobile.ui.theme.DsTheme

/**
 * Desktop counterpart of the app's full-screen page window.
 *
 * When mounted inside `WindowChrome`, renders into [LocalDesktopOverlayHost] so it fills the
 * client area *below* the custom title bar instead of covering the title bar. Falls back to a
 * Compose Desktop `Dialog` when rendered standalone (e.g., smoke tests).
 */
@Composable
fun DsFullScreenDialog(
    onDismissRequest: () -> Unit,
    containerColor: Color = DsTheme.colors.bgBase,
    visibleState: MutableTransitionState<Boolean>? = null,
    onWindowReady: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val overlayHost = LocalDesktopOverlayHost.current
    if (overlayHost != null) {
        val currentDismiss by rememberUpdatedState(onDismissRequest)
        val currentReady by rememberUpdatedState(onWindowReady)
        val currentColor by rememberUpdatedState(containerColor)
        val currentVisibleState by rememberUpdatedState(visibleState)
        val currentContent by rememberUpdatedState(content)
        val capturedLocals = currentCompositionLocalContext
        val entry = remember(overlayHost) {
            DesktopOverlayHost.Entry(
                onDismiss = { currentDismiss() },
                dimBehind = true,
                locals = capturedLocals,
                content = {
                    val ready = currentReady
                    if (ready != null) {
                        LaunchedEffect(Unit) { ready() }
                    }
                    val transitionState = currentVisibleState
                    if (transitionState != null) {
                        AnimatedVisibility(
                            visibleState = transitionState,
                            enter = fadeIn(),
                            exit = fadeOut(),
                        ) {
                            Surface(Modifier.fillMaxSize(), color = currentColor) {
                                Column(Modifier.fillMaxSize(), content = currentContent)
                            }
                        }
                    } else {
                        Surface(Modifier.fillMaxSize(), color = currentColor) {
                            Column(Modifier.fillMaxSize(), content = currentContent)
                        }
                    }
                },
            )
        }
        SideEffect {
            entry.locals = capturedLocals
        }
        DisposableEffect(overlayHost, entry) {
            overlayHost.entries.add(entry)
            onDispose { overlayHost.entries.remove(entry) }
        }
        return
    }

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
