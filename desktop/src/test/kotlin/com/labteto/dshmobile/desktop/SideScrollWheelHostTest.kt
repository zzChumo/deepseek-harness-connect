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
                            Spacer(Modifier.height(100.dp))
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

                // 1) Horizontal wheel (Shift+wheel or trackpad swipe, deltaX > 0) scrolls SideScroll right,
                //    leaving outer vertical list untouched. SideScroll sits at y = 40 + 100 = 140..158.
                scroll(dx = 1f, dy = 0f, y = 148f)
                val afterShift = hState.value
                assertTrue("Horizontal wheel should scroll horizontally (got $afterShift)", afterShift > 0)
                assertEquals("Horizontal wheel should not scroll outer vertical list", 0, vState.value)

                // 2) Horizontal wheel left (deltaX < 0) returns SideScroll to 0.
                repeat(4) { scroll(dx = -1f, dy = 0f, y = 148f) }
                assertEquals("Horizontal wheel left should return horizontal scroll to 0", 0, hState.value)

                // 3) Plain vertical wheel (deltaX == 0, deltaY > 0) RIGHT OVER SideScroll must NOT
                //    hijack sideways scrolling — it passes straight through to scroll the vertical list.
                repeat(2) { scroll(dx = 0f, dy = 1f, y = 148f) }
                val scrolledV = vState.value
                assertTrue("Plain vertical wheel over SideScroll should scroll outer vertical list (got $scrolledV)", scrolledV > 0)
                assertEquals("Plain vertical wheel must not scroll SideScroll horizontally", 0, hState.value)

                // 4) After outer vertical scroll shifted SideScroll up by scrolledV, horizontal wheel at
                //    the new y position still hits and scrolls it.
                val shiftedY = 148f - scrolledV
                scroll(dx = 1f, dy = 0f, y = shiftedY)
                assertTrue("Horizontal wheel after vertical scroll should still move SideScroll", hState.value > 0)
            } finally {
                scene.close()
            }
        }
    }
}
