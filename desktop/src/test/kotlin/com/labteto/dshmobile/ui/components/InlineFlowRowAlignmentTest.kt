package com.labteto.dshmobile.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.labteto.dshmobile.ui.screens.main.ToolResultOutput
import com.labteto.dshmobile.ui.theme.DsSizes
import com.labteto.dshmobile.ui.theme.DsSpacing
import com.labteto.dshmobile.ui.theme.DsType
import com.labteto.dshmobile.ui.theme.DshTheme
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.swing.SwingUtilities
import kotlin.math.abs

class InlineFlowRowAlignmentTest {

    @Test
    fun inlineActionTypographyMatchesThreeItemAverage() {
        // Average of caption11 (11sp / 17sp) and two small13Strong items (13sp / 20sp):
        // (11 + 13 + 13) / 3 = 12.33sp -> 12sp, (17 + 20 + 20) / 3 = 19sp.
        assertEquals(12.sp, DsType.xsmall12.fontSize)
        assertEquals(19.sp, DsType.xsmall12.lineHeight)
        assertEquals(12.sp, DsType.xsmall12Strong.fontSize)
        assertEquals(19.sp, DsType.xsmall12Strong.lineHeight)
        assertEquals(32.dp, DsSizes.inlineAction)
    }

    @Test
    fun inlineFlowRowVerticallyCentersLabelActionAndWrapToggle() {
        System.setProperty("skiko.renderApi", "SOFTWARE")
        System.setProperty("java.awt.headless", "true")

        var labelBounds: Rect? = null
        var copyBounds: Rect? = null
        var wrapBounds: Rect? = null
        var rowBounds: Rect? = null

        SwingUtilities.invokeAndWait {
            val scene = ImageComposeScene(width = 480, height = 160, density = Density(1f)) {
                DshTheme {
                    val wrap = rememberCodeWrap("test-block")
                    InlineFlowRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .onGloballyPositioned { rowBounds = it.boundsInRoot() },
                    ) {
                        Text(
                            "Output",
                            style = DsType.xsmall12,
                            modifier = Modifier
                                .padding(end = DsSpacing.tiny)
                                .onGloballyPositioned { labelBounds = it.boundsInRoot() },
                        )
                        Box(
                            modifier = Modifier
                                .heightIn(min = DsSizes.inlineAction)
                                .padding(horizontal = DsSpacing.small),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                "Copy",
                                style = DsType.xsmall12Strong,
                                modifier = Modifier.onGloballyPositioned { copyBounds = it.boundsInRoot() },
                            )
                        }
                        WrapToggle(
                            state = wrap,
                            modifier = Modifier.onGloballyPositioned { wrapBounds = it.boundsInRoot() },
                        )
                    }
                }
            }
            try {
                scene.render(0L)
                scene.render(16_000_000L)
            } finally {
                scene.close()
            }
        }

        val row = assertNotNull(rowBounds).let { rowBounds!! }
        val label = assertNotNull(labelBounds).let { labelBounds!! }
        val copy = assertNotNull(copyBounds).let { copyBounds!! }
        val wrap = assertNotNull(wrapBounds).let { wrapBounds!! }

        // Row height matches the compact 32dp inline action bar (center at 16dp, midpoint of old 10dp..24dp stagger).
        assertEquals(32f, row.height, 1f)

        val expectedCenterY = row.top + row.height / 2f
        val labelCenterY = (label.top + label.bottom) / 2f
        val copyCenterY = (copy.top + copy.bottom) / 2f
        val wrapCenterY = (wrap.top + wrap.bottom) / 2f

        assertTrue("label center $labelCenterY vs row center $expectedCenterY", abs(labelCenterY - expectedCenterY) <= 1f)
        assertTrue("copy center $copyCenterY vs row center $expectedCenterY", abs(copyCenterY - expectedCenterY) <= 1f)
        assertTrue("wrap center $wrapCenterY vs row center $expectedCenterY", abs(wrapCenterY - expectedCenterY) <= 1f)
    }

    @Test
    fun toolResultOutputRendersWithLongLineWithoutError() {
        System.setProperty("skiko.renderApi", "SOFTWARE")
        System.setProperty("java.awt.headless", "true")

        var renderedBounds: Rect? = null
        SwingUtilities.invokeAndWait {
            val scene = ImageComposeScene(width = 480, height = 240, density = Density(1f)) {
                DshTheme {
                    ToolResultOutput(
                        content = JsonPrimitive("a".repeat(120)),
                        label = "Output",
                        modifier = Modifier.onGloballyPositioned { renderedBounds = it.boundsInRoot() },
                    )
                }
            }
            try {
                scene.render(0L)
                scene.render(16_000_000L)
            } finally {
                scene.close()
            }
        }

        val bounds = assertNotNull(renderedBounds).let { renderedBounds!! }
        assertTrue("ToolResultOutput should have positive height, got ${bounds.height}", bounds.height > 40f)
    }
}
