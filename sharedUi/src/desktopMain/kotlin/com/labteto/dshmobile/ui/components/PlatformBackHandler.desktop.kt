package com.labteto.dshmobile.ui.components

import androidx.compose.runtime.Composable

/**
 * No system back gesture exists on the desktop window; sheets close through their own buttons and
 * scrims, so this stays inert (the same behaviour the port's BackHandler shim always had).
 */
@Composable
actual fun PlatformBackHandler(enabled: Boolean, onBack: () -> Unit) = Unit
