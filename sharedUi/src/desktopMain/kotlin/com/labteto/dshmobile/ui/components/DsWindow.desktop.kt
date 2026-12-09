package com.labteto.dshmobile.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalContext
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.currentCompositionLocalContext
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/**
 * In-window overlay host mounted *below* `WindowChrome`'s custom title bar.
 *
 * Shared by both `:sharedUi`'s [DsWindow] (dialogs, full-screen composer, output viewer) and
 * `:desktop`'s `DsFullScreenDialog`, so overlays preserve chronological z-order, keep the
 * title bar interactive, avoid double-dimming, and inherit every call-site `CompositionLocal`.
 */
class DesktopOverlayHost {
    class Entry(
        val onDismiss: () -> Unit,
        dimBehind: Boolean,
        locals: CompositionLocalContext,
        content: @Composable () -> Unit,
    ) {
        var dimBehind by mutableStateOf(dimBehind)
        var locals by mutableStateOf(locals)
        var content by mutableStateOf(content)
    }

    val entries = mutableStateListOf<Entry>()
}

val LocalDesktopOverlayHost = compositionLocalOf<DesktopOverlayHost?> { null }

@Composable
fun DesktopOverlayHostScope(content: @Composable () -> Unit) {
    val host = remember { DesktopOverlayHost() }
    CompositionLocalProvider(LocalDesktopOverlayHost provides host) {
        Box(Modifier.fillMaxSize()) {
            content()
            host.entries.forEachIndexed { index, entry ->
                key(entry) {
                    val isTop = index == host.entries.lastIndex
                    val focusRequester = remember(entry) { FocusRequester() }
                    if (isTop) {
                        LaunchedEffect(entry) { runCatching { focusRequester.requestFocus() } }
                    }
                    val scrim = if (entry.dimBehind) {
                        Modifier.background(Color.Black.copy(alpha = 0.32f))
                    } else {
                        Modifier
                    }
                    Box(
                        Modifier
                            .fillMaxSize()
                            .then(scrim)
                            .focusRequester(focusRequester)
                            .focusable()
                            // Block pointer events from falling through to content below the
                            // overlay without using `.clickable`, which installs a FocusTarget
                            // that can steal focus from child SelectionContainers during drag
                            // selection and break Ctrl+C copy inside WorkspacePanels/FullPreview.
                            .pointerInput(Unit) {
                                awaitPointerEventScope {
                                    while (true) {
                                        val event = awaitPointerEvent(PointerEventPass.Main)
                                        event.changes.forEach { it.consume() }
                                    }
                                }
                            }
                            .onKeyEvent { ev ->
                                if (isTop && ev.type == KeyEventType.KeyDown && ev.key == Key.Escape) {
                                    entry.onDismiss()
                                    true
                                } else {
                                    false
                                }
                            },
                    ) {
                        CompositionLocalProvider(entry.locals) {
                            entry.content()
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal actual fun DsWindow(
    onDismissRequest: () -> Unit,
    dimBehind: Boolean,
    content: @Composable (insets: WindowInsets) -> Unit,
) {
    val overlayHost = LocalDesktopOverlayHost.current
    if (overlayHost != null) {
        val currentDismiss by rememberUpdatedState(onDismissRequest)
        val currentContent by rememberUpdatedState(content)
        val capturedLocals = currentCompositionLocalContext
        val entry = remember(overlayHost) {
            DesktopOverlayHost.Entry(
                onDismiss = { currentDismiss() },
                dimBehind = dimBehind,
                locals = capturedLocals,
                content = {
                    currentContent(WindowInsets(0, 0, 0, 0))
                },
            )
        }
        SideEffect {
            entry.dimBehind = dimBehind
            entry.locals = capturedLocals
        }
        DisposableEffect(overlayHost, entry) {
            overlayHost.entries.add(entry)
            onDispose { overlayHost.entries.remove(entry) }
        }
        return
    }

    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            scrimColor = if (dimBehind) Color.Black.copy(alpha = 0.32f) else Color.Transparent,
        ),
    ) {
        Box(Modifier.fillMaxSize().dismissOnEscape { onDismissRequest() }) {
            content(WindowInsets(0, 0, 0, 0))
        }
    }
}
