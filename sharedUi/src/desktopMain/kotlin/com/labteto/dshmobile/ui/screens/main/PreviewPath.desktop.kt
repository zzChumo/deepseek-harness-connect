package com.labteto.dshmobile.ui.screens.main

import android.net.Uri

internal actual fun fileUriPath(uri: String): String? {
    if (!uri.startsWith("file:", ignoreCase = true)) return null
    return Uri.resolveFilePath(uri)
}
