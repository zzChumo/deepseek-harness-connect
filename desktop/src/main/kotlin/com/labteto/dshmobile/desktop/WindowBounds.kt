package com.labteto.dshmobile.desktop

import androidx.compose.ui.awt.ComposeWindow
import java.awt.Dimension
import java.awt.GraphicsEnvironment
import java.awt.MouseInfo
import java.awt.Point
import java.awt.Rectangle
import java.awt.Toolkit

/**
 * Window bounds, work-area, and screen-clamping helpers shared by [WindowChrome] and
 * [DesktopResizeHandles].
 */
internal object WindowBounds {

    /** Minimum allowed logical window size (dp / AWT units) per platform. */
    fun minimumWindowSize(isWindows: Boolean): Dimension =
        Dimension(720, if (isWindows) 560 else 480)

    /** The mouse position in AWT/screen coordinates, or null when no pointer is available (headless). */
    fun screenPointer(): Point? = runCatching { MouseInfo.getPointerInfo()?.location }.getOrNull()

    /**
     * Keeps at least [visibleMargin] pixels of the window inside the union of all screens, and the
     * caption's vertical band on-screen, so a drag can never make the window unreachable.
     */
    fun clampToScreens(x: Int, y: Int, width: Int, height: Int): Point {
        val devices = runCatching {
            GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices
        }.getOrNull().orEmpty()
        if (devices.isEmpty()) return Point(x, y)
        var union = devices.first().defaultConfiguration.bounds
        devices.drop(1).forEach { union = union.union(it.defaultConfiguration.bounds) }
        return clampToUnion(x, y, width, height, union)
    }

    internal fun clampToUnion(x: Int, y: Int, width: Int, height: Int, union: Rectangle): Point {
        val visibleMargin = 120
        val minX = union.x - width + visibleMargin
        val maxX = union.x + union.width - visibleMargin
        val minY = union.y
        val maxY = union.y + union.height - 40
        return Point(
            x.coerceIn(minX, maxX),
            y.coerceIn(minY, maxY),
        )
    }

    /** Usable logical work area on the monitor containing [window], excluding panels/taskbars. */
    fun currentWorkArea(window: ComposeWindow): Rectangle {
        val gc = runCatching { window.graphicsConfiguration }.getOrNull()
        if (gc != null) {
            val b = gc.bounds
            val insets = runCatching { Toolkit.getDefaultToolkit().getScreenInsets(gc) }.getOrNull()
            val w = b.width - (insets?.left ?: 0) - (insets?.right ?: 0)
            val h = b.height - (insets?.top ?: 0) - (insets?.bottom ?: 0)
            if (w >= 400 && h >= 300) {
                return Rectangle(b.x + (insets?.left ?: 0), b.y + (insets?.top ?: 0), w, h)
            }
        }
        val maxBounds = runCatching { GraphicsEnvironment.getLocalGraphicsEnvironment().maximumWindowBounds }.getOrNull()
        if (maxBounds != null && maxBounds.width >= 400 && maxBounds.height >= 300) {
            return maxBounds
        }
        return Rectangle(0, 0, 1280, 800)
    }

    /**
     * True when [bounds] represents a genuine non-maximized window smaller than GNOME Mutter's ~80-85%
     * auto-maximize threshold in at least one axis.
     */
    fun isReasonableWindowedBounds(bounds: Rectangle, work: Rectangle): Boolean {
        if (bounds.width < 500 || bounds.height < 360) return false
        return bounds.width < (work.width * 0.90).toInt() || bounds.height < (work.height * 0.90).toInt()
    }

    fun safeRestoredBounds(saved: Rectangle?, work: Rectangle): Rectangle {
        if (saved != null && isReasonableWindowedBounds(saved, work)) {
            val w = saved.width.coerceAtMost((work.width * 0.88).toInt()).coerceAtLeast(minOf(640, work.width))
            val h = saved.height.coerceAtMost((work.height * 0.88).toInt()).coerceAtLeast(minOf(480, work.height))
            val clamped = clampToScreens(saved.x, saved.y, w, h)
            return Rectangle(clamped.x, clamped.y, w, h)
        }
        // Keep default restored size comfortably under GNOME Mutter's auto-maximize area threshold (~80%).
        val w = minOf(1080, (work.width * 0.78).toInt()).coerceAtLeast(minOf(640, work.width))
        val h = minOf(760, (work.height * 0.78).toInt()).coerceAtLeast(minOf(480, work.height))
        val x = work.x + (work.width - w) / 2
        val y = work.y + (work.height - h) / 2
        return Rectangle(x, y, w, h)
    }
}
