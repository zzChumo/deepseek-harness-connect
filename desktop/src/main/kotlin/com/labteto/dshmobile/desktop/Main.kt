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
fun main() = application {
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
    val windowState = rememberWindowState(size = DpSize(1280.dp, 902.dp))
    Window(
        onCloseRequest = ::exitApplication,
        title = "DSH Mobile",
        state = windowState,
        icon = painterResource("dsh-res/icon.png"),
        // The caption bar is drawn by WindowChrome so it can follow the app palette and carry
        // slightly larger window buttons; an OS-drawn caption cannot do either.
        undecorated = true,
        resizable = true,
    ) {
        WindowChrome(
            window = window,
            title = "DSH Mobile",
            onClose = ::exitApplication,
        ) {
            DesktopRoot(windowState.size)
        }
    }
}

@Composable
private fun DesktopRoot(windowSize: DpSize) {
    DesktopProviders(windowSize.width.value.toInt(), windowSize.height.value.toInt()) {
        if (System.getProperty("dsh.probe") == "7") { ProbeDrawer(); return@DesktopProviders }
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
