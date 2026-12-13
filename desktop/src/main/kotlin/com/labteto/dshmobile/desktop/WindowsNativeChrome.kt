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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Hands the caption bar and frame borders back to Windows.
 *
 * Compose Desktop on Windows hosts a heavyweight `SkiaLayer` (`HardwareLayer` / `SunAwtCanvas`)
 * child `HWND` covering 100% of the `ComposeWindow` client area. On Windows, `WM_NCHITTEST` goes
 * to the child `HWND` first — unless the child returns `HTTRANSPARENT` (-1), the parent frame
 * never sees `WM_NCHITTEST` at all.
 *
 * This hook subclasses both:
 *  1. The parent `ComposeWindow` `HWND`:
 *     - sets standard overlapped frame styles (`WS_CAPTION | WS_THICKFRAME | WS_MAXIMIZEBOX |
 *       WS_MINIMIZEBOX | WS_SYSMENU`) so DWM provides native Aero Snap, drag-from-maximised
 *       restore, drop shadow, rounded corners (Win11), and the Win11 Snap Layouts flyout;
 *     - handles `WM_NCCALCSIZE` (returning 0, and clamping to the monitor's work area when
 *       maximised) so no OS title bar or extra border thickness is ever added;
 *     - extends the DWM frame 1px into the bottom (`DwmExtendFrameIntoClientArea`) so shadows and
 *       Win11 rounded corners remain active with zero top-edge artefact;
 *     - answers `WM_NCHITTEST` with `HTCAPTION`, `HTMINBUTTON`, `HTMAXBUTTON`, `HTCLOSE`, and
 *       `HTLEFT..HTBOTTOMRIGHT` resize borders;
 *     - intercepts `WM_NCLBUTTONDOWN`/`WM_NCLBUTTONUP` on the three caption buttons (posting
 *       `WM_SYSCOMMAND`) so Windows does not paint legacy Win32 buttons over our Compose chrome.
 *  2. Every child `HWND` (Skiko's canvas):
 *     - on `WM_NCHITTEST`, if the parent hit-test is anything other than `HTCLIENT`, returns
 *       `HTTRANSPARENT` so Windows routes the hit-test straight to the parent frame.
 */
internal object WindowsNativeChrome {

    const val HTTRANSPARENT = -1
    const val HTCLIENT = 1
    const val HTCAPTION = 2
    const val HTMINBUTTON = 8
    const val HTMAXBUTTON = 9
    const val HTLEFT = 10
    const val HTRIGHT = 11
    const val HTTOP = 12
    const val HTTOPLEFT = 13
    const val HTTOPRIGHT = 14
    const val HTBOTTOM = 15
    const val HTBOTTOMLEFT = 16
    const val HTBOTTOMRIGHT = 17
    const val HTCLOSE = 20

    private const val WM_NCCALCSIZE = 0x0083
    private const val WM_NCHITTEST = 0x0084
    private const val WM_NCACTIVATE = 0x0086
    private const val WM_NCMOUSEMOVE = 0x00A0
    private const val WM_NCLBUTTONDOWN = 0x00A1
    private const val WM_NCLBUTTONUP = 0x00A2
    private const val WM_NCLBUTTONDBLCLK = 0x00A3
    private const val WM_SYSCOMMAND = 0x0112
    private const val WM_POINTERUPDATE = 0x0245
    private const val WM_POINTERDOWN = 0x0246
    private const val WM_POINTERUP = 0x0247
    private const val WM_POINTERCAPTURECHANGED = 0x024C
    private const val WM_NCMOUSELEAVE = 0x02A2

    private const val PT_TOUCH = 2

    private const val SC_MINIMIZE = 0xF020L
    private const val SC_MAXIMIZE = 0xF030L
    private const val SC_CLOSE = 0xF060L
    private const val SC_RESTORE = 0xF120L

    private const val GWL_STYLE = -16
    private const val GWLP_WNDPROC = -4
    private const val WS_POPUP = 0x80000000L
    private const val WS_CAPTION = 0x00C00000L
    private const val WS_SYSMENU = 0x00080000L
    private const val WS_THICKFRAME = 0x00040000L
    private const val WS_MINIMIZEBOX = 0x00020000L
    private const val WS_MAXIMIZEBOX = 0x00010000L

    private const val SWP_NOSIZE = 0x0001
    private const val SWP_NOMOVE = 0x0002
    private const val SWP_NOZORDER = 0x0004
    private const val SWP_NOACTIVATE = 0x0010
    private const val SWP_FRAMECHANGED = 0x0020

    private const val TME_LEAVE = 0x00000002
    private const val TME_NONCLIENT = 0x00000010

    private const val MONITOR_DEFAULTTONEAREST = 2

    private interface User32Ex : StdCallLibrary {
        fun GetWindowLongPtrW(hwnd: HWND, index: Int): Long
        fun SetWindowLongPtrW(hwnd: HWND, index: Int, value: Long): Long
        fun CallWindowProcW(proc: Long, hwnd: HWND, msg: Int, wParam: Long, lParam: Long): Long
        fun ScreenToClient(hwnd: HWND, point: Pointer): Boolean
        fun GetClientRect(hwnd: HWND, rect: Pointer): Boolean
        fun SetWindowPos(hwnd: HWND, after: HWND?, x: Int, y: Int, cx: Int, cy: Int, flags: Int): Boolean
        fun TrackMouseEvent(pointer: Pointer): Boolean
        fun IsZoomed(hwnd: HWND): Boolean
        fun IsWindow(hwnd: HWND): Boolean
        fun PostMessageW(hwnd: HWND, msg: Int, wParam: Long, lParam: Long): Boolean
        fun MonitorFromWindow(hwnd: HWND, flags: Int): Pointer?
        fun GetMonitorInfoW(hMonitor: Pointer, monitorInfo: Pointer): Boolean
        fun EnumChildWindows(parent: HWND, callback: EnumWindowsProc, lParam: Long): Boolean
        fun GetPointerType(pointerId: Int, pointerType: Pointer): Boolean
    }

    private interface WndProc : StdCallLibrary.StdCallCallback {
        fun callback(hwnd: HWND, msg: Int, wParam: Long, lParam: Long): Long
    }

    private interface EnumWindowsProc : StdCallLibrary.StdCallCallback {
        fun callback(hwnd: HWND, lParam: Long): Boolean
    }

    private class ChildHook(
        val hwnd: HWND,
        val proc: WndProc,
        val procPtr: Long,
        val originalProc: java.util.concurrent.atomic.AtomicLong,
    )

    /** Rectangles the Compose caption reports, in Compose window coordinates. */
    private class HitRects(
        @Volatile var captionWidth: Int = 0,
        @Volatile var captionHeight: Int = 0,
        @Volatile var minimize: Rectangle? = null,
        @Volatile var maximize: Rectangle? = null,
        @Volatile var close: Rectangle? = null,
    ) {
        fun isValid(): Boolean =
            captionWidth > 0 && captionHeight > 0 && minimize != null && maximize != null && close != null
    }

    private val rects = HitRects()
    private val hoverListener = AtomicReference<((Int) -> Unit)?>(null)
    private val childHooks = ConcurrentHashMap<Long, ChildHook>()
    private val activeTouchPointers = ConcurrentHashMap.newKeySet<Int>()
    private val lastPostedHover = AtomicInteger(HTCLIENT)
    private val hitTestPointBuf = ThreadLocal.withInitial { Memory(8) }
    private val hitTestRectBuf = ThreadLocal.withInitial { Memory(16) }
    private val pointerTypeBuf = ThreadLocal.withInitial { Memory(4) }
    private val touchPointBuf = ThreadLocal.withInitial { Memory(8) }
    private val monitorInfoBuf = ThreadLocal.withInitial { Memory(40) }
    private val trackMouseEventBuf = ThreadLocal.withInitial {
        Memory(if (Native.POINTER_SIZE == 8) 24L else 16L)
    }

    private var user32: User32Ex? = null
    @Volatile private var frameRef: Frame? = null
    @Volatile private var hwnd: HWND? = null
    @Volatile private var ourProcPointer: Long = 0
    @Volatile private var originalProc: Long = 0
    @Volatile private var procRef: WndProc? = null
    @Volatile private var childEnumProcRef: EnumWindowsProc? = null
    @Volatile private var installed = false
    @Volatile private var pressedButton = 0
    @Volatile private var trackingNcLeave = false

    fun updateCaptionSize(width: Int, height: Int) {
        rects.captionWidth = width
        rects.captionHeight = height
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

    fun install(target: Frame): Boolean {
        if (!Platform.isWindows()) return false
        if (installed) {
            ensureHook()
            return true
        }
        var success = false
        runCatching {
            val api = Native.load("user32", User32Ex::class.java) as User32Ex
            user32 = api

            val handle = Native.getWindowPointer(target) ?: return@runCatching
            val frameHandle = HWND(handle)
            if (!api.IsWindow(frameHandle)) {
                DesktopRuntime.logEvent("native chrome: invalid window handle")
                return@runCatching
            }
            this.frameRef = target
            this.hwnd = frameHandle

            // 1. Subclass the parent WndProc FIRST so WM_NCCALCSIZE is already intercepted when
            //    SetWindowPos(SWP_FRAMECHANGED) fires below — zero thick-caption flash.
            //    Pre-populate originalProc BEFORE SetWindowLongPtrW so concurrent AWT-Windows
            //    messages arriving inside/immediately after SetWindowLongPtrW never see 0L.
            originalProc = api.GetWindowLongPtrW(frameHandle, GWLP_WNDPROC)
            val proc = object : WndProc {
                override fun callback(hwndArg: HWND, msg: Int, wParam: Long, lParam: Long): Long {
                    return handleParentMessage(api, hwndArg, msg, wParam, lParam)
                }
            }
            procRef = proc
            val pointer = CallbackReference.getFunctionPointer(proc)
            ourProcPointer = Pointer.nativeValue(pointer)
            val prevProc = api.SetWindowLongPtrW(frameHandle, GWLP_WNDPROC, ourProcPointer)
            if (prevProc != 0L && prevProc != ourProcPointer) {
                originalProc = prevProc
            }

            // 2. Apply standard overlapped window styles so Windows 11 enables Snap Layouts,
            //    Aero Snap, drag-from-maximised restore, shadows and rounded corners.
            val style = api.GetWindowLongPtrW(frameHandle, GWL_STYLE)
            val wantedStyle = (style and WS_POPUP.inv()) or
                WS_CAPTION or WS_THICKFRAME or WS_MAXIMIZEBOX or WS_MINIMIZEBOX or WS_SYSMENU
            api.SetWindowLongPtrW(frameHandle, GWL_STYLE, wantedStyle)
            api.SetWindowPos(
                frameHandle, null, 0, 0, 0, 0,
                SWP_FRAMECHANGED or SWP_NOMOVE or SWP_NOSIZE or SWP_NOZORDER or SWP_NOACTIVATE,
            )

            // 3. Extend DWM frame 1px into the bottom so drop shadow + Win11 rounded corners stay
            //    enabled even though WM_NCCALCSIZE removes all non-client borders.
            Win32Dwmapi.api?.let { dwm ->
                val margins = Memory(16)
                margins.clear()
                margins.setInt(12, 1) // cyBottomHeight = 1
                val hr = dwm.DwmExtendFrameIntoClientArea(frameHandle, margins)
                DesktopRuntime.logEvent("native chrome: DwmExtendFrameIntoClientArea hr=$hr")
            }

            // 4. Subclass Skiko's child HWND(s) so WM_NCHITTEST bubbles up to the parent.
            hookChildren(api, frameHandle)

            installed = true
            success = true
            DesktopRuntime.logEvent(
                "native chrome: installed style=" +
                    java.lang.Long.toHexString(style) + " -> " +
                    java.lang.Long.toHexString(api.GetWindowLongPtrW(frameHandle, GWL_STYLE)) +
                    " children=${childHooks.size}"
            )
        }.onFailure {
            DesktopRuntime.logEvent("native chrome: install failed ${it.javaClass.simpleName}: ${it.message}")
        }
        return success
    }

    private fun handleParentMessage(
        api: User32Ex,
        hwndArg: HWND,
        msg: Int,
        wParam: Long,
        lParam: Long,
    ): Long {
        when (msg) {
            WM_NCCALCSIZE -> {
                if (wParam != 0L && lParam != 0L) {
                    if (api.IsZoomed(hwndArg)) {
                        clampMaximizedRectToWorkArea(api, hwndArg, lParam)
                    }
                    return 0L
                }
            }

            WM_NCACTIVATE -> {
                // Passing lParam = -1 stops DefWindowProc from painting a classic non-client bar
                // when activation changes, while still notifying AWT.
                return api.CallWindowProcW(originalProc, hwndArg, msg, wParam, -1L)
            }

            WM_NCHITTEST -> {
                return hitTest(api, hwndArg, lParam).toLong()
            }

            WM_NCLBUTTONDOWN -> {
                val code = wParam.toInt()
                if (code == HTMINBUTTON || code == HTMAXBUTTON || code == HTCLOSE) {
                    pressedButton = code
                    return 0L
                }
            }

            WM_NCLBUTTONUP -> {
                val code = wParam.toInt()
                if (code == HTMINBUTTON || code == HTMAXBUTTON || code == HTCLOSE) {
                    val fire = pressedButton == code
                    pressedButton = 0
                    if (fire) perform(api, hwndArg, code)
                    return 0L
                }
            }

            WM_NCLBUTTONDBLCLK -> {
                val code = wParam.toInt()
                if (code == HTMAXBUTTON) {
                    perform(api, hwndArg, HTMAXBUTTON)
                    return 0L
                }
            }

            WM_NCMOUSEMOVE -> {
                val code = wParam.toInt()
                postHover(code)
                if (!trackingNcLeave) {
                    trackLeave(api, hwndArg)
                }
            }

            WM_NCMOUSELEAVE -> {
                trackingNcLeave = false
                pressedButton = 0
                postHover(HTCLIENT)
            }

            DesktopHorizontalWheel.WM_MOUSEHWHEEL -> {
                DesktopHorizontalWheel.dispatchWindowsHorizontalWheel(frameRef, wParam, lParam)
                return 0L
            }

            WM_POINTERDOWN, WM_POINTERUPDATE, WM_POINTERUP, WM_POINTERCAPTURECHANGED -> {
                if (handlePointerMessage(api, hwndArg, msg, wParam, lParam)) {
                    return 0L
                }
            }
        }
        return api.CallWindowProcW(originalProc, hwndArg, msg, wParam, lParam)
    }

    private fun handlePointerMessage(
        api: User32Ex,
        parentHwnd: HWND,
        msg: Int,
        wParam: Long,
        lParam: Long,
    ): Boolean {
        if (!DesktopTouchBridge.enabled) return false
        val frame = frameRef ?: return false
        val pointerId = (wParam and 0xFFFFL).toInt()
        return runCatching {
            when (msg) {
                WM_POINTERDOWN -> {
                    val typeBuf = pointerTypeBuf.get()
                    typeBuf.setInt(0, 0)
                    if (!api.GetPointerType(pointerId, typeBuf) || typeBuf.getInt(0) != PT_TOUCH) {
                        return@runCatching false
                    }
                    // Keep native titlebar/border touch drag and caption buttons intact.
                    if (hitTest(api, parentHwnd, lParam) != HTCLIENT) {
                        return@runCatching false
                    }
                    val pt = screenLParamToClient(api, parentHwnd, lParam) ?: return@runCatching false
                    val handled = DesktopTouchBridge.dispatchTouch(
                        window = frame,
                        phase = TouchPhase.DOWN,
                        pointerId = pointerId.toLong(),
                        xPx = pt.first,
                        yPx = pt.second,
                    )
                    if (handled) activeTouchPointers.add(pointerId)
                    handled
                }
                WM_POINTERUPDATE -> {
                    if (!activeTouchPointers.contains(pointerId)) return@runCatching false
                    val pt = screenLParamToClient(api, parentHwnd, lParam) ?: return@runCatching false
                    DesktopTouchBridge.dispatchTouch(
                        window = frame,
                        phase = TouchPhase.MOVE,
                        pointerId = pointerId.toLong(),
                        xPx = pt.first,
                        yPx = pt.second,
                    )
                }
                WM_POINTERUP -> {
                    if (!activeTouchPointers.remove(pointerId)) return@runCatching false
                    val pt = screenLParamToClient(api, parentHwnd, lParam) ?: return@runCatching false
                    DesktopTouchBridge.dispatchTouch(
                        window = frame,
                        phase = TouchPhase.UP,
                        pointerId = pointerId.toLong(),
                        xPx = pt.first,
                        yPx = pt.second,
                    )
                }
                WM_POINTERCAPTURECHANGED -> {
                    if (activeTouchPointers.remove(pointerId)) {
                        DesktopTouchBridge.dispatchTouch(
                            window = frame,
                            phase = TouchPhase.CANCEL,
                            pointerId = pointerId.toLong(),
                            xPx = 0f,
                            yPx = 0f,
                        )
                    }
                    false
                }
                else -> false
            }
        }.getOrDefault(false)
    }

    private fun screenLParamToClient(api: User32Ex, parentHwnd: HWND, lParam: Long): Pair<Float, Float>? {
        val screenX = (lParam and 0xFFFFL).toShort().toInt()
        val screenY = ((lParam shr 16) and 0xFFFFL).toShort().toInt()
        val ptBuf = touchPointBuf.get()
        ptBuf.setInt(0, screenX)
        ptBuf.setInt(4, screenY)
        if (!api.ScreenToClient(parentHwnd, ptBuf)) return null
        return ptBuf.getInt(0).toFloat() to ptBuf.getInt(4).toFloat()
    }

    private fun clampMaximizedRectToWorkArea(api: User32Ex, hwndArg: HWND, lParam: Long) {
        runCatching {
            val monitor = api.MonitorFromWindow(hwndArg, MONITOR_DEFAULTTONEAREST) ?: return
            val info = monitorInfoBuf.get()
            info.clear()
            info.setInt(0, 40) // MONITORINFO.cbSize
            if (!api.GetMonitorInfoW(monitor, info)) return
            // rcWork is at offset 20..35; NCCALCSIZE_PARAMS.rgrc[0] is at offset 0..15.
            val params = Pointer(lParam)
            params.setInt(0, info.getInt(20))  // left
            params.setInt(4, info.getInt(24))  // top
            params.setInt(8, info.getInt(28))  // right
            params.setInt(12, info.getInt(32)) // bottom
        }
    }

    private fun ensureChildEnumProc(api: User32Ex): EnumWindowsProc {
        childEnumProcRef?.let { return it }
        val proc = object : EnumWindowsProc {
            override fun callback(childHwnd: HWND, lParam: Long): Boolean {
                val parentHandle = hwnd ?: return false
                val key = Pointer.nativeValue(childHwnd.pointer)
                val existing = childHooks[key]
                if (existing != null) {
                    val current = api.GetWindowLongPtrW(childHwnd, GWLP_WNDPROC)
                    if (current != existing.procPtr) {
                        existing.originalProc.set(current)
                        api.SetWindowLongPtrW(childHwnd, GWLP_WNDPROC, existing.procPtr)
                    }
                    return true
                }
                val origBefore = api.GetWindowLongPtrW(childHwnd, GWLP_WNDPROC)
                val origRef = java.util.concurrent.atomic.AtomicLong(origBefore)
                val childProc = object : WndProc {
                    override fun callback(cHwnd: HWND, msg: Int, wParam: Long, lParam: Long): Long {
                        if (msg == WM_NCHITTEST) {
                            val parentCode = hitTest(api, parentHandle, lParam)
                            if (parentCode != HTCLIENT) {
                                return HTTRANSPARENT.toLong()
                            }
                        } else if (msg == DesktopHorizontalWheel.WM_MOUSEHWHEEL) {
                            DesktopHorizontalWheel.dispatchWindowsHorizontalWheel(frameRef, wParam, lParam)
                            return 0L
                        } else if (
                            msg == WM_POINTERDOWN ||
                            msg == WM_POINTERUPDATE ||
                            msg == WM_POINTERUP ||
                            msg == WM_POINTERCAPTURECHANGED
                        ) {
                            if (handlePointerMessage(api, parentHandle, msg, wParam, lParam)) {
                                return 0L
                            }
                        }
                        val targetProc = origRef.get()
                        return if (targetProc != 0L) {
                            api.CallWindowProcW(targetProc, cHwnd, msg, wParam, lParam)
                        } else {
                            0L
                        }
                    }
                }
                val ptr = Pointer.nativeValue(CallbackReference.getFunctionPointer(childProc))
                val hook = ChildHook(childHwnd, childProc, ptr, origRef)
                childHooks[key] = hook
                val prev = api.SetWindowLongPtrW(childHwnd, GWLP_WNDPROC, ptr)
                if (prev != 0L && prev != ptr) {
                    origRef.set(prev)
                }
                DesktopRuntime.logEvent("native chrome: hooked child hwnd=0x${java.lang.Long.toHexString(key)}")
                return true
            }
        }
        childEnumProcRef = proc
        return proc
    }

    private fun hookChildren(api: User32Ex, parentHandle: HWND) {
        runCatching {
            api.EnumChildWindows(parentHandle, ensureChildEnumProc(api), 0L)
        }.onFailure {
            DesktopRuntime.logEvent("native chrome: hookChildren failed ${it.message}")
        }
    }

    private fun trackLeave(api: User32Ex, hwndArg: HWND) {
        runCatching {
            // TRACKMOUSEEVENT on x64: cbSize(4) + dwFlags(4) + hwndTrack(8) + dwHoverTime(4) + pad(4) = 24.
            val ptrSize = Native.POINTER_SIZE
            val cbSize = if (ptrSize == 8) 24 else 16
            val track = trackMouseEventBuf.get()
            track.clear()
            track.setInt(0, cbSize)
            track.setInt(4, TME_LEAVE or TME_NONCLIENT)
            track.setPointer(8, hwndArg.pointer)
            track.setInt((8 + ptrSize).toLong(), 0)
            if (api.TrackMouseEvent(track)) {
                trackingNcLeave = true
            }
        }
    }

    private fun hitTest(api: User32Ex, parentHwnd: HWND, lParam: Long): Int {
        if (!rects.isValid()) return HTCLIENT
        runCatching {
            val screenX = (lParam and 0xFFFFL).toShort().toInt()
            val screenY = ((lParam shr 16) and 0xFFFFL).toShort().toInt()
            val point = hitTestPointBuf.get()
            point.setInt(0, screenX)
            point.setInt(4, screenY)
            if (!api.ScreenToClient(parentHwnd, point)) return HTCLIENT
            val clientX = point.getInt(0)
            val clientY = point.getInt(4)

            val clientRect = hitTestRectBuf.get()
            if (!api.GetClientRect(parentHwnd, clientRect)) return HTCLIENT
            val clientWidth = clientRect.getInt(8) - clientRect.getInt(0)
            val clientHeight = clientRect.getInt(12) - clientRect.getInt(4)
            if (clientWidth <= 0 || clientHeight <= 0) return HTCLIENT

            // Auto-calibrate Win32 client pixels -> Compose window coordinates so DPI scaling never mismatches.
            val scale = rects.captionWidth.toDouble() / clientWidth.toDouble()
            val cx = (clientX * scale).toInt()
            val cy = (clientY * scale).toInt()

            val zoomed = api.IsZoomed(parentHwnd)
            val border = if (zoomed) 0 else (6.0 / scale).toInt().coerceIn(5, 12)

            // 1. Caption buttons first (so top-right Close/Max/Min are easy to hit even at y=0).
            val close = rects.close
            val maximize = rects.maximize
            val minimize = rects.minimize
            if (cy in 0 until rects.captionHeight) {
                if (close != null && close.contains(cx, cy)) return HTCLOSE
                if (maximize != null && maximize.contains(cx, cy)) return HTMAXBUTTON
                if (minimize != null && minimize.contains(cx, cy)) return HTMINBUTTON
            }

            // 2. Native resize borders when not maximised.
            if (!zoomed) {
                val onLeft = clientX < border
                val onRight = clientX >= clientWidth - border
                val onTop = clientY < border
                val onBottom = clientY >= clientHeight - border
                val borderCode = when {
                    onTop && onLeft -> HTTOPLEFT
                    onTop && onRight -> HTTOPRIGHT
                    onBottom && onLeft -> HTBOTTOMLEFT
                    onBottom && onRight -> HTBOTTOMRIGHT
                    onLeft -> HTLEFT
                    onRight -> HTRIGHT
                    onTop -> HTTOP
                    onBottom -> HTBOTTOM
                    else -> 0
                }
                if (borderCode != 0) return borderCode
            }

            // 3. Caption drag strip.
            if (cy in 0 until rects.captionHeight) return HTCAPTION

            return HTCLIENT
        }.onFailure {
            DesktopRuntime.logEvent("native chrome: hit test failed ${it.message}")
        }
        return HTCLIENT
    }

    /** AWT/Skiko can re-create peers or child canvases; keep our hooks attached. */
    fun ensureHook(forceEnumChildren: Boolean = false) {
        if (!installed) return
        runCatching {
            val api = user32 ?: return
            val handle = hwnd ?: return
            if (!api.IsWindow(handle)) return
            val current = api.GetWindowLongPtrW(handle, GWLP_WNDPROC)
            if (current != ourProcPointer) {
                originalProc = current
                api.SetWindowLongPtrW(handle, GWLP_WNDPROC, ourProcPointer)
                DesktopRuntime.logEvent("native chrome: parent window procedure re-attached")
            }
            var needsChildEnum = forceEnumChildren || childHooks.isEmpty()
            val iter = childHooks.entries.iterator()
            while (iter.hasNext()) {
                val hook = iter.next().value
                if (!api.IsWindow(hook.hwnd)) {
                    iter.remove()
                    needsChildEnum = true
                } else {
                    val childProc = api.GetWindowLongPtrW(hook.hwnd, GWLP_WNDPROC)
                    if (childProc != hook.procPtr) {
                        hook.originalProc.set(childProc)
                        api.SetWindowLongPtrW(hook.hwnd, GWLP_WNDPROC, hook.procPtr)
                    }
                }
            }
            if (needsChildEnum) {
                hookChildren(api, handle)
            }
        }.onFailure {
            DesktopRuntime.logEvent("native chrome: ensureHook failed ${it.message}")
        }
    }

    /** Native maximise/restore, used by Compose fallback button clicks if needed. */
    fun toggleMaximize(): Boolean {
        val api = user32 ?: return false
        val handle = hwnd ?: return false
        return runCatching {
            val cmd = if (api.IsZoomed(handle)) SC_RESTORE else SC_MAXIMIZE
            api.PostMessageW(handle, WM_SYSCOMMAND, cmd, 0L)
            true
        }.getOrDefault(false)
    }

    /** Whether the window is natively maximised (the state Windows' own caption logic uses). */
    fun isMaximized(): Boolean {
        val api = user32 ?: return false
        val handle = hwnd ?: return false
        return runCatching { api.IsZoomed(handle) }.getOrDefault(false)
    }

    private fun perform(api: User32Ex, hwndArg: HWND, code: Int) {
        runCatching {
            when (code) {
                HTMINBUTTON -> api.PostMessageW(hwndArg, WM_SYSCOMMAND, SC_MINIMIZE, 0L)
                HTMAXBUTTON -> {
                    val cmd = if (api.IsZoomed(hwndArg)) SC_RESTORE else SC_MAXIMIZE
                    api.PostMessageW(hwndArg, WM_SYSCOMMAND, cmd, 0L)
                }
                HTCLOSE -> api.PostMessageW(hwndArg, WM_SYSCOMMAND, SC_CLOSE, 0L)
            }
        }.onFailure {
            DesktopRuntime.logEvent("native chrome: action failed ${it.message}")
        }
    }

    private fun postHover(code: Int) {
        if (lastPostedHover.getAndSet(code) == code) return
        val listener = hoverListener.get() ?: return
        EventQueue.invokeLater { runCatching { listener(code) } }
    }
}
