package androidx.compose.ui.platform

import android.content.Context
import android.content.res.Configuration
import androidx.compose.runtime.staticCompositionLocalOf
import com.labteto.dshmobile.desktop.DesktopGraph

/**
 * The two Android-only composition locals the app reads. The desktop root provides real values
 * (window size in dp, the app language) once; screens then use the same code as on a phone.
 *
 * `LocalContext` defaults to `DesktopGraph.appContext()` so that any overlay, popup, or dialog
 * can safely read `LocalContext.current` even outside the root `DesktopProviders`.
 */
val LocalContext = staticCompositionLocalOf<Context> { DesktopGraph.appContext() }

val LocalConfiguration = staticCompositionLocalOf { Configuration() }

val LocalResources = staticCompositionLocalOf { android.content.res.Resources() }

/** The Android view backing the composition; the desktop has no view tree, so this is a stand-in
 *  that keeps the accessibility-announcement call sites compiling and harmless. */
val LocalView = staticCompositionLocalOf { android.view.View() }
