package com.labteto.dshmobile.ui.screens.main.preview

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.loadImageBitmap
import androidx.compose.ui.unit.dp
import com.labteto.dshmobile.data.SessionStore
import com.labteto.dshmobile.ui.screens.main.ComposerKey
import com.labteto.dshmobile.ui.screens.main.PreviewTab
import com.labteto.dshmobile.ui.theme.DsTheme
import com.labteto.dshmobile.ui.theme.DsType

/**
 * Desktop counterpart of the workspace file preview pane.
 *
 * Stage 2 draws what needs no new subsystem: images decode through Compose Desktop, text/code is
 * shown as text, and PDF/HTML/terminal land when PDFBox/JCEF are wired (both approved). The
 * signature matches the Android composable so `WorkspacePanels` is reused unchanged.
 */
@Composable
internal fun DocumentPreview(
    store: SessionStore,
    key: ComposerKey,
    tab: PreviewTab,
    modifier: Modifier,
    onClose: () -> Unit,
    onDirectory: () -> Unit,
) {
    val colors = DsTheme.colors
    val type = tab.type
    Column(modifier.fillMaxSize().padding(16.dp)) {
        Text(
            tab.path,
            style = DsType.caption11,
            color = colors.labelTertiary,
            modifier = Modifier.fillMaxWidth(),
        )
        val image = remember(tab.bytes) { tab.bytes?.let { runCatching { loadImageBitmap(it.inputStream()) }.getOrNull() } }
        when {
            image != null -> Image(
                bitmap = image,
                contentDescription = tab.path,
                contentScale = ContentScale.Fit,
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
            tab.text != null -> Text(tab.text.orEmpty(), style = DsType.std14, color = colors.labelSecondary)
            type?.kind == PreviewKind.Pdf -> Text(
                "PDF preview is not wired yet on Windows.",
                style = DsType.std14,
                color = colors.labelSecondary,
            )
            else -> Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text(
                    type?.label ?: "No preview",
                    style = DsType.std14,
                    color = colors.labelTertiary,
                )
            }
        }
    }
}
