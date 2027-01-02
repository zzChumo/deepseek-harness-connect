package com.labteto.dshmobile.ui.adaptive

import kotlin.test.Test
import kotlin.test.assertEquals

class HorizontalCursorDirectionTrackerTest {

    @Test
    fun microJitterWithinTwoPxDeadzoneNeverFlickers() {
        val tracker = HorizontalCursorDirectionTracker(deadzonePx = 2f)
        assertEquals(HorizontalCursorDirection.East, tracker.direction)

        // Rest at x=100, then jitter left by < 2px and oscillate.
        assertEquals(HorizontalCursorDirection.East, tracker.update(100f, 100f))
        assertEquals(HorizontalCursorDirection.East, tracker.update(100f, 99f))
        assertEquals(HorizontalCursorDirection.East, tracker.update(99f, 98.1f))
        assertEquals(HorizontalCursorDirection.East, tracker.update(98.1f, 99.5f))
        assertEquals(HorizontalCursorDirection.East, tracker.update(99.5f, 100f))
    }

    @Test
    fun slowOnePxStepsAccumulateAcrossDeadzoneAndSwitchDirection() {
        val tracker = HorizontalCursorDirectionTracker(deadzonePx = 2f)

        assertEquals(HorizontalCursorDirection.East, tracker.update(100f, 100f))
        assertEquals(HorizontalCursorDirection.East, tracker.update(100f, 99f))
        assertEquals(HorizontalCursorDirection.West, tracker.update(99f, 98f))

        // Continuing west advances the anchor to 90 so reversing east only needs 2px from 90.
        assertEquals(HorizontalCursorDirection.West, tracker.update(98f, 94f))
        assertEquals(HorizontalCursorDirection.West, tracker.update(94f, 90f))
        assertEquals(HorizontalCursorDirection.West, tracker.update(90f, 91f))
        assertEquals(HorizontalCursorDirection.West, tracker.update(91f, 91.9f))
        assertEquals(HorizontalCursorDirection.East, tracker.update(91.9f, 92f))
    }

    @Test
    fun duplicateEnterAndMoveDispatchIsIdempotent() {
        val tracker = HorizontalCursorDirectionTracker(deadzonePx = 2f)

        // A 1px leftward move dispatched twice (Enter + Move with identical coordinates) must stay East.
        assertEquals(HorizontalCursorDirection.East, tracker.update(325f, 324f))
        assertEquals(HorizontalCursorDirection.East, tracker.update(325f, 324f))

        // One more 1px leftward move crosses the 2px deadzone from anchor 325 -> 323.
        assertEquals(HorizontalCursorDirection.West, tracker.update(324f, 323f))
    }

    @Test
    fun entryFromRightFlipsImmediatelyAndResetClearsAnchor() {
        val tracker = HorizontalCursorDirectionTracker(deadzonePx = 2f)

        // Fast approach from the right (340 -> 324) flips to West on the very first event.
        assertEquals(HorizontalCursorDirection.West, tracker.update(340f, 324f))
        tracker.reset()

        // Next entry from the left (300 -> 316) flips back to East immediately.
        assertEquals(HorizontalCursorDirection.East, tracker.update(300f, 316f))
    }

    @Test
    fun nonFiniteCoordinatesAreIgnoredSafely() {
        val tracker = HorizontalCursorDirectionTracker(deadzonePx = 2f)
        assertEquals(HorizontalCursorDirection.East, tracker.update(Float.NaN, Float.NaN))
        assertEquals(HorizontalCursorDirection.East, tracker.update(Float.NaN, 100f))
        assertEquals(HorizontalCursorDirection.West, tracker.update(100f, 97f))
    }
}
