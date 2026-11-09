package com.labteto.dshmobile.ui.components

import androidx.compose.runtime.Composable
import com.labteto.dshmobile.ui.theme.HapticStrength

/**
 * Desktop counterpart of the app's `AndroidHaptics.kt`: the shared UI asks for a [HapticPlayer]
 * through [AndroidHapticPlatform] (the name AppRoot imports), and a Windows/Linux desktop has no
 * actuator, so the player silences every event. It keeps the port's click log alive: taps are
 * logged the way the old desktop `DsHaptics` shim did, which is what makes a dead-click report
 * diagnosable on a machine with no console.
 */
private object DesktopHapticPlayer : HapticPlayer {
    override fun play(event: HapticEvent, strength: HapticStrength, weight: Float): Boolean {
        if (event == HapticEvent.Tap) {
            val frame = Thread.currentThread().stackTrace.getOrNull(3)
            com.labteto.dshmobile.desktop.DesktopRuntime.logClick(
                frame?.className + "." + frame?.methodName
            )
        }
        return false
    }
}

object AndroidHapticPlatform : HapticPlatform {
    @Composable
    override fun rememberPlayer(): HapticPlayer = DesktopHapticPlayer
}
