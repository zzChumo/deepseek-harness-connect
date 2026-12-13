package com.labteto.dshmobile.desktop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.event.InputEvent
import java.awt.event.MouseEvent
import java.awt.event.MouseWheelEvent
import javax.swing.JPanel

class DesktopHorizontalWheelTest {

    private val dummyComponent = JPanel()

    /**
     * `MouseEvent` constructor calls `MouseInfo.getNumberOfButtons()` when `button > 3`, which
     * throws `HeadlessException` in headless CI. Subclassing `MouseEvent` with an overridden
     * `getButton()` exercises the full `translateLinuxHorizontalButton` path headlessly.
     */
    private fun fakeButtonEvent(id: Int, button: Int, x: Int = 40, y: Int = 80): MouseEvent =
        object : MouseEvent(dummyComponent, id, 1234L, 0, x, y, x + 100, y + 100, 1, false, NOBUTTON) {
            override fun getButton(): Int = button
        }

    @Test
    fun linuxButton4And5PressTranslateToShiftWheelEvents() {
        val leftTranslated = DesktopHorizontalWheel.translateLinuxHorizontalButton(
            fakeButtonEvent(MouseEvent.MOUSE_PRESSED, button = 4, x = 40, y = 80),
        ) as MouseWheelEvent
        assertSame(dummyComponent, leftTranslated.component)
        assertEquals(MouseEvent.MOUSE_WHEEL, leftTranslated.id)
        assertTrue((leftTranslated.modifiersEx and InputEvent.SHIFT_DOWN_MASK) != 0)
        assertEquals(-1, leftTranslated.wheelRotation)
        assertEquals(-1.0, leftTranslated.preciseWheelRotation, 1e-6)
        assertEquals(40, leftTranslated.x)
        assertEquals(80, leftTranslated.y)

        val rightTranslated = DesktopHorizontalWheel.translateLinuxHorizontalButton(
            fakeButtonEvent(MouseEvent.MOUSE_PRESSED, button = 5, x = 42, y = 84),
        ) as MouseWheelEvent
        assertTrue((rightTranslated.modifiersEx and InputEvent.SHIFT_DOWN_MASK) != 0)
        assertEquals(1, rightTranslated.wheelRotation)
        assertEquals(1.0, rightTranslated.preciseWheelRotation, 1e-6)
    }

    @Test
    fun linuxButton4And5ReleaseAndClickAreDropped() {
        for (button in listOf(4, 5)) {
            for (id in listOf(MouseEvent.MOUSE_RELEASED, MouseEvent.MOUSE_CLICKED)) {
                val ev = fakeButtonEvent(id, button)
                assertNull("Expected button=$button id=$id to be dropped", DesktopHorizontalWheel.translateLinuxHorizontalButton(ev))
            }
        }
    }

    @Test
    fun linuxOtherButtonsAndExistingWheelEventsPassThroughUnchanged() {
        for (button in listOf(MouseEvent.BUTTON1, MouseEvent.BUTTON2, MouseEvent.BUTTON3, 6, 7)) {
            assertEquals(0, DesktopHorizontalWheel.linuxHorizontalDirection(button))
            val ev = fakeButtonEvent(MouseEvent.MOUSE_PRESSED, button)
            assertSame(ev, DesktopHorizontalWheel.translateLinuxHorizontalButton(ev))
        }
        val wheel = MouseWheelEvent(
            dummyComponent,
            MouseEvent.MOUSE_WHEEL,
            200L,
            InputEvent.SHIFT_DOWN_MASK,
            10,
            10,
            10,
            10,
            0,
            false,
            MouseWheelEvent.WHEEL_UNIT_SCROLL,
            1,
            1,
            1.0,
        )
        assertSame(wheel, DesktopHorizontalWheel.translateLinuxHorizontalButton(wheel))
    }

    @Test
    fun windowsWheelDeltaDecodesSignedHighWordIncludingPrecisionIncrements() {
        val rightNotch = (120L shl 16) or 0x0004L
        val leftNotch = ((-120 and 0xFFFF).toLong() shl 16) or 0x0008L
        val precisionRight = (30L shl 16)
        val precisionLeft = ((-60 and 0xFFFF).toLong() shl 16)

        assertEquals(1.0, DesktopHorizontalWheel.windowsWheelDeltaToRotation(rightNotch), 1e-6)
        assertEquals(-1.0, DesktopHorizontalWheel.windowsWheelDeltaToRotation(leftNotch), 1e-6)
        assertEquals(0.25, DesktopHorizontalWheel.windowsWheelDeltaToRotation(precisionRight), 1e-6)
        assertEquals(-0.5, DesktopHorizontalWheel.windowsWheelDeltaToRotation(precisionLeft), 1e-6)
        assertEquals(0.0, DesktopHorizontalWheel.windowsWheelDeltaToRotation(0L), 1e-6)
    }
}
