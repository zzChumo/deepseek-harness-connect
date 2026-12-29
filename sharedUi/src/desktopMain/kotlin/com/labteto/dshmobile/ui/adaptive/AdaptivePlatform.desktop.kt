package com.labteto.dshmobile.ui.adaptive

import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.awt.Cursor

internal val DesktopDockedListMinWidth: Dp = 275.dp

internal actual fun Modifier.horizontalResizeCursor(): Modifier =
    pointerHoverIcon(PointerIcon(Cursor.getPredefinedCursor(Cursor.E_RESIZE_CURSOR)))

internal actual fun platformDockedListMinimumWidth(measuredMinimum: Dp): Dp =
    DesktopDockedListMinWidth

internal actual val platformDockedListDragCanCollapse: Boolean = false

internal actual val platformDockedListResizeHandleWidth: Dp = 10.dp

internal actual val platformDockedListBodyDragEnabled: Boolean = false
