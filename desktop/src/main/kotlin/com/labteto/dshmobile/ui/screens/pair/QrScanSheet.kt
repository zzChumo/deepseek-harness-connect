package com.labteto.dshmobile.ui.screens.pair

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect

/**
 * Desktop has no built-in camera QR scanner. When triggered from the shared `PairContent` button,
 * immediately hand off to manual code entry so `scanning` never sticks open invisibly.
 */
@Composable
internal fun QrScanSheet(
    onClose: () -> Unit,
    onDecoded: (String) -> Unit,
    onTypeCode: () -> Unit,
) {
    LaunchedEffect(Unit) {
        onTypeCode()
    }
}
