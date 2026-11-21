package androidx.activity.compose

import android.net.Uri
import androidx.activity.result.ActivityResultContract
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import kotlinx.coroutines.flow.Flow
import androidx.activity.BackEventCompat
import java.awt.FileDialog
import java.awt.Frame
import java.io.File

/**
 * Back on a desktop is Escape/the window's own navigation; a screen that only wants to intercept a
 * phone BACK press has nothing to intercept here.
 */
@Composable
fun BackHandler(enabled: Boolean = true, onBack: () -> Unit) = Unit

/**
 * Replaces the Android activity-result launcher with the desktop equivalents: permission requests
 * are granted (there is no per-app permission model on Windows), and document pickers are AWT file
 * dialogs. The app's five call sites stay byte-identical.
 */
@Composable
fun <I, O> rememberLauncherForActivityResult(
    contract: ActivityResultContract<I, O>,
    onResult: (O) -> Unit,
): ActivityResultLauncher<I> = remember(contract, onResult) {
    ActivityResultLauncher<I> { input ->
        when (contract) {
            is ActivityResultContracts.RequestPermission -> {
                @Suppress("UNCHECKED_CAST")
                (onResult as (Boolean) -> Unit)(true)
            }
            is ActivityResultContracts.OpenDocument -> {
                val files = showFileDialog(multi = false, save = false)
                @Suppress("UNCHECKED_CAST")
                (onResult as (Uri?) -> Unit)(files.firstOrNull()?.let(Uri::fromFile))
            }
            is ActivityResultContracts.GetMultipleContents -> {
                val files = showFileDialog(multi = true, save = false)
                @Suppress("UNCHECKED_CAST")
                (onResult as (List<Uri>) -> Unit)(files.map(Uri::fromFile))
            }
            is ActivityResultContracts.CreateDocument -> {
                val files = showFileDialog(multi = false, save = true)
                @Suppress("UNCHECKED_CAST")
                (onResult as (Uri?) -> Unit)(files.firstOrNull()?.let(Uri::fromFile))
            }
            is ActivityResultContracts.StartActivityForResult -> {
                @Suppress("UNCHECKED_CAST")
                (onResult as (Any?) -> Unit)(null)
            }
            else -> Unit
        }
    }
}

private fun showFileDialog(multi: Boolean, save: Boolean): List<File> {
    val dialog = FileDialog(null as Frame?, if (save) "Save" else "Open", if (save) FileDialog.SAVE else FileDialog.LOAD)
    if (!save) {
        runCatching { dialog.isMultipleMode = multi }
    }
    dialog.isVisible = true
    val files = dialog.files?.toList().orEmpty()
    val directory = dialog.directory
    return files.mapNotNull { file -> if (directory != null && !file.isAbsolute) File(directory, file.name) else file }
}

/**
 * Predictive back is an Android gesture; a desktop window has no back gesture to predict, so this
 * registers nothing. The call site's lambda still compiles against the same signature.
 */
@Composable
fun PredictiveBackHandler(enabled: Boolean = true, onBack: suspend (progress: Flow<BackEventCompat>) -> Unit) = Unit
