package com.labteto.dshmobile.ui.screens.main.browser

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.labteto.dshmobile.R
import com.labteto.dshmobile.core.browser.AddressInput
import com.labteto.dshmobile.core.browser.parseBrowserAddress
import com.labteto.dshmobile.data.SessionStore
import com.labteto.dshmobile.desktop.DesktopRuntime
import com.labteto.dshmobile.ui.components.DsButton
import com.labteto.dshmobile.ui.components.DsButtonVariant
import com.labteto.dshmobile.ui.screens.main.ComposerKey
import com.labteto.dshmobile.ui.theme.DsSpacing
import com.labteto.dshmobile.ui.theme.DsTheme
import com.labteto.dshmobile.ui.theme.DsType
import java.awt.Desktop
import java.net.IDN
import java.net.URI

internal class BrowserViewHolder(private val state: BrowserTabState) {
    fun goBack(): Boolean = false

    fun load(rawUrl: String) {
        when (val parsed = parseBrowserAddress(rawUrl, toAscii = { runCatching { IDN.toASCII(it) }.getOrNull() })) {
            is AddressInput.Refused -> {
                state.problem = BrowserProblem.Refused(parsed.reason, parsed.scheme, rawUrl)
                DesktopRuntime.logEvent("desktop browser refused url ($rawUrl): ${parsed.reason}")
            }
            is AddressInput.Web -> {
                val safeUrl = parsed.address.url
                state.problem = null
                state.url = safeUrl
                state.lastUrl = safeUrl
                openExternalUrl(safeUrl)
            }
        }
    }

    private fun openExternalUrl(url: String) {
        Thread({
            val openedViaAwt = runCatching {
                if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                    Desktop.getDesktop().browse(URI(url))
                    true
                } else {
                    false
                }
            }.getOrDefault(false)
            if (!openedViaAwt) {
                val os = System.getProperty("os.name", "").lowercase()
                runCatching {
                    when {
                        os.contains("linux") -> ProcessBuilder("xdg-open", url).start()
                        os.contains("mac") -> ProcessBuilder("open", url).start()
                        os.contains("win") -> ProcessBuilder("rundll32", "url.dll,FileProtocolHandler", url).start()
                    }
                }.onFailure {
                    DesktopRuntime.logEvent("desktop browser open failed ($url): ${it.message}")
                }
            }
        }, "dsh-open-browser").apply { isDaemon = true }.start()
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
    val pending = state.pending
    LaunchedEffect(pending) {
        if (!pending.isNullOrBlank()) {
            state.pending = null
            holder.load(pending)
        }
    }

    val activeUrl = state.url ?: state.lastUrl
    val clipboard = LocalClipboardManager.current
    Box(modifier.fillMaxSize().padding(DsSpacing.large), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier.widthIn(max = 520.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(DsSpacing.medium),
        ) {
            Text(
                text = stringResource(R.string.browser_tab),
                style = DsType.title17,
                color = DsTheme.colors.labelPrimary,
            )
            val problem = state.problem
            if (problem is BrowserProblem.Refused) {
                Text(
                    text = problem.typed.orEmpty(),
                    style = DsType.mono12,
                    color = DsTheme.colors.error,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            } else if (!activeUrl.isNullOrBlank()) {
                Text(
                    text = activeUrl,
                    style = DsType.mono12,
                    color = DsTheme.colors.labelSecondary,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(DsSpacing.small)) {
                    DsButton(
                        text = stringResource(R.string.browser_open_external),
                        variant = DsButtonVariant.Primary,
                        onClick = { holder.load(activeUrl) },
                    )
                    DsButton(
                        text = stringResource(R.string.browser_copy_link),
                        variant = DsButtonVariant.Outline,
                        onClick = { clipboard.setText(AnnotatedString(activeUrl)) },
                    )
                }
            }
        }
    }
}
