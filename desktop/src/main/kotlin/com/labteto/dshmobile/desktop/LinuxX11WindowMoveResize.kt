package com.labteto.dshmobile.desktop

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.NativeLong
import com.sun.jna.Platform
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.NativeLongByReference
import java.awt.GraphicsEnvironment
import java.awt.Window
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Freedesktop EWMH X11/XWayland window operations for undecorated Compose Desktop windows on Linux.
 *
 * Under GNOME + Wayland (Mutter via XWayland):
 * - Setting `window.bounds` alone cannot un-maximize a window while `_NET_WM_STATE_MAXIMIZED_*` or
 *   `_NET_WM_STATE_FULLSCREEN` is set; Mutter ignores `XMoveResizeWindow` until `_NET_WM_STATE`
 *   removes those atoms.
 * - Sending `_NET_WM_MOVERESIZE` lets XWayland translate caption drags and edge resizes into native
 *   Wayland `xdg_toplevel_move` / `xdg_toplevel_resize` operations (smooth resize + edge snapping,
 *   without relying on `MouseInfo.getPointerInfo()`, which Wayland restricts).
 */
internal object LinuxX11WindowMoveResize {

    const val SIZE_TOPLEFT = 0
    const val SIZE_TOP = 1
    const val SIZE_TOPRIGHT = 2
    const val SIZE_RIGHT = 3
    const val SIZE_BOTTOMRIGHT = 4
    const val SIZE_BOTTOM = 5
    const val SIZE_BOTTOMLEFT = 6
    const val SIZE_LEFT = 7
    const val MOVE = 8

    private const val CLIENT_MESSAGE = 33
    private const val SUBSTRUCTURE_NOTIFY_MASK = 1L shl 19
    private const val SUBSTRUCTURE_REDIRECT_MASK = 1L shl 20
    private const val ROOT_EVENT_MASK = SUBSTRUCTURE_NOTIFY_MASK or SUBSTRUCTURE_REDIRECT_MASK
    private const val NET_WM_STATE_REMOVE = 0L
    private const val NET_WM_STATE_ADD = 1L

    @Structure.FieldOrder(
        "type",
        "serial",
        "send_event",
        "display",
        "window",
        "message_type",
        "format",
        "data",
        "pad",
    )
    class XClientMessageEvent : Structure() {
        @JvmField var type: Int = CLIENT_MESSAGE
        @JvmField var serial: NativeLong = NativeLong(0)
        @JvmField var send_event: Int = 1
        @JvmField var display: Pointer? = null
        @JvmField var window: NativeLong = NativeLong(0)
        @JvmField var message_type: NativeLong = NativeLong(0)
        @JvmField var format: Int = 32
        @JvmField var data: Array<NativeLong> = Array(5) { NativeLong(0) }
        // Pad to >= sizeof(XEvent) (192 bytes on LP64) so XSendEvent never reads out of bounds.
        @JvmField var pad: Array<NativeLong> = Array(16) { NativeLong(0) }
    }

    private interface X11Wm : Library {
        fun XDefaultRootWindow(display: Pointer): NativeLong
        fun XInternAtom(display: Pointer, name: String, onlyIfExists: Int): NativeLong
        fun XUngrabPointer(display: Pointer, time: NativeLong): Int
        fun XSendEvent(
            display: Pointer,
            w: NativeLong,
            propagate: Int,
            eventMask: NativeLong,
            eventSend: XClientMessageEvent,
        ): Int
        fun XQueryPointer(
            display: Pointer,
            w: NativeLong,
            rootReturn: NativeLongByReference,
            childReturn: NativeLongByReference,
            rootXReturn: IntByReference,
            rootYReturn: IntByReference,
            winXReturn: IntByReference,
            winYReturn: IntByReference,
            maskReturn: IntByReference,
        ): Int
        fun XFlush(display: Pointer): Int
    }

    private class Bridge(
        val x11: X11Wm,
        val awtLock: Method,
        val awtUnlock: Method,
        val getDisplay: Method,
        val getComponentAccessor: Method,
        val getPeer: Method,
    )

    private val initialized = AtomicBoolean(false)
    @Volatile
    private var bridge: Bridge? = null

    private fun ensureBridge(): Bridge? {
        if (initialized.compareAndSet(false, true)) {
            bridge = createBridge()
        }
        return bridge
    }

    private fun createBridge(): Bridge? {
        if (!Platform.isLinux() || GraphicsEnvironment.isHeadless()) return null
        return runCatching {
            val xToolkitClass = Class.forName("sun.awt.X11.XToolkit")
            val awtLock = xToolkitClass.getMethod("awtLock").apply { isAccessible = true }
            val awtUnlock = xToolkitClass.getMethod("awtUnlock").apply { isAccessible = true }
            val getDisplay = xToolkitClass.getMethod("getDisplay").apply { isAccessible = true }
            val awtAccessorClass = Class.forName("sun.awt.AWTAccessor")
            val getComponentAccessor = awtAccessorClass.getMethod("getComponentAccessor").apply { isAccessible = true }
            val accessor = getComponentAccessor.invoke(null)
            val getPeer = accessor.javaClass.getMethod("getPeer", java.awt.Component::class.java).apply {
                isAccessible = true
            }
            val x11 = runCatching { Native.load("X11", X11Wm::class.java) }.getOrNull()
                ?: Native.load("libX11.so.6", X11Wm::class.java)
            Bridge(x11, awtLock, awtUnlock, getDisplay, getComponentAccessor, getPeer)
        }.onFailure {
            DesktopRuntime.logEvent("x11 wm bridge unavailable: ${it.javaClass.simpleName}: ${it.message}")
        }.getOrNull()
    }

    private fun resolveXid(b: Bridge, window: Window): Long? {
        val accessor = b.getComponentAccessor.invoke(null) ?: return null
        val peer = b.getPeer.invoke(accessor, window) ?: return null
        val getWindow = peer.javaClass.methods.firstOrNull {
            it.name == "getWindow" && it.parameterCount == 0
        } ?: return null
        getWindow.isAccessible = true
        return (getWindow.invoke(peer) as? Long)?.takeIf { it != 0L }
    }

    /**
     * Requests GNOME/Mutter/X11 to add or remove `_NET_WM_STATE_MAXIMIZED_HORZ/VERT` (and when
     * restoring, also removes `_NET_WM_STATE_FULLSCREEN` in case Mutter promoted an undecorated
     * screen-sized window to fullscreen).
     */
    fun setMaximized(window: Window, maximized: Boolean): Boolean {
        val b = ensureBridge() ?: return false
        return runCatching {
            val xid = resolveXid(b, window) ?: return@runCatching false
            b.awtLock.invoke(null)
            try {
                val displayAddr = (b.getDisplay.invoke(null) as? Long) ?: return@runCatching false
                if (displayAddr == 0L) return@runCatching false
                val display = Pointer(displayAddr)
                val root = b.x11.XDefaultRootWindow(display)
                val netWmState = b.x11.XInternAtom(display, "_NET_WM_STATE", 0)
                val maxHorz = b.x11.XInternAtom(display, "_NET_WM_STATE_MAXIMIZED_HORZ", 0)
                val maxVert = b.x11.XInternAtom(display, "_NET_WM_STATE_MAXIMIZED_VERT", 0)
                if (netWmState.toLong() == 0L || maxHorz.toLong() == 0L || maxVert.toLong() == 0L) {
                    return@runCatching false
                }
                val action = if (maximized) NET_WM_STATE_ADD else NET_WM_STATE_REMOVE
                sendClientMessage(
                    b.x11,
                    display,
                    root,
                    xid,
                    netWmState,
                    action,
                    maxHorz.toLong(),
                    maxVert.toLong(),
                    1L,
                    0L,
                )
                if (!maximized) {
                    val fullscreen = b.x11.XInternAtom(display, "_NET_WM_STATE_FULLSCREEN", 0)
                    if (fullscreen.toLong() != 0L) {
                        sendClientMessage(
                            b.x11,
                            display,
                            root,
                            xid,
                            netWmState,
                            NET_WM_STATE_REMOVE,
                            fullscreen.toLong(),
                            0L,
                            1L,
                            0L,
                        )
                    }
                }
                b.x11.XFlush(display)
                true
            } finally {
                b.awtUnlock.invoke(null)
            }
        }.getOrDefault(false)
    }

    /**
     * Initiates a native compositor interactive move or edge resize via `_NET_WM_MOVERESIZE`.
     * Returns true if the message was sent to the window manager.
     */
    fun beginMoveResize(window: Window, direction: Int): Boolean {
        val b = ensureBridge() ?: return false
        return runCatching {
            val xid = resolveXid(b, window) ?: return@runCatching false
            b.awtLock.invoke(null)
            try {
                val displayAddr = (b.getDisplay.invoke(null) as? Long) ?: return@runCatching false
                if (displayAddr == 0L) return@runCatching false
                val display = Pointer(displayAddr)
                val root = b.x11.XDefaultRootWindow(display)
                val moveResizeAtom = b.x11.XInternAtom(display, "_NET_WM_MOVERESIZE", 0)
                if (moveResizeAtom.toLong() == 0L) return@runCatching false

                val rootRet = NativeLongByReference()
                val childRet = NativeLongByReference()
                val rootX = IntByReference()
                val rootY = IntByReference()
                val winX = IntByReference()
                val winY = IntByReference()
                val mask = IntByReference()
                val queried = b.x11.XQueryPointer(
                    display,
                    root,
                    rootRet,
                    childRet,
                    rootX,
                    rootY,
                    winX,
                    winY,
                    mask,
                )
                if (queried == 0) return@runCatching false

                // EWMH requires releasing any active/passive pointer grab before _NET_WM_MOVERESIZE.
                b.x11.XUngrabPointer(display, NativeLong(0L))
                sendClientMessage(
                    b.x11,
                    display,
                    root,
                    xid,
                    moveResizeAtom,
                    rootX.value.toLong(),
                    rootY.value.toLong(),
                    direction.toLong(),
                    1L, // Button1
                    1L, // Normal application
                )
                b.x11.XFlush(display)
                true
            } finally {
                b.awtUnlock.invoke(null)
            }
        }.getOrDefault(false)
    }

    private fun sendClientMessage(
        x11: X11Wm,
        display: Pointer,
        root: NativeLong,
        xid: Long,
        messageType: NativeLong,
        d0: Long,
        d1: Long,
        d2: Long,
        d3: Long,
        d4: Long,
    ) {
        val ev = XClientMessageEvent().apply {
            type = CLIENT_MESSAGE
            serial = NativeLong(0)
            send_event = 1
            this.display = display
            this.window = NativeLong(xid)
            this.message_type = messageType
            format = 32
            data[0] = NativeLong(d0)
            data[1] = NativeLong(d1)
            data[2] = NativeLong(d2)
            data[3] = NativeLong(d3)
            data[4] = NativeLong(d4)
        }
        x11.XSendEvent(display, root, 0, NativeLong(ROOT_EVENT_MASK), ev)
    }
}
