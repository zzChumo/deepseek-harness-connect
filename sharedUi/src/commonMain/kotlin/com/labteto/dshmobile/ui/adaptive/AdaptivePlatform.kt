package com.labteto.dshmobile.ui.adaptive

import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp

/** Hover cursor for the docked sidebar width drag-resize handle (`ew-resize` on desktop). */
internal expect fun Modifier.horizontalResizeCursor(): Modifier

/** Minimum docked sidebar width for this platform given the text-measured [measuredMinimum]. */
internal expect fun platformDockedListMinimumWidth(measuredMinimum: Dp): Dp

/**
 * Whether dragging an open docked sidebar narrower than its minimum can collapse it shut.
 * Touch platforms allow swipe-to-hide; desktop clamps live drag and release to the minimum width.
 */
internal expect val platformDockedListDragCanCollapse: Boolean
