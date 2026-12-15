package com.labteto.dshmobile.desktop

import org.junit.Assert.assertEquals
import org.junit.Test
import java.awt.Dimension

class WindowBoundsTest {

    @Test
    fun minimumWindowSizeAllows720WidthOnWindowsAndNonWindows() {
        assertEquals(Dimension(720, 560), WindowBounds.minimumWindowSize(isWindows = true))
        assertEquals(Dimension(720, 480), WindowBounds.minimumWindowSize(isWindows = false))
    }
}
