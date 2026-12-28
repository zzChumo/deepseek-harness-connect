package com.labteto.dshmobile.desktop

import java.awt.AWTEvent
import java.awt.Component
import java.awt.EventQueue
import java.awt.Frame
import java.awt.MouseInfo
import java.awt.Point
import java.awt.Toolkit
import java.awt.event.InputEvent
import java.awt.event.MouseEvent
import java.awt.event.MouseWheelEvent
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.SwingUtilities
import kotlin.math.roundToInt

/**
 * Bridges native horizontal trackpad / tilt-wheel events into Compose Desktop.
 *
 * `java.awt.event.MouseWheelEvent` has no horizontal axis, so Compose Desktop's
 * `ComposeSceneMediator` only produces `scrollDelta.x` when `MouseWheelEvent.isShiftDown()` is
 * true. OpenJDK 17 AWT breaks horizontal scrolling on both desktop platforms:
 * - On Linux (X11 / XWayland), `sun.awt.X11.XWindow.isWheel()` only recognizes buttons 4 and 5
 *   (vertical). X11 horizontal scroll buttons 6 (left) and 7 (right) are decremented by 2 and
 *   posted as plain `MouseEvent`s with `button = 4` and `button = 5`.
 * - On Windows, AWT's native `WindowProc` ignores `WM_MOUSEHWHEEL` (`0x020E`) completely.
 *
 * Both paths below synthesize a `MouseWheelEvent` carrying `InputEvent.SHIFT_DOWN_MASK`, which
 * `ComposeSceneMediator` turns into `PointerEventType.Scroll(scrollDelta = Offset(x, 0f))` for
 * `SideScrollWheelHost` and any other horizontal scroll container.
 */
internal object DesktopHorizontalWheel {

    const val WM_MOUSEHWHEEL = 0x020E
    private const val WHEEL_DELTA = 120.0

    // X11 buttons 6 (left) and 7 (right) after OpenJDK XWindow's `button -= 2` mapping.
    // Physical mouse Back/Forward buttons on X11 are 8 and 9 -> AWT buttons 6 and 7, so 4/5 are
    // exclusively horizontal scroll on Linux.
    private const val LINUX_AWT_HSCROLL_LEFT = 4
    private const val LINUX_AWT_HSCROLL_RIGHT = 5

    private val linuxInstalled = AtomicBoolean(false)

    /** Installs the AWT `EventQueue` translator on Linux desktop (no-op elsewhere or headless). */
    fun installLinuxFilterIfNeeded() {
        if (!LinuxX11Support.isHeadfulLinux) return
        if (!linuxInstalled.compareAndSet(false, true)) return
        runCatching {
            Toolkit.getDefaultToolkit().systemEventQueue.push(
                object : EventQueue() {
                    override fun dispatchEvent(event: AWTEvent) {
                        if (shouldDropSyntheticTouchMouse(event)) return
                        val translated = translateLinuxHorizontalButton(event) ?: return
                        super.dispatchEvent(translated)
                    }
                },
            )
            DesktopRuntime.logEvent("horizontal wheel: installed Linux X11 button 6/7 EventQueue filter")
        }.onFailure {
            linuxInstalled.set(false)
            DesktopRuntime.logEvent("horizontal wheel: Linux filter install failed ${it.message}")
        }
    }

    /**
     * True when [event] is an OS-emulated pointer mouse event arriving while [DesktopTouchBridge]
     * is actively handling native XInput2 touch frames, so a tap or drag is not delivered twice.
     */
    internal fun shouldDropSyntheticTouchMouse(
        event: AWTEvent,
        suppressActive: Boolean = DesktopTouchBridge.shouldSuppressSyntheticMouse(),
    ): Boolean {
        if (!suppressActive || event !is MouseEvent || event is MouseWheelEvent) return false
        if (event.button > MouseEvent.BUTTON3) return false
        return when (event.id) {
            MouseEvent.MOUSE_PRESSED,
            MouseEvent.MOUSE_RELEASED,
            MouseEvent.MOUSE_CLICKED,
            MouseEvent.MOUSE_DRAGGED,
            MouseEvent.MOUSE_MOVED,
            -> true
            else -> false
        }
    }

    /**
     * Maps an AWT mouse button number on Linux to a horizontal scroll direction:
     * `-1` for left (X11 button 6 -> AWT button 4), `+1` for right (X11 button 7 -> AWT button 5),
     * or `0` for any other button (including physical Back/Forward which are X11 8/9 -> AWT 6/7).
     */
    internal fun linuxHorizontalDirection(awtButton: Int): Int = when (awtButton) {
        LINUX_AWT_HSCROLL_LEFT -> -1
        LINUX_AWT_HSCROLL_RIGHT -> 1
        else -> 0
    }

    /**
     * Translates a Linux AWT `MouseEvent` produced from X11 horizontal scroll (button 4 = left,
     * button 5 = right) into a Shift-modified `MouseWheelEvent`.
     *
     * Returns:
     * - a synthesized [MouseWheelEvent] for `MOUSE_PRESSED` on button 4/5,
     * - `null` for `MOUSE_RELEASED` / `MOUSE_CLICKED` on button 4/5 (so they are dropped),
     * - [event] unchanged for all other events.
     */
    internal fun translateLinuxHorizontalButton(event: AWTEvent): AWTEvent? {
        if (event !is MouseEvent || event is MouseWheelEvent) return event
        val direction = linuxHorizontalDirection(event.button)
        if (direction == 0) return event
        return when (event.id) {
            MouseEvent.MOUSE_PRESSED -> horizontalWheelEvent(
                source = event.component,
                whenMs = event.getWhen(),
                modifiersEx = event.modifiersEx or InputEvent.SHIFT_DOWN_MASK,
                localX = event.x,
                localY = event.y,
                screenX = event.xOnScreen,
                screenY = event.yOnScreen,
                wheelRotation = direction,
                preciseWheelRotation = direction.toDouble(),
            )
            MouseEvent.MOUSE_RELEASED, MouseEvent.MOUSE_CLICKED -> null
            else -> event
        }
    }

    /** Extracts signed wheel rotation in standard notches from a Win32 `WM_MOUSEHWHEEL` `wParam`. */
    internal fun windowsWheelDeltaToRotation(wParam: Long): Double {
        val rawDelta = ((wParam shr 16) and 0xFFFFL).toShort().toInt()
        return rawDelta.toDouble() / WHEEL_DELTA
    }

    /**
     * Synthesizes a Shift-modified [MouseWheelEvent] on the EDT from a Win32 `WM_MOUSEHWHEEL`
     * message intercepted by [WindowsNativeChrome].
     */
    fun dispatchWindowsHorizontalWheel(frame: Frame?, wParam: Long, lParam: Long) {
        if (frame == null) return
        val rotation = windowsWheelDeltaToRotation(wParam)
        if (rotation == 0.0) return
        val physScreenX = (lParam and 0xFFFFL).toShort().toInt()
        val physScreenY = ((lParam shr 16) and 0xFFFFL).toShort().toInt()
        val timestamp = System.currentTimeMillis()
        EventQueue.invokeLater {
            if (!frame.isDisplayable || !frame.isShowing) return@invokeLater
            val target: Component = DesktopWindowFocus.findFocusableCanvas(frame) ?: frame
            if (!target.isShowing) return@invokeLater
            val (localX, localY, screenX, screenY) = resolveLogicalCoordinates(target, physScreenX, physScreenY)
            val intRotation = if (rotation > 0.0) maxOf(1, rotation.roundToInt()) else minOf(-1, rotation.roundToInt())
            target.dispatchEvent(
                horizontalWheelEvent(
                    source = target,
                    whenMs = timestamp,
                    modifiersEx = InputEvent.SHIFT_DOWN_MASK,
                    localX = localX,
                    localY = localY,
                    screenX = screenX,
                    screenY = screenY,
                    wheelRotation = intRotation,
                    preciseWheelRotation = rotation,
                ),
            )
        }
    }

    private fun horizontalWheelEvent(
        source: Component,
        whenMs: Long,
        modifiersEx: Int,
        localX: Int,
        localY: Int,
        screenX: Int,
        screenY: Int,
        wheelRotation: Int,
        preciseWheelRotation: Double,
    ): MouseWheelEvent = MouseWheelEvent(
        source,
        MouseEvent.MOUSE_WHEEL,
        whenMs,
        modifiersEx,
        localX,
        localY,
        screenX,
        screenY,
        0,
        false,
        MouseWheelEvent.WHEEL_UNIT_SCROLL,
        1,
        wheelRotation,
        preciseWheelRotation,
    )

    private data class Coords(val localX: Int, val localY: Int, val screenX: Int, val screenY: Int)

    private fun resolveLogicalCoordinates(target: Component, physScreenX: Int, physScreenY: Int): Coords {
        val pointerScreen = runCatching { MouseInfo.getPointerInfo()?.location }.getOrNull()
        if (pointerScreen != null) {
            val local = Point(pointerScreen)
            SwingUtilities.convertPointFromScreen(local, target)
            return Coords(local.x, local.y, pointerScreen.x, pointerScreen.y)
        }
        val tx = target.graphicsConfiguration?.defaultTransform
        val scaleX = tx?.scaleX?.takeIf { it > 0.0 } ?: 1.0
        val scaleY = tx?.scaleY?.takeIf { it > 0.0 } ?: 1.0
        val logicalScreenX = (physScreenX / scaleX).roundToInt()
        val logicalScreenY = (physScreenY / scaleY).roundToInt()
        val origin = runCatching { target.locationOnScreen }.getOrElse { Point(0, 0) }
        return Coords(logicalScreenX - origin.x, logicalScreenY - origin.y, logicalScreenX, logicalScreenY)
    }
}
