package com.labteto.dshmobile.ui.adaptive

import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal actual fun Modifier.horizontalResizeCursor(): Modifier = this

internal actual fun platformDockedListMinimumWidth(measuredMinimum: Dp): Dp = measuredMinimum

internal actual val platformDockedListDragCanCollapse: Boolean = true

internal actual val platformDockedListResizeHandleWidth: Dp = 24.dp

internal actual val platformDockedListBodyDragEnabled: Boolean = true
