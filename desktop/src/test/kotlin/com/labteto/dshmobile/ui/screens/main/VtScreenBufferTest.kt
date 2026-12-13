package com.labteto.dshmobile.ui.screens.main

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VtScreenBufferTest {

    @Test
    fun `basic typing, CR, LF, backspace and erase-in-line`() {
        val vt = VtScreenBuffer(initialCols = 20, initialRows = 5)
        vt.write("hello\r\nworld")
        assertEquals("hello\nworld", vt.plainText())

        vt.write("\b\bXY")
        assertEquals("worXY", vt.rowText(1))

        vt.write("\u001B[1;3H\u001B[K")
        assertEquals("he", vt.rowText(0))
    }

    @Test
    fun `scrollback caps at maxScrollback and alternate screen preserves main screen`() {
        val vt = VtScreenBuffer(initialCols = 16, initialRows = 3, maxScrollback = 4)
        for (i in 1..10) {
            vt.write("line-$i\r\n")
        }
        assertEquals(4, vt.scrollback.size)
        val mainSnapshot = vt.plainText()

        // Switch to alt screen (?1049h)
        vt.write("\u001B[?1049hALT CONTENT")
        assertTrue(vt.altScreen)
        assertEquals("ALT CONTENT", vt.plainText())

        // Leave alt screen (?1049l) -> main screen & scrollback restored
        vt.write("\u001B[?1049l")
        assertFalse(vt.altScreen)
        assertEquals(mainSnapshot, vt.plainText())
    }

    @Test
    fun `SGR 16, 256, truecolor, attributes and reset`() {
        val vt = VtScreenBuffer(initialCols = 20, initialRows = 2)
        vt.write("\u001B[1;4;38;2;10;20;30mA\u001B[0mB\u001B[38;5;196mC")
        val a = vt.grid[0][0]
        assertEquals('A', a.ch)
        assertTrue(a.style.bold)
        assertTrue(a.style.underline)
        assertEquals(VtScreenBuffer.argb(10, 20, 30), a.style.fgArgb)

        val b = vt.grid[0][1]
        assertEquals('B', b.ch)
        assertEquals(VtScreenBuffer.CellStyle.Default, b.style)

        val c = vt.grid[0][2]
        assertEquals('C', c.ch)
        assertEquals(VtScreenBuffer.xterm256Argb(196), c.style.fgArgb)
    }

    @Test
    fun `bracketed paste and cursor visibility private modes`() {
        val vt = VtScreenBuffer(20, 4)
        assertFalse(vt.bracketedPaste)
        assertTrue(vt.cursorVisible)

        vt.write("\u001B[?2004h\u001B[?25l")
        assertTrue(vt.bracketedPaste)
        assertFalse(vt.cursorVisible)

        vt.write("\u001B[?2004l\u001B[?25h")
        assertFalse(vt.bracketedPaste)
        assertTrue(vt.cursorVisible)

        // RIS (ESC c) resets cursor visibility back to visible.
        vt.write("\u001B[?25l")
        assertFalse(vt.cursorVisible)
        vt.write("\u001Bc")
        assertTrue(vt.cursorVisible)
    }

    @Test
    fun `cursor on trailing blank cell emits NBSP with cursor background so Skia paints it`() {
        val emu = DesktopTerminalEmulator(initialCols = 40, initialRows = 4)
        emu.write("user@host:~$ ")
        val rendered = emu.render(
            defaultFg = Color.White,
            defaultBg = Color.Black,
            cursorBg = Color.Cyan,
            cursorFg = Color.Black,
            showCursor = true,
        )
        val line = rendered.lines[0]
        assertEquals(13, rendered.cursorCol)
        assertEquals('\u00A0', line.text[13])
        assertTrue(
            line.spanStyles.any { it.start == 13 && it.end == 14 && it.item.background == Color.Cyan },
        )
        // plainText() still reads the raw VT buffer without NBSP.
        assertEquals("user@host:~$", emu.plainText())
    }

    @Test
    fun `scrollback compacts trailing blank cells and keeps unstyled rows style-array-free`() {
        val vt = VtScreenBuffer(initialCols = 120, initialRows = 2, maxScrollback = 10)
        vt.write("short\r\nsecond\r\nthird")
        assertEquals(1, vt.scrollback.size)
        val compacted = vt.scrollback.first()
        assertEquals(5, compacted.size)
        assertNull(compacted.styles)
    }

    @Test
    fun `TerminalKeyMapper translates special, ctrl, alt, and printable keys`() {
        assertEquals("\r", TerminalKeyMapper.mapKeyToVtSequence(Key.Enter, 0, ctrl = false, shift = false, alt = false, meta = false))
        assertEquals("\u007F", TerminalKeyMapper.mapKeyToVtSequence(Key.Backspace, 0, ctrl = false, shift = false, alt = false, meta = false))
        assertEquals("\u001B[Z", TerminalKeyMapper.mapKeyToVtSequence(Key.Tab, 0, ctrl = false, shift = true, alt = false, meta = false))
        assertEquals("\u001B[A", TerminalKeyMapper.mapKeyToVtSequence(Key.DirectionUp, 0, ctrl = false, shift = false, alt = false, meta = false))
        assertEquals("\u0003", TerminalKeyMapper.mapKeyToVtSequence(Key.C, 0, ctrl = true, shift = false, alt = false, meta = false))
        assertEquals("\u001Bx", TerminalKeyMapper.mapKeyToVtSequence(Key.X, 'x'.code, ctrl = false, shift = false, alt = true, meta = false))
        assertEquals("中", TerminalKeyMapper.mapKeyToVtSequence(Key.Unknown, '中'.code, ctrl = false, shift = false, alt = false, meta = false))
        assertNull(TerminalKeyMapper.mapKeyToVtSequence(Key.ShiftLeft, 0, ctrl = false, shift = true, alt = false, meta = false))
    }
}
