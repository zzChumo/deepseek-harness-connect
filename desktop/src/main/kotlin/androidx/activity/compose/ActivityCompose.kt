package androidx.activity.compose

import android.net.Uri
import androidx.activity.BackEventCompat
import androidx.activity.result.ActivityResultContract
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import com.labteto.dshmobile.desktop.DesktopWindowFocus
import com.labteto.dshmobile.ui.input.AppShortcut
import com.labteto.dshmobile.ui.input.LocalShortcutRouter
import kotlinx.coroutines.flow.Flow
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import javax.swing.Timer

/**
 * Back on a desktop is Escape/the window's own navigation; a screen that only wants to intercept a
 * phone BACK press has nothing to intercept here.
 */
@Composable
fun BackHandler(enabled: Boolean = true, onBack: () -> Unit) = Unit

private val dialogInFlight = AtomicBoolean(false)

/**
 * Replaces the Android activity-result launcher with desktop equivalents: permission requests are
 * granted, and document/image pickers use an owned AWT [FileDialog].
 *
 * File dialogs are deferred briefly onto a fresh EDT turn so any triggering sheet (such as
 * `CommandSheet`'s `ModalBottomSheet`) finishes closing its Compose popup before the native modal
 * dialog opens. After the dialog closes, the native peer is always disposed and AWT + Compose
 * focus are restored to the main window (and to the composer field for attachment picks) so typing
 * and send shortcuts (`Enter` / `Ctrl+Enter`) continue working immediately.
 */
@Composable
fun <I, O> rememberLauncherForActivityResult(
    contract: ActivityResultContract<I, O>,
    onResult: (O) -> Unit,
): ActivityResultLauncher<I> {
    val currentOnResult by rememberUpdatedState(onResult)
    val shortcutRouter = LocalShortcutRouter.current
    return remember(contract, shortcutRouter) {
        ActivityResultLauncher<I> { _ ->
            when (contract) {
                is ActivityResultContracts.RequestPermission -> {
                    @Suppress("UNCHECKED_CAST")
                    (currentOnResult as (Boolean) -> Unit)(true)
                }
                is ActivityResultContracts.OpenDocument -> {
                    launchFileDialogAsync(
                        multi = false,
                        save = false,
                        refocusComposer = true,
                        onFocusComposer = { shortcutRouter.post(AppShortcut.FocusComposer) },
                    ) { files ->
                        @Suppress("UNCHECKED_CAST")
                        (currentOnResult as (Uri?) -> Unit)(files.firstOrNull()?.let(Uri::fromFile))
                    }
                }
                is ActivityResultContracts.GetMultipleContents -> {
                    launchFileDialogAsync(
                        multi = true,
                        save = false,
                        refocusComposer = true,
                        onFocusComposer = { shortcutRouter.post(AppShortcut.FocusComposer) },
                    ) { files ->
                        @Suppress("UNCHECKED_CAST")
                        (currentOnResult as (List<Uri>) -> Unit)(files.map(Uri::fromFile))
                    }
                }
                is ActivityResultContracts.CreateDocument -> {
                    launchFileDialogAsync(
                        multi = false,
                        save = true,
                        refocusComposer = false,
                        onFocusComposer = {},
                    ) { files ->
                        @Suppress("UNCHECKED_CAST")
                        (currentOnResult as (Uri?) -> Unit)(files.firstOrNull()?.let(Uri::fromFile))
                    }
                }
                is ActivityResultContracts.StartActivityForResult -> {
                    @Suppress("UNCHECKED_CAST")
                    (currentOnResult as (Any?) -> Unit)(null)
                }
                else -> Unit
            }
        }
    }
}

private fun launchFileDialogAsync(
    multi: Boolean,
    save: Boolean,
    refocusComposer: Boolean,
    onFocusComposer: () -> Unit,
    deliver: (List<File>) -> Unit,
) {
    if (!dialogInFlight.compareAndSet(false, true)) {
        deliver(emptyList())
        return
    }
    // Wait briefly so a closing ModalBottomSheet (e.g. CommandSheet) finishes tearing down its
    // Compose popup before the native modal FileDialog blocks the EDT.
    Timer(60) {
        val owner = DesktopWindowFocus.activeFrame()
        val picked = try {
            showFileDialog(owner = owner, multi = multi, save = save)
        } catch (_: Throwable) {
            emptyList()
        } finally {
            dialogInFlight.set(false)
        }
        deliver(picked)
        DesktopWindowFocus.restoreAfterModalDialog(owner) {
            if (refocusComposer) onFocusComposer()
        }
    }.apply {
        isRepeats = false
        start()
    }
}

private fun showFileDialog(owner: Frame?, multi: Boolean, save: Boolean): List<File> {
    val dialog = FileDialog(owner, if (save) "Save" else "Open", if (save) FileDialog.SAVE else FileDialog.LOAD)
    return try {
        if (!save) {
            runCatching { dialog.isMultipleMode = multi }
        }
        dialog.isVisible = true
        val files = dialog.files?.toList().orEmpty()
        val directory = dialog.directory
        files.mapNotNull { file ->
            if (directory != null && !file.isAbsolute) File(directory, file.name) else file
        }
    } finally {
        runCatching { dialog.dispose() }
    }
}

/**
 * Predictive back is an Android gesture; a desktop window has no back gesture to predict, so this
 * registers nothing. The call site's lambda still compiles against the same signature.
 */
@Composable
fun PredictiveBackHandler(enabled: Boolean = true, onBack: suspend (progress: Flow<BackEventCompat>) -> Unit) = Unit
