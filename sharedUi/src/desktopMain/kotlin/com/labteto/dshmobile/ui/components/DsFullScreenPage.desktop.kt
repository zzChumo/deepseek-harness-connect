package com.labteto.dshmobile.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import com.labteto.dshmobile.ui.theme.DsAnimations
import com.labteto.dshmobile.ui.theme.DsTheme

@Composable
internal actual fun DsFullScreenPage(
    onDismissRequest: () -> Unit,
    visibleState: MutableTransitionState<Boolean>?,
    onWindowReady: (() -> Unit)?,
    content: @Composable ColumnScope.() -> Unit,
) {
    DsWindow(onDismissRequest = onDismissRequest, dimBehind = false) { _ ->
        if (onWindowReady != null) {
            val ready by rememberUpdatedState(onWindowReady)
            LaunchedEffect(Unit) {
                withFrameNanos { }
                ready()
            }
        }
        val page: @Composable () -> Unit = {
            Surface(Modifier.fillMaxSize(), color = DsTheme.colors.bgBase) {
                Column(Modifier.fillMaxSize(), content = content)
            }
        }
        if (visibleState == null) {
            page()
        } else {
            AnimatedVisibility(
                visibleState = visibleState,
                modifier = Modifier.fillMaxSize(),
                enter = DsAnimations.pageEnter,
                exit = DsAnimations.pageExit,
            ) { page() }
        }
    }
}
