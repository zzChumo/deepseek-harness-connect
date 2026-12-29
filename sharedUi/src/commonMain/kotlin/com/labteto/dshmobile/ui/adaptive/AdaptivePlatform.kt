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

/** Hit-zone width of the docked sidebar edge resize handle. */
internal expect val platformDockedListResizeHandleWidth: Dp

/**
 * Whether dragging across the docked session list or chat pane body resizes the sidebar.
 * Touch platforms allow body drags; desktop restricts resizing to the divider handle.
 */
internal expect val platformDockedListBodyDragEnabled: Boolean
