package com.labteto.dshmobile.ui.addons

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect

internal class UiAddonsHost

internal val LocalUiAddonsHost = staticCompositionLocalOf<UiAddonsHost?> { null }

internal val LocalUiAddonsChrome = staticCompositionLocalOf<UiAddonsChrome?> { null }

internal class UiAddonsChrome {
    var contentTop: Float? = null
    var composer: Rect? = null
}

internal fun Modifier.uiAddonsContentTop(chrome: UiAddonsChrome?): Modifier = this

internal fun Modifier.uiAddonsComposer(chrome: UiAddonsChrome?): Modifier = this

internal fun uiAddonsDefaultOn(context: Context): Boolean = false

@Composable
internal fun rememberUiAddonsHost(): UiAddonsHost? = null

@Composable
internal fun UiAddonsChat(covered: Boolean, content: @Composable () -> Unit) {
    content()
}
