package com.labteto.dshmobile.desktop

import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.NativeLong
import com.sun.jna.Platform
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.ptr.IntByReference
import com.sun.jna.ptr.NativeLongByReference
import com.sun.jna.ptr.PointerByReference
import java.awt.GraphicsEnvironment
import java.awt.Window
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Native Linux X11 / XWayland multi-touch reader using XInput2 (`libXi.so.6`, XI 2.2+).
 *
 * Subscribes to `XI_TouchBegin`, `XI_TouchUpdate`, and `XI_TouchEnd` on the AWT window's XID via a
 * dedicated `XOpenDisplay` connection and forwards raw multi-touch frames into [DesktopTouchBridge].
 * Under GNOME Wayland (Mutter), XWayland translates Wayland `wl_touch` events into XInput2 touch
 * events, so this covers both native X11 and XWayland sessions.
 */
internal object LinuxX11TouchBridge {

    internal const val GENERIC_EVENT = 35
    internal const val XI_ALL_MASTER_DEVICES = 1
    internal const val XI_TOUCH_BEGIN = 18
    internal const val XI_TOUCH_UPDATE = 19
    internal const val XI_TOUCH_END = 20
    private const val XI_MASK_LEN = 4
    private const val POLLIN: Short = 0x0001
    private const val POLL_TIMEOUT_MS = 100

    @Structure.FieldOrder("deviceid", "mask_len", "mask")
    internal class XIEventMask : Structure {
        @JvmField var deviceid: Int = 0
        @JvmField var mask_len: Int = 0
        @JvmField var mask: Pointer? = null

        constructor() : super()
        constructor(p: Pointer) : super(p) {
            read()
        }
    }

    @Structure.FieldOrder("type", "serial", "send_event", "display", "extension", "evtype", "cookie", "data")
    internal class XGenericEventCookie(p: Pointer) : Structure(p) {
        @JvmField var type: Int = 0
        @JvmField var serial: NativeLong = NativeLong(0)
        @JvmField var send_event: Int = 0
        @JvmField var display: Pointer? = null
        @JvmField var extension: Int = 0
        @JvmField var evtype: Int = 0
        @JvmField var cookie: Int = 0
        @JvmField var data: Pointer? = null

        init {
            read()
        }
    }

    @Structure.FieldOrder(
        "type", "serial", "send_event", "display", "extension", "evtype", "time",
        "deviceid", "sourceid", "detail", "root", "event", "child",
        "root_x", "root_y", "event_x", "event_y", "flags",
    )
    internal class XIDeviceEvent(p: Pointer) : Structure(p) {
        @JvmField var type: Int = 0
        @JvmField var serial: NativeLong = NativeLong(0)
        @JvmField var send_event: Int = 0
        @JvmField var display: Pointer? = null
        @JvmField var extension: Int = 0
        @JvmField var evtype: Int = 0
        @JvmField var time: NativeLong = NativeLong(0)
        @JvmField var deviceid: Int = 0
        @JvmField var sourceid: Int = 0
        @JvmField var detail: Int = 0
        @JvmField var root: NativeLong = NativeLong(0)
        @JvmField var event: NativeLong = NativeLong(0)
        @JvmField var child: NativeLong = NativeLong(0)
        @JvmField var root_x: Double = 0.0
        @JvmField var root_y: Double = 0.0
        @JvmField var event_x: Double = 0.0
        @JvmField var event_y: Double = 0.0
        @JvmField var flags: Int = 0

        init {
            read()
        }
    }

    @Structure.FieldOrder("fd", "events", "revents")
    internal class PollFd : Structure() {
        @JvmField var fd: Int = 0
        @JvmField var events: Short = 0
        @JvmField var revents: Short = 0
    }

    private interface X11TouchLib : Library {
        fun XOpenDisplay(displayName: String?): Pointer?
        fun XCloseDisplay(display: Pointer): Int
        fun XFlush(display: Pointer): Int
        fun XConnectionNumber(display: Pointer): Int
        fun XPending(display: Pointer): Int
        fun XNextEvent(display: Pointer, eventReturn: Pointer): Int
        fun XQueryExtension(
            display: Pointer,
            name: String,
            majorOpcodeReturn: IntByReference,
            firstEventReturn: IntByReference,
            firstErrorReturn: IntByReference,
        ): Int
        fun XGetEventData(display: Pointer, cookie: Pointer): Int
        fun XFreeEventData(display: Pointer, cookie: Pointer)
        fun XFree(data: Pointer): Int
        fun XQueryTree(
            display: Pointer,
            win: NativeLong,
            rootReturn: NativeLongByReference,
            parentReturn: NativeLongByReference,
            childrenReturn: PointerByReference,
            nchildrenReturn: IntByReference,
        ): Int
        fun XGetGeometry(
            display: Pointer,
            drawable: NativeLong,
            rootReturn: NativeLongByReference,
            xReturn: IntByReference,
            yReturn: IntByReference,
            widthReturn: IntByReference,
            heightReturn: IntByReference,
            borderReturn: IntByReference,
            depthReturn: IntByReference,
        ): Int
    }

    private interface XiLib : Library {
        fun XIQueryVersion(display: Pointer, majorInOut: IntByReference, minorInOut: IntByReference): Int
        fun XISelectEvents(display: Pointer, win: NativeLong, masks: XIEventMask, numMasks: Int): Int
        fun XIGetSelectedEvents(display: Pointer, win: NativeLong, numMasksReturn: IntByReference): Pointer?
    }

    private interface CLib : Library {
        fun poll(fds: PollFd, nfds: NativeLong, timeoutMs: Int): Int
    }

    private class Session(val running: AtomicBoolean, val thread: Thread)

    private val sessions = ConcurrentHashMap<Window, Session>()

    private val x11: X11TouchLib? by lazy {
        if (!Platform.isLinux()) null
        else runCatching { Native.load("X11", X11TouchLib::class.java) }.getOrNull()
    }

    private val xi: XiLib? by lazy {
        if (!Platform.isLinux()) null
        else runCatching { Native.load("Xi", XiLib::class.java) }.getOrNull()
    }

    private val libc: CLib? by lazy {
        if (!Platform.isLinux()) null
        else runCatching { Native.load("c", CLib::class.java) }.getOrNull()
    }

    internal fun setXiMaskBit(mask: ByteArray, event: Int) {
        val byteIndex = event ushr 3
        if (byteIndex in mask.indices) {
            mask[byteIndex] = (mask[byteIndex].toInt() or (1 shl (event and 7))).toByte()
        }
    }

    internal fun hasXiMaskBit(mask: ByteArray, event: Int): Boolean {
        val byteIndex = event ushr 3
        if (byteIndex !in mask.indices) return false
        return (mask[byteIndex].toInt() and (1 shl (event and 7))) != 0
    }

    internal data class X11WindowNode(
        val xid: Long,
        val depth: Int,
        val width: Int,
        val height: Int,
    )

    /**
     * Picks the deepest child X11 window that represents the app's real canvas (ignoring 1x1
     * helper windows like AWT's FocusProxy), breaking ties by largest area.
     */
    internal fun selectDeepestLargeWindow(nodes: List<X11WindowNode>, fallbackXid: Long): Long {
        val candidate = nodes
            .filter { it.width > 16 && it.height > 16 }
            .maxWithOrNull(
                compareBy<X11WindowNode> { it.depth }
                    .thenBy { it.width.toLong() * it.height.toLong() },
            )
        return candidate?.xid ?: fallbackXid
    }

    internal fun xiEvTypeToPhase(evtype: Int): TouchPhase? = when (evtype) {
        XI_TOUCH_BEGIN -> TouchPhase.DOWN
        XI_TOUCH_UPDATE -> TouchPhase.MOVE
        XI_TOUCH_END -> TouchPhase.UP
        else -> null
    }

    /** Starts an XInput2 touch reader for [window] on Linux (no-op elsewhere or when disabled). */
    fun attach(window: Window) {
        if (!Platform.isLinux() || GraphicsEnvironment.isHeadless() || !DesktopTouchBridge.enabled) return
        if (sessions.containsKey(window)) return
        val x11Lib = x11 ?: return
        val xiLib = xi ?: return
        val cLib = libc ?: return

        val xid = runCatching { Native.getWindowID(window) }.getOrDefault(0L)
        if (xid == 0L) {
            DesktopRuntime.logEvent("touch(linux): window has no XID yet, skipping XInput2 attach")
            return
        }

        val running = AtomicBoolean(true)
        val thread = Thread({
            runReaderLoop(window, xid, x11Lib, xiLib, cLib, running)
        }, "dsh-x11-touch").apply {
            isDaemon = true
        }
        val session = Session(running, thread)
        if (sessions.putIfAbsent(window, session) == null) {
            thread.start()
        }
    }

    /** Stops the XInput2 reader for [window] and cleans up its touch state. */
    fun detach(window: Window) {
        val session = sessions.remove(window) ?: return
        session.running.set(false)
        DesktopTouchBridge.resetWindow(window)
    }

    private fun runReaderLoop(
        window: Window,
        xid: Long,
        x11Lib: X11TouchLib,
        xiLib: XiLib,
        cLib: CLib,
        running: AtomicBoolean,
    ) {
        val display = x11Lib.XOpenDisplay(null)
        if (display == null) {
            DesktopRuntime.logEvent("touch(linux): XOpenDisplay returned null")
            sessions.remove(window)
            return
        }
        try {
            val xiOpcode = IntByReference()
            val firstEvent = IntByReference()
            val firstError = IntByReference()
            if (x11Lib.XQueryExtension(display, "XInputExtension", xiOpcode, firstEvent, firstError) == 0) {
                DesktopRuntime.logEvent("touch(linux): XInputExtension unavailable")
                return
            }
            val major = IntByReference(2)
            val minor = IntByReference(2)
            if (xiLib.XIQueryVersion(display, major, minor) != 0 ||
                major.value < 2 || (major.value == 2 && minor.value < 2)
            ) {
                DesktopRuntime.logEvent("touch(linux): XInput2 >= 2.2 unavailable (got ${major.value}.${minor.value})")
                return
            }

            val targetXid = resolveCanvasXid(window, xid, x11Lib, display, running)
            val winId = NativeLong(targetXid)
            if (isTouchAlreadySelected(x11Lib, xiLib, display, winId)) {
                DesktopRuntime.logEvent(
                    "touch(linux): XI_Touch already selected on canvas xid=0x${java.lang.Long.toHexString(targetXid)} (frame=0x${java.lang.Long.toHexString(xid)}), skipping",
                )
                return
            }

            val maskBytes = ByteArray(XI_MASK_LEN)
            setXiMaskBit(maskBytes, XI_TOUCH_BEGIN)
            setXiMaskBit(maskBytes, XI_TOUCH_UPDATE)
            setXiMaskBit(maskBytes, XI_TOUCH_END)
            val maskMem = Memory(XI_MASK_LEN.toLong()).apply { write(0, maskBytes, 0, XI_MASK_LEN) }
            val evMask = XIEventMask().apply {
                deviceid = XI_ALL_MASTER_DEVICES
                mask_len = XI_MASK_LEN
                mask = maskMem
                write()
            }
            xiLib.XISelectEvents(display, winId, evMask, 1)
            x11Lib.XFlush(display)
            DesktopRuntime.logEvent(
                "touch(linux): attached XInput ${major.value}.${minor.value} on canvas xid=0x${java.lang.Long.toHexString(targetXid)} (frame=0x${java.lang.Long.toHexString(xid)})",
            )

            val fd = x11Lib.XConnectionNumber(display)
            val pollFd = PollFd().apply {
                this.fd = fd
                this.events = POLLIN
                write()
            }
            val eventBuf = Memory(192)
            val opcode = xiOpcode.value
            val loggedFirstTouch = AtomicBoolean(false)

            while (running.get() && window.isDisplayable) {
                if (x11Lib.XPending(display) <= 0) {
                    val ready = cLib.poll(pollFd, NativeLong(1), POLL_TIMEOUT_MS)
                    if (ready <= 0) continue
                }
                while (running.get() && x11Lib.XPending(display) > 0) {
                    x11Lib.XNextEvent(display, eventBuf)
                    if (eventBuf.getInt(0) != GENERIC_EVENT) continue
                    if (x11Lib.XGetEventData(display, eventBuf) == 0) continue
                    try {
                        val cookie = XGenericEventCookie(eventBuf)
                        val data = cookie.data
                        if (cookie.extension == opcode && data != null) {
                            val phase = xiEvTypeToPhase(cookie.evtype) ?: continue
                            val dev = XIDeviceEvent(data)
                            if (phase == TouchPhase.DOWN && loggedFirstTouch.compareAndSet(false, true)) {
                                DesktopRuntime.logEvent(
                                    "touch(linux): first XI_TouchBegin id=${dev.detail} pos=${dev.event_x.toInt()},${dev.event_y.toInt()}",
                                )
                            }
                            DesktopTouchBridge.dispatchTouch(
                                window = window,
                                phase = phase,
                                pointerId = dev.detail.toLong(),
                                xPx = dev.event_x.toFloat(),
                                yPx = dev.event_y.toFloat(),
                            )
                        }
                    } finally {
                        x11Lib.XFreeEventData(display, eventBuf)
                    }
                }
            }
        } catch (t: Throwable) {
            DesktopRuntime.logEvent("touch(linux): reader stopped (${t.javaClass.simpleName}: ${t.message})")
        } finally {
            runCatching { x11Lib.XCloseDisplay(display) }
            sessions.remove(window)
        }
    }

    /**
     * Resolves the heavyweight leaf `SkiaLayer` (`sun-awt-X11-XCanvasPeer`) XID inside [window].
     *
     * On X11/XWayland, `ComposeWindow` is a 3-layer tree (`JFrame` -> `Content window` ->
     * `XCanvasPeer`). Selecting `XI_Touch*` only on the outer `JFrame` misses touches landing on the
     * leaf canvas where AWT selects legacy `ButtonPressMask`; subscribing directly to the leaf
     * canvas receives `XI_Touch*` in exact canvas pixel coordinates and suppresses core pointer
     * emulation on that window.
     */
    private fun resolveCanvasXid(
        window: Window,
        frameXid: Long,
        x11Lib: X11TouchLib,
        display: Pointer,
        running: AtomicBoolean,
    ): Long {
        repeat(10) { attempt ->
            if (!running.get() || !window.isDisplayable) return frameXid
            val awtCanvasXid = runCatching {
                val canvas = DesktopWindowFocus.findFocusableCanvas(window)
                if (canvas != null && canvas.isDisplayable) Native.getComponentID(canvas) else 0L
            }.getOrDefault(0L)
            if (awtCanvasXid != 0L && awtCanvasXid != frameXid) {
                return awtCanvasXid
            }
            val treeXid = findDeepestCanvasViaXQueryTree(x11Lib, display, frameXid)
            if (treeXid != frameXid) {
                return treeXid
            }
            if (attempt < 9) {
                runCatching { Thread.sleep(200) }
            }
        }
        return frameXid
    }

    private fun findDeepestCanvasViaXQueryTree(
        x11Lib: X11TouchLib,
        display: Pointer,
        frameXid: Long,
    ): Long {
        val collected = ArrayList<X11WindowNode>()
        fun walk(winXid: Long, depth: Int) {
            if (depth > 6) return
            val rootRef = NativeLongByReference()
            val parentRef = NativeLongByReference()
            val childrenRef = PointerByReference()
            val countRef = IntByReference(0)
            if (x11Lib.XQueryTree(display, NativeLong(winXid), rootRef, parentRef, childrenRef, countRef) == 0) {
                return
            }
            val childrenPtr = childrenRef.value ?: return
            try {
                val count = countRef.value
                for (i in 0 until count) {
                    val childXid = childrenPtr.getNativeLong(i.toLong() * NativeLong.SIZE).toLong()
                    val geomRoot = NativeLongByReference()
                    val gx = IntByReference()
                    val gy = IntByReference()
                    val gw = IntByReference()
                    val gh = IntByReference()
                    val gb = IntByReference()
                    val gd = IntByReference()
                    if (x11Lib.XGetGeometry(display, NativeLong(childXid), geomRoot, gx, gy, gw, gh, gb, gd) != 0) {
                        collected += X11WindowNode(childXid, depth, gw.value, gh.value)
                    }
                    walk(childXid, depth + 1)
                }
            } finally {
                x11Lib.XFree(childrenPtr)
            }
        }
        walk(frameXid, 1)
        return selectDeepestLargeWindow(collected, fallbackXid = frameXid)
    }

    private fun isTouchAlreadySelected(
        x11Lib: X11TouchLib,
        xiLib: XiLib,
        display: Pointer,
        winId: NativeLong,
    ): Boolean {
        val countRef = IntByReference(0)
        val ptr = xiLib.XIGetSelectedEvents(display, winId, countRef) ?: return false
        try {
            val count = countRef.value
            if (count <= 0) return false
            val structSize = XIEventMask().size().toLong()
            for (i in 0 until count) {
                val entry = XIEventMask(ptr.share(i * structSize))
                val maskPtr = entry.mask ?: continue
                if (entry.mask_len <= 0) continue
                val bytes = maskPtr.getByteArray(0, entry.mask_len)
                if (hasXiMaskBit(bytes, XI_TOUCH_BEGIN)) return true
            }
            return false
        } finally {
            x11Lib.XFree(ptr)
        }
    }
}
