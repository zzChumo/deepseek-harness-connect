package com.labteto.dshmobile.ui.components

import androidx.compose.runtime.Composable
import java.util.Locale

/** Same contract as the Android actual: a locale-aware count with no grouping for small numbers. */
@Composable
actual fun localizedCount(value: Int): String = String.format(Locale.getDefault(), "%d", value)
