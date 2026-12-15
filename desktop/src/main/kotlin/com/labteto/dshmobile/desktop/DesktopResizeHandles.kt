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

private enum class ResizeEdge(val x11Direction: Int, val awtCursor: Int) {
    Left(LinuxX11WindowMoveResize.SIZE_LEFT, Cursor.W_RESIZE_CURSOR),
    Right(LinuxX11WindowMoveResize.SIZE_RIGHT, Cursor.E_RESIZE_CURSOR),
    Top(LinuxX11WindowMoveResize.SIZE_TOP, Cursor.N_RESIZE_CURSOR),
    Bottom(LinuxX11WindowMoveResize.SIZE_BOTTOM, Cursor.S_RESIZE_CURSOR),
    TopLeft(LinuxX11WindowMoveResize.SIZE_TOPLEFT, Cursor.NW_RESIZE_CURSOR),
    TopRight(LinuxX11WindowMoveResize.SIZE_TOPRIGHT, Cursor.NE_RESIZE_CURSOR),
    BottomLeft(LinuxX11WindowMoveResize.SIZE_BOTTOMLEFT, Cursor.SW_RESIZE_CURSOR),
    BottomRight(LinuxX11WindowMoveResize.SIZE_BOTTOMRIGHT, Cursor.SE_RESIZE_CURSOR),
}

/**
 * Thin invisible 8-way edge and corner resize strips for undecorated Compose Desktop windows
 * (used on Linux and whenever Windows native chrome is inactive).
 */
@Composable
internal fun ResizeHandles(window: ComposeWindow, maximized: Boolean, modifier: Modifier = Modifier) {
    // AWT window bounds (x, y, width, height) are in logical units (dp), matching window.minimumSize.
    val minSize = WindowBounds.minimumWindowSize(JnaPlatform.isWindows())
    val minWidth = minSize.width
    val minHeight = minSize.height
    if (maximized) return
    Box(modifier) {
        Box(
            Modifier.align(Alignment.CenterStart).fillMaxHeight().width(6.dp)
                .resizeDrag(window, maximized, ResizeEdge.Left, minWidth, minHeight),
        )
        Box(
            Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(6.dp)
                .resizeDrag(window, maximized, ResizeEdge.Right, minWidth, minHeight),
        )
        Box(
            Modifier.align(Alignment.TopCenter).fillMaxWidth().height(6.dp)
                .resizeDrag(window, maximized, ResizeEdge.Top, minWidth, minHeight),
        )
        Box(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(6.dp)
                .resizeDrag(window, maximized, ResizeEdge.Bottom, minWidth, minHeight),
        )
        Box(
            Modifier.align(Alignment.TopStart).size(12.dp)
                .resizeDrag(window, maximized, ResizeEdge.TopLeft, minWidth, minHeight),
        )
        Box(
            Modifier.align(Alignment.TopEnd).size(12.dp)
                .resizeDrag(window, maximized, ResizeEdge.TopRight, minWidth, minHeight),
        )
        Box(
            Modifier.align(Alignment.BottomStart).size(12.dp)
                .resizeDrag(window, maximized, ResizeEdge.BottomLeft, minWidth, minHeight),
        )
        Box(
            Modifier.align(Alignment.BottomEnd).size(12.dp)
                .resizeDrag(window, maximized, ResizeEdge.BottomRight, minWidth, minHeight),
        )
    }
}

private fun Modifier.resizeDrag(
    window: ComposeWindow,
    maximized: Boolean,
    edge: ResizeEdge,
    minWidth: Int,
    minHeight: Int,
): Modifier = this
    .pointerHoverIcon(PointerIcon(Cursor.getPredefinedCursor(edge.awtCursor)))
    .pointerInput(window, edge, maximized) {
        if (maximized) return@pointerInput
        val isLinux = JnaPlatform.isLinux()
        var startX = 0
        var startY = 0
        var startW = 0
        var startH = 0
        var startPointerX = 0
        var startPointerY = 0
        var active = false
        var nativeResizeActive = false
        detectDragGestures(
            onDragStart = {
                nativeResizeActive = false
                if (isLinux && LinuxX11WindowMoveResize.beginMoveResize(window, edge.x11Direction)) {
                    nativeResizeActive = true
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
            onDragEnd = { active = false; nativeResizeActive = false },
            onDragCancel = { active = false; nativeResizeActive = false },
            onDrag = { change, _ ->
                if (nativeResizeActive || !active) return@detectDragGestures
                change.consume()
                val pointer = WindowBounds.screenPointer() ?: return@detectDragGestures
                val dx = pointer.x - startPointerX
                val dy = pointer.y - startPointerY
                var x = startX
                var y = startY
                var w = startW
                var h = startH
                when (edge) {
                    ResizeEdge.Left, ResizeEdge.TopLeft, ResizeEdge.BottomLeft -> {
                        w = (startW - dx).coerceAtLeast(minWidth)
                        x = startX + (startW - w)
                    }
                    ResizeEdge.Right, ResizeEdge.TopRight, ResizeEdge.BottomRight -> {
                        w = (startW + dx).coerceAtLeast(minWidth)
                    }
                    else -> Unit
                }
                when (edge) {
                    ResizeEdge.Top, ResizeEdge.TopLeft, ResizeEdge.TopRight -> {
                        h = (startH - dy).coerceAtLeast(minHeight)
                        y = startY + (startH - h)
                    }
                    ResizeEdge.Bottom, ResizeEdge.BottomLeft, ResizeEdge.BottomRight -> {
                        h = (startH + dy).coerceAtLeast(minHeight)
                    }
                    else -> Unit
                }
                window.setBounds(x, y, w, h)
            },
        )
    }
