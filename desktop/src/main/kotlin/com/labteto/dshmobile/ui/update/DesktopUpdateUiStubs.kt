package com.labteto.dshmobile.ui.update

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.labteto.dshmobile.BuildConfig
import com.labteto.dshmobile.R
import com.labteto.dshmobile.ui.components.DsButton
import com.labteto.dshmobile.ui.components.DsButtonSize
import com.labteto.dshmobile.ui.components.DsButtonVariant
import com.labteto.dshmobile.ui.components.DsDialog
import com.labteto.dshmobile.ui.components.FeatherIcons
import com.labteto.dshmobile.ui.components.MarkdownText
import com.labteto.dshmobile.ui.components.clickable
import com.labteto.dshmobile.ui.screens.main.browser.openExternalBrowser
import com.labteto.dshmobile.ui.theme.DsAnimations
import com.labteto.dshmobile.ui.theme.DsSpacing
import com.labteto.dshmobile.ui.theme.DsTheme
import com.labteto.dshmobile.ui.theme.DsType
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

val LocalUpdateUi = staticCompositionLocalOf<UpdateUiController?> { null }

private fun openReleasePage(url: String, ui: UpdateUiController?) {
    if (!openExternalBrowser(url)) {
        ui?.openUrl?.invoke(url)
    }
}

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
) {
    val colors = DsTheme.colors
    val dismiss = {
        onLater()
        onDismiss()
    }
    DsDialog(
        title = stringResource(R.string.update_available_title),
        onDismiss = dismiss,
        body = {
            Text(
                stringResource(R.string.update_available_body, update.version, BuildConfig.VERSION_NAME),
                style = DsType.std14,
                color = colors.labelSecondary,
            )
            update.notes?.let { DesktopReleaseNotes(it) }
        },
        actions = {
            DsButton(
                text = stringResource(R.string.update_later),
                onClick = dismiss,
                variant = DsButtonVariant.Ghost,
            )
            DsButton(
                text = stringResource(R.string.update_open),
                onClick = {
                    openReleasePage(update.url, ui)
                    dismiss()
                },
                variant = DsButtonVariant.Info,
            )
        },
    )
}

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
) {
    val update = shown ?: return
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(DsSpacing.small)) {
        DsButton(
            text = stringResource(R.string.update_open),
            onClick = { openReleasePage(update.url, updateUi) },
            variant = DsButtonVariant.Outline,
            size = DsButtonSize.Small,
            allowWrap = true,
            modifier = Modifier.fillMaxWidth(),
        )
        update.notes?.let { DesktopReleaseNotes(it) }
    }
}

@Composable
private fun DesktopReleaseNotes(notes: String) {
    val colors = DsTheme.colors
    var open by rememberSaveable { mutableStateOf(false) }
    val rotation by animateFloatAsState(if (open) 90f else 0f, DsAnimations.chevron, label = "desktopNotesChevron")
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = DsSpacing.touchTarget)
                .clip(CircleShape)
                .clickable(role = Role.Button) { open = !open },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DsSpacing.small),
        ) {
            Icon(
                FeatherIcons.ChevronRight,
                contentDescription = null,
                tint = colors.labelSecondary,
                modifier = Modifier
                    .size(16.dp)
                    .graphicsLayer {
                        rotationZ = if (rtl) -rotation else rotation
                        scaleX = if (rtl) -1f else 1f
                    },
            )
            Text(stringResource(R.string.update_whats_new), style = DsType.std14Strong, color = colors.labelPrimary)
        }
        AnimatedVisibility(visible = open, enter = DsAnimations.dockEnter, exit = DsAnimations.dockExit) {
            MarkdownText(notes, Modifier.padding(top = DsSpacing.tiny, bottom = DsSpacing.small))
        }
    }
}
