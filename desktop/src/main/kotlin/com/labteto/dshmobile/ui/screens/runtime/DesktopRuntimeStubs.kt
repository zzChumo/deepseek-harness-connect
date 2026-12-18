package com.labteto.dshmobile.ui.screens.runtime

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.lifecycle.ViewModel
import com.labteto.dshmobile.runtime.workspace.ProjectJob
import com.labteto.dshmobile.runtime.workspace.ProjectOperations
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import javax.inject.Inject

/**
 * Desktop counterparts ONLY for the three Android-only files excluded from `ui/screens/runtime/`:
 * `RuntimeSystem.kt`, `ProjectsPage.kt`, and `ProjectDialogs.kt`.
 *
 * All core built-in harness UI (`BuiltInHarnessCard`, `BuiltInSettingsEntry`, `RuntimeSetupPage`,
 * `RuntimeControlPage`, `BuiltInOverlay`, `CommandChoice`, `RuntimeWidgets`, `SandboxNotice`) is
 * reused directly from `:app`.
 */
object RuntimeSystem {
    // Desktop has no Android background-kill / notification / battery restriction gates.
    val hasChildProcessLimit: Boolean = false
    val hasChildProcessSwitch: Boolean = false

    fun notificationsEnabled(context: Context): Boolean = true
    fun batteryUnrestricted(context: Context): Boolean = true
    fun childRestrictionsOff(context: Context): Boolean = true

    fun openNotificationSettings(context: Context) = Unit
    fun openBatterySettings(context: Context) = Unit
    fun openDeveloperOptions(context: Context) = Unit
    fun openStorageSettings(context: Context) = Unit
    fun openAppUpdate(context: Context) {
        com.labteto.dshmobile.ui.screens.main.browser.openExternalBrowser(
            com.labteto.dshmobile.update.UpdateFeed.GitHub.releasesPageUrl,
        )
    }

    /** Copy the harness log to the system clipboard on desktop. */
    fun share(context: Context, text: String, title: String) {
        runCatching {
            Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
        }
    }
}

enum class ProjectStart { EMPTY, CLONE, FOLDER, ZIP }

class ProjectStarters {
    fun request(start: ProjectStart) = Unit
}

class ProjectsViewModel @Inject constructor(
    val operations: ProjectOperations = ProjectOperations(),
) : ViewModel()

@Composable
fun rememberProjectStarters(
    operations: ProjectOperations,
    open: Boolean,
    onStarted: () -> Unit = {},
    onCreated: (String) -> Unit = {},
): ProjectStarters = remember { ProjectStarters() }

@Composable
fun ProjectJobDialog(
    operations: ProjectOperations,
    job: ProjectJob,
    onHide: () -> Unit = {},
    onOpened: () -> Unit = {},
) = Unit

@Composable
fun ProjectsPage(
    operations: ProjectOperations,
    onClose: () -> Unit = {},
) = Unit

fun openInFiles(context: Context, id: String = ""): Boolean = runCatching {
    val dir = java.io.File(com.labteto.dshmobile.desktop.DesktopRuntime.appDataDir, "runtime").apply { mkdirs() }
    if (java.awt.Desktop.isDesktopSupported()) {
        java.awt.Desktop.getDesktop().open(dir)
        true
    } else false
}.getOrDefault(false)

internal fun isolated(text: String): String = text

@Composable
fun ExportDialog(
    operations: ProjectOperations,
    name: String,
    saveCopy: Boolean,
    onDismiss: () -> Unit = {},
    onStarted: () -> Unit = {},
) = Unit
