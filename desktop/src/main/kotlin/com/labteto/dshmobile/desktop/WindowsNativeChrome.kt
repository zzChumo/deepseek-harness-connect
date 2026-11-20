package com.labteto.dshmobile.desktop

import com.sun.jna.CallbackReference
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Platform
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.WinDef.HWND
import com.sun.jna.win32.StdCallLibrary
import java.awt.EventQueue
import java.awt.Frame
import java.awt.Rectangle
import java.awt.event.WindowEvent
import java.util.concurrent.atomic.AtomicReference

/**
 * Hands the caption bar back to Windows.
 *
 * The port draws its own caption, but a caption drawn in Compose cannot use any of the window
 * manager's caption behaviour. Windows exposes that behaviour through `WM_NCHITTEST`: answers in
 * the non-client range make the system run its own move/snap loop (`HTCAPTION`), its own buttons
 * (`HTMINBUTTON`, `HTMAXBUTTON`, `HTCLOSE`) and, on Windows 11, the snap-layouts flyout over the
 * maximise button — all native, nothing reimplemented here.
 *
 * The Compose chrome reports the pixel rectangles of the caption strip and its three buttons; this
 * hook answers the hit test from those rectangles and routes the non-client button presses to the
 * window (minimise / toggle native maximise / close). The rectangles are in window pixels, the
 * same space Win32's client coordinates use after ScreenToClient.
 */
internal object WindowsNativeChrome {

    const val HTCLIENT = 1
    const val HTCAPTION = 2
    const val HTMINBUTTON = 8
    const val HTMAXBUTTON = 9
    const val HTCLOSE = 20

    private const val WM_NCHITTEST = 0x0084
    private const val WM_NCLBUTTONDOWN = 0x00A1
    private const val WM_NCLBUTTONDBLCLK = 0x00A3
    private const val WM_NCMOUSEMOVE = 0x00A0
    private const val WM_NCMOUSELEAVE = 0x02A2
    private const val GWL_STYLE = -16
    private const val GWLP_WNDPROC = -4
    private const val WS_MAXIMIZEBOX = 0x00010000L
    private const val WS_MINIMIZEBOX = 0x00020000L
    private const val WS_THICKFRAME = 0x00040000L
    private const val WS_SYSMENU = 0x00080000L
    private const val SWP_FRAMECHANGED = 0x0020
    private const val SWP_NOMOVE = 0x0002
    private const val SWP_NOSIZE = 0x0001
    private const val SWP_NOZORDER = 0x0004
    private const val SWP_NOACTIVATE = 0x0010
    private const val TME_NONCLIENT = 0x00000002
    private const val TME_LEAVE = 0x00000002
    private const val SW_MAXIMIZE = 3
    private const val SW_RESTORE = 9
    private const val GWLP_WNDPROC_INDEX = -4

    private interface User32Ex : StdCallLibrary {
        fun GetWindowLongPtrW(hwnd: HWND, index: Int): Long
        fun SetWindowLongPtrW(hwnd: HWND, index: Int, value: Long): Long
        fun CallWindowProcW(proc: Long, hwnd: HWND, msg: Int, wParam: Long, lParam: Long): Long
        fun ScreenToClient(hwnd: HWND, point: Pointer): Boolean
        fun SetWindowPos(hwnd: HWND, after: HWND?, x: Int, y: Int, cx: Int, cy: Int, flags: Int): Boolean
        fun TrackMouseEvent(pointer: Pointer): Boolean
        fun ShowWindow(hwnd: HWND, command: Int): Boolean
        fun IsZoomed(hwnd: HWND): Boolean
        fun IsWindow(hwnd: HWND): Boolean
    }

    private interface WndProc : StdCallLibrary.StdCallCallback {
        fun callback(hwnd: HWND, msg: Int, wParam: Long, lParam: Long): Long
    }

    /** Rectangles the Compose caption reports, in window pixels. */
    private class HitRects(
        @Volatile var captionHeight: Int = 0,
        @Volatile var minimize: Rectangle? = null,
        @Volatile var maximize: Rectangle? = null,
        @Volatile var close: Rectangle? = null,
    ) {
        fun isValid(): Boolean =
            captionHeight > 0 && minimize != null && maximize != null && close != null
    }

    private val rects = HitRects()
    private val hoverListener = AtomicReference<((Int) -> Unit)?>(null)
    private var user32: User32Ex? = null
    @Volatile private var hwnd: HWND? = null
    @Volatile private var ourProcPointer: Long = 0
    private var originalProc: Long = 0
    @Volatile private var procRef: WndProc? = null
    @Volatile private var window: Frame? = null
    @Volatile private var installed = false

    fun updateCaptionHeight(pixels: Int) {
        rects.captionHeight = pixels
    }

    fun updateButtonRect(code: Int, rect: Rectangle) {
        when (code) {
            HTMINBUTTON -> rects.minimize = rect
            HTMAXBUTTON -> rects.maximize = rect
            HTCLOSE -> rects.close = rect
        }
    }

    fun setHoverListener(listener: (Int) -> Unit) {
        hoverListener.set(listener)
    }

    fun isInstalled(): Boolean = installed

    fun install(target: Frame): Boolean {
        if (!Platform.isWindows()) return false
        if (installed) return true
        window = target
        var success = false
        runCatching {
            val api = Native.load("user32", User32Ex::class.java) as User32Ex
            user32 = api
            val handle = Native.getWindowPointer(target) ?: return@runCatching
            val frameHandle = HWND(handle)
            this.hwnd = frameHandle
            // A caption-less AWT frame has none of the frame styles Windows keys its caption
            // behaviour on. Add the ordinary minimisable/maximisable/system-menu bits so the
            // system treats this window as a normal frame: native move, native maximise and the
            // Windows 11 snap-layouts flyout. WS_THICKFRAME is deliberately NOT added: it gives the
            // frame a native sizing border, which AWT knows nothing about and which showed up as a
            // thicker strip above the drawn caption.
            val style = api.GetWindowLongPtrW(frameHandle, GWL_STYLE)
            val wantedStyle = style or WS_MAXIMIZEBOX or WS_MINIMIZEBOX or WS_SYSMENU
            api.SetWindowLongPtrW(frameHandle, GWL_STYLE, wantedStyle)
            DesktopRuntime.logEvent(
                "native chrome: style " + java.lang.Long.toHexString(style) + " -> " +
                    java.lang.Long.toHexString(api.GetWindowLongPtrW(frameHandle, GWL_STYLE))
            )
            if (!api.IsWindow(frameHandle)) {
                DesktopRuntime.logEvent("native chrome: window handle went away during install")
                return@runCatching
            }
            api.SetWindowPos(
                frameHandle, null, 0, 0, 0, 0,
                SWP_FRAMECHANGED or SWP_NOMOVE or SWP_NOSIZE or SWP_NOZORDER or SWP_NOACTIVATE,
            )
            val proc = object : WndProc {
                override fun callback(hwndArg: HWND, msg: Int, wParam: Long, lParam: Long): Long {
                    when (msg) {
                        WM_NCHITTEST -> return hitTest(api, hwndArg, lParam).toLong()
                        WM_NCLBUTTONDOWN -> {
                            val code = wParam.toInt()
                            if (code == HTMINBUTTON || code == HTMAXBUTTON || code == HTCLOSE) {
                                perform(api, code)
                                return 0L
                            }
                        }
                        WM_NCLBUTTONDBLCLK -> {
                            val code = wParam.toInt()
                            if (code == HTMAXBUTTON) {
                                perform(api, HTMAXBUTTON)
                                return 0L
                            }
                        }
                        WM_NCMOUSEMOVE -> {
                            val code = wParam.toInt()
                            postHover(code)
                            trackLeave(api)
                        }
                        WM_NCMOUSELEAVE -> postHover(HTCLIENT)
                    }
                    return api.CallWindowProcW(originalProc, hwndArg, msg, wParam, lParam)
                }
            }
            procRef = proc
            val pointer = CallbackReference.getFunctionPointer(proc)
            ourProcPointer = Pointer.nativeValue(pointer)
            originalProc = api.SetWindowLongPtrW(frameHandle, GWLP_WNDPROC, ourProcPointer)
            installed = true
            success = true
            DesktopRuntime.logEvent("native chrome: caption handed to the window manager")
        }.onFailure {
            DesktopRuntime.logEvent("native chrome: install failed ${it.javaClass.simpleName}: ${it.message}")
        }
        return success
    }

    private fun trackLeave(api: User32Ex) {
        runCatching {
            // Ask for WM_NCMOUSELEAVE once per hover so the Compose shading clears when the pointer
            // leaves the caption.
            val track = Memory(16)
            track.clear()
            track.setInt(0, 16)
            track.setInt(4, TME_LEAVE or TME_NONCLIENT)
            api.TrackMouseEvent(track)
        }
    }

    private fun hitTest(api: User32Ex, hwnd: HWND, lParam: Long): Int {
        val win = window ?: return HTCLIENT
        if (!rects.isValid()) return HTCLIENT
        runCatching {
            val screenX = (lParam and 0xFFFFL).toShort().toInt()
            val screenY = ((lParam shr 16) and 0xFFFFL).toShort().toInt()
            val point = Memory(8)
            point.setInt(0, screenX)
            point.setInt(4, screenY)
            if (!api.ScreenToClient(hwnd, point)) return HTCLIENT
            val x = point.getInt(0)
            val y = point.getInt(4)
            if (y !in 0 until rects.captionHeight) {
                logHitTest(HTCLIENT, x, y)
                return HTCLIENT
            }
            val close = rects.close
            val maximize = rects.maximize
            val minimize = rects.minimize
            val code = when {
                close != null && close.contains(x, y) -> HTCLOSE
                maximize != null && maximize.contains(x, y) -> HTMAXBUTTON
                minimize != null && minimize.contains(x, y) -> HTMINBUTTON
                else -> HTCAPTION
            }
            logHitTest(code, x, y)
            return code
        }.onFailure {
            DesktopRuntime.logEvent("native chrome: hit test failed ${it.message}")
        }
        return HTCLIENT
    }

    /** AWT can replace the window procedure (peer re-creation); put ours back if that happened. */
    fun ensureHook() {
        if (!installed) return
        runCatching {
            val api = user32 ?: return
            val handle = hwnd ?: return
            val current = api.GetWindowLongPtrW(handle, GWLP_WNDPROC_INDEX)
            if (current != ourProcPointer) {
                originalProc = current
                api.SetWindowLongPtrW(handle, GWLP_WNDPROC_INDEX, ourProcPointer)
                DesktopRuntime.logEvent("native chrome: window procedure re-attached")
            }
        }.onFailure {
            DesktopRuntime.logEvent("native chrome: ensureHook failed ${it.message}")
        }
    }

    /**
     * Native maximise/restore, used by the Compose-drawn button when the hit-test hook is not the
     * one receiving the click. Returns false when there is no window to act on.
     */
    fun toggleMaximize(): Boolean {
        val api = user32 ?: return false
        val handle = hwnd ?: return false
        return runCatching {
            if (api.IsZoomed(handle)) api.ShowWindow(handle, SW_RESTORE)
            else api.ShowWindow(handle, SW_MAXIMIZE)
            true
        }.getOrDefault(false)
    }

    /** Whether the window is natively maximised (the state Windows' own caption logic uses). */
    fun isMaximized(): Boolean {
        val api = user32 ?: return false
        val handle = hwnd ?: return false
        return runCatching { api.IsZoomed(handle) }.getOrDefault(false)
    }

    private fun perform(api: User32Ex, code: Int) {
        val win = window ?: return
        EventQueue.invokeLater {
            runCatching {
                when (code) {
                    HTMINBUTTON -> win.extendedState = win.extendedState or Frame.ICONIFIED
                    HTMAXBUTTON -> {
                        val handle = hwnd ?: return@invokeLater
                        if (user32?.IsZoomed(handle) == true) {
                            api.ShowWindow(handle, SW_RESTORE)
                        } else {
                            api.ShowWindow(handle, SW_MAXIMIZE)
                        }
                    }
                    HTCLOSE -> win.dispatchEvent(WindowEvent(win, WindowEvent.WINDOW_CLOSING))
                }
            }.onFailure { DesktopRuntime.logEvent("native chrome: action failed ${it.message}") }
        }
    }

    private val hitTestCount = java.util.concurrent.atomic.AtomicInteger()

    private fun logHitTest(code: Int, x: Int, y: Int) {
        // Enough to diagnose a report without turning the log into a firehose.
        val count = hitTestCount.incrementAndGet()
        if (count <= 200 || count % 500 == 0) {
            DesktopRuntime.logEvent("native chrome: hitTest code=$code at $x,$y (#$count)")
        }
    }

    private fun postHover(code: Int) {
        val listener = hoverListener.get() ?: return
        EventQueue.invokeLater { runCatching { listener(code) } }
    }
}
