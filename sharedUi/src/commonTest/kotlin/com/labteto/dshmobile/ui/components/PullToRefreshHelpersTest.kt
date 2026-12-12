package com.labteto.dshmobile.ui.components

import com.labteto.dshmobile.testing.assertEquals
import com.labteto.dshmobile.testing.assertFalse
import com.labteto.dshmobile.testing.assertTrue
import kotlin.test.Test

class PullToRefreshHelpersTest {
    @Test
    fun latchMatchesMaterialThresholdStrictInequality() {
        assertFalse(isPullLatched(0f))
        assertFalse(isPullLatched(0.99f))
        assertFalse(isPullLatched(1f))
        assertTrue(isPullLatched(1.01f))
    }

    @Test
    fun unconsumedWheelUpAtRestPullsDownAndScrollDownOnlyRetractsWhenPulled() {
        val step = 48f
        // Mouse wheel up / trackpad two-finger swipe down (`scrollDeltaY < 0`) pulls down (+dy).
        assertEquals(48f, unconsumedWheelPullDeltaPx(scrollDeltaY = -1f, distanceFraction = 0f, stepPx = step))
        assertEquals(24f, unconsumedWheelPullDeltaPx(scrollDeltaY = -0.5f, distanceFraction = 0.3f, stepPx = step))

        // Scrolling forward (`scrollDeltaY > 0`) at rest does not pull into negative territory.
        assertEquals(0f, unconsumedWheelPullDeltaPx(scrollDeltaY = 1f, distanceFraction = 0f, stepPx = step))

        // Scrolling forward while pulled retracts the indicator (-dy).
        assertEquals(-48f, unconsumedWheelPullDeltaPx(scrollDeltaY = 1f, distanceFraction = 0.4f, stepPx = step))
        assertEquals(0f, unconsumedWheelPullDeltaPx(scrollDeltaY = 0f, distanceFraction = 0.4f, stepPx = step))
    }

    @Test
    fun settleDispatchesOnlyWhenIdleUnpressedNotAnimatingAndNoInFlightSettle() {
        assertTrue(
            shouldDispatchPullSettle(
                pulled = true,
                pressed = false,
                phase = PullRefreshPhase.Idle,
                animating = false,
                settleActive = false,
            ),
        )
        assertFalse(shouldDispatchPullSettle(false, false, PullRefreshPhase.Idle, false, false))
        assertFalse(shouldDispatchPullSettle(true, true, PullRefreshPhase.Idle, false, false))
        assertFalse(shouldDispatchPullSettle(true, false, PullRefreshPhase.Refreshing, false, false))
        assertFalse(shouldDispatchPullSettle(true, false, PullRefreshPhase.Done, false, false))
        assertFalse(shouldDispatchPullSettle(true, false, PullRefreshPhase.Idle, true, false))
        assertFalse(shouldDispatchPullSettle(true, false, PullRefreshPhase.Idle, false, true))
    }
}
