package com.labteto.dshmobile.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal actual fun screenWidth(): Dp {
    val px = LocalWindowInfo.current.containerSize.width
    return if (px > 0) with(LocalDensity.current) { px.toDp() } else 1280.dp
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal actual fun screenHeight(): Dp {
    val px = LocalWindowInfo.current.containerSize.height
    return if (px > 0) with(LocalDensity.current) { px.toDp() } else 860.dp
}
