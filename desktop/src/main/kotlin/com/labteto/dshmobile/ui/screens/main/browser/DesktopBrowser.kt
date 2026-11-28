package com.labteto.dshmobile.ui.screens.main.browser

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.labteto.dshmobile.R
import com.labteto.dshmobile.data.SessionStore
import com.labteto.dshmobile.ui.screens.main.ComposerKey
import com.labteto.dshmobile.ui.theme.DsTheme
import com.labteto.dshmobile.ui.theme.DsType
import java.awt.Desktop
import java.net.URI

internal class BrowserViewHolder(private val state: BrowserTabState) {
    fun goBack(): Boolean = false
    fun load(url: String) {
        state.url = url
        runCatching {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(URI(url))
            }
        }
    }
}

@Composable
internal fun rememberBrowserViewHolder(state: BrowserTabState): BrowserViewHolder =
    remember(state) { BrowserViewHolder(state) }

@Composable
internal fun BrowserSection(
    store: SessionStore,
    key: ComposerKey,
    state: BrowserTabState,
    holder: BrowserViewHolder,
    modifier: Modifier = Modifier,
) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(
            text = stringResource(R.string.browser_tab),
            style = DsType.title17,
            color = DsTheme.colors.labelSecondary,
        )
    }
}
