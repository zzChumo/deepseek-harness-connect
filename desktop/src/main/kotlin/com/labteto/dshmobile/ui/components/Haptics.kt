package com.labteto.dshmobile.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember

/**
 * The app's haptic vocabulary, kept and silenced.
 *
 * Windows desktops have no haptic actuator, and the port's agreed scope drops vibration. Every call
 * the phone UI makes still exists with the same name and signature, so the screens compile without
 * a single edit and a future controller/Steam Deck build only has to replace this file.
 */
class DsHaptics {
    fun tap() {
        // Every app click handler goes through here: one log line per click, so a machine with no
        // console can still report exactly where (and whether) taps arrive.
        val frame = Thread.currentThread().stackTrace.getOrNull(3)
        com.labteto.dshmobile.desktop.DesktopRuntime.logClick(frame?.className + "." + frame?.methodName)
    }
    fun toggle(on: Boolean) = Unit
    fun selection() = Unit
    fun confirm() = Unit
    fun reject() = Unit
    fun attention() = Unit
    fun longPress() = Unit
    fun tick() = Unit
    fun dragStart() = Unit
    fun dragCross(weight: Float = 1f) = Unit
    fun dragDrop() = Unit
    fun ticker(): HapticTicker = HapticTicker()
}

/** The per-gesture tick stream; a no-op on the desktop. */
class HapticTicker {
    fun reset() = Unit
    fun cross(weight: Float = 1f) = Unit
    fun settle() = Unit
}

/** Counts the detents a moving value passes, one every [step]; no feedback on the desktop. */
class DetentCounter(private val step: Float) {
    private var lastIndex = Int.MIN_VALUE

    fun crossed(value: Float): Int {
        val index = kotlin.math.floor(value / step).toInt()
        val passed = if (lastIndex == Int.MIN_VALUE) 0 else kotlin.math.abs(index - lastIndex)
        lastIndex = index
        return passed
    }

    fun reset() {
        lastIndex = Int.MIN_VALUE
    }
}

@Composable
fun rememberDsHaptics(): DsHaptics = remember { DsHaptics() }

/** A tick stream for one gesture; kept for API parity, silent on the desktop. */
@Composable
fun rememberHapticTicker(): HapticTicker {
    val haptics = rememberDsHaptics()
    return remember(haptics) { haptics.ticker() }
}
