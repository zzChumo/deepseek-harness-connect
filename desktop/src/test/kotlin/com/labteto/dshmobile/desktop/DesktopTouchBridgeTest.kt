package com.labteto.dshmobile.desktop

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.scene.ComposeScene
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.labteto.dshmobile.ui.components.SideScroll
import com.labteto.dshmobile.ui.components.UserBubble
import com.labteto.dshmobile.ui.theme.DshTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.event.MouseEvent
import java.awt.event.MouseWheelEvent
import javax.swing.JPanel
import javax.swing.SwingUtilities

@OptIn(InternalComposeUiApi::class)
class DesktopTouchBridgeTest {

    @Test
    fun trackerHandlesSingleAndMultiTouchLifecycle() {
        val tracker = TouchTracker()

        // Stray move/up before down are ignored.
        assertNull(tracker.onEvent(TouchPhase.MOVE, 1L, 10f, 10f))
        assertNull(tracker.onEvent(TouchPhase.UP, 1L, 10f, 10f))

        // Finger 1 down.
        val f1Down = tracker.onEvent(TouchPhase.DOWN, 1L, 100f, 200f)!!
        assertEquals(PointerEventType.Press, f1Down.eventType)
        assertEquals(1, f1Down.pointers.size)
        assertTrue(f1Down.pointers[0].pressed)
        assertEquals(PointerType.Touch, f1Down.pointers[0].type)

        // Finger 2 down while finger 1 is still down.
        val f2Down = tracker.onEvent(TouchPhase.DOWN, 2L, 150f, 220f)!!
        assertEquals(PointerEventType.Press, f2Down.eventType)
        assertEquals(2, f2Down.pointers.size)
        assertTrue(f2Down.pointers.all { it.pressed })

        // Finger 1 moves.
        val f1Move = tracker.onEvent(TouchPhase.MOVE, 1L, 110f, 210f)!!
        assertEquals(PointerEventType.Move, f1Move.eventType)
        assertEquals(110f, f1Move.pointers.first { it.id.value == 1L }.position.x, 1e-3f)

        // Finger 1 lifts: emitted with pressed=false while finger 2 stays pressed=true.
        val f1Up = tracker.onEvent(TouchPhase.UP, 1L, 112f, 212f)!!
        assertEquals(PointerEventType.Release, f1Up.eventType)
        assertEquals(2, f1Up.pointers.size)
        assertFalse(f1Up.pointers.first { it.id.value == 1L }.pressed)
        assertTrue(f1Up.pointers.first { it.id.value == 2L }.pressed)
        assertEquals(1, tracker.activeCount)

        // Finger 2 lifts.
        val f2Up = tracker.onEvent(TouchPhase.UP, 2L, 150f, 220f)!!
        assertEquals(PointerEventType.Release, f2Up.eventType)
        assertEquals(1, f2Up.pointers.size)
        assertFalse(f2Up.pointers[0].pressed)
        assertEquals(0, tracker.activeCount)
    }

    @Test
    fun trackerCancelClearsPointersAndSignalsCancelAllWhenEmpty() {
        val tracker = TouchTracker()
        tracker.onEvent(TouchPhase.DOWN, 7L, 20f, 30f)
        val cancelled = tracker.onEvent(TouchPhase.CANCEL, 7L, 0f, 0f)!!
        assertTrue(cancelled.cancelAll)
        assertEquals(0, tracker.activeCount)

        tracker.onEvent(TouchPhase.DOWN, 8L, 20f, 30f)
        tracker.onEvent(TouchPhase.DOWN, 9L, 40f, 50f)
        val cancelAll = tracker.onEvent(TouchPhase.CANCEL, TouchTracker.ALL_POINTERS, 0f, 0f)!!
        assertTrue(cancelAll.cancelAll)
        assertEquals(0, tracker.activeCount)
    }

    @Test
    fun linuxXiMaskAndEventTypeMappingWorkCorrectly() {
        val mask = ByteArray(4)
        LinuxX11TouchBridge.setXiMaskBit(mask, LinuxX11TouchBridge.XI_TOUCH_BEGIN)
        LinuxX11TouchBridge.setXiMaskBit(mask, LinuxX11TouchBridge.XI_TOUCH_UPDATE)
        LinuxX11TouchBridge.setXiMaskBit(mask, LinuxX11TouchBridge.XI_TOUCH_END)

        assertTrue(LinuxX11TouchBridge.hasXiMaskBit(mask, LinuxX11TouchBridge.XI_TOUCH_BEGIN))
        assertTrue(LinuxX11TouchBridge.hasXiMaskBit(mask, LinuxX11TouchBridge.XI_TOUCH_UPDATE))
        assertTrue(LinuxX11TouchBridge.hasXiMaskBit(mask, LinuxX11TouchBridge.XI_TOUCH_END))
        assertFalse(LinuxX11TouchBridge.hasXiMaskBit(mask, 2))

        assertEquals(TouchPhase.DOWN, LinuxX11TouchBridge.xiEvTypeToPhase(LinuxX11TouchBridge.XI_TOUCH_BEGIN))
        assertEquals(TouchPhase.MOVE, LinuxX11TouchBridge.xiEvTypeToPhase(LinuxX11TouchBridge.XI_TOUCH_UPDATE))
        assertEquals(TouchPhase.UP, LinuxX11TouchBridge.xiEvTypeToPhase(LinuxX11TouchBridge.XI_TOUCH_END))
        assertNull(LinuxX11TouchBridge.xiEvTypeToPhase(6))
    }

    @Test
    fun selectDeepestLargeWindowPicksLeafCanvasOverShellAndFocusProxy() {
        val frameXid = 0xa00007L
        val nodes = listOf(
            LinuxX11TouchBridge.X11WindowNode(xid = 0xa0001fL, depth = 1, width = 1, height = 1),
            LinuxX11TouchBridge.X11WindowNode(xid = 0xa0001cL, depth = 1, width = 2736, height = 1760),
            LinuxX11TouchBridge.X11WindowNode(xid = 0xa00020L, depth = 2, width = 2736, height = 1760),
        )
        assertEquals(0xa00020L, LinuxX11TouchBridge.selectDeepestLargeWindow(nodes, fallbackXid = frameXid))

        val onlyTiny = listOf(
            LinuxX11TouchBridge.X11WindowNode(xid = 0xa0001fL, depth = 1, width = 1, height = 1),
        )
        assertEquals(frameXid, LinuxX11TouchBridge.selectDeepestLargeWindow(onlyTiny, fallbackXid = frameXid))
    }

    @Test
    fun syntheticMouseSuppressionDropsEmulatedMouseOnlyWhileActive() {
        val comp = JPanel()
        val press = MouseEvent(comp, MouseEvent.MOUSE_PRESSED, 100L, 0, 10, 10, 10, 10, 1, false, MouseEvent.BUTTON1)
        val wheel = MouseWheelEvent(
            comp, MouseEvent.MOUSE_WHEEL, 100L, 0, 10, 10, 10, 10, 0, false,
            MouseWheelEvent.WHEEL_UNIT_SCROLL, 1, 1, 1.0,
        )

        assertTrue(DesktopHorizontalWheel.shouldDropSyntheticTouchMouse(press, suppressActive = true))
        assertFalse(DesktopHorizontalWheel.shouldDropSyntheticTouchMouse(press, suppressActive = false))
        assertFalse(DesktopHorizontalWheel.shouldDropSyntheticTouchMouse(wheel, suppressActive = true))
    }

    @OptIn(InternalComposeUiApi::class)
    @Test
    fun touchTrackerDrivesRealComposeVerticalAndHorizontalScroll() {
        System.setProperty("skiko.renderApi", "SOFTWARE")
        System.setProperty("java.awt.headless", "true")

        SwingUtilities.invokeAndWait {
            val vState = ScrollState(0)
            val hState = ScrollState(0)
            val imageScene = ImageComposeScene(width = 500, height = 300, density = Density(1f)) {
                Column(Modifier.height(300.dp).fillMaxWidth().verticalScroll(vState)) {
                    SideScroll(Color.Black, Modifier.fillMaxWidth(), state = hState) {
                        Text("x".repeat(400), softWrap = false, style = TextStyle(Color.White))
                    }
                    Text("line\n".repeat(120), softWrap = false, style = TextStyle(Color.White))
                }
            }
            val sceneField = imageScene.javaClass.getDeclaredField("scene").apply { isAccessible = true }
            val composeScene = sceneField.get(imageScene) as ComposeScene
            assertNotNull(composeScene)

            val tracker = TouchTracker()
            var frame = 1L
            fun pump(n: Int = 2) = repeat(n) { imageScene.render(frame++ * 16_000_000L) }
            fun touch(phase: TouchPhase, id: Long, x: Float, y: Float) {
                val tf = tracker.onEvent(phase, id, x, y) ?: return
                composeScene.sendPointerEvent(
                    eventType = tf.eventType,
                    pointers = tf.pointers,
                    timeMillis = frame * 16L,
                )
                pump(1)
            }

            try {
                imageScene.render(0L)
                pump(3)

                // 1) Horizontal finger swipe on SideScroll (y = 10f): drag right-to-left scrolls forward.
                touch(TouchPhase.DOWN, 1L, 300f, 10f)
                for (step in 1..10) {
                    touch(TouchPhase.MOVE, 1L, 300f - step * 20f, 10f)
                }
                touch(TouchPhase.UP, 1L, 100f, 10f)
                pump(3)
                assertTrue("Horizontal touch swipe should scroll SideScroll (got ${hState.value})", hState.value > 0)

                // 2) Vertical finger swipe on body text (y = 220f): drag bottom-to-top scrolls down.
                touch(TouchPhase.DOWN, 2L, 200f, 240f)
                for (step in 1..10) {
                    touch(TouchPhase.MOVE, 2L, 200f, 240f - step * 16f)
                }
                touch(TouchPhase.UP, 2L, 200f, 80f)
                pump(3)
                assertTrue("Vertical touch swipe should scroll vertical list (got ${vState.value})", vState.value > 0)
            } finally {
                imageScene.close()
            }
        }
    }

    @Test
    fun touchLongPressOnUserBubbleTriggersHoldMenuInsteadOfTextSelection() {
        System.setProperty("skiko.renderApi", "SOFTWARE")
        System.setProperty("java.awt.headless", "true")

        var held = false
        SwingUtilities.invokeAndWait {
            val imageScene = ImageComposeScene(width = 500, height = 200, density = Density(1f)) {
                DshTheme {
                    UserBubble(
                        text = "hello from user bubble long press test",
                        onHold = { held = true },
                        holdLabel = "Message actions",
                    )
                }
            }
            val sceneField = imageScene.javaClass.getDeclaredField("scene").apply { isAccessible = true }
            val composeScene = sceneField.get(imageScene) as ComposeScene
            val tracker = TouchTracker()
            var frame = 1L
            fun pump(n: Int = 2) = repeat(n) { imageScene.render(frame++ * 16_000_000L) }

            try {
                imageScene.render(0L)
                pump(3)

                // UserBubble is right-aligned inside the 500px width, around x=420, y=20.
                val down = tracker.onEvent(TouchPhase.DOWN, 1L, 420f, 20f)!!
                composeScene.sendPointerEvent(
                    eventType = down.eventType,
                    pointers = down.pointers,
                    timeMillis = System.currentTimeMillis(),
                )
                // Pump frames past Compose's default longPressTimeoutMillis (~400-500ms) while holding.
                val deadline = System.currentTimeMillis() + 700L
                while (System.currentTimeMillis() < deadline && !held) {
                    pump(1)
                    Thread.sleep(20)
                }
                val up = tracker.onEvent(TouchPhase.UP, 1L, 420f, 20f)!!
                composeScene.sendPointerEvent(
                    eventType = up.eventType,
                    pointers = up.pointers,
                    timeMillis = System.currentTimeMillis(),
                )
                pump(2)
            } finally {
                imageScene.close()
            }
        }
        assertTrue("Touch long-press on UserBubble must trigger onHold", held)
    }
}
