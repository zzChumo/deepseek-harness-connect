package com.labteto.dshmobile.ui.screens.main.preview

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.labteto.dshmobile.data.SessionStore
import com.labteto.dshmobile.ui.components.SideScrollWheelHost
import com.labteto.dshmobile.ui.screens.main.ComposerKey
import com.labteto.dshmobile.ui.screens.main.DocumentMarkdown
import com.labteto.dshmobile.ui.screens.main.PreviewTab
import com.labteto.dshmobile.ui.theme.DsSpacing

@Composable
internal fun MarkdownPageView(
    store: SessionStore,
    key: ComposerKey,
    tab: PreviewTab,
    text: String,
    full: Boolean,
    modifier: Modifier = Modifier,
) {
    // DocumentMarkdown -> MarkdownText already wraps its content in a single SelectionContainer
    // (with LocalInSelectionScope = true). Wrapping it in a second outer SelectionContainer causes
    // nested-selection conflicts in Compose Foundation that break mouse drag selection and Ctrl+C.
    SideScrollWheelHost(modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .verticalScroll(if (full) tab.scrollState("Full:md") else tab.scroll)
                .padding(DsSpacing.medium),
        ) {
            DocumentMarkdown(text)
        }
    }
}
