package com.labteto.dshmobile.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.FlowRowScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import com.labteto.dshmobile.ui.theme.DsSpacing

/**
 * A wrapping horizontal row whose items always share a common vertical centerline on each line.
 *
 * Compose's [FlowRow] defaults to `itemVerticalAlignment = Alignment.Top`, which misaligns mixed
 * inline labels, text actions, chips, and toggles whenever their minimum heights differ. Use this
 * wrapper for any inline bar of captions, links, pills, or compact controls so vertical alignment
 * is enforced by the container itself instead of fragile per-child offsets.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun InlineFlowRow(
    modifier: Modifier = Modifier,
    horizontalSpacing: Dp = DsSpacing.small,
    verticalSpacing: Dp = DsSpacing.tiny,
    content: @Composable FlowRowScope.() -> Unit,
) {
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(horizontalSpacing),
        verticalArrangement = Arrangement.spacedBy(verticalSpacing),
        itemVerticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}
