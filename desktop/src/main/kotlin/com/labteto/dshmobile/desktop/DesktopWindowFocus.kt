package com.labteto.dshmobile.desktop

import java.awt.Component
import java.awt.Container
import java.awt.EventQueue
import java.awt.Frame
import java.awt.KeyboardFocusManager
import java.awt.Window
import java.util.concurrent.atomic.AtomicReference
import javax.swing.SwingUtilities
import javax.swing.Timer

/**
 * Tracks the primary desktop [Window] and ensures AWT keyboard focus lands on the inner Compose /
 * Skiko canvas (`SkiaLayer`) rather than getting stranded on `null` or the undecorated `JFrame`
 * shell after a native modal [java.awt.FileDialog] or sheet closes.
 */
internal object DesktopWindowFocus {

    private val primaryWindowRef = AtomicReference<Window?>(null)

    fun register(window: Window) {
        primaryWindowRef.set(window)
    }

    fun unregister(window: Window) {
        primaryWindowRef.compareAndSet(window, null)
    }

    /** Returns the active app [Frame] to use as the owner of native modal dialogs. */
    fun activeFrame(): Frame? =
        (primaryWindowRef.get() as? Frame)?.takeIf { it.isDisplayable && it.isVisible }
            ?: Frame.getFrames().firstOrNull { it.isDisplayable && it.isVisible }

    /**
     * True when the primary app window is displayable, visible, focused, and not minimized.
     * Used by desktop notifications to suppress alerts only when the user can actually see the
     * active session.
     */
    fun isPrimaryWindowFocused(): Boolean = isWindowFocused(primaryWindowRef.get())

    internal fun isWindowFocused(window: Window?): Boolean {
        if (window == null || !window.isDisplayable || !window.isVisible || !window.isFocused) return false
        if (window is Frame && (window.extendedState and Frame.ICONIFIED) != 0) return false
        return true
    }

    /**
     * Restores the primary window (if minimized/hidden), brings it to front, and focuses its
     * Compose canvas. Safe to call from any thread or in headless mode.
     */
    fun restoreAndFocusPrimaryWindow() {
        val target = primaryWindowRef.get() ?: activeFrame() ?: return
        EventQueue.invokeLater {
            runCatching {
                if (!target.isDisplayable) return@runCatching
                if (target is Frame && (target.extendedState and Frame.ICONIFIED) != 0) {
                    target.extendedState = target.extendedState and Frame.ICONIFIED.inv()
                }
                if (!target.isVisible) {
                    target.isVisible = true
                }
                LinuxX11WindowMoveResize.activateWindow(target)
                ensureKeyboardFocus(target, bringToFront = true)
            }
        }
    }

    /**
     * True when AWT will not currently deliver keyboard events to Compose's canvas inside [window]:
     * either the window itself is unfocused, or AWT's `focusOwner` is missing / stuck on the outer
     * `JFrame` instead of its focusable child canvas.
     */
    fun needsKeyboardFocus(window: Window): Boolean {
        if (!window.isFocused) return true
        val owner = KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner ?: return true
        return owner === window || !SwingUtilities.isDescendingFrom(owner, window)
    }

    /**
     * Transfers AWT keyboard focus to [window] and its inner focusable Compose canvas so key
     * presses (text input and shortcuts like Enter / Ctrl+Enter) reach Compose reliably.
     */
    fun ensureKeyboardFocus(window: Window, bringToFront: Boolean = false) {
        runCatching {
            if (bringToFront) window.toFront()
            if (!window.isFocused) window.requestFocus()
            (findFocusableCanvas(window) ?: window).requestFocusInWindow()
        }
    }

    /**
     * Restores AWT + Compose focus after a native modal dialog (`FileDialog` / `JFileChooser`)
     * closes. Re-applies once after 90 ms because GNOME/Mutter over XWayland (and Windows DWM on
     * undecorated frames) may complete focus handoff asynchronously after the dialog dismisses.
     */
    fun restoreAfterModalDialog(owner: Frame?, onFocusRestored: () -> Unit = {}) {
        val target: Window? = owner ?: primaryWindowRef.get()
        fun apply() {
            if (target != null && target.isDisplayable && target.isVisible) {
                ensureKeyboardFocus(target, bringToFront = true)
            }
            onFocusRestored()
        }
        EventQueue.invokeLater {
            apply()
            Timer(90) { apply() }.apply {
                isRepeats = false
                start()
            }
        }
    }

    /**
     * Finds the deepest visible, focusable descendant inside [container] that accepts keyboard
     * events (preferring a component with registered `KeyListener`s, i.e. Skiko's `SkiaLayer`).
     */
    internal fun findFocusableCanvas(container: Container): Component? {
        var fallback: Component? = null
        fun walk(parent: Container): Component? {
            for (child in parent.components) {
                if (!child.isVisible) continue
                if (child is Container) {
                    walk(child)?.let { return it }
                }
                if (child.isFocusable && child.isEnabled) {
                    if (child.keyListeners.isNotEmpty()) return child
                    if (fallback == null) fallback = child
                }
            }
            return null
        }
        return walk(container) ?: fallback
    }
}
