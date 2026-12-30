package com.labteto.dshmobile.desktop

import android.content.res.Configuration
import android.os.LocaleList
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.LocalSystemTheme
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.LocalWindowExceptionHandlerFactory
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowExceptionHandler
import androidx.compose.ui.window.WindowExceptionHandlerFactory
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
import com.labteto.dshmobile.connection.AppSettings
import com.labteto.dshmobile.connection.HostsStore
import com.labteto.dshmobile.desktop.res.DshRes
import com.labteto.dshmobile.desktop.res.LocalDshLocale
import com.labteto.dshmobile.ui.AppRoot
import com.labteto.dshmobile.ui.input.LocalShortcutRouter
import com.labteto.dshmobile.ui.input.ShortcutRouter
import com.labteto.dshmobile.ui.input.matchAppShortcut
import java.util.Locale

/**
 * The Windows/Linux desktop entry point: what `MainActivity` is on a phone.
 *
 * It owns the window, provides the Android-only composition locals the reused screens read
 * (`LocalContext`, `LocalConfiguration`, lifecycle/ViewModelStore), and hands the rest of the app
 * root to `AppRoot` so theme, routing, connect, pair, chat, workspace, and settings stay unified.
 */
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
    // Keep initial Linux window area below GNOME Mutter's ~80% auto-maximize threshold so the
    // app opens in a resizable windowed state instead of being immediately forced full-screen.
    val isLinux = System.getProperty("os.name", "").lowercase().contains("linux")
    val ratio = if (isLinux) 0.82 else 0.92
    val width = minOf(1280, ((availableWidth * ratio).toInt()).coerceAtLeast(minOf(800, availableWidth)))
    val height = minOf(902, ((availableHeight * ratio).toInt()).coerceAtLeast(minOf(560, availableHeight)))
    return DpSize(width.dp, height.dp)
}

@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    // HiDPI: `sun.java2d.uiScale` has to exist before AWT's graphics environment initialises, so
    // the scale is computed here rather than inside the composition (no launcher arguments needed).
    LinuxHiDpiScale.applyComputedUiScale()
    // GNOME Shell and X11/XWayland window managers match windows and display their name in the
    // top panel using WM_CLASS. Set AWT's app class name before any window is created so GNOME
    // displays "DSH-Connect" instead of "com-labteto-dshmobile-desktop-MainKt".
    LinuxX11Support.setAppClassName("DSH-Connect")
    application {
        DesktopRuntime.installExceptionHandlers()
        DesktopHorizontalWheel.installLinuxFilterIfNeeded()
        // The Android app constructs the SessionStore at process start (Hilt injects it into
        // DshApplication), so it is already collecting connection state when the connection flips to
        // CONNECTED — and that transition is what starts the host streams and loads the session list.
        // The desktop port used to create the store lazily on the main screen, i.e. after the socket was
        // already up, so the transition was missed: connected, but an empty session drawer. Build it
        // here, before any connect can happen.
        runCatching { DesktopGraph.get(com.labteto.dshmobile.data.SessionStore::class.java) }
            .onFailure { DesktopRuntime.logEvent("eager SessionStore failed: ${it.javaClass.simpleName}: ${it.message}") }
            .onSuccess { DesktopRuntime.logEvent("SessionStore eagerly constructed") }
        runCatching { DesktopGraph.get(com.labteto.dshmobile.notify.NotificationObserver::class.java).start() }
            .onFailure { DesktopRuntime.logEvent("NotificationObserver start failed: ${it.javaClass.simpleName}: ${it.message}") }
            .onSuccess { DesktopRuntime.logEvent("NotificationObserver started") }
        runCatching { DesktopGraph.get(com.labteto.dshmobile.update.DesktopBackgroundUpdateScheduler::class.java).start() }
            .onFailure { DesktopRuntime.logEvent("DesktopBackgroundUpdateScheduler start failed: ${it.javaClass.simpleName}: ${it.message}") }
            .onSuccess { DesktopRuntime.logEvent("DesktopBackgroundUpdateScheduler started") }
        runCatching { DesktopSystemTheme.start() }
            .onFailure { DesktopRuntime.logEvent("DesktopSystemTheme start failed: ${it.javaClass.simpleName}: ${it.message}") }
            .onSuccess { DesktopRuntime.logEvent("DesktopSystemTheme started") }
        val windowState = rememberWindowState(size = initialWindowSize())
        val closing = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
        val windowRef = remember { java.util.concurrent.atomic.AtomicReference<java.awt.Window?>(null) }
        val shutdownAndExit: () -> Unit = {
            if (closing.compareAndSet(false, true)) {
                runCatching { windowRef.get()?.isVisible = false }
                Thread({
                    runCatching { DesktopSystemTheme.stop() }
                    runCatching {
                        DesktopGraph.getIfCreated(com.labteto.dshmobile.update.DesktopBackgroundUpdateScheduler::class.java)?.stop()
                    }
                    runCatching {
                        DesktopGraph.getIfCreated(com.labteto.dshmobile.notify.DshNotifications::class.java)?.dispose()
                    }
                    runCatching {
                        DesktopGraph.getIfCreated(com.labteto.dshmobile.runtime.BuiltInHarnessHost::class.java)?.stopBlocking()
                    }
                    exitApplication()
                }, "dsh-window-close").start()
            }
        }
        val shortcutRouter = remember { ShortcutRouter() }
        val windowExceptionHandlerFactory = remember {
            WindowExceptionHandlerFactory {
                WindowExceptionHandler { error ->
                    DesktopRuntime.reportCrash(
                        threadName = "Compose-Window",
                        error = error,
                        onDialogClosed = shutdownAndExit,
                    )
                }
            }
        }
        CompositionLocalProvider(
            LocalWindowExceptionHandlerFactory provides windowExceptionHandlerFactory,
        ) {
            Window(
                onCloseRequest = shutdownAndExit,
                title = "DSH Connect",
                state = windowState,
                icon = painterResource("dsh-res/icon.png"),
                // The caption bar is drawn by WindowChrome so it can follow the app palette and carry
                // slightly larger window buttons; an OS-drawn caption cannot do either.
                undecorated = true,
                resizable = true,
                onPreviewKeyEvent = { event ->
                    if (com.labteto.dshmobile.ui.screens.main.DesktopTerminalFocus.active) {
                        false
                    } else {
                        val shortcut = matchAppShortcut(
                            key = event.key,
                            ctrl = event.isCtrlPressed,
                            shift = event.isShiftPressed,
                            alt = event.isAltPressed,
                            meta = event.isMetaPressed,
                        )
                        if (shortcut != null) {
                            if (event.type == KeyEventType.KeyDown) shortcutRouter.post(shortcut)
                            true
                        } else {
                            false
                        }
                    }
                },
            ) {
                windowRef.set(window)
                DesktopProviders(
                    widthDp = windowState.size.width.value.toInt(),
                    heightDp = windowState.size.height.value.toInt(),
                    shortcutRouter = shortcutRouter,
                ) {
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
}

@Composable
private fun DesktopRoot(windowSize: DpSize) {
    val density = androidx.compose.ui.platform.LocalDensity.current.density
    androidx.compose.runtime.LaunchedEffect(Unit) {
        val graphicsScale = runCatching {
            if (java.awt.GraphicsEnvironment.isHeadless()) "headless"
            else java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment()
                .defaultScreenDevice.defaultConfiguration.defaultTransform.scaleX.toString()
        }.getOrDefault("unknown")
        DesktopRuntime.logStartup(
            "pid=" + ProcessHandle.current().pid() +
                " window=${windowSize.width}x${windowSize.height} density=$density " +
                "os=${System.getProperty("os.name")} scale=$graphicsScale"
        )
    }
    AppRoot()
}

/**
 * Everything the ported UI needs from "the platform": the two Android-only composition locals,
 * the app language, and the ViewModelStore/lifecycle an Activity would otherwise provide. Shared
 * by the real window and by the offscreen render used to verify the port.
 */
@OptIn(InternalComposeUiApi::class)
@Composable
internal fun DesktopProviders(
    widthDp: Int,
    heightDp: Int,
    shortcutRouter: ShortcutRouter = remember { ShortcutRouter() },
    content: @Composable () -> Unit,
) {
    val owner = remember { DesktopWindowOwner() }
    val hostsStore = remember { DesktopGraph.get(HostsStore::class.java) }
    val settings by hostsStore.settings.collectAsState(initial = AppSettings())
    val systemTheme by DesktopSystemTheme.state.collectAsState()
    val effectiveLocale = remember(settings.localeOverride) {
        DshRes.applyLocaleOverride(settings.localeOverride)
    }
    val dshLocale = remember(settings.localeOverride) { DshRes.activeLocale }
    val layoutDirection = remember(effectiveLocale) {
        if (effectiveLocale.language.lowercase(Locale.ROOT) in setOf("ar", "ur", "he", "fa")) {
            LayoutDirection.Rtl
        } else {
            LayoutDirection.Ltr
        }
    }
    val configuration = remember(widthDp, heightDp, effectiveLocale) {
        Configuration().apply {
            screenWidthDp = widthDp
            screenHeightDp = heightDp
            orientation = if (heightDp > widthDp) {
                Configuration.ORIENTATION_PORTRAIT
            } else {
                Configuration.ORIENTATION_LANDSCAPE
            }
            locales = LocaleList(effectiveLocale)
        }
    }

    CompositionLocalProvider(
        LocalContext provides DesktopGraph.appContext(),
        LocalConfiguration provides configuration,
        LocalDshLocale provides dshLocale,
        LocalLayoutDirection provides layoutDirection,
        LocalShortcutRouter provides shortcutRouter,
        LocalViewModelStoreOwner provides owner,
        LocalLifecycleOwner provides owner,
        LocalSystemTheme provides systemTheme,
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
