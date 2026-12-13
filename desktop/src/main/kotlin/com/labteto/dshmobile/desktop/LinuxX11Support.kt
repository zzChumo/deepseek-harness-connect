package com.labteto.dshmobile.desktop

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Platform
import com.sun.jna.Pointer
import java.awt.Component
import java.awt.GraphicsEnvironment
import java.awt.Toolkit
import java.awt.Window
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Shared Linux X11 / XWayland reflection and JNA loader helpers for OpenJDK's `XToolkit`.
 *
 * Centralizes AWT display lock access, native XID resolution, `libX11` loading, and `WM_CLASS`
 * configuration so [LinuxX11WindowMoveResize], [LinuxXimSpotBridge], and [MainKt] do not duplicate
 * reflection plumbing.
 */
internal object LinuxX11Support {

    private class ToolkitBridge(
        val awtLock: Method,
        val awtUnlock: Method,
        val getDisplay: Method,
    )

    private class PeerBridge(
        val getComponentAccessor: Method,
        val getPeer: Method,
    )

    private val initialized = AtomicBoolean(false)
    @Volatile
    private var bridge: ToolkitBridge? = null

    private val peerInitialized = AtomicBoolean(false)
    @Volatile
    private var peerBridge: PeerBridge? = null

    private fun ensureBridge(): ToolkitBridge? {
        if (initialized.compareAndSet(false, true)) {
            bridge = createBridge()
        }
        return bridge
    }

    private fun ensurePeerBridge(): PeerBridge? {
        if (peerInitialized.compareAndSet(false, true)) {
            peerBridge = createPeerBridge()
        }
        return peerBridge
    }

    private fun createBridge(): ToolkitBridge? {
        if (!Platform.isLinux() || GraphicsEnvironment.isHeadless()) return null
        return runCatching {
            val xToolkitClass = Class.forName("sun.awt.X11.XToolkit")
            val awtLock = xToolkitClass.getMethod("awtLock").apply { isAccessible = true }
            val awtUnlock = xToolkitClass.getMethod("awtUnlock").apply { isAccessible = true }
            val getDisplay = xToolkitClass.getMethod("getDisplay").apply { isAccessible = true }
            ToolkitBridge(awtLock, awtUnlock, getDisplay)
        }.onFailure {
            DesktopRuntime.logEvent("x11 toolkit bridge unavailable: ${it.javaClass.simpleName}: ${it.message}")
        }.getOrNull()
    }

    private fun createPeerBridge(): PeerBridge? {
        if (!Platform.isLinux() || GraphicsEnvironment.isHeadless()) return null
        return runCatching {
            val awtAccessorClass = Class.forName("sun.awt.AWTAccessor")
            val getComponentAccessor = awtAccessorClass.getMethod("getComponentAccessor").apply { isAccessible = true }
            // Resolve `getPeer` on the `sun.awt.AWTAccessor$ComponentAccessor` interface rather than
            // on the runtime implementation `java.awt.Component$1` (which lives in `java.awt` and
            // throws InaccessibleObjectException when `java.desktop/java.awt` is not opened).
            val componentAccessorInterface = Class.forName("sun.awt.AWTAccessor\$ComponentAccessor")
            val getPeer = componentAccessorInterface.getMethod("getPeer", Component::class.java).apply {
                isAccessible = true
            }
            PeerBridge(getComponentAccessor, getPeer)
        }.onFailure {
            DesktopRuntime.logEvent("x11 peer bridge unavailable: ${it.javaClass.simpleName}: ${it.message}")
        }.getOrNull()
    }

    /** True when running headful on Linux and the OpenJDK XToolkit reflection bridge is usable. */
    val isAvailable: Boolean get() = ensureBridge() != null

    /** Loads a JNA binding for `libX11`, trying both the generic name and SONAME `libX11.so.6`. */
    fun <T : Library> loadX11Library(type: Class<T>): T? {
        if (!Platform.isLinux() || GraphicsEnvironment.isHeadless()) return null
        return runCatching { Native.load("X11", type) }.getOrNull()
            ?: runCatching { Native.load("libX11.so.6", type) }.getOrNull()
    }

    /** Resolves the native X11 window ID (XID) backing an AWT [window], or null if unavailable. */
    fun resolveWindowXid(window: Window): Long? {
        val jnaXid = runCatching { Native.getWindowID(window) }.getOrDefault(0L)
        if (jnaXid != 0L) return jnaXid
        val b = ensurePeerBridge() ?: return null
        return runCatching {
            val accessor = b.getComponentAccessor.invoke(null) ?: return@runCatching null
            val peer = b.getPeer.invoke(accessor, window) ?: return@runCatching null
            val getWindow = peer.javaClass.methods.firstOrNull {
                it.name == "getWindow" && it.parameterCount == 0
            } ?: return@runCatching null
            getWindow.isAccessible = true
            (getWindow.invoke(peer) as? Long)?.takeIf { it != 0L }
        }.getOrNull()
    }

    /**
     * Runs [block] while holding AWT's X11 lock, passing the active X11 `Display*` pointer (or
     * returning null if no X11 display is initialized).
     */
    fun <T> withAwtDisplayLock(block: (display: Pointer) -> T): T? {
        val b = ensureBridge() ?: return null
        return runCatching {
            b.awtLock.invoke(null)
            try {
                val displayAddr = (b.getDisplay.invoke(null) as? Long) ?: return@runCatching null
                if (displayAddr == 0L) return@runCatching null
                block(Pointer(displayAddr))
            } finally {
                b.awtUnlock.invoke(null)
            }
        }.getOrNull()
    }

    /**
     * Runs [block] while holding AWT's X11 lock, supplying a lazy `Display*` accessor for callers
     * that only need the display pointer after validating native state.
     */
    fun <T> withAwtLock(block: (display: () -> Pointer?) -> T): T? {
        val b = ensureBridge() ?: return null
        return runCatching {
            b.awtLock.invoke(null)
            try {
                block {
                    val addr = (b.getDisplay.invoke(null) as? Long) ?: 0L
                    if (addr != 0L) Pointer(addr) else null
                }
            } finally {
                b.awtUnlock.invoke(null)
            }
        }.getOrNull()
    }

    /**
     * Sets OpenJDK XToolkit's `awtAppClassName` before any window is created so GNOME Shell, KDE,
     * and other X11/XWayland window managers match the `.desktop` entry and show `DSH-Connect`
     * instead of `com-labteto-dshmobile-desktop-MainKt`.
     */
    fun setAppClassName(name: String = "DSH-Connect") {
        if (!Platform.isLinux()) return
        runCatching {
            val toolkit = Toolkit.getDefaultToolkit()
            val xToolkitClass = Class.forName("sun.awt.X11.XToolkit")
            if (xToolkitClass.isInstance(toolkit)) {
                val field = xToolkitClass.getDeclaredField("awtAppClassName")
                runCatching {
                    field.isAccessible = true
                    field.set(null, name)
                }.onFailure {
                    // If module boundary blocks setAccessible, fall back to Unsafe.
                    val unsafeClass = Class.forName("sun.misc.Unsafe")
                    val theUnsafeField = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
                    val unsafe = theUnsafeField.get(null)
                    val staticFieldBase = unsafeClass.getMethod("staticFieldBase", java.lang.reflect.Field::class.java)
                    val staticFieldOffset = unsafeClass.getMethod("staticFieldOffset", java.lang.reflect.Field::class.java)
                    val putObject = unsafeClass.getMethod(
                        "putObject",
                        Any::class.java,
                        Long::class.javaPrimitiveType,
                        Any::class.java,
                    )
                    val base = staticFieldBase.invoke(unsafe, field)
                    val offset = staticFieldOffset.invoke(unsafe, field) as Long
                    putObject.invoke(unsafe, base, offset, name)
                }
                DesktopRuntime.logEvent("x11 wm_class: set to $name")
            }
        }.onFailure {
            DesktopRuntime.logEvent("x11 wm_class failed: ${it.javaClass.simpleName}: ${it.message}")
        }
    }
}
