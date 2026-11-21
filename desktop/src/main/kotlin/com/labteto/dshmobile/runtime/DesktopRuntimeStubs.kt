package com.labteto.dshmobile.runtime

import com.labteto.dshmobile.desktop.DesktopRuntime
import com.labteto.dshmobile.ui.screens.connect.BuiltInHarness
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import javax.inject.Inject

/**
 * The desktop's built-in (local) harness, app-scoped so a set-up or a start outlives the Connect
 * screen. The runtime lives under the app data directory (`%APPDATA%\DSH Connect\runtime` on
 * Windows, `~/.dsh-connect/runtime` on Linux), not the install directory: the install directory is
 * read-only on a typical Linux install and not writable by a non-admin Windows user.
 */
class BuiltInHarnessHost @Inject constructor() : BuiltInHarness by DesktopHarnessRuntime(
    File(DesktopRuntime.appDataDir, "runtime"),
) {
    val lastDownload: StateFlow<Any?> = MutableStateFlow(null)

    fun refreshRelease() = Unit

    fun isMetered(): Boolean = false

    fun updateApp(onNothingFound: () -> Unit) {
        onNothingFound()
    }

    fun uninstall(keepUserData: Boolean) {
        val dir = File(DesktopRuntime.appDataDir, "runtime")
        if (keepUserData) {
            // Keep the harness's own state (workspaces, home), drop only the node/harness layers.
            File(dir, "node_modules").deleteRecursively()
            File(dir, "bin").deleteRecursively()
            File(dir, "node").deleteRecursively()
        } else {
            dir.deleteRecursively()
        }
    }
}

class RuntimeUpdates @Inject constructor() {
    fun onAppOpen() = Unit
}

fun nextPort(current: Int): Int = if (current >= 65535) 3080 else current + 1
fun termuxSectionStartsOpen(installed: Boolean): Boolean = false

object sandboxNoticeTarget {
    operator fun invoke(onBuiltIn: Boolean, chosen: Any?, selectable: List<String>): String? = null
}
