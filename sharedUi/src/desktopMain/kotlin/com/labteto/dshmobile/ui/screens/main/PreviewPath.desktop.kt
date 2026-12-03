package com.labteto.dshmobile.ui.screens.main

import java.io.File
import java.net.URI

internal actual fun fileUriPath(uri: String): String? = runCatching {
    val parsed = URI(uri)
    if (!parsed.scheme.equals("file", ignoreCase = true)) return@runCatching null
    File(parsed).path
}.getOrNull()
