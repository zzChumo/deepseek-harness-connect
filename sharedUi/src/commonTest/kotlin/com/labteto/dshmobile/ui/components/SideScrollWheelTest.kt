package com.labteto.dshmobile.ui.components

import androidx.compose.foundation.ScrollState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

class SideScrollWheelTest {

    @Test
    fun shiftWheelUsesDeltaXWhenMovable() {
        val step = 48f
        assertEquals(48f, horizontalWheelDeltaPx(deltaX = 1f, deltaY = 0f, canScrollBackward = false, canScrollForward = true, stepPx = step))
        assertEquals(-48f, horizontalWheelDeltaPx(deltaX = -1f, deltaY = 0f, canScrollBackward = true, canScrollForward = false, stepPx = step))
        assertEquals(0f, horizontalWheelDeltaPx(deltaX = 1f, deltaY = 0f, canScrollBackward = true, canScrollForward = false, stepPx = step))
        assertEquals(0f, horizontalWheelDeltaPx(deltaX = -1f, deltaY = 0f, canScrollBackward = false, canScrollForward = true, stepPx = step))
    }

    @Test
    fun plainWheelFallsBackToDeltaYAndReleasesAtEdges() {
        val step = 48f
        assertEquals(48f, horizontalWheelDeltaPx(deltaX = 0f, deltaY = 1f, canScrollBackward = false, canScrollForward = true, stepPx = step))
        assertEquals(-48f, horizontalWheelDeltaPx(deltaX = 0f, deltaY = -1f, canScrollBackward = true, canScrollForward = true, stepPx = step))
        // At the left edge, scrolling up passes through to the vertical transcript.
        assertEquals(0f, horizontalWheelDeltaPx(deltaX = 0f, deltaY = -1f, canScrollBackward = false, canScrollForward = true, stepPx = step))
        // At the right edge, scrolling down passes through to the vertical transcript.
        assertEquals(0f, horizontalWheelDeltaPx(deltaX = 0f, deltaY = 1f, canScrollBackward = true, canScrollForward = false, stepPx = step))
        // Non-overflowing block never consumes.
        assertEquals(0f, horizontalWheelDeltaPx(deltaX = 0f, deltaY = 1f, canScrollBackward = false, canScrollForward = false, stepPx = step))
    }

    @Test
    fun registryIgnoresEmptyOrDetachedEntriesAndPrefersInnermost() {
        val registry = SideScrollRegistry()
        val nonOverflow = ScrollState(0) // maxValue defaults to Int.MAX_VALUE until laid out; use bounds check
        val outerToken = Any()
        val innerToken = Any()
        val outer = ScrollState(0)
        val inner = ScrollState(0)

        registry.update(outerToken, outer, Rect(0f, 0f, 200f, 100f))
        registry.update(innerToken, inner, Rect(20f, 20f, 120f, 80f))

        assertSame(inner, registry.find(Offset(50f, 50f)))
        assertSame(outer, registry.find(Offset(150f, 50f)))
        assertNull(registry.find(Offset(250f, 50f)))

        registry.unregister(innerToken)
        assertSame(outer, registry.find(Offset(50f, 50f)))

        registry.update(outerToken, nonOverflow, Rect.Zero)
        assertNull(registry.find(Offset(0f, 0f)))
    }
}
