package com.labteto.dshmobile.desktop

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Platform
import com.sun.jna.Pointer
import com.sun.jna.Structure
import java.awt.AWTEvent
import java.awt.Component
import java.awt.EventQueue
import java.awt.GraphicsEnvironment
import java.awt.KeyboardFocusManager
import java.awt.Toolkit
import java.awt.Window
import java.awt.event.AWTEventListener
import java.awt.event.FocusEvent
import java.awt.event.InputMethodEvent
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.SwingUtilities
import javax.swing.Timer
import kotlin.math.roundToInt

/**
 * Bridges Compose Desktop's [java.awt.im.InputMethodRequests.getTextLocation] to X11 XIM's
 * `XNSpotLocation` on Linux OpenJDK (JDK-8264728 / JDK-8278999).
 *
 * Standard Linux OpenJDK (`openjdk-17-jre` / `openjdk-21-jre`) never calls `getTextLocation` or
 * `XSetICValues(..., XNPreeditAttributes, XVaCreateNestedList(0, XNSpotLocation, ...))`, causing
 * IBus and Fcitx/Fcitx5 candidate popups to stay pinned at the bottom-left corner of the window.
 *
 * JetBrains Runtime (JBR) already implements native spot tracking, so this bridge automatically
 * no-ops on JBR, non-Linux platforms, headless environments, or if reflection / struct validation
 * fails.
 */
internal object LinuxXimSpotBridge {

    @Structure.FieldOrder("x", "y")
    class XPoint(
        @JvmField var x: Short = 0,
        @JvmField var y: Short = 0,
    ) : Structure()

    private interface X11Ime : Library {
        fun XVaCreateNestedList(unused: Int, vararg args: Any?): Pointer?
        fun XSetICValues(ic: Pointer, vararg args: Any?): Pointer?
        fun XFree(data: Pointer?): Int
        fun XFlush(display: Pointer): Int
    }

    private class ReflectionBridge(
        val inputMethodField: Field,
        val pDataField: Field,
        val awtLockMethod: Method,
        val awtUnlockMethod: Method,
        val getDisplayMethod: Method,
        val x11: X11Ime,
    )

    private val initialized = AtomicBoolean(false)
    @Volatile
    private var bridge: ReflectionBridge? = null

    private fun ensureBridge(): ReflectionBridge? {
        if (initialized.compareAndSet(false, true)) {
            bridge = createBridge()
        }
        return bridge
    }

    private fun createBridge(): ReflectionBridge? {
        if (!Platform.isLinux() || GraphicsEnvironment.isHeadless()) return null
        val vendor = System.getProperty("java.vendor", "")
        if (vendor.contains("JetBrains", ignoreCase = true)) {
            DesktopRuntime.logEvent("xim spot bridge: skipped on JetBrains Runtime ($vendor)")
            return null
        }
        return runCatching {
            val inputContextClass = Class.forName("sun.awt.im.InputContext")
            val inputMethodField = inputContextClass.getDeclaredField("inputMethod").apply {
                isAccessible = true
            }
            val x11ImBaseClass = Class.forName("sun.awt.X11InputMethodBase")
            val pDataField = x11ImBaseClass.getDeclaredField("pData").apply {
                isAccessible = true
            }
            val xToolkitClass = Class.forName("sun.awt.X11.XToolkit")
            val awtLockMethod = xToolkitClass.getMethod("awtLock").apply { isAccessible = true }
            val awtUnlockMethod = xToolkitClass.getMethod("awtUnlock").apply { isAccessible = true }
            val getDisplayMethod = xToolkitClass.getMethod("getDisplay").apply { isAccessible = true }
            val x11 = runCatching { Native.load("X11", X11Ime::class.java) }.getOrNull()
                ?: Native.load("libX11.so.6", X11Ime::class.java)
            DesktopRuntime.logEvent("xim spot bridge: initialized for Linux OpenJDK XIM")
            ReflectionBridge(
                inputMethodField = inputMethodField,
                pDataField = pDataField,
                awtLockMethod = awtLockMethod,
                awtUnlockMethod = awtUnlockMethod,
                getDisplayMethod = getDisplayMethod,
                x11 = x11,
            )
        }.onFailure { err ->
            DesktopRuntime.logEvent("xim spot bridge: unavailable (${err.javaClass.simpleName}: ${err.message})")
        }.getOrNull()
    }

    /**
     * Installs an AWT event listener that keeps XIM's `XNSpotLocation` synced with the active
     * Compose text field caret for [window]. Returns a disposer to uninstall the listener.
     */
    fun install(window: Window): () -> Unit {
        val activeBridge = ensureBridge() ?: return {}
        var lastIcAddr = 0L
        var lastX = Int.MIN_VALUE
        var lastY = Int.MIN_VALUE
        var loggedOnce = false

        fun syncNow() {
            if (!window.isShowing) return
            val focusOwner = KeyboardFocusManager.getCurrentKeyboardFocusManager().focusOwner ?: return
            if (focusOwner !== window && SwingUtilities.getWindowAncestor(focusOwner) !== window) return
            val req = focusOwner.inputMethodRequests ?: return
            val screenRect = runCatching { req.getTextLocation(null) }.getOrNull() ?: return
            if (screenRect.x == 0 && screenRect.y == 0 && screenRect.width == 0 && screenRect.height == 0) return

            val winLoc = runCatching { window.locationOnScreen }.getOrNull() ?: return
            val insets = window.insets
            val transform = window.graphicsConfiguration?.defaultTransform
            val scaleX = transform?.scaleX?.takeIf { it > 0.0 } ?: 1.0
            val scaleY = transform?.scaleY?.takeIf { it > 0.0 } ?: scaleX

            val caretHeight = screenRect.height.coerceIn(14, 48)
            val logicalX = screenRect.x - (winLoc.x + insets.left)
            val logicalY = (screenRect.y + caretHeight) - (winLoc.y + insets.top)
            val relX = (logicalX * scaleX).roundToInt().coerceIn(0, Short.MAX_VALUE.toInt())
            val relY = (logicalY * scaleY).roundToInt().coerceIn(0, Short.MAX_VALUE.toInt())

            val inputContext = focusOwner.inputContext ?: window.inputContext ?: return
            val inputMethod = runCatching { activeBridge.inputMethodField.get(inputContext) }.getOrNull() ?: return
            if (!activeBridge.pDataField.declaringClass.isInstance(inputMethod)) return
            val pData = runCatching { activeBridge.pDataField.getLong(inputMethod) }.getOrDefault(0L)
            if (pData == 0L) return

            runCatching {
                activeBridge.awtLockMethod.invoke(null)
                try {
                    val dataPtr = Pointer(pData)
                    val ptrSize = Native.POINTER_SIZE.toLong()
                    // X11InputMethodData starts with: XIC current_ic; XIC ic_active; XIC ic_passive;
                    val currentIc = dataPtr.getPointer(0L) ?: return
                    val icActive = dataPtr.getPointer(ptrSize)
                    val icPassive = dataPtr.getPointer(ptrSize * 2L)
                    // Self-validation guard: only call XSetICValues if struct invariant holds.
                    if (currentIc != icActive && currentIc != icPassive) return

                    val icAddr = Pointer.nativeValue(currentIc)
                    if (icAddr == lastIcAddr && relX == lastX && relY == lastY) return

                    val spot = XPoint(relX.toShort(), relY.toShort())
                    spot.write()
                    val nestedList = activeBridge.x11.XVaCreateNestedList(0, "spotLocation", spot.pointer, null)
                    if (nestedList != null) {
                        try {
                            activeBridge.x11.XSetICValues(currentIc, "preeditAttributes", nestedList, null)
                            val displayAddr = (activeBridge.getDisplayMethod.invoke(null) as? Long) ?: 0L
                            if (displayAddr != 0L) {
                                activeBridge.x11.XFlush(Pointer(displayAddr))
                            }
                            lastIcAddr = icAddr
                            lastX = relX
                            lastY = relY
                            if (!loggedOnce) {
                                loggedOnce = true
                                DesktopRuntime.logEvent("xim spot bridge: updated XNSpotLocation=($relX,$relY) scale=${scaleX}x$scaleY")
                            }
                        } finally {
                            activeBridge.x11.XFree(nestedList)
                        }
                    }
                } finally {
                    activeBridge.awtUnlockMethod.invoke(null)
                }
            }
        }

        // Coalesced post-layout pass so Compose has already updated focusedRectInRoot after input.
        val deferredTimer = Timer(40) { syncNow() }.apply { isRepeats = false }

        fun scheduleSync(immediate: Boolean) {
            if (immediate) syncNow()
            EventQueue.invokeLater { syncNow() }
            deferredTimer.restart()
        }

        val listener = AWTEventListener { event ->
            val src = event.source as? Component ?: return@AWTEventListener
            if (src !== window && SwingUtilities.getWindowAncestor(src) !== window) return@AWTEventListener
            when (event.id) {
                KeyEvent.KEY_PRESSED,
                InputMethodEvent.INPUT_METHOD_TEXT_CHANGED,
                InputMethodEvent.CARET_POSITION_CHANGED -> scheduleSync(immediate = true)
                KeyEvent.KEY_RELEASED,
                MouseEvent.MOUSE_PRESSED,
                MouseEvent.MOUSE_RELEASED,
                FocusEvent.FOCUS_GAINED -> scheduleSync(immediate = false)
            }
        }

        val mask = AWTEvent.KEY_EVENT_MASK or
            AWTEvent.INPUT_METHOD_EVENT_MASK or
            AWTEvent.MOUSE_EVENT_MASK or
            AWTEvent.FOCUS_EVENT_MASK
        Toolkit.getDefaultToolkit().addAWTEventListener(listener, mask)

        return {
            deferredTimer.stop()
            runCatching { Toolkit.getDefaultToolkit().removeAWTEventListener(listener) }
        }
    }
}
