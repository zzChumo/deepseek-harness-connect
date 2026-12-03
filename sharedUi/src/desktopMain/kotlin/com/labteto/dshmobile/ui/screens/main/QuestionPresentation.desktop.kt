package com.labteto.dshmobile.ui.screens.main

import androidx.compose.runtime.Composable
import java.util.Locale

@Composable
internal actual fun countdownNumber(seconds: Int): String = String.format(Locale.getDefault(), "%d", seconds)
