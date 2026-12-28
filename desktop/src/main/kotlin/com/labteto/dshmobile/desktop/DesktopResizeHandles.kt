package com.labteto.dshmobile.desktop

import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import com.sun.jna.Platform as JnaPlatform
import java.awt.Cursor

private enum class ResizeEdge(
    val x11Direction: Int,
    val awtCursor: Int,
    val alignment: Alignment,
    val horizontalSign: Int,
    val verticalSign: Int,
) {
    Left(LinuxX11WindowMoveResize.SIZE_LEFT, Cursor.W_RESIZE_CURSOR, Alignment.CenterStart, -1, 0),
    Right(LinuxX11WindowMoveResize.SIZE_RIGHT, Cursor.E_RESIZE_CURSOR, Alignment.CenterEnd, 1, 0),
    Top(LinuxX11WindowMoveResize.SIZE_TOP, Cursor.N_RESIZE_CURSOR, Alignment.TopCenter, 0, -1),
    Bottom(LinuxX11WindowMoveResize.SIZE_BOTTOM, Cursor.S_RESIZE_CURSOR, Alignment.BottomCenter, 0, 1),
    TopLeft(LinuxX11WindowMoveResize.SIZE_TOPLEFT, Cursor.NW_RESIZE_CURSOR, Alignment.TopStart, -1, -1),
    TopRight(LinuxX11WindowMoveResize.SIZE_TOPRIGHT, Cursor.NE_RESIZE_CURSOR, Alignment.TopEnd, 1, -1),
    BottomLeft(LinuxX11WindowMoveResize.SIZE_BOTTOMLEFT, Cursor.SW_RESIZE_CURSOR, Alignment.BottomStart, -1, 1),
    BottomRight(LinuxX11WindowMoveResize.SIZE_BOTTOMRIGHT, Cursor.SE_RESIZE_CURSOR, Alignment.BottomEnd, 1, 1),
    ;

    val isCorner: Boolean get() = horizontalSign != 0 && verticalSign != 0
}

/**
 * Thin invisible 8-way edge and corner resize strips for undecorated Compose Desktop windows
 * (used on Linux and whenever Windows native chrome is inactive).
 */
@Composable
internal fun ResizeHandles(window: ComposeWindow, maximized: Boolean, modifier: Modifier = Modifier) {
    if (maximized) return
    // AWT window bounds (x, y, width, height) are in logical units (dp), matching window.minimumSize.
    val minSize = WindowBounds.minimumWindowSize(JnaPlatform.isWindows())
    Box(modifier) {
        ResizeEdge.entries.forEach { edge ->
            val stripSize = when {
                edge.isCorner -> Modifier.size(12.dp)
                edge.horizontalSign != 0 -> Modifier.fillMaxHeight().width(6.dp)
                else -> Modifier.fillMaxWidth().height(6.dp)
            }
            Box(
                Modifier
                    .align(edge.alignment)
                    .then(stripSize)
                    .resizeDrag(window, edge, minSize.width, minSize.height),
            )
        }
    }
}

private fun Modifier.resizeDrag(
    window: ComposeWindow,
    edge: ResizeEdge,
    minWidth: Int,
    minHeight: Int,
): Modifier = this
    .pointerHoverIcon(PointerIcon(Cursor.getPredefinedCursor(edge.awtCursor)))
    .pointerInput(window, edge) {
        val isLinux = JnaPlatform.isLinux()
        var startX = 0
        var startY = 0
        var startW = 0
        var startH = 0
        var startPointerX = 0
        var startPointerY = 0
        var active = false
        detectDragGestures(
            onDragStart = {
                if (isLinux && LinuxX11WindowMoveResize.beginMoveResize(window, edge.x11Direction)) {
                    active = false
                    return@detectDragGestures
                }
                val pointer = WindowBounds.screenPointer()
                if (pointer == null) {
                    active = false
                    return@detectDragGestures
                }
                startX = window.x
                startY = window.y
                startW = window.width
                startH = window.height
                startPointerX = pointer.x
                startPointerY = pointer.y
                active = true
            },
            onDragEnd = { active = false },
            onDragCancel = { active = false },
            onDrag = { change, _ ->
                if (!active) return@detectDragGestures
                change.consume()
                val pointer = WindowBounds.screenPointer() ?: return@detectDragGestures
                val dx = pointer.x - startPointerX
                val dy = pointer.y - startPointerY
                val w = when (edge.horizontalSign) {
                    -1 -> (startW - dx).coerceAtLeast(minWidth)
                    1 -> (startW + dx).coerceAtLeast(minWidth)
                    else -> startW
                }
                val h = when (edge.verticalSign) {
                    -1 -> (startH - dy).coerceAtLeast(minHeight)
                    1 -> (startH + dy).coerceAtLeast(minHeight)
                    else -> startH
                }
                val x = if (edge.horizontalSign == -1) startX + (startW - w) else startX
                val y = if (edge.verticalSign == -1) startY + (startH - h) else startY
                window.setBounds(x, y, w, h)
            },
        )
    }
