package com.labteto.dshmobile.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.labteto.dshmobile.ui.adaptive.AdaptiveShell
import com.labteto.dshmobile.ui.adaptive.planShell
import com.labteto.dshmobile.ui.adaptive.resolveListWidth
import com.labteto.dshmobile.ui.screens.main.treeContentMinimumWidth
import com.labteto.dshmobile.ui.theme.DshTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.Cursor
import javax.swing.SwingUtilities

@OptIn(ExperimentalComposeUiApi::class)
class DockedSidebarResizeTest {

    private fun findByTag(root: SemanticsNode, tag: String): SemanticsNode? {
        if (root.config.getOrNull(SemanticsProperties.TestTag) == tag) return root
        for (child in root.children) {
            findByTag(child, tag)?.let { return it }
        }
        return null
    }

    @Test
    fun desktopDockedSidebarEnforces275dpMinimumAndAttachesEwResizeCursorToHandle() {
        SwingUtilities.invokeAndWait {
            var measuredMin = Dp.Unspecified
            var updatedWidth: Dp? = null
            var listShown = true

            val scene = ImageComposeScene(width = 900, height = 700, density = Density(1f)) {
                DshTheme {
                    val drawerState = rememberDrawerState(DrawerValue.Closed)
                    val plan = remember { planShell(900.dp, 700.dp, hinge = null, rtl = false) }
                    val minWidth = treeContentMinimumWidth()
                    measuredMin = minWidth
                    var preferred by remember { mutableStateOf<Dp?>(320.dp) }

                    AdaptiveShell(
                        plan = plan,
                        drawerState = drawerState,
                        listShown = listShown,
                        detailsShown = false,
                        list = { Box(Modifier.fillMaxSize()) },
                        details = { Box(Modifier.fillMaxSize()) },
                        chat = { Box(Modifier.fillMaxSize()) },
                        preferredListWidth = preferred,
                        onListWidthChange = { w ->
                            preferred = w
                            updatedWidth = w
                        },
                        onListShownChange = { listShown = it },
                        minimumListContentWidth = minWidth,
                        resizeListEnabled = true,
                    )
                }
            }

            try {
                scene.render(0L)
                assertEquals(275.dp, measuredMin)

                // Verify resolveListWidth clamps narrow preferred widths up to 275.dp on desktop.
                val plan = planShell(900.dp, 700.dp, hinge = null, rtl = false)
                assertEquals(
                    275.dp,
                    resolveListWidth(plan, 900.dp, 200.dp, detailsShown = false, minimumContentWidth = measuredMin),
                )

                val handle = scene.semanticsOwners
                    .asSequence()
                    .mapNotNull { findByTag(it.rootSemanticsNode, "list-resize-handle") }
                    .firstOrNull()
                assertNotNull("Expected list-resize-handle to exist on desktop docked shell", handle)
                val bounds = handle!!.boundsInRoot
                assertEquals(315f, bounds.left, 0.5f)
                assertEquals(325f, bounds.right, 0.5f)
                assertEquals(10f, bounds.width, 0.5f)

                val expectedCursorModifier = Modifier.pointerHoverIcon(
                    PointerIcon(Cursor.getPredefinedCursor(Cursor.E_RESIZE_CURSOR)),
                )
                val hasResizeCursor = handle.layoutInfo.getModifierInfo()
                    .any { it.modifier == expectedCursorModifier }
                assertTrue("Expected E_RESIZE_CURSOR hover icon on list-resize-handle", hasResizeCursor)

                // Dragging the handle far past 275.dp (well past the mobile collapse threshold)
                // clamps live at 275.dp and never collapses on release.
                scene.sendPointerEvent(
                    eventType = PointerEventType.Press,
                    position = Offset(320f, 350f),
                    type = PointerType.Mouse,
                    button = PointerButton.Primary,
                    timeMillis = 30L,
                )
                scene.render(30_000_000L)
                scene.sendPointerEvent(
                    eventType = PointerEventType.Move,
                    position = Offset(120f, 350f),
                    type = PointerType.Mouse,
                    button = PointerButton.Primary,
                    timeMillis = 400L,
                )
                scene.render(400_000_000L)
                val clampedHandle = scene.semanticsOwners
                    .asSequence()
                    .mapNotNull { findByTag(it.rootSemanticsNode, "list-resize-handle") }
                    .firstOrNull()
                assertNotNull(clampedHandle)
                assertEquals(270f, clampedHandle!!.boundsInRoot.left, 0.5f)
                assertEquals(280f, clampedHandle.boundsInRoot.right, 0.5f)

                scene.sendPointerEvent(
                    eventType = PointerEventType.Release,
                    position = Offset(120f, 350f),
                    type = PointerType.Mouse,
                    button = PointerButton.Primary,
                    timeMillis = 800L,
                )
                scene.render(800_000_000L)
                scene.render(950_000_000L)

                assertTrue(listShown)
                assertEquals(275.dp, updatedWidth)
                val settledHandle = scene.semanticsOwners
                    .asSequence()
                    .mapNotNull { findByTag(it.rootSemanticsNode, "list-resize-handle") }
                    .firstOrNull()
                assertNotNull(settledHandle)
                assertEquals(270f, settledHandle!!.boundsInRoot.left, 0.5f)
                assertEquals(280f, settledHandle.boundsInRoot.right, 0.5f)
            } finally {
                scene.close()
            }
        }
    }

    @Test
    fun fastLeftDragAndOvershootReturnKeep275dpFloorAndButtonToggleStillCollapses() {
        SwingUtilities.invokeAndWait {
            var updatedWidth: Dp? = null
            var listShownState by mutableStateOf(true)

            val scene = ImageComposeScene(width = 900, height = 700, density = Density(1f)) {
                DshTheme {
                    val drawerState = rememberDrawerState(DrawerValue.Closed)
                    val plan = remember { planShell(900.dp, 700.dp, hinge = null, rtl = false) }
                    val minWidth = treeContentMinimumWidth()
                    var preferred by remember { mutableStateOf<Dp?>(320.dp) }

                    AdaptiveShell(
                        plan = plan,
                        drawerState = drawerState,
                        listShown = listShownState,
                        detailsShown = false,
                        list = { Box(Modifier.fillMaxSize()) },
                        details = { Box(Modifier.fillMaxSize()) },
                        chat = { Box(Modifier.fillMaxSize()) },
                        preferredListWidth = preferred,
                        onListWidthChange = { w ->
                            preferred = w
                            updatedWidth = w
                        },
                        onListShownChange = { listShownState = it },
                        minimumListContentWidth = minWidth,
                        resizeListEnabled = true,
                    )
                }
            }

            try {
                scene.render(0L)

                // Fast flick left past 275.dp must not collapse or overshoot narrower than 275.dp.
                scene.sendPointerEvent(
                    eventType = PointerEventType.Press,
                    position = Offset(320f, 350f),
                    type = PointerType.Mouse,
                    button = PointerButton.Primary,
                    timeMillis = 10L,
                )
                scene.render(10_000_000L)
                scene.sendPointerEvent(
                    eventType = PointerEventType.Move,
                    position = Offset(260f, 350f),
                    type = PointerType.Mouse,
                    button = PointerButton.Primary,
                    timeMillis = 30L,
                )
                scene.render(30_000_000L)
                scene.sendPointerEvent(
                    eventType = PointerEventType.Move,
                    position = Offset(100f, 350f),
                    type = PointerType.Mouse,
                    button = PointerButton.Primary,
                    timeMillis = 50L,
                )
                scene.render(50_000_000L)
                scene.sendPointerEvent(
                    eventType = PointerEventType.Release,
                    position = Offset(100f, 350f),
                    type = PointerType.Mouse,
                    button = PointerButton.Primary,
                    timeMillis = 60L,
                )
                scene.render(60_000_000L)
                scene.render(110_000_000L)
                scene.render(260_000_000L)

                assertTrue("Fast left drag must not collapse desktop sidebar", listShownState)
                assertEquals(275.dp, updatedWidth)
                val afterFastFlick = scene.semanticsOwners
                    .asSequence()
                    .mapNotNull { findByTag(it.rootSemanticsNode, "list-resize-handle") }
                    .firstOrNull()
                assertNotNull(afterFastFlick)
                assertEquals(270f, afterFastFlick!!.boundsInRoot.left, 0.5f)
                assertEquals(280f, afterFastFlick.boundsInRoot.right, 0.5f)

                // Drag past minimum, return right while still below 275 stays clamped, then widens once past 275.
                scene.sendPointerEvent(
                    eventType = PointerEventType.Press,
                    position = Offset(275f, 350f),
                    type = PointerType.Mouse,
                    button = PointerButton.Primary,
                    timeMillis = 300L,
                )
                scene.render(300_000_000L)
                scene.sendPointerEvent(
                    eventType = PointerEventType.Move,
                    position = Offset(175f, 350f),
                    type = PointerType.Mouse,
                    button = PointerButton.Primary,
                    timeMillis = 350L,
                )
                scene.render(350_000_000L)
                scene.sendPointerEvent(
                    eventType = PointerEventType.Move,
                    position = Offset(240f, 350f),
                    type = PointerType.Mouse,
                    button = PointerButton.Primary,
                    timeMillis = 400L,
                )
                scene.render(400_000_000L)
                val stillClamped = scene.semanticsOwners
                    .asSequence()
                    .mapNotNull { findByTag(it.rootSemanticsNode, "list-resize-handle") }
                    .firstOrNull()
                assertEquals(270f, stillClamped!!.boundsInRoot.left, 0.5f)
                assertEquals(280f, stillClamped.boundsInRoot.right, 0.5f)

                scene.sendPointerEvent(
                    eventType = PointerEventType.Move,
                    position = Offset(315f, 350f),
                    type = PointerType.Mouse,
                    button = PointerButton.Primary,
                    timeMillis = 450L,
                )
                scene.render(450_000_000L)
                scene.sendPointerEvent(
                    eventType = PointerEventType.Release,
                    position = Offset(315f, 350f),
                    type = PointerType.Mouse,
                    button = PointerButton.Primary,
                    timeMillis = 500L,
                )
                scene.render(500_000_000L)
                assertEquals(315f, updatedWidth!!.value, 0.5f)

                // Collapsing explicitly (top bar button / shortcut) still works.
                listShownState = false
                scene.render(600_000_000L)
                assertFalse(listShownState)
                val hiddenHandle = scene.semanticsOwners
                    .asSequence()
                    .mapNotNull { findByTag(it.rootSemanticsNode, "list-resize-handle") }
                    .firstOrNull()
                assertNull(hiddenHandle)
            } finally {
                scene.close()
            }
        }
    }

    @Test
    fun compactPhoneDrawerIsUnaffectedAndHasNoResizeHandle() {
        SwingUtilities.invokeAndWait {
            val scene = ImageComposeScene(width = 412, height = 915, density = Density(1f)) {
                DshTheme {
                    val drawerState = rememberDrawerState(DrawerValue.Closed)
                    val plan = remember { planShell(412.dp, 915.dp, hinge = null, rtl = false) }
                    AdaptiveShell(
                        plan = plan,
                        drawerState = drawerState,
                        listShown = true,
                        detailsShown = false,
                        list = { Box(Modifier.fillMaxSize()) },
                        details = { Box(Modifier.fillMaxSize()) },
                        chat = { Box(Modifier.fillMaxSize()) },
                        resizeListEnabled = false,
                    )
                }
            }
            try {
                scene.render(0L)
                val handle = scene.semanticsOwners
                    .asSequence()
                    .mapNotNull { findByTag(it.rootSemanticsNode, "list-resize-handle") }
                    .firstOrNull()
                assertNull(handle)
            } finally {
                scene.close()
            }
        }
    }

    @Test
    fun desktopResizeHandleWidthIsExactly10dp() {
        SwingUtilities.invokeAndWait {
            val scene = ImageComposeScene(width = 900, height = 700, density = Density(1f)) {
                DshTheme {
                    val drawerState = rememberDrawerState(DrawerValue.Closed)
                    val plan = remember { planShell(900.dp, 700.dp, hinge = null, rtl = false) }
                    val minWidth = treeContentMinimumWidth()
                    AdaptiveShell(
                        plan = plan,
                        drawerState = drawerState,
                        listShown = true,
                        detailsShown = false,
                        list = { Box(Modifier.fillMaxSize()) },
                        details = { Box(Modifier.fillMaxSize()) },
                        chat = { Box(Modifier.fillMaxSize()) },
                        preferredListWidth = 320.dp,
                        minimumListContentWidth = minWidth,
                        resizeListEnabled = true,
                    )
                }
            }
            try {
                scene.render(0L)
                val handle = scene.semanticsOwners
                    .asSequence()
                    .mapNotNull { findByTag(it.rootSemanticsNode, "list-resize-handle") }
                    .firstOrNull()
                assertNotNull(handle)
                val bounds = handle!!.boundsInRoot
                assertEquals(10f, bounds.width, 0.01f)
                assertEquals(315f, bounds.left, 0.5f)
                assertEquals(325f, bounds.right, 0.5f)
            } finally {
                scene.close()
            }
        }
    }

    @Test
    fun desktopBodyDragInSidebarOrChatDoesNotResizeSidebar() {
        SwingUtilities.invokeAndWait {
            var updatedWidth: Dp? = null
            var listShown = true
            val scene = ImageComposeScene(width = 900, height = 700, density = Density(1f)) {
                DshTheme {
                    val drawerState = rememberDrawerState(DrawerValue.Closed)
                    val plan = remember { planShell(900.dp, 700.dp, hinge = null, rtl = false) }
                    val minWidth = treeContentMinimumWidth()
                    var preferred by remember { mutableStateOf<Dp?>(320.dp) }

                    AdaptiveShell(
                        plan = plan,
                        drawerState = drawerState,
                        listShown = listShown,
                        detailsShown = false,
                        list = { Box(Modifier.fillMaxSize()) },
                        details = { Box(Modifier.fillMaxSize()) },
                        chat = { Box(Modifier.fillMaxSize()) },
                        preferredListWidth = preferred,
                        onListWidthChange = { w ->
                            preferred = w
                            updatedWidth = w
                        },
                        onListShownChange = { listShown = it },
                        minimumListContentWidth = minWidth,
                        resizeListEnabled = true,
                    )
                }
            }
            try {
                scene.render(0L)

                // Horizontal drag inside the sidebar body must not resize or collapse it.
                scene.sendPointerEvent(
                    eventType = PointerEventType.Press,
                    position = Offset(150f, 350f),
                    type = PointerType.Mouse,
                    button = PointerButton.Primary,
                    timeMillis = 20L,
                )
                scene.render(20_000_000L)
                scene.sendPointerEvent(
                    eventType = PointerEventType.Move,
                    position = Offset(260f, 350f),
                    type = PointerType.Mouse,
                    button = PointerButton.Primary,
                    timeMillis = 120L,
                )
                scene.render(120_000_000L)
                scene.sendPointerEvent(
                    eventType = PointerEventType.Release,
                    position = Offset(260f, 350f),
                    type = PointerType.Mouse,
                    button = PointerButton.Primary,
                    timeMillis = 200L,
                )
                scene.render(200_000_000L)

                // Horizontal drag inside the chat body must not resize or collapse the sidebar.
                scene.sendPointerEvent(
                    eventType = PointerEventType.Press,
                    position = Offset(600f, 350f),
                    type = PointerType.Mouse,
                    button = PointerButton.Primary,
                    timeMillis = 250L,
                )
                scene.render(250_000_000L)
                scene.sendPointerEvent(
                    eventType = PointerEventType.Move,
                    position = Offset(480f, 350f),
                    type = PointerType.Mouse,
                    button = PointerButton.Primary,
                    timeMillis = 350L,
                )
                scene.render(350_000_000L)
                scene.sendPointerEvent(
                    eventType = PointerEventType.Release,
                    position = Offset(480f, 350f),
                    type = PointerType.Mouse,
                    button = PointerButton.Primary,
                    timeMillis = 420L,
                )
                scene.render(420_000_000L)

                assertTrue(listShown)
                assertNull("Expected body drags not to update sidebar width", updatedWidth)
                val handle = scene.semanticsOwners
                    .asSequence()
                    .mapNotNull { findByTag(it.rootSemanticsNode, "list-resize-handle") }
                    .firstOrNull()
                assertNotNull(handle)
                assertEquals(315f, handle!!.boundsInRoot.left, 0.5f)
                assertEquals(325f, handle.boundsInRoot.right, 0.5f)
            } finally {
                scene.close()
            }
        }
    }

    @Test
    fun hoveringAndDraggingHandleResizesNormallyWithoutException() {
        SwingUtilities.invokeAndWait {
            var updatedWidth: Dp? = null
            var listShown = true
            val scene = ImageComposeScene(width = 900, height = 700, density = Density(1f)) {
                DshTheme {
                    val drawerState = rememberDrawerState(DrawerValue.Closed)
                    val plan = remember { planShell(900.dp, 700.dp, hinge = null, rtl = false) }
                    val minWidth = treeContentMinimumWidth()
                    var preferred by remember { mutableStateOf<Dp?>(320.dp) }

                    AdaptiveShell(
                        plan = plan,
                        drawerState = drawerState,
                        listShown = listShown,
                        detailsShown = false,
                        list = { Box(Modifier.fillMaxSize()) },
                        details = { Box(Modifier.fillMaxSize()) },
                        chat = { Box(Modifier.fillMaxSize()) },
                        preferredListWidth = preferred,
                        onListWidthChange = { w ->
                            preferred = w
                            updatedWidth = w
                        },
                        onListShownChange = { listShown = it },
                        minimumListContentWidth = minWidth,
                        resizeListEnabled = true,
                    )
                }
            }
            try {
                scene.render(0L)

                // Hover over the handle and step animation frames.
                scene.sendPointerEvent(
                    eventType = PointerEventType.Enter,
                    position = Offset(320f, 350f),
                    type = PointerType.Mouse,
                    timeMillis = 20L,
                )
                scene.render(20_000_000L)
                scene.sendPointerEvent(
                    eventType = PointerEventType.Move,
                    position = Offset(320f, 350f),
                    type = PointerType.Mouse,
                    timeMillis = 40L,
                )
                scene.render(40_000_000L)
                scene.render(120_000_000L)
                scene.render(240_000_000L)

                // Drag the handle wider while hovered.
                scene.sendPointerEvent(
                    eventType = PointerEventType.Press,
                    position = Offset(320f, 350f),
                    type = PointerType.Mouse,
                    button = PointerButton.Primary,
                    timeMillis = 260L,
                )
                scene.render(260_000_000L)
                scene.sendPointerEvent(
                    eventType = PointerEventType.Move,
                    position = Offset(360f, 350f),
                    type = PointerType.Mouse,
                    button = PointerButton.Primary,
                    timeMillis = 360L,
                )
                scene.render(360_000_000L)
                scene.render(460_000_000L)
                scene.sendPointerEvent(
                    eventType = PointerEventType.Release,
                    position = Offset(360f, 350f),
                    type = PointerType.Mouse,
                    button = PointerButton.Primary,
                    timeMillis = 500L,
                )
                scene.render(500_000_000L)
                scene.sendPointerEvent(
                    eventType = PointerEventType.Exit,
                    position = Offset(500f, 350f),
                    type = PointerType.Mouse,
                    timeMillis = 550L,
                )
                scene.render(550_000_000L)
                scene.render(700_000_000L)

                assertTrue(listShown)
                assertNotNull(updatedWidth)
                assertEquals(360f, updatedWidth!!.value, 0.5f)
                val handle = scene.semanticsOwners
                    .asSequence()
                    .mapNotNull { findByTag(it.rootSemanticsNode, "list-resize-handle") }
                    .firstOrNull()
                assertNotNull(handle)
                assertEquals(355f, handle!!.boundsInRoot.left, 0.5f)
                assertEquals(365f, handle.boundsInRoot.right, 0.5f)
            } finally {
                scene.close()
            }
        }
    }

    @Test
    fun linuxResizeHandleSwitchesCursorByDirectionWithTwoPxDeadzone() {
        if (!System.getProperty("os.name", "").lowercase().contains("linux")) return
        SwingUtilities.invokeAndWait {
            val eastCursorModifier = Modifier.pointerHoverIcon(
                PointerIcon(Cursor.getPredefinedCursor(Cursor.E_RESIZE_CURSOR)),
            )
            val westCursorModifier = Modifier.pointerHoverIcon(
                PointerIcon(Cursor.getPredefinedCursor(Cursor.W_RESIZE_CURSOR)),
            )

            val scene = ImageComposeScene(width = 900, height = 700, density = Density(1f)) {
                DshTheme {
                    val drawerState = rememberDrawerState(DrawerValue.Closed)
                    val plan = remember { planShell(900.dp, 700.dp, hinge = null, rtl = false) }
                    val minWidth = treeContentMinimumWidth()
                    var preferred by remember { mutableStateOf<Dp?>(320.dp) }

                    AdaptiveShell(
                        plan = plan,
                        drawerState = drawerState,
                        listShown = true,
                        detailsShown = false,
                        list = { Box(Modifier.fillMaxSize()) },
                        details = { Box(Modifier.fillMaxSize()) },
                        chat = { Box(Modifier.fillMaxSize()) },
                        preferredListWidth = preferred,
                        onListWidthChange = { preferred = it },
                        onListShownChange = {},
                        minimumListContentWidth = minWidth,
                        resizeListEnabled = true,
                    )
                }
            }

            fun handleCursorHas(expected: Modifier): Boolean {
                val handle = scene.semanticsOwners
                    .asSequence()
                    .mapNotNull { findByTag(it.rootSemanticsNode, "list-resize-handle") }
                    .firstOrNull()
                assertNotNull(handle)
                return handle!!.layoutInfo.getModifierInfo().any { it.modifier == expected }
            }

            try {
                scene.render(0L)
                assertTrue("Initial cursor should be E_RESIZE_CURSOR", handleCursorHas(eastCursorModifier))

                // Enter handle [315, 325] at x=324, then move 1px left (within 2px deadzone) -> stays E_RESIZE_CURSOR.
                scene.sendPointerEvent(PointerEventType.Move, Offset(324f, 350f), type = PointerType.Mouse, timeMillis = 10L)
                scene.render(10_000_000L)
                scene.sendPointerEvent(PointerEventType.Move, Offset(323f, 350f), type = PointerType.Mouse, timeMillis = 20L)
                scene.render(20_000_000L)
                assertTrue("1px leftward move must stay E_RESIZE_CURSOR within 2px deadzone", handleCursorHas(eastCursorModifier))

                // Reaching 2px left (324 -> 322) switches to W_RESIZE_CURSOR (XC_left_side).
                scene.sendPointerEvent(PointerEventType.Move, Offset(322f, 350f), type = PointerType.Mouse, timeMillis = 30L)
                scene.render(30_000_000L)
                assertTrue("Moving >= 2px right-to-left should show W_RESIZE_CURSOR", handleCursorHas(westCursorModifier))

                // 1px jitter to the right (322 -> 323) stays within the 2px deadzone -> still W_RESIZE_CURSOR.
                scene.sendPointerEvent(PointerEventType.Move, Offset(323f, 350f), type = PointerType.Mouse, timeMillis = 40L)
                scene.render(40_000_000L)
                assertTrue("1px rightward jitter must stay W_RESIZE_CURSOR", handleCursorHas(westCursorModifier))

                // Crossing 2px to the right (322 -> 324) switches back to E_RESIZE_CURSOR (XC_right_side).
                scene.sendPointerEvent(PointerEventType.Move, Offset(324f, 350f), type = PointerType.Mouse, timeMillis = 50L)
                scene.render(50_000_000L)
                assertTrue("Moving >= 2px left-to-right should show E_RESIZE_CURSOR", handleCursorHas(eastCursorModifier))

                // Live drag left switches to W_RESIZE_CURSOR while handle translates, and 1px reversal keeps it.
                scene.sendPointerEvent(
                    eventType = PointerEventType.Press,
                    position = Offset(320f, 350f),
                    type = PointerType.Mouse,
                    button = PointerButton.Primary,
                    timeMillis = 60L,
                )
                scene.render(60_000_000L)
                scene.sendPointerEvent(
                    eventType = PointerEventType.Move,
                    position = Offset(300f, 350f),
                    type = PointerType.Mouse,
                    button = PointerButton.Primary,
                    timeMillis = 80L,
                )
                scene.render(80_000_000L)
                assertTrue("Dragging left should show W_RESIZE_CURSOR", handleCursorHas(westCursorModifier))

                scene.sendPointerEvent(
                    eventType = PointerEventType.Move,
                    position = Offset(301f, 350f),
                    type = PointerType.Mouse,
                    button = PointerButton.Primary,
                    timeMillis = 90L,
                )
                scene.render(90_000_000L)
                assertTrue("1px rightward drag reversal must stay W_RESIZE_CURSOR", handleCursorHas(westCursorModifier))

                scene.sendPointerEvent(
                    eventType = PointerEventType.Move,
                    position = Offset(302f, 350f),
                    type = PointerType.Mouse,
                    button = PointerButton.Primary,
                    timeMillis = 100L,
                )
                scene.render(100_000_000L)
                assertTrue("Dragging >= 2px right should switch back to E_RESIZE_CURSOR", handleCursorHas(eastCursorModifier))

                scene.sendPointerEvent(
                    eventType = PointerEventType.Release,
                    position = Offset(302f, 350f),
                    type = PointerType.Mouse,
                    button = PointerButton.Primary,
                    timeMillis = 110L,
                )
                scene.render(110_000_000L)
            } finally {
                scene.close()
            }
        }
    }
}
