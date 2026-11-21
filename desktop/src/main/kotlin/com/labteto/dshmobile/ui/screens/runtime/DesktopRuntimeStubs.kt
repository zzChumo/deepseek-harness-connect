package com.labteto.dshmobile.ui.screens.runtime

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModel
import com.labteto.dshmobile.R
import com.labteto.dshmobile.runtime.BuiltInCard
import com.labteto.dshmobile.runtime.RuntimeAction
import com.labteto.dshmobile.runtime.workspace.ProjectJob
import com.labteto.dshmobile.runtime.workspace.ProjectOperations
import com.labteto.dshmobile.ui.components.DsButton
import com.labteto.dshmobile.ui.components.DsButtonVariant
import com.labteto.dshmobile.ui.theme.DsSpacing
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

enum class ProjectStart { EMPTY, CLONE, FOLDER, ZIP }

class ProjectStarters {
    fun request(start: ProjectStart) = Unit
}

class ProjectsViewModel @Inject constructor(
    val operations: ProjectOperations = ProjectOperations()
) : ViewModel()

@Composable
fun rememberProjectStarters(
    operations: ProjectOperations,
    open: Boolean,
    onStarted: () -> Unit = {},
    onCreated: (String) -> Unit = {},
): ProjectStarters? = null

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

@Composable
fun BuiltInHarnessCard(
    card: Any? = null,
    builtIn: Any? = null,
    port: Int = 0,
    onAction: (RuntimeAction) -> Unit = {},
) = Unit

@Composable
fun RuntimeControlPage(
    card: Any? = null,
    host: Any? = null,
    port: Int = 0,
    autoStart: Boolean = false,
    onAutoStartChange: (Boolean) -> Unit = {},
    onStart: () -> Unit = {},
    onStop: () -> Unit = {},
    onRestart: () -> Unit = {},
    onSetUp: () -> Unit = {},
    onAction: (RuntimeAction) -> Unit = {},
    onClose: () -> Unit = {},
    onUninstall: (Boolean) -> Unit = {},
    scrollToLog: Boolean = false,
    initialTab: Int = 0,
) = Unit

@Composable
fun RuntimeSetupPage(
    host: Any? = null,
    state: Any? = null,
    connectStage: Any? = null,
    onSetUp: () -> Unit = {},
    onConnect: () -> Unit = {},
    onAction: (RuntimeAction) -> Unit = {},
    onClose: () -> Unit = {},
    onDismiss: () -> Unit = {},
) = Unit

@Composable
fun TermuxDisclosure(
    installed: Boolean = false,
    open: Boolean = false,
    onToggle: () -> Unit = {},
    onDismiss: () -> Unit = {},
    content: @Composable () -> Unit = {},
) = Unit

@Composable
fun BuiltInSettingsEntry(
    host: Any? = null,
    port: Int = 0,
    autoStart: Boolean = false,
    onAutoStartChange: (Boolean) -> Unit = {},
    onStart: () -> Unit = {},
    onStop: () -> Unit = {},
    onRestart: () -> Unit = {},
    onSetUp: () -> Unit = {},
    onUninstall: (Boolean) -> Unit = {},
) = Unit

@Composable
fun BuiltInControlsOverlay(
    open: Boolean = false,
    atLog: Boolean = false,
    onClose: () -> Unit = {},
) = Unit

@Composable
fun BuiltInChatNotice(
    content: @Composable () -> Unit = {},
) {
    content()
}

@Composable
fun SandboxRefusalNotice(
    nodes: List<Any?> = emptyList(),
    permissions: Any? = null,
    pending: String? = null,
    onSwitch: (String) -> Unit = {},
) = Unit

object OpenRuntimeControls {
    val requested: StateFlow<Boolean> = MutableStateFlow(false)
    fun done() = Unit
}

object RuntimeSystem {
    fun openStorageSettings(context: Context) = Unit
    fun openAppUpdate(context: Context) = Unit
}

class PageVisibility(val state: androidx.compose.animation.core.MutableTransitionState<Boolean>) {
    var shown by mutableStateOf(false)
        private set
    var hiding by mutableStateOf(false)
        private set

    fun show() {
        shown = true
        state.targetState = true
    }

    fun hide() {
        hiding = true
        state.targetState = false
    }
}

@Composable
fun rememberPageVisibility(onClosed: () -> Unit): PageVisibility {
    val page = remember { PageVisibility(androidx.compose.animation.core.MutableTransitionState(false)) }
    val closed = rememberUpdatedState(onClosed)
    val state = page.state
    LaunchedEffect(page.hiding, page.shown, state.currentState, state.isIdle) {
        if (page.hiding && (!page.shown || !state.currentState && state.isIdle)) closed.value()
    }
    return page
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DialogButtons(
    confirm: String = "",
    enabled: Boolean = true,
    dismiss: String = stringResource(R.string.common_cancel),
    onDismiss: () -> Unit = {},
    onConfirm: () -> Unit = {},
    danger: Boolean = false,
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(DsSpacing.small, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(DsSpacing.small),
    ) {
        DsButton(text = dismiss, onClick = onDismiss, variant = DsButtonVariant.Ghost)
        DsButton(text = confirm, onClick = onConfirm, variant = if (danger) DsButtonVariant.Danger else DsButtonVariant.Info, enabled = enabled)
    }
}

fun openInFiles(context: Context, id: String) = Unit

@Composable
fun ExportDialog(
    operations: ProjectOperations,
    name: String,
    saveCopy: Boolean,
    onDismiss: () -> Unit = {},
    onStarted: () -> Unit = {},
) = Unit
