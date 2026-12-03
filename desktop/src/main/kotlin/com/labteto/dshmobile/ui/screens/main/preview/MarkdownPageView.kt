package com.labteto.dshmobile.ui.screens.main.preview

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.labteto.dshmobile.data.SessionStore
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
    SelectionContainer(
        modifier
            .fillMaxSize()
            .verticalScroll(if (full) tab.scrollState("Full:md") else tab.scroll)
            .padding(DsSpacing.medium),
    ) {
        DocumentMarkdown(text)
    }
}
