package com.labteto.dshmobile.desktop

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.scene.ComposeScene
import androidx.compose.ui.scene.ComposeScenePointer
import java.awt.EventQueue
import java.awt.Window
import java.lang.reflect.Field
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

internal enum class TouchPhase {
    DOWN,
    MOVE,
    UP,
    CANCEL,
}

@OptIn(InternalComposeUiApi::class)
internal data class TouchFrame(
    val eventType: PointerEventType,
    val pointers: List<ComposeScenePointer>,
    val cancelAll: Boolean = false,
)

/**
 * Stateful multi-touch pointer tracker that maintains the active finger set and emits Compose
 * multi-pointer snapshots matching `ComposeScene.sendPointerEvent`'s contract:
 * - On `DOWN`: the new finger is included with `pressed = true` (`PointerEventType.Press`).
 * - On `MOVE`: all active fingers are included with `pressed = true` (`PointerEventType.Move`).
 * - On `UP`: the lifted finger is included one final time with `pressed = false` while any other
 *   remaining fingers stay `pressed = true` (`PointerEventType.Release`), then removed.
 * - On `CANCEL`: clears the cancelled finger (or all) and signals `cancelAll` when empty.
 */
internal class TouchTracker {

    private data class Tracked(var x: Float, var y: Float, var pressure: Float)

    private val active = LinkedHashMap<Long, Tracked>()

    val activeCount: Int get() = active.size

    @OptIn(InternalComposeUiApi::class)
    fun onEvent(
        phase: TouchPhase,
        pointerId: Long,
        xPx: Float,
        yPx: Float,
        pressure: Float = 1f,
    ): TouchFrame? = when (phase) {
        TouchPhase.DOWN -> {
            active[pointerId] = Tracked(xPx, yPx, pressure)
            TouchFrame(PointerEventType.Press, snapshot(releasedId = null))
        }
        TouchPhase.MOVE -> {
            val existing = active[pointerId] ?: return null
            existing.x = xPx
            existing.y = yPx
            existing.pressure = pressure
            TouchFrame(PointerEventType.Move, snapshot(releasedId = null))
        }
        TouchPhase.UP -> {
            val existing = active[pointerId] ?: return null
            existing.x = xPx
            existing.y = yPx
            existing.pressure = pressure
            val pointers = snapshot(releasedId = pointerId)
            active.remove(pointerId)
            TouchFrame(PointerEventType.Release, pointers)
        }
        TouchPhase.CANCEL -> {
            if (active.isEmpty()) return null
            if (pointerId == ALL_POINTERS) {
                active.clear()
                TouchFrame(PointerEventType.Release, emptyList(), cancelAll = true)
            } else {
                active.remove(pointerId) ?: return null
                if (active.isEmpty()) {
                    TouchFrame(PointerEventType.Release, emptyList(), cancelAll = true)
                } else {
                    TouchFrame(PointerEventType.Move, snapshot(releasedId = null))
                }
            }
        }
    }

    fun clear() {
        active.clear()
    }

    @OptIn(InternalComposeUiApi::class)
    private fun snapshot(releasedId: Long?): List<ComposeScenePointer> =
        active.entries.map { (id, pt) ->
            ComposeScenePointer(
                id = PointerId(id),
                position = Offset(pt.x, pt.y),
                pressed = id != releasedId,
                type = PointerType.Touch,
                pressure = if (id == releasedId) 0f else pt.pressure,
            )
        }

    companion object {
        const val ALL_POINTERS: Long = Long.MIN_VALUE
    }
}

/**
 * Shared native-touch-to-ComposeScene bridge for Windows (`WM_POINTER*`) and Linux (XInput2).
 *
 * Injects native `PointerType.Touch` pointers directly into Compose Desktop's `ComposeScene` so
 * all existing Compose Foundation / Material 3 / `sharedUi` touch gestures (inertial scrolling,
 * pull-to-refresh, `SideScroll` horizontal swipe, pinch-to-zoom, long-press) work natively without
 * reimplementing gesture recognizers.
 *
 * Can be disabled at runtime via `-Ddsh.touch=false`.
 */
@OptIn(InternalComposeUiApi::class)
internal object DesktopTouchBridge {

    private const val SYNTHETIC_MOUSE_GRACE_NS = 80_000_000L // 80 ms

    val enabled: Boolean =
        !System.getProperty("dsh.touch", "true").equals("false", ignoreCase = true)

    private val tracker = TouchTracker()
    private val lastTouchActivityNanos = AtomicLong(0L)
    private val activeFingerCount = AtomicLong(0L)
    private val sceneCache = WeakHashMap<Window, ComposeScene>()
    private val loggedResolve = AtomicBoolean(false)
    private val loggedFailure = AtomicBoolean(false)

    /**
     * True while a native touch gesture is active or within [SYNTHETIC_MOUSE_GRACE_NS] of the last
     * touch event, so OS-emulated mouse events from the same gesture can be dropped cleanly.
     */
    fun shouldSuppressSyntheticMouse(nowNanos: Long = System.nanoTime()): Boolean {
        if (!enabled) return false
        if (activeFingerCount.get() > 0L) return true
        val last = lastTouchActivityNanos.get()
        return last != 0L && (nowNanos - last) in 0L..SYNTHETIC_MOUSE_GRACE_NS
    }

    /**
     * Resolves and caches the `ComposeScene` backing [window] (`ComposeWindow` in Compose 1.11.1).
     * Returns `null` if unavailable (e.g., future Compose refactor or non-Compose window).
     */
    fun resolveScene(window: Window): ComposeScene? {
        synchronized(sceneCache) {
            sceneCache[window]?.let { return it }
        }
        val resolved = runCatching {
            // Compose Desktop 1.11.1 chain:
            // ComposeWindow.composePanel -> ComposeWindowPanel._composeContainer ->
            // ComposeContainer.mediator -> ComposeSceneMediator.scene$delegate (Lazy<ComposeScene>)
            val panel = readField(window, "composePanel") ?: return@runCatching null
            val container = readField(panel, "_composeContainer") ?: return@runCatching null
            val mediator = readField(container, "mediator") ?: return@runCatching null
            val delegate = readField(mediator, "scene\$delegate") as? Lazy<*>
            val scene = delegate?.value as? ComposeScene
            scene
        }.onFailure { err ->
            if (loggedFailure.compareAndSet(false, true)) {
                DesktopRuntime.logEvent("touch: ComposeScene lookup failed ${err.javaClass.simpleName}: ${err.message}")
            }
        }.getOrNull()

        if (resolved != null) {
            synchronized(sceneCache) {
                sceneCache[window] = resolved
            }
            if (loggedResolve.compareAndSet(false, true)) {
                DesktopRuntime.logEvent("touch: resolved ComposeScene for ${window.javaClass.simpleName}")
            }
        }
        return resolved
    }

    /**
     * Delivers a native touch sample (in scene physical pixels) to [window]'s `ComposeScene` on
     * the EDT. Safe to call from a Win32 `WndProc` or Linux XInput2 reader thread.
     *
     * Returns `true` if the bridge is enabled and accepted the sample (meaning the caller should
     * suppress OS mouse emulation for this touch event).
     */
    fun dispatchTouch(
        window: Window?,
        phase: TouchPhase,
        pointerId: Long,
        xPx: Float,
        yPx: Float,
        pressure: Float = 1f,
        timeMillis: Long = System.currentTimeMillis(),
    ): Boolean {
        if (!enabled || window == null) return false
        val scene = resolveScene(window) ?: return false
        val now = System.nanoTime()
        lastTouchActivityNanos.set(now)
        if (phase == TouchPhase.DOWN) {
            activeFingerCount.incrementAndGet()
        }
        val deliver = Runnable {
            runCatching {
                val frame = tracker.onEvent(phase, pointerId, xPx, yPx, pressure)
                activeFingerCount.set(tracker.activeCount.toLong())
                lastTouchActivityNanos.set(System.nanoTime())
                if (frame != null) {
                    if (frame.cancelAll) {
                        scene.cancelPointerInput()
                    } else {
                        scene.sendPointerEvent(
                            eventType = frame.eventType,
                            pointers = frame.pointers,
                            timeMillis = timeMillis,
                        )
                    }
                }
            }.onFailure { err ->
                tracker.clear()
                activeFingerCount.set(0L)
                DesktopRuntime.logEvent("touch: dispatch failed ${err.javaClass.simpleName}: ${err.message}")
            }
        }
        if (EventQueue.isDispatchThread()) {
            deliver.run()
        } else {
            EventQueue.invokeLater(deliver)
        }
        return true
    }

    /** Clears active touch state when a window closes or loses capture. */
    fun resetWindow(window: Window) {
        synchronized(sceneCache) {
            sceneCache.remove(window)
        }
        val clearTask = Runnable {
            tracker.clear()
            activeFingerCount.set(0L)
        }
        if (EventQueue.isDispatchThread()) clearTask.run() else EventQueue.invokeLater(clearTask)
    }

    private fun readField(target: Any, name: String): Any? {
        var cls: Class<*>? = target.javaClass
        while (cls != null) {
            val field: Field? = runCatching { cls.getDeclaredField(name) }.getOrNull()
            if (field != null) {
                field.isAccessible = true
                return field.get(target)
            }
            cls = cls.superclass
        }
        return null
    }
}
