package com.labteto.dshmobile.ui.adaptive

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.awt.Cursor

internal val DesktopDockedListMinWidth: Dp = 275.dp

internal const val RESIZE_CURSOR_DEADZONE_PX: Float = 2f

private val EastResizeIcon = PointerIcon(Cursor.getPredefinedCursor(Cursor.E_RESIZE_CURSOR))
private val WestResizeIcon = PointerIcon(Cursor.getPredefinedCursor(Cursor.W_RESIZE_CURSOR))

private val isLinuxDesktop: Boolean =
    System.getProperty("os.name", "").lowercase().contains("linux")

internal enum class HorizontalCursorDirection {
    East,
    West,
}

/**
 * Hysteresis tracker for horizontal pointer direction with a [deadzonePx] threshold.
 *
 * - Continuing in the active direction advances the anchor so reversing only needs to travel
 *   [deadzonePx] from the turning point.
 * - Jitter smaller than [deadzonePx] in the opposite direction leaves the active cursor unchanged.
 * - Operating on root-space X coordinates makes duplicate Enter/Move dispatches idempotent and
 *   keeps direction accurate while the handle translates during a live drag.
 */
internal class HorizontalCursorDirectionTracker(
    deadzonePx: Float = RESIZE_CURSOR_DEADZONE_PX,
    initialDirection: HorizontalCursorDirection = HorizontalCursorDirection.East,
) {
    private val deadzone: Float = deadzonePx.coerceAtLeast(0f)

    var direction: HorizontalCursorDirection = initialDirection
        private set

    private var anchorX: Float = Float.NaN

    fun reset() {
        anchorX = Float.NaN
    }

    fun update(previousX: Float, currentX: Float): HorizontalCursorDirection {
        if (!currentX.isFinite()) return direction
        if (anchorX.isNaN()) {
            anchorX = if (previousX.isFinite()) previousX else currentX
        }
        val delta = currentX - anchorX
        when (direction) {
            HorizontalCursorDirection.East -> when {
                delta >= 0f -> anchorX = currentX
                delta <= -deadzone -> {
                    direction = HorizontalCursorDirection.West
                    anchorX = currentX
                }
            }
            HorizontalCursorDirection.West -> when {
                delta <= 0f -> anchorX = currentX
                delta >= deadzone -> {
                    direction = HorizontalCursorDirection.East
                    anchorX = currentX
                }
            }
        }
        return direction
    }
}

private class CoordinatesRef {
    var value: LayoutCoordinates? = null
}

internal actual fun Modifier.horizontalResizeCursor(): Modifier =
    if (!isLinuxDesktop) {
        pointerHoverIcon(EastResizeIcon)
    } else {
        directionalHorizontalResizeCursor()
    }

/**
 * Linux-only directional resize cursor: shows `E_RESIZE_CURSOR` (`XC_right_side`) when moving
 * left-to-right and `W_RESIZE_CURSOR` (`XC_left_side`) when moving right-to-left, guarded by a
 * [deadzonePx] hysteresis deadzone so small hover jitter does not flicker the cursor.
 */
internal fun Modifier.directionalHorizontalResizeCursor(
    deadzonePx: Float = RESIZE_CURSOR_DEADZONE_PX,
): Modifier = composed {
    var cursorIcon by remember { mutableStateOf(EastResizeIcon) }
    val tracker = remember(deadzonePx) { HorizontalCursorDirectionTracker(deadzonePx) }
    val coordsRef = remember { CoordinatesRef() }

    this
        .onGloballyPositioned { coordsRef.value = it }
        .pointerInput(tracker) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    when (event.type) {
                        PointerEventType.Exit -> tracker.reset()
                        PointerEventType.Enter, PointerEventType.Move -> {
                            val change = event.changes.firstOrNull { it.type == PointerType.Mouse }
                                ?: continue
                            val coords = coordsRef.value?.takeIf { it.isAttached }
                            val currentX = coords?.localToRoot(change.position)?.x ?: change.position.x
                            val previousX = coords?.localToRoot(change.previousPosition)?.x ?: change.previousPosition.x
                            val nextIcon = when (tracker.update(previousX, currentX)) {
                                HorizontalCursorDirection.East -> EastResizeIcon
                                HorizontalCursorDirection.West -> WestResizeIcon
                            }
                            if (cursorIcon != nextIcon) {
                                cursorIcon = nextIcon
                            }
                        }
                    }
                }
            }
        }
        .pointerHoverIcon(cursorIcon)
}

internal actual fun platformDockedListMinimumWidth(measuredMinimum: Dp): Dp =
    DesktopDockedListMinWidth

internal actual val platformDockedListDragCanCollapse: Boolean = false

internal actual val platformDockedListResizeHandleWidth: Dp = 10.dp

internal actual val platformDockedListBodyDragEnabled: Boolean = false
