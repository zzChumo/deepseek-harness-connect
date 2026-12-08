package com.labteto.dshmobile.desktop

import org.junit.Assert.assertSame
import org.junit.Test
import java.awt.event.KeyAdapter
import javax.swing.JPanel

class DesktopWindowFocusTest {

    @Test
    fun `findFocusableCanvas prefers focusable descendant with KeyListeners`() {
        val root = JPanel()
        val nonListenerChild = JPanel().apply { isFocusable = true }
        val innerContainer = JPanel()
        val skiaLikeCanvas = JPanel().apply {
            isFocusable = true
            addKeyListener(object : KeyAdapter() {})
        }
        innerContainer.add(skiaLikeCanvas)
        root.add(nonListenerChild)
        root.add(innerContainer)

        assertSame(skiaLikeCanvas, DesktopWindowFocus.findFocusableCanvas(root))
    }

    @Test
    fun `findFocusableCanvas falls back to first visible focusable child when no KeyListeners exist`() {
        val root = JPanel()
        val hidden = JPanel().apply {
            isFocusable = true
            isVisible = false
            addKeyListener(object : KeyAdapter() {})
        }
        val visible = JPanel().apply { isFocusable = true }
        root.add(hidden)
        root.add(visible)

        assertSame(visible, DesktopWindowFocus.findFocusableCanvas(root))
    }
}
