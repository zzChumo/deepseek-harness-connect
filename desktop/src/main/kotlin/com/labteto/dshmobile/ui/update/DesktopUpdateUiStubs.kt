package com.labteto.dshmobile.ui.update

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import com.labteto.dshmobile.update.AvailableUpdate
import com.labteto.dshmobile.update.JustUpdated
import com.labteto.dshmobile.update.UpdaterState
import kotlinx.coroutines.flow.StateFlow

class UpdateUiController(
    val state: StateFlow<UpdaterState>,
    val latest: StateFlow<AvailableUpdate?>,
    val download: (AvailableUpdate, Boolean) -> Unit,
    val cancel: () -> Unit,
    val installAnyway: () -> Unit,
    val install: () -> Unit,
    val requestPermission: () -> Unit,
    val acknowledge: () -> Unit,
    val openUrl: (String) -> Unit,
)

val LocalUpdateUi = compositionLocalOf<UpdateUiController?> { null }

@Composable
fun UpdateDialog(
    update: AvailableUpdate,
    state: UpdaterState,
    ui: UpdateUiController,
    installCommand: String? = null,
    onInstallViaTermux: (() -> Unit)? = null,
    hasTermuxPermission: () -> Boolean = { false },
    onCopied: () -> Unit = {},
    onLater: () -> Unit = {},
    onHide: () -> Unit = {},
    onDismiss: () -> Unit = {},
    onDownload: () -> Unit = {},
) = Unit

@Composable
fun UpdatedDialog(
    updated: JustUpdated,
    onOpenUrl: (String) -> Unit = {},
    onDismiss: () -> Unit = {},
) = Unit

@Composable
fun UpdatePanel(
    shown: AvailableUpdate? = null,
    updaterState: UpdaterState? = null,
    updateUi: UpdateUiController? = null,
    onDismiss: () -> Unit = {},
) = Unit
