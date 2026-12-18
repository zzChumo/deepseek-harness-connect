package com.labteto.dshmobile.ui.addons

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect

internal class UiAddonsHost

internal val LocalUiAddonsHost = staticCompositionLocalOf<UiAddonsHost?> { null }

internal val LocalUiAddonsChrome = staticCompositionLocalOf<UiAddonsChrome?> { null }

internal data class UiAddonsRoom(val top: Float, val bottom: Float) {
    companion object {
        val None = UiAddonsRoom(0f, 0f)
    }
}

internal class UiAddonsChrome {
    var contentTop: Float? = null
    var composer: Rect? = null
    var tabArea: Rect? = null
    var room: UiAddonsRoom = UiAddonsRoom.None
}

internal fun Modifier.uiAddonsTabArea(chrome: UiAddonsChrome?): Modifier = this

internal fun Modifier.uiAddonsContentTop(chrome: UiAddonsChrome?): Modifier = this

internal fun Modifier.uiAddonsComposer(chrome: UiAddonsChrome?): Modifier = this

internal fun uiAddonsDefaultOn(context: Context): Boolean = false

@Composable
internal fun rememberUiAddonsHost(): UiAddonsHost? = null

@Composable
internal fun UiAddonsHereCard(sessionId: String?) = Unit

@Composable
internal fun UiAddonsChat(covered: Boolean, content: @Composable () -> Unit) {
    content()
}
