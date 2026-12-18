package com.labteto.dshmobile.ui.screens.main.preview

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.labteto.dshmobile.R
import com.labteto.dshmobile.data.SessionStore
import com.labteto.dshmobile.ui.components.rememberCopier
import com.labteto.dshmobile.ui.components.rememberDsHaptics
import com.labteto.dshmobile.ui.screens.main.ComposerKey
import com.labteto.dshmobile.ui.screens.main.PreviewTab
import com.labteto.dshmobile.ui.theme.DsSpacing
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.FileDialog
import java.awt.Frame
import java.io.File
import javax.swing.JFileChooser
import javax.swing.SwingUtilities

/**
 * Desktop counterpart of the workspace file preview pane, reusing upstream [PreviewLoader],
 * [PreviewHeader], [PreviewBody], and [FullPreview].
 */
@Composable
internal fun DocumentPreview(
    store: SessionStore,
    key: ComposerKey,
    tab: PreviewTab,
    modifier: Modifier,
    onClose: () -> Unit,
    onDirectory: (String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptics = rememberDsHaptics()
    val copy = rememberCopier()
    val directory by rememberUpdatedState(onDirectory)
    val loader = remember(tab, store, key) {
        PreviewLoader(store, key, tab, context, scope) { path -> directory(path) }
    }
    LaunchedEffect(tab) { loader.load() }
    LaunchedEffect(tab.stat) { if (tab.stat == null) loader.load() }

    val saveTitle = stringResource(R.string.preview_save_copy)
    val saved = stringResource(R.string.preview_saved)
    val saveFailed = stringResource(R.string.preview_save_failed)
    val actions = PreviewActions(
        canSave = tab.stat != null,
        saving = tab.saving,
        onSave = {
            val suggested = splitPath(tab.path).second.ifEmpty { "file" }
            scope.launch {
                val target = pickSaveFile(saveTitle, suggested) ?: return@launch
                val ok = loader.saveTo(target)
                if (ok) haptics.confirm() else haptics.reject()
                Toast.makeText(context, if (ok) saved else saveFailed, Toast.LENGTH_SHORT).show()
            }
        },
        onOpenFull = { tab.fullOpen = true },
    )
    val text = tab.text
    val commands = FileCommands(
        onCopy = if (tab.type?.isText == true) {
            { text?.let(copy) }
        } else null,
        onCopyPath = { copy(tab.stat?.absolutePath ?: tab.path) },
        onRefresh = loader::refresh,
        onClose = onClose,
    )

    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(DsSpacing.small)) {
        PreviewHeader(tab, actions, commands)
        PreviewBody(
            store = store,
            key = key,
            tab = tab,
            loader = loader,
            surface = PreviewSurface.Inline,
            actions = actions,
            viewer = null,
            modifier = Modifier.weight(1f).fillMaxWidth(),
            suspended = tab.fullOpen,
        )
    }
    if (tab.fullOpen) {
        FullPreview(
            store = store,
            key = key,
            tab = tab,
            loader = loader,
            actions = actions,
            commands = commands,
            onDismiss = { tab.fullOpen = false },
        )
    }
}

private suspend fun pickSaveFile(title: String, suggestedName: String): File? = withContext(Dispatchers.IO) {
    var chosen: File? = null
    runCatching {
        SwingUtilities.invokeAndWait {
            val owner = com.labteto.dshmobile.desktop.DesktopWindowFocus.activeFrame()
            val os = System.getProperty("os.name").orEmpty().lowercase()
            if ("win" in os || "mac" in os) {
                val dialog = FileDialog(owner, title, FileDialog.SAVE)
                try {
                    dialog.file = suggestedName
                    dialog.isVisible = true
                    val dir = dialog.directory
                    val file = dialog.file
                    if (dir != null && file != null) chosen = File(dir, file)
                } finally {
                    runCatching { dialog.dispose() }
                }
            } else {
                val chooser = JFileChooser().apply {
                    dialogTitle = title
                    selectedFile = File(suggestedName)
                }
                if (chooser.showSaveDialog(owner) == JFileChooser.APPROVE_OPTION) {
                    chosen = chooser.selectedFile
                }
            }
            com.labteto.dshmobile.desktop.DesktopWindowFocus.restoreAfterModalDialog(owner)
        }
    }
    chosen
}
