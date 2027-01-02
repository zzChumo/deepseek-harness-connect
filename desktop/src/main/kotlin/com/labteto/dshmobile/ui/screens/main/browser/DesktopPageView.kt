package com.labteto.dshmobile.ui.screens.main.browser

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.selection.DisableSelection
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.labteto.dshmobile.R
import com.labteto.dshmobile.ui.components.DsButton
import com.labteto.dshmobile.ui.components.DsButtonSize
import com.labteto.dshmobile.ui.components.DsButtonVariant
import com.labteto.dshmobile.ui.components.DsPill
import com.labteto.dshmobile.ui.components.clickable
import com.labteto.dshmobile.ui.theme.DsShapes
import com.labteto.dshmobile.ui.theme.DsSpacing
import com.labteto.dshmobile.ui.theme.DsTheme
import com.labteto.dshmobile.ui.theme.DsType

/**
 * Virtualized page viewer for [LoadedPage] (HTML reader blocks, HTML source, plain text, images,
 * and binary download fallback). Uses [LazyColumn] so large pages or source dumps stay responsive.
 */
@Composable
internal fun DesktopPageView(
    page: LoadedPage,
    onNavigate: (String) -> Unit,
    onOpenExternal: (String) -> Unit,
) {
    val colors = DsTheme.colors
    var showSource by remember(page.url) { mutableStateOf(false) }

    Column(
        Modifier
            .fillMaxSize()
            .clip(DsShapes.code)
            .background(colors.bgLayer1)
            .border(1.dp, colors.borderL1, DsShapes.code),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .background(colors.bgLayer2)
                .padding(horizontal = DsSpacing.medium, vertical = DsSpacing.xsmall),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DsSpacing.small),
        ) {
            val statusColor = if (page.statusCode in 200..399) colors.accent else colors.error
            Text(
                "${page.statusCode} ${page.statusMessage}".trim(),
                style = DsType.mono12,
                color = statusColor,
                maxLines = 1,
            )
            Text(
                page.contentType.substringBefore(';'),
                style = DsType.mono12,
                color = colors.labelTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (page.content is LoadedContent.Html) {
                DsPill(
                    text = if (showSource) "Reader" else "HTML",
                    selected = showSource,
                    onClick = { showSource = !showSource },
                )
            }
            DsButton(
                text = stringResource(R.string.browser_open_external),
                onClick = { onOpenExternal(page.url) },
                variant = DsButtonVariant.Ghost,
                size = DsButtonSize.Small,
            )
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (val content = page.content) {
                is LoadedContent.Picture -> {
                    Box(Modifier.fillMaxSize().padding(DsSpacing.medium), contentAlignment = Alignment.Center) {
                        Image(
                            bitmap = content.bitmap,
                            contentDescription = page.title ?: page.url,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Fit,
                        )
                    }
                }
                is LoadedContent.PlainText -> {
                    ChunkedMonospaceView(content.text, DsType.mono13)
                }
                is LoadedContent.Binary -> {
                    Box(Modifier.fillMaxSize().padding(DsSpacing.large), contentAlignment = Alignment.Center) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(DsSpacing.small),
                        ) {
                            Text(
                                "${content.contentType} (${content.sizeBytes} bytes)",
                                style = DsType.mono13,
                                color = colors.labelSecondary,
                            )
                            DsButton(
                                text = stringResource(R.string.browser_open_external),
                                onClick = { onOpenExternal(page.url) },
                                variant = DsButtonVariant.Primary,
                            )
                        }
                    }
                }
                is LoadedContent.Html -> {
                    if (showSource) {
                        ChunkedMonospaceView(content.rawHtml, DsType.mono12)
                    } else if (content.blocks.isEmpty()) {
                        Column(
                            Modifier.fillMaxSize().padding(DsSpacing.medium),
                            verticalArrangement = Arrangement.spacedBy(DsSpacing.small),
                        ) {
                            Text(
                                page.title ?: page.url,
                                style = DsType.title17,
                                color = colors.labelPrimary,
                            )
                            Text(
                                "This page renders primarily via client-side scripts. Open it in your system browser for full interactive rendering.",
                                style = DsType.std14,
                                color = colors.labelSecondary,
                            )
                            DsButton(
                                text = stringResource(R.string.browser_open_external),
                                onClick = { onOpenExternal(page.url) },
                                variant = DsButtonVariant.Primary,
                            )
                        }
                    } else {
                        SelectionContainer(Modifier.pointerHoverIcon(PointerIcon.Text)) {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(DsSpacing.medium),
                                verticalArrangement = Arrangement.spacedBy(DsSpacing.small),
                            ) {
                                itemsIndexed(content.blocks, key = { index, _ -> index }) { _, block ->
                                    when (block) {
                                        is HtmlBlock.Heading -> Text(
                                            block.text,
                                            style = if (block.level <= 2) DsType.title17 else DsType.rowTitle,
                                            color = colors.labelPrimary,
                                            modifier = Modifier.padding(top = DsSpacing.xsmall),
                                        )
                                        is HtmlBlock.Paragraph -> Text(
                                            block.text,
                                            style = DsType.std14,
                                            color = colors.labelPrimary,
                                        )
                                        is HtmlBlock.Bullet -> Text(
                                            "• ${block.text}",
                                            style = DsType.std14,
                                            color = colors.labelPrimary,
                                            modifier = Modifier.padding(start = DsSpacing.small),
                                        )
                                        is HtmlBlock.Code -> Box(
                                            Modifier
                                                .fillMaxWidth()
                                                .clip(DsShapes.code)
                                                .background(colors.codeBlockBg)
                                                .border(1.dp, colors.borderL1, DsShapes.code)
                                                .padding(DsSpacing.small),
                                        ) {
                                            Text(block.text, style = DsType.mono12, color = colors.labelPrimary)
                                        }
                                        is HtmlBlock.LinkRow -> DisableSelection {
                                            Text(
                                                block.label,
                                                style = DsType.std14.copy(textDecoration = TextDecoration.Underline),
                                                color = colors.accent,
                                                modifier = Modifier.clickable(role = Role.Button) { onNavigate(block.href) },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Splits large plain-text or HTML source payloads into 80-line chunks inside a [LazyColumn]. */
@Composable
private fun ChunkedMonospaceView(text: String, style: TextStyle) {
    val colors = DsTheme.colors
    val chunks = remember(text) {
        if (text.length <= 8_192) {
            listOf(text)
        } else {
            text.lineSequence().chunked(80).map { it.joinToString("\n") }.toList()
        }
    }
    SelectionContainer(Modifier.pointerHoverIcon(PointerIcon.Text)) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(DsSpacing.medium),
        ) {
            itemsIndexed(chunks, key = { index, _ -> index }) { _, chunk ->
                Text(chunk, style = style, color = colors.labelPrimary)
            }
        }
    }
}
