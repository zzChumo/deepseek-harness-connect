package com.labteto.dshmobile.ui.screens.pair

import androidx.compose.runtime.Composable

/**
 * QR pairing is out of scope for the Windows port (agreed): no camera, and the pair screen's
 * manual code entry covers the same flow with the same expiring code. This stub keeps the pair
 * screen's existing call site compiling; the screen variant for desktop hides the scan entry.
 */
@Composable
internal fun QrScanSheet(
    onClose: () -> Unit,
    onDecoded: (String) -> Unit,
    onTypeCode: () -> Unit,
) = Unit
