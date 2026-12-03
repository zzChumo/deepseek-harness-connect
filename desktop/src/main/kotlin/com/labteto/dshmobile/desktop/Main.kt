package com.labteto.dshmobile.desktop

import android.content.res.Configuration
import android.os.LocaleList
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.compose.ui.res.painterResource
import com.labteto.dshmobile.desktop.res.DshRes
import com.labteto.dshmobile.desktop.res.LocalDshLocale
import com.labteto.dshmobile.ui.AppRoot
import java.util.Locale

/**
 * The Windows desktop entry point: what `MainActivity` is on a phone.
 *
 * It owns the one window, provides the Android-only composition locals the app's screens read
 * (`LocalContext`, `LocalConfiguration` — both with real values), and hands the rest of the app
 * root to the same `AppRoot` composable the Android build uses, so theme, routing, connect, pair
 * and settings are literally the same code.
 *
 * Stage 1 of the port: connection shell + pairing + settings are live; the chat/workspace screens
 * are the next stage (see ui/screens/main/MainScreen.kt in this source set).
 */
/**
 * Linux/Wayland HiDPI: AWT under XWayland often reports a 1x screen even on a 2x panel, so the
 * window comes up tiny. Compute a scale without touching AWT (the property must be set *before*
 * the graphics environment initialises, and any AWT call would initialise it):
 *
 *   - `DSH_UI_SCALE` / `-Ddsh.uiScale` wins;
 *   - otherwise the panel's native mode from /sys/class/drm gives the pixel size, which for the
 *     common HiDPI panels implies 2x (>=2100 px wide) or 1.5x (>=1600 px).
 *
 * The result is handed to AWT via `sun.java2d.uiScale`; the actual density the window ends up with
 * is logged after startup (`window=... density=...`), which is what calibrates the heuristic.
 */
private fun applyComputedUiScale() {
    val existing = System.getProperty("sun.java2d.uiScale")?.toDoubleOrNull()
    if (existing != null && existing > 1.05) return
    val forced = (System.getenv("DSH_UI_SCALE") ?: System.getProperty("dsh.uiScale"))?.toDoubleOrNull()
    var width = 0
    var height = 0
    runCatching {
        java.io.File("/sys/class/drm").listFiles()?.forEach { dir ->
            val modes = java.io.File(dir, "modes")
            if (modes.isFile) {
                modes.bufferedReader().use { reader ->
                    val first = reader.readLine() ?: return@use
                    val parts = first.trim().split("x")
                    if (parts.size == 2) {
                        width = parts[0].toIntOrNull() ?: width
                        height = parts[1].toIntOrNull() ?: height
                    }
                }
            }
        }
    }
    val heuristic = when {
        width >= 2100 && height >= 1300 -> 2.0
        width >= 3840 -> 2.0
        width >= 1600 -> 1.5
        else -> 1.0
    }
    val scale = forced ?: heuristic
    DesktopRuntime.logEvent("uiScale: nativeMode=${width}x$height heuristic=$heuristic forced=$forced -> $scale")
    if (scale > 1.01) System.setProperty("sun.java2d.uiScale", scale.toString())
}

/**
 * The design window is 1280x902 dp, but on a HiDPI panel that can be wider than the screen once
 * the scale factor is applied. Clamp it to the usable area (in logical units) so the window always
 * fits, whatever the session scale reports.
 */
private fun initialWindowSize(): DpSize {
    val environment = runCatching {
        java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment()
    }.getOrNull() ?: return DpSize(1280.dp, 902.dp)
    val scale = runCatching {
        environment.defaultScreenDevice.defaultConfiguration.defaultTransform.scaleX
    }.getOrDefault(1.0).takeIf { it > 0.0 } ?: 1.0
    // `maximumWindowBounds` is 0x0 on some Wayland/XWayland sessions; fall back to the display mode.
    var availableWidth = runCatching { environment.maximumWindowBounds.width }.getOrDefault(0)
    var availableHeight = runCatching { environment.maximumWindowBounds.height }.getOrDefault(0)
    if (availableWidth < 400 || availableHeight < 300) {
        val mode = runCatching { environment.defaultScreenDevice.displayMode }.getOrNull()
        availableWidth = ((mode?.width ?: 1280) / scale).toInt()
        availableHeight = ((mode?.height ?: 902) / scale).toInt()
    }
    val width = minOf(1280, ((availableWidth * 0.92).toInt()).coerceAtLeast(800))
    val height = minOf(902, ((availableHeight * 0.92).toInt()).coerceAtLeast(560))
    return DpSize(width.dp, height.dp)
}

fun main() {
    // HiDPI: `sun.java2d.uiScale` has to exist before AWT's graphics environment initialises, so
    // the scale is computed here rather than inside the composition (no launcher arguments needed).
    applyComputedUiScale()
    // GNOME Shell and X11/XWayland window managers match windows and display their name in the
    // top panel using WM_CLASS. Set AWT's app class name before any window is created so GNOME
    // displays "DSH-Connect" instead of "com-labteto-dshmobile-desktop-MainKt".
    applyX11AppClassName("DSH-Connect")
    application {
    DesktopRuntime.installExceptionHandlers()
    // The Android app constructs the SessionStore at process start (Hilt injects it into
    // DshApplication), so it is already collecting connection state when the connection flips to
    // CONNECTED — and that transition is what starts the host streams and loads the session list.
    // The desktop port used to create the store lazily on the main screen, i.e. after the socket was
    // already up, so the transition was missed: connected, but an empty session drawer. Build it
    // here, before any connect can happen.
    runCatching { DesktopGraph.get(com.labteto.dshmobile.data.SessionStore::class.java) }
        .onFailure { DesktopRuntime.logEvent("eager SessionStore failed: ${it.javaClass.simpleName}: ${it.message}") }
        .onSuccess { DesktopRuntime.logEvent("SessionStore eagerly constructed") }
    val windowState = rememberWindowState(size = initialWindowSize())
    val closing = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
    val windowRef = remember { java.util.concurrent.atomic.AtomicReference<java.awt.Window?>(null) }
    val shutdownAndExit: () -> Unit = {
        if (closing.compareAndSet(false, true)) {
            runCatching { windowRef.get()?.isVisible = false }
            Thread({
                runCatching {
                    DesktopGraph.getIfCreated(com.labteto.dshmobile.runtime.BuiltInHarnessHost::class.java)?.stopBlocking()
                }
                exitApplication()
            }, "dsh-window-close").start()
        }
    }
    Window(
        onCloseRequest = shutdownAndExit,
        title = "DSH Connect",
        state = windowState,
        icon = painterResource("dsh-res/icon.png"),
        // The caption bar is drawn by WindowChrome so it can follow the app palette and carry
        // slightly larger window buttons; an OS-drawn caption cannot do either.
        undecorated = true,
        resizable = true,
    ) {
        windowRef.set(window)
        DesktopProviders(windowState.size.width.value.toInt(), windowState.size.height.value.toInt()) {
            WindowChrome(
                window = window,
                title = "DSH Connect",
                onClose = shutdownAndExit,
            ) {
                DesktopRoot(windowState.size)
            }
        }
    }
    }
}

/**
 * X11 / XWayland application class name: GNOME Shell, KDE, and other desktop environments match
 * windows to their `.desktop` launcher and display the application name in the top panel using
 * `WM_CLASS`.
 *
 * OpenJDK's `XToolkit` defaults `awtAppClassName` to the main class name with dots replaced by
 * hyphens (`com-labteto-dshmobile-desktop-MainKt`). Here we set it to `DSH-Connect` so GNOME
 * Shell's top bar displays `DSH-Connect` instead of the ugly class name.
 */
private fun applyX11AppClassName(name: String = "DSH-Connect") {
    if (!System.getProperty("os.name", "").lowercase().contains("linux")) return
    runCatching {
        val toolkit = java.awt.Toolkit.getDefaultToolkit()
        val xToolkitClass = Class.forName("sun.awt.X11.XToolkit")
        if (xToolkitClass.isInstance(toolkit)) {
            val field = xToolkitClass.getDeclaredField("awtAppClassName")
            runCatching {
                field.isAccessible = true
                field.set(null, name)
            }.onFailure {
                // If module boundary blocks setAccessible, fall back to Unsafe
                val unsafeClass = Class.forName("sun.misc.Unsafe")
                val theUnsafeField = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
                val unsafe = theUnsafeField.get(null)
                val staticFieldBase = unsafeClass.getMethod("staticFieldBase", java.lang.reflect.Field::class.java)
                val staticFieldOffset = unsafeClass.getMethod("staticFieldOffset", java.lang.reflect.Field::class.java)
                val putObject = unsafeClass.getMethod("putObject", Any::class.java, Long::class.javaPrimitiveType, Any::class.java)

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

@Composable
private fun DesktopRoot(windowSize: DpSize) {
    if (System.getProperty("dsh.probe") == "7") { ProbeDrawer(); return }
    val density = androidx.compose.ui.platform.LocalDensity.current.density
    androidx.compose.runtime.LaunchedEffect(Unit) {
        DesktopRuntime.logStartup(
            "pid=" + ProcessHandle.current().pid() +
                " window=${windowSize.width}x${windowSize.height} density=$density " +
                "os=${System.getProperty("os.name")} scale=" +
                (java.awt.GraphicsEnvironment.isHeadless() || true)
        )
    }
    AppRoot()
}

/**
 * Everything the ported UI needs from "the platform": the two Android-only composition locals,
 * the app language, and the ViewModelStore/lifecycle an Activity would otherwise provide. Shared
 * by the real window and by the offscreen render used to verify the port.
 */
@Composable
internal fun DesktopProviders(
    widthDp: Int,
    heightDp: Int,
    content: @Composable () -> Unit,
) {
    val owner = remember { DesktopWindowOwner() }
    val configuration = remember(widthDp, heightDp) {
        Configuration().apply {
            screenWidthDp = widthDp
            screenHeightDp = heightDp
            locales = LocaleList(Locale.getDefault())
        }
    }

    CompositionLocalProvider(
        LocalContext provides DesktopGraph.appContext(),
        LocalConfiguration provides configuration,
        LocalDshLocale provides DshRes.deviceLocale,
        LocalViewModelStoreOwner provides owner,
        LocalLifecycleOwner provides owner,
    ) {
        content()
    }
}

/** One window = one ViewModelStore and one lifecycle, mirroring what an Activity provides. */
internal class DesktopWindowOwner : ViewModelStoreOwner, LifecycleOwner {
    override val viewModelStore: ViewModelStore = ViewModelStore()
    private val registry = LifecycleRegistry(this)
    override val lifecycle: Lifecycle get() = registry

    init {
        registry.currentState = Lifecycle.State.RESUMED
    }
}
