package com.labteto.dshmobile.desktop

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.labteto.dshmobile.ui.components.SideScroll
import com.labteto.dshmobile.ui.components.SideScrollWheelHost
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.swing.SwingUtilities

class SideScrollWheelHostTest {

    private val longLine = "x".repeat(400)
    private val tallFiller = "line\n".repeat(120)

    @Test
    fun shiftWheelAndPlainWheelScrollNestedSideScrollAndPassThroughAtEdges() {
        System.setProperty("skiko.renderApi", "SOFTWARE")
        System.setProperty("java.awt.headless", "true")

        SwingUtilities.invokeAndWait {
            val hState = ScrollState(0)
            val vState = ScrollState(0)
            val scene = ImageComposeScene(width = 500, height = 300, density = Density(1f)) {
                // Place the host at a non-zero offset (40dp from top) to verify localToRoot mapping.
                Column(Modifier.height(300.dp).fillMaxWidth()) {
                    Spacer(Modifier.height(40.dp))
                    SideScrollWheelHost(Modifier.height(260.dp).fillMaxWidth()) {
                        Column(Modifier.height(260.dp).fillMaxWidth().verticalScroll(vState)) {
                            Spacer(Modifier.height(20.dp))
                            SideScroll(
                                fadeColor = Color.Black,
                                modifier = Modifier.fillMaxWidth(),
                                state = hState,
                            ) {
                                Text(longLine, softWrap = false, style = TextStyle(Color.White))
                            }
                            Text(tallFiller, softWrap = false, style = TextStyle(Color.White))
                        }
                    }
                }
            }

            var frame = 1L
            fun pump(n: Int = 3) = repeat(n) { scene.render(frame++ * 16_000_000L) }
            fun scroll(dx: Float = 0f, dy: Float = 0f, x: Float = 120f, y: Float = 68f) {
                scene.sendPointerEvent(
                    eventType = PointerEventType.Scroll,
                    position = Offset(x, y),
                    scrollDelta = Offset(dx, dy),
                    timeMillis = frame * 16L,
                )
                pump(2)
            }

            try {
                scene.render(0L)
                pump()
                assertTrue("SideScroll must overflow horizontally", hState.maxValue > 0)

                // 1) Shift+wheel (deltaX > 0) scrolls SideScroll right, leaving outer vertical untouched.
                scroll(dx = 1f, dy = 0f, y = 68f)
                val afterShift = hState.value
                assertTrue("Shift+wheel should scroll horizontally (got $afterShift)", afterShift > 0)
                assertEquals("Shift+wheel should not scroll outer vertical list", 0, vState.value)

                // 2) Plain wheel down (deltaY > 0) continues scrolling SideScroll right.
                scroll(dx = 0f, dy = 1f, y = 68f)
                val afterPlainDown = hState.value
                assertTrue("Plain wheel down should advance horizontal scroll ($afterPlainDown > $afterShift)", afterPlainDown > afterShift)
                assertEquals("Plain wheel inside horizontal block should not scroll outer list", 0, vState.value)

                // 3) Plain wheel up (deltaY < 0) returns SideScroll to 0.
                repeat(4) { scroll(dx = 0f, dy = -1f, y = 68f) }
                assertEquals("Plain wheel up should return horizontal scroll to 0", 0, hState.value)

                // 4) Plain wheel outside SideScroll (over filler text) scrolls the outer vertical list.
                repeat(2) { scroll(dx = 0f, dy = 1f, y = 180f) }
                val scrolledV = vState.value
                assertTrue("Wheel over filler text should scroll outer vertical list (got $scrolledV)", scrolledV > 0)
                assertEquals("Wheel outside SideScroll should not move it", 0, hState.value)

                // 5) After outer vertical scroll moved SideScroll up by `scrolledV`, at left edge (h == 0)
                //    plain wheel up passes through to scroll the outer list back up.
                val shiftedY = (68f - scrolledV).coerceAtLeast(45f)
                scroll(dx = 0f, dy = -1f, y = shiftedY)
                assertTrue("At left edge, wheel up should pass through to outer vertical list", vState.value < scrolledV)
            } finally {
                scene.close()
            }
        }
    }
}
