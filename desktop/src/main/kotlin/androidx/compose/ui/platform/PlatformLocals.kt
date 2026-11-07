package androidx.compose.ui.platform

import android.content.Context
import android.content.res.Configuration
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * The two Android-only composition locals the app reads. The desktop root provides real values
 * (window size in dp, the app language) once; screens then use the same code as on a phone.
 */
val LocalContext = staticCompositionLocalOf<Context> { error("LocalContext was not provided") }

val LocalConfiguration = staticCompositionLocalOf { Configuration() }

/** The Android view backing the composition; the desktop has no view tree, so this is a stand-in
 *  that keeps the accessibility-announcement call sites compiling and harmless. */
val LocalView = staticCompositionLocalOf { android.view.View() }
