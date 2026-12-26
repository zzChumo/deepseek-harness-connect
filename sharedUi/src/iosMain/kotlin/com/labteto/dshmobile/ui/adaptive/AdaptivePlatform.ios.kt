package com.labteto.dshmobile.ui.adaptive

import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp

internal actual fun Modifier.horizontalResizeCursor(): Modifier = this

internal actual fun platformDockedListMinimumWidth(measuredMinimum: Dp): Dp = measuredMinimum

internal actual val platformDockedListDragCanCollapse: Boolean = true
