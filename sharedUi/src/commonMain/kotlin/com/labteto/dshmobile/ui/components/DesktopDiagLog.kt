package com.labteto.dshmobile.ui.components

import kotlin.concurrent.Volatile

/**
 * Lightweight hook for desktop-only runtime diagnostics without coupling `:sharedUi` to `:desktop`.
 *
 * Wired once at startup in `:desktop`'s `MainKt`; remains null (no-op) on Android, iOS, and tests.
 */
object DesktopDiagLog {
    @Volatile
    var sink: ((String) -> Unit)? = null

    fun log(tag: String, message: String) {
        sink?.invoke("[$tag] $message")
    }
}
