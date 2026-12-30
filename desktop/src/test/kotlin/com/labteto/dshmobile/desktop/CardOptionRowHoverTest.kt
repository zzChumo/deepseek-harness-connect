package com.labteto.dshmobile.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.labteto.dshmobile.ui.components.DsCard
import com.labteto.dshmobile.ui.components.ToggleRow
import com.labteto.dshmobile.ui.components.cardOptionRow
import com.labteto.dshmobile.ui.components.clickable
import com.labteto.dshmobile.ui.input.rememberAppIndication
import com.labteto.dshmobile.ui.theme.DshTheme
import com.labteto.dshmobile.ui.theme.ThemeCustomization
import com.labteto.dshmobile.ui.theme.ThemePreference
import org.jetbrains.skia.Bitmap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.swing.SwingUtilities

@OptIn(ExperimentalComposeUiApi::class)
class CardOptionRowHoverTest {

    @Test
    fun optionRowHoverAndClickCoverCardHorizontalMarginsWhileKeepingContentAligned() {
        SwingUtilities.invokeAndWait {
            var checked by mutableStateOf(false)
            var clicked by mutableStateOf(false)
            var cardLeft = -1f
            var cardRight = -1f
            var labelLeft = -1f
            var clickableRowCenterY = -1f

            val scene = ImageComposeScene(width = 360, height = 240, density = Density(1f)) {
                DshTheme(
                    customization = ThemeCustomization(preference = ThemePreference.DARK),
                    indication = { _, accent -> rememberAppIndication(accent) },
                ) {
                    Box(Modifier.width(320.dp)) {
                        DsCard(
                            modifier = Modifier.onGloballyPositioned {
                                val b = it.boundsInRoot()
                                cardLeft = b.left
                                cardRight = b.right
                            },
                        ) {
                            ToggleRow(
                                label = "Notify",
                                checked = checked,
                                onChange = { checked = !checked },
                            )
                            Row(
                                modifier = Modifier
                                    .cardOptionRow {
                                        heightIn(min = 48.dp).clickable { clicked = true }
                                    }
                                    .onGloballyPositioned {
                                        val b = it.boundsInRoot()
                                        clickableRowCenterY = (b.top + b.bottom) / 2f
                                    },
                            ) {
                                Text(
                                    "Built-in Harness",
                                    modifier = Modifier.onGloballyPositioned {
                                        labelLeft = it.boundsInRoot().left
                                    },
                                )
                            }
                        }
                    }
                }
            }
            try {
                val baseBitmap = Bitmap.makeFromImage(scene.render(0L))
                assertEquals(0f, cardLeft, 0.5f)
                assertEquals(320f, cardRight, 0.5f)
                // Inner label stays aligned to the card's 16dp horizontal padding.
                assertEquals(16f, labelLeft, 1.5f)
                assertTrue("Expected positive clickableRowCenterY", clickableRowCenterY > 0f)

                val y = clickableRowCenterY
                // Hover inside the left outer margin (x = 4px, inside the card's 16dp padding).
                scene.sendPointerEvent(
                    eventType = PointerEventType.Move,
                    position = Offset(4f, y),
                    type = PointerType.Mouse,
                )
                // Advance frames so DsIndication's hover fade animation settles.
                scene.render(16_000_000L)
                val hoveredBitmap = Bitmap.makeFromImage(scene.render(400_000_000L))

                // Verify the hover fill covers BOTH the left (x=4) and right (x=315) outer margins.
                val baseLeft = baseBitmap.getColor(4, y.toInt())
                val hoverLeft = hoveredBitmap.getColor(4, y.toInt())
                val baseRight = baseBitmap.getColor(315, y.toInt())
                val hoverRight = hoveredBitmap.getColor(315, y.toInt())
                assertNotEquals("Left outer margin should change color on hover", baseLeft, hoverLeft)
                assertNotEquals("Right outer margin should change color on hover", baseRight, hoverRight)

                // Clicking inside the left outer margin activates the option row.
                scene.sendPointerEvent(
                    eventType = PointerEventType.Press,
                    position = Offset(4f, y),
                    type = PointerType.Mouse,
                    button = PointerButton.Primary,
                )
                scene.sendPointerEvent(
                    eventType = PointerEventType.Release,
                    position = Offset(4f, y),
                    type = PointerType.Mouse,
                    button = PointerButton.Primary,
                )
                scene.render(32_000_000L)
                assertTrue("Click in left card margin should activate option row", clicked)

                // Clicking inside the right outer margin of ToggleRow flips the switch.
                val toggleY = 44f
                scene.sendPointerEvent(
                    eventType = PointerEventType.Press,
                    position = Offset(315f, toggleY),
                    type = PointerType.Mouse,
                    button = PointerButton.Primary,
                )
                scene.sendPointerEvent(
                    eventType = PointerEventType.Release,
                    position = Offset(315f, toggleY),
                    type = PointerType.Mouse,
                    button = PointerButton.Primary,
                )
                scene.render(48_000_000L)
                assertTrue("Click in right card margin should toggle ToggleRow", checked)
            } finally {
                scene.close()
            }
        }
    }
}
