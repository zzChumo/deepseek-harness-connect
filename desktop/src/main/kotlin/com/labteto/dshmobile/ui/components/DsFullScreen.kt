package com.labteto.dshmobile.ui.components

import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.window.Dialog
import com.labteto.dshmobile.ui.theme.DsTheme

/**
 * In-window overlay host mounted *below* `CaptionBar` inside `WindowChrome`.
 *
 * `androidx.compose.ui.window.Dialog` in Compose Desktop draws on the window's root popup layer,
 * which covers `WindowChrome`'s custom title bar (`y = 0..42dp`) with its dark scrim and content.
 * Mounting full-screen pages here keeps the custom title bar visible and interactive at all times.
 */
internal class DesktopOverlayHost {
    class Entry(
        val onDismiss: () -> Unit,
        content: @Composable () -> Unit,
    ) {
        var content by mutableStateOf(content)
    }

    val entries = mutableStateListOf<Entry>()
}

internal val LocalDesktopOverlayHost = compositionLocalOf<DesktopOverlayHost?> { null }

@Composable
internal fun DesktopOverlayHostScope(content: @Composable () -> Unit) {
    val host = remember { DesktopOverlayHost() }
    CompositionLocalProvider(LocalDesktopOverlayHost provides host) {
        Box(Modifier.fillMaxSize()) {
            content()
            host.entries.forEachIndexed { index, entry ->
                val isTop = index == host.entries.lastIndex
                val focusRequester = remember(entry) { FocusRequester() }
                if (isTop) {
                    LaunchedEffect(entry) { runCatching { focusRequester.requestFocus() } }
                }
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.32f))
                        .focusRequester(focusRequester)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {},
                        )
                        .onPreviewKeyEvent { ev ->
                            if (isTop && ev.type == KeyEventType.KeyDown && ev.key == Key.Escape) {
                                entry.onDismiss()
                                true
                            } else {
                                false
                            }
                        },
                ) {
                    entry.content()
                }
            }
        }
    }
}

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
        val currentContent by rememberUpdatedState(content)
        val entry = remember(overlayHost) {
            DesktopOverlayHost.Entry(
                onDismiss = { currentDismiss() },
                content = {
                    val ready = currentReady
                    if (ready != null) {
                        LaunchedEffect(Unit) { ready() }
                    }
                    Surface(Modifier.fillMaxSize(), color = currentColor) {
                        Column(Modifier.fillMaxSize(), content = currentContent)
                    }
                },
            )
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
