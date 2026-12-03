package com.labteto.dshmobile.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import java.util.Locale

/** Same contract as the Android actual: a locale-aware count with no grouping for small numbers. */
@Composable
actual fun localizedCount(value: Int): String = String.format(Locale.getDefault(), "%d", value)

/** [value] with exactly [decimals] digits after the separator, in the JVM's default locale. */
@Composable
actual fun localizedDecimal(value: Double, decimals: Int): String =
    String.format(Locale.getDefault(), "%.${decimals.coerceIn(0, 6)}f", value)

@Composable
actual fun rememberCountFormat(): (Int) -> String {
    val locale = Locale.getDefault()
    return remember(locale) { { value -> String.format(locale, "%d", value) } }
}
