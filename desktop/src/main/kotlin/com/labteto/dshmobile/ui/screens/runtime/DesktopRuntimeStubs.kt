package com.labteto.dshmobile.ui.screens.runtime

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModel
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.unit.dp
import com.labteto.dshmobile.R
import com.labteto.dshmobile.runtime.BuiltInCard
import com.labteto.dshmobile.runtime.BuiltInCardPhase
import com.labteto.dshmobile.runtime.BuiltInHarnessState
import com.labteto.dshmobile.runtime.RuntimeAction
import com.labteto.dshmobile.runtime.RuntimeState
import com.labteto.dshmobile.runtime.runtimeActionLabel
import com.labteto.dshmobile.runtime.runtimeIssue
import com.labteto.dshmobile.runtime.runtimeIssueText
import com.labteto.dshmobile.ui.screens.connect.BuiltInHarness
import com.labteto.dshmobile.ui.theme.DsTheme
import com.labteto.dshmobile.ui.theme.DsType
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
internal fun BuiltInHarnessCard(
    card: BuiltInCard,
    builtIn: BuiltInHarnessState,
    port: Int,
    onAction: (RuntimeAction) -> Unit,
) {
    val colors = DsTheme.colors
    Surface(shape = RoundedCornerShape(12.dp), color = colors.bgBase, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(DsSpacing.medium), verticalArrangement = Arrangement.spacedBy(DsSpacing.small)) {
            Text(stringResource(R.string.runtime_card_title), style = DsType.std14Strong, color = colors.labelPrimary)
            Text(
                buildString {
                    append("127.0.0.1:").append(port)
                    builtIn.installed?.let { append(" · v").append(it.harnessVersion) }
                },
                style = DsType.mono12,
                color = colors.labelTertiary,
            )
            when (card.phase) {
                BuiltInCardPhase.Failed -> card.issue?.let {
                    Text(runtimeIssueText(it), style = DsType.std14, color = colors.warnLabel)
                }
                BuiltInCardPhase.Running ->
                    Text(
                        if (card.connected) stringResource(R.string.common_connected)
                        else stringResource(R.string.runtime_card_running, port.toString()),
                        style = DsType.std14,
                        color = colors.success,
                    )
                BuiltInCardPhase.NotSetUp -> Text(stringResource(R.string.runtime_card_intro), style = DsType.std14, color = colors.labelSecondary)
                BuiltInCardPhase.Stopped -> Text(stringResource(R.string.runtime_card_stopped), style = DsType.std14, color = colors.labelTertiary)
                BuiltInCardPhase.Starting -> Text(stringResource(R.string.runtime_card_starting), style = DsType.std14, color = colors.labelTertiary)
                BuiltInCardPhase.Stopping -> Text(stringResource(R.string.runtime_card_stopping), style = DsType.std14, color = colors.labelTertiary)
                BuiltInCardPhase.SettingUp -> Text(stringResource(R.string.runtime_card_setting_up), style = DsType.std14, color = colors.labelSecondary)
                BuiltInCardPhase.Updating -> Text(stringResource(R.string.runtime_card_updating), style = DsType.std14, color = colors.labelSecondary)
            }
            if (card.primary != null || card.secondary != null) {
                Row(horizontalArrangement = Arrangement.spacedBy(DsSpacing.small)) {
                    card.secondary?.let { action ->
                        DsButton(runtimeActionLabel(action, card.issue), onClick = { onAction(action) }, variant = DsButtonVariant.Ghost)
                    }
                    card.primary?.let { action ->
                        DsButton(runtimeActionLabel(action, card.issue), onClick = { onAction(action) }, variant = DsButtonVariant.Primary)
                    }
                }
            }
        }
    }
}

@Composable
fun RuntimeControlPage(
    host: BuiltInHarness? = null,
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
    card: Any? = null,
) {
    val colors = DsTheme.colors
    val harnessState by (host?.state ?: MutableStateFlow(BuiltInHarnessState(RuntimeState.NotInstalled))).collectAsState()
    val running = harnessState.runtime is RuntimeState.Running
    val failure = (harnessState.runtime as? RuntimeState.Failed)?.let {
        runtimeIssue(it.reason, installed = harnessState.installed != null, port = port)
    }
    Surface(shape = RoundedCornerShape(12.dp), color = colors.bgBase, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(DsSpacing.medium), verticalArrangement = Arrangement.spacedBy(DsSpacing.small)) {
            Text(stringResource(R.string.runtime_card_title), style = DsType.std14Strong, color = colors.labelPrimary)
            Text("127.0.0.1:$port", style = DsType.mono12, color = colors.labelTertiary)
            failure?.let { Text(runtimeIssueText(it), style = DsType.std14, color = colors.warnLabel) }
            Row(horizontalArrangement = Arrangement.spacedBy(DsSpacing.small)) {
                if (running) {
                    DsButton(runtimeActionLabel(RuntimeAction.Stop), onClick = onStop, variant = DsButtonVariant.Info)
                } else {
                    DsButton(runtimeActionLabel(RuntimeAction.Start), onClick = onStart, variant = DsButtonVariant.Primary)
                }
                DsButton(runtimeActionLabel(RuntimeAction.Restart), onClick = onRestart, variant = DsButtonVariant.Ghost)
                DsButton(stringResource(R.string.common_cancel), onClick = onClose, variant = DsButtonVariant.Ghost)
            }
        }
    }
}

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
) {
    // The desktop has no layered set-up page: "Set up" installs and starts in one go, so run it once.
    LaunchedEffect(Unit) { onSetUp() }
    val colors = DsTheme.colors
    Surface(shape = RoundedCornerShape(12.dp), color = colors.bgBase, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(DsSpacing.medium), verticalArrangement = Arrangement.spacedBy(DsSpacing.small)) {
            Text(stringResource(R.string.runtime_card_setting_up), style = DsType.std14, color = colors.labelSecondary)
            DsButton(stringResource(R.string.common_cancel), onClick = onClose, variant = DsButtonVariant.Ghost)
        }
    }
}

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
