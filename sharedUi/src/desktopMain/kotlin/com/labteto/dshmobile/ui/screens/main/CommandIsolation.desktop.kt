package com.labteto.dshmobile.ui.screens.main

/** Isolate LTR command text cleanly using Unicode directional isolates (LRI .. PDI). */
internal actual fun isolatedCommand(text: String): String = "\u2066$text\u2069"
