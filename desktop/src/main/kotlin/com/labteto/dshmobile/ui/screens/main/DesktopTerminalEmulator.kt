package com.labteto.dshmobile.ui.screens.main

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import java.util.ArrayDeque

/**
 * Lightweight, self-contained VT100/xterm-256color terminal emulator backing the desktop
 * [TerminalPanel]. Maintains a 2D character cell buffer, scrollback history, alternate screen
 * buffer (`?1049h`/`?47h`), SGR 16/256/truecolor styling, and cursor state.
 */
internal class DesktopTerminalEmulator(
    initialCols: Int = 80,
    initialRows: Int = 24,
    private val maxScrollback: Int = 2000,
) {
    data class CellStyle(
        val fg: Color? = null,
        val bg: Color? = null,
        val bold: Boolean = false,
        val dim: Boolean = false,
        val underline: Boolean = false,
        val inverse: Boolean = false,
    ) {
        companion object {
            val Default = CellStyle()
        }
    }

    data class Cell(
        val ch: Char = ' ',
        val style: CellStyle = CellStyle.Default,
    )

    private enum class ParserState {
        NORMAL,
        ESC,
        CSI,
        OSC,
        OSC_ESC,
        CHARSET,
        DCS,
        DCS_ESC,
    }

    private val lock = Any()

    var revision by mutableIntStateOf(0)
        private set

    var cols: Int = initialCols.coerceIn(2, 500)
        private set
    var rows: Int = initialRows.coerceIn(1, 200)
        private set

    @Volatile
    var bracketedPaste: Boolean = false
        private set

    private var grid: Array<Array<Cell>> = newGrid(cols, rows)
    private val scrollback = ArrayDeque<Array<Cell>>()
    private var cursorRow = 0
    private var cursorCol = 0
    private var pendingWrap = false
    private var cursorVisible = true
    private var style = CellStyle.Default
    private var scrollTop = 0
    private var scrollBottom = rows - 1

    private var savedRow = 0
    private var savedCol = 0
    private var savedStyle = CellStyle.Default

    private var altScreen = false
    private var mainGrid: Array<Array<Cell>>? = null
    private var mainCursorRow = 0
    private var mainCursorCol = 0
    private var mainScrollTop = 0
    private var mainScrollBottom = rows - 1

    private var parserState = ParserState.NORMAL
    private val csiBuf = StringBuilder(32)

    fun resetAndWrite(newCols: Int, newRows: Int, screen: String) {
        synchronized(lock) {
            cols = newCols.coerceIn(2, 500)
            rows = newRows.coerceIn(1, 200)
            grid = newGrid(cols, rows)
            scrollback.clear()
            cursorRow = 0
            cursorCol = 0
            pendingWrap = false
            cursorVisible = true
            style = CellStyle.Default
            scrollTop = 0
            scrollBottom = rows - 1
            altScreen = false
            mainGrid = null
            bracketedPaste = false
            parserState = ParserState.NORMAL
            csiBuf.setLength(0)
            feedLocked(screen)
        }
        revision++
    }

    fun write(data: String) {
        if (data.isEmpty()) return
        synchronized(lock) {
            feedLocked(data)
        }
        revision++
    }

    fun resize(newCols: Int, newRows: Int) {
        val c = newCols.coerceIn(2, 500)
        val r = newRows.coerceIn(1, 200)
        synchronized(lock) {
            if (c == cols && r == rows) return
            grid = resizeGrid(grid, c, r)
            mainGrid = mainGrid?.let { resizeGrid(it, c, r) }
            cols = c
            rows = r
            scrollTop = 0
            scrollBottom = rows - 1
            cursorRow = cursorRow.coerceIn(0, rows - 1)
            cursorCol = cursorCol.coerceIn(0, cols - 1)
            pendingWrap = false
        }
        revision++
    }

    data class RenderedScreen(
        val lines: List<AnnotatedString>,
        val cursorLineIndex: Int,
        val isAltScreen: Boolean,
    )

    fun render(
        defaultFg: Color,
        defaultBg: Color,
        cursorBg: Color,
        cursorFg: Color,
        showCursor: Boolean,
    ): RenderedScreen = synchronized(lock) {
        val historyCount = if (altScreen) 0 else scrollback.size
        val out = ArrayList<AnnotatedString>(historyCount + rows)
        if (!altScreen) {
            for (row in scrollback) {
                out.add(buildLine(row, -1, defaultFg, defaultBg, cursorBg, cursorFg))
            }
        }
        val activeCursorRow = if (showCursor && cursorVisible) cursorRow else -1
        for (r in 0 until rows) {
            val activeCursorCol = if (r == activeCursorRow) cursorCol.coerceIn(0, cols - 1) else -1
            out.add(buildLine(grid[r], activeCursorCol, defaultFg, defaultBg, cursorBg, cursorFg))
        }
        RenderedScreen(
            lines = out,
            cursorLineIndex = historyCount + cursorRow,
            isAltScreen = altScreen,
        )
    }

    fun plainText(): String = synchronized(lock) {
        val sb = StringBuilder()
        if (!altScreen) {
            for (row in scrollback) {
                sb.append(rowToTrimmedString(row)).append('\n')
            }
        }
        for (r in 0 until rows) {
            sb.append(rowToTrimmedString(grid[r]))
            if (r < rows - 1) sb.append('\n')
        }
        sb.toString().trimEnd()
    }

    private fun rowToTrimmedString(row: Array<Cell>): String {
        var last = row.size - 1
        while (last >= 0 && row[last].ch == ' ') last--
        if (last < 0) return ""
        val chars = CharArray(last + 1) { row[it].ch }
        return String(chars)
    }

    private fun buildLine(
        row: Array<Cell>,
        cursorColIdx: Int,
        defaultFg: Color,
        defaultBg: Color,
        cursorBg: Color,
        cursorFg: Color,
    ): AnnotatedString {
        var lastNonBlank = row.size - 1
        while (lastNonBlank >= 0) {
            val cell = row[lastNonBlank]
            if (cell.ch != ' ' || cell.style.bg != null || cell.style.inverse || lastNonBlank == cursorColIdx) break
            lastNonBlank--
        }
        val length = maxOf(lastNonBlank + 1, if (cursorColIdx >= 0) cursorColIdx + 1 else 0)
        if (length == 0) return AnnotatedString(" ")
        return buildAnnotatedString {
            var runStart = 0
            var runStyle: SpanStyle? = null
            for (i in 0 until length) {
                val cell = if (i < row.size) row[i] else Cell()
                val ch = cell.ch
                val span = if (i == cursorColIdx) {
                    SpanStyle(color = cursorFg, background = cursorBg, fontWeight = FontWeight.SemiBold)
                } else {
                    cellStyleToSpan(cell.style, defaultFg, defaultBg)
                }
                if (i == 0) {
                    runStyle = span
                } else if (span != runStyle) {
                    runStyle?.let { addStyle(it, runStart, i) }
                    runStart = i
                    runStyle = span
                }
                append(ch)
            }
            runStyle?.let { addStyle(it, runStart, length) }
        }
    }

    private fun cellStyleToSpan(st: CellStyle, defaultFg: Color, defaultBg: Color): SpanStyle? {
        if (st == CellStyle.Default) return null
        val rawFg = st.fg ?: defaultFg
        val rawBg = st.bg ?: Color.Transparent
        val fg = if (st.inverse) (st.bg ?: defaultBg) else if (st.dim) rawFg.copy(alpha = 0.65f) else rawFg
        val bg = if (st.inverse) (st.fg ?: defaultFg) else rawBg
        return SpanStyle(
            color = fg,
            background = bg,
            fontWeight = if (st.bold) FontWeight.Bold else null,
            textDecoration = if (st.underline) TextDecoration.Underline else null,
        )
    }

    // ---- VT100 / ANSI parser ---------------------------------------------------------------

    private fun feedLocked(text: String) {
        var i = 0
        val n = text.length
        while (i < n) {
            val ch = text[i++]
            when (parserState) {
                ParserState.NORMAL -> handleNormal(ch)
                ParserState.ESC -> handleEsc(ch)
                ParserState.CSI -> handleCsi(ch)
                ParserState.OSC -> {
                    when (ch) {
                        '\u0007' -> parserState = ParserState.NORMAL
                        '\u001B' -> parserState = ParserState.OSC_ESC
                    }
                }
                ParserState.OSC_ESC -> {
                    parserState = if (ch == '\\') ParserState.NORMAL else ParserState.OSC
                }
                ParserState.CHARSET -> {
                    parserState = ParserState.NORMAL
                }
                ParserState.DCS -> {
                    if (ch == '\u001B') parserState = ParserState.DCS_ESC
                }
                ParserState.DCS_ESC -> {
                    parserState = if (ch == '\\') ParserState.NORMAL else ParserState.DCS
                }
            }
        }
    }

    private fun handleNormal(ch: Char) {
        when (ch) {
            '\u001B' -> parserState = ParserState.ESC
            '\r' -> {
                cursorCol = 0
                pendingWrap = false
            }
            '\n', '\u000B', '\u000C' -> {
                lineFeed()
                pendingWrap = false
            }
            '\b' -> {
                if (cursorCol > 0) cursorCol--
                pendingWrap = false
            }
            '\t' -> {
                pendingWrap = false
                val nextTab = ((cursorCol / 8) + 1) * 8
                cursorCol = nextTab.coerceAtMost(cols - 1)
            }
            '\u0007', '\u0000', '\u000E', '\u000F' -> Unit
            else -> {
                if (ch.code >= 0x20) {
                    putChar(ch)
                }
            }
        }
    }

    private fun handleEsc(ch: Char) {
        when (ch) {
            '[' -> {
                csiBuf.setLength(0)
                parserState = ParserState.CSI
            }
            ']' -> parserState = ParserState.OSC
            'P', '_', '^' -> parserState = ParserState.DCS
            '(', ')', '*', '+' -> parserState = ParserState.CHARSET
            '7' -> {
                savedRow = cursorRow
                savedCol = cursorCol
                savedStyle = style
                parserState = ParserState.NORMAL
            }
            '8' -> {
                cursorRow = savedRow.coerceIn(0, rows - 1)
                cursorCol = savedCol.coerceIn(0, cols - 1)
                style = savedStyle
                pendingWrap = false
                parserState = ParserState.NORMAL
            }
            'D' -> {
                lineFeed()
                parserState = ParserState.NORMAL
            }
            'E' -> {
                cursorCol = 0
                lineFeed()
                parserState = ParserState.NORMAL
            }
            'M' -> {
                reverseIndex()
                parserState = ParserState.NORMAL
            }
            'c' -> {
                grid = newGrid(cols, rows)
                cursorRow = 0
                cursorCol = 0
                pendingWrap = false
                style = CellStyle.Default
                scrollTop = 0
                scrollBottom = rows - 1
                parserState = ParserState.NORMAL
            }
            else -> parserState = ParserState.NORMAL
        }
    }

    private fun handleCsi(ch: Char) {
        if (ch.code in 0x40..0x7E) {
            executeCsi(csiBuf.toString(), ch)
            parserState = ParserState.NORMAL
        } else {
            if (csiBuf.length < 128) csiBuf.append(ch)
        }
    }

    private fun executeCsi(rawParams: String, cmd: Char) {
        val isPrivate = rawParams.startsWith("?")
        val clean = if (isPrivate || rawParams.startsWith(">") || rawParams.startsWith("!")) {
            rawParams.substring(1)
        } else {
            rawParams
        }
        val params = if (clean.isEmpty()) {
            emptyList()
        } else {
            clean.split(';').map { it.toIntOrNull() ?: 0 }
        }
        fun p(index: Int, default: Int): Int {
            val v = params.getOrNull(index) ?: 0
            return if (v == 0) default else v
        }

        if (isPrivate) {
            if (cmd == 'h' || cmd == 'l') {
                val enable = cmd == 'h'
                for (code in params) {
                    when (code) {
                        25 -> cursorVisible = enable
                        47, 1047, 1049 -> switchAltScreen(enable)
                        2004 -> bracketedPaste = enable
                    }
                }
            }
            return
        }

        when (cmd) {
            'A' -> {
                cursorRow = (cursorRow - p(0, 1)).coerceAtLeast(scrollTop)
                pendingWrap = false
            }
            'B', 'e' -> {
                cursorRow = (cursorRow + p(0, 1)).coerceAtMost(scrollBottom)
                pendingWrap = false
            }
            'C', 'a' -> {
                cursorCol = (cursorCol + p(0, 1)).coerceAtMost(cols - 1)
                pendingWrap = false
            }
            'D' -> {
                cursorCol = (cursorCol - p(0, 1)).coerceAtLeast(0)
                pendingWrap = false
            }
            'E' -> {
                cursorRow = (cursorRow + p(0, 1)).coerceAtMost(scrollBottom)
                cursorCol = 0
                pendingWrap = false
            }
            'F' -> {
                cursorRow = (cursorRow - p(0, 1)).coerceAtLeast(scrollTop)
                cursorCol = 0
                pendingWrap = false
            }
            'G', '`' -> {
                cursorCol = (p(0, 1) - 1).coerceIn(0, cols - 1)
                pendingWrap = false
            }
            'H', 'f' -> {
                cursorRow = (p(0, 1) - 1).coerceIn(0, rows - 1)
                cursorCol = (p(1, 1) - 1).coerceIn(0, cols - 1)
                pendingWrap = false
            }
            'd' -> {
                cursorRow = (p(0, 1) - 1).coerceIn(0, rows - 1)
                pendingWrap = false
            }
            'J' -> eraseInDisplay(params.getOrNull(0) ?: 0)
            'K' -> eraseInLine(params.getOrNull(0) ?: 0)
            'L' -> insertLines(p(0, 1))
            'M' -> deleteLines(p(0, 1))
            'P' -> deleteChars(p(0, 1))
            '@' -> insertChars(p(0, 1))
            'X' -> eraseChars(p(0, 1))
            'S' -> scrollUp(p(0, 1))
            'T' -> scrollDown(p(0, 1))
            'r' -> {
                val top = (p(0, 1) - 1).coerceIn(0, rows - 1)
                val bottom = (p(1, rows) - 1).coerceIn(0, rows - 1)
                if (top < bottom) {
                    scrollTop = top
                    scrollBottom = bottom
                } else {
                    scrollTop = 0
                    scrollBottom = rows - 1
                }
                cursorRow = 0
                cursorCol = 0
                pendingWrap = false
            }
            's' -> {
                savedRow = cursorRow
                savedCol = cursorCol
                savedStyle = style
            }
            'u' -> {
                cursorRow = savedRow.coerceIn(0, rows - 1)
                cursorCol = savedCol.coerceIn(0, cols - 1)
                style = savedStyle
                pendingWrap = false
            }
            'm' -> applySgr(if (params.isEmpty()) listOf(0) else params)
        }
    }

    private fun switchAltScreen(enable: Boolean) {
        if (enable == altScreen) return
        if (enable) {
            mainGrid = grid
            mainCursorRow = cursorRow
            mainCursorCol = cursorCol
            mainScrollTop = scrollTop
            mainScrollBottom = scrollBottom
            grid = newGrid(cols, rows)
            cursorRow = 0
            cursorCol = 0
            scrollTop = 0
            scrollBottom = rows - 1
            pendingWrap = false
            altScreen = true
        } else {
            grid = mainGrid?.let { resizeGrid(it, cols, rows) } ?: newGrid(cols, rows)
            mainGrid = null
            cursorRow = mainCursorRow.coerceIn(0, rows - 1)
            cursorCol = mainCursorCol.coerceIn(0, cols - 1)
            scrollTop = mainScrollTop.coerceIn(0, rows - 1)
            scrollBottom = mainScrollBottom.coerceIn(scrollTop, rows - 1)
            pendingWrap = false
            altScreen = false
        }
    }

    private fun putChar(ch: Char) {
        if (pendingWrap) {
            cursorCol = 0
            lineFeed()
            pendingWrap = false
        }
        grid[cursorRow][cursorCol] = Cell(ch, style)
        if (cursorCol == cols - 1) {
            pendingWrap = true
        } else {
            cursorCol++
        }
    }

    private fun lineFeed() {
        if (cursorRow == scrollBottom) {
            scrollUp(1)
        } else if (cursorRow < rows - 1) {
            cursorRow++
        }
    }

    private fun reverseIndex() {
        if (cursorRow == scrollTop) {
            scrollDown(1)
        } else if (cursorRow > 0) {
            cursorRow--
        }
    }

    private fun scrollUp(count: Int) {
        val n = count.coerceIn(1, scrollBottom - scrollTop + 1)
        for (i in 0 until n) {
            if (!altScreen && scrollTop == 0 && scrollBottom == rows - 1) {
                scrollback.addLast(grid[0])
                while (scrollback.size > maxScrollback) scrollback.removeFirst()
            }
            for (r in scrollTop until scrollBottom) {
                grid[r] = grid[r + 1]
            }
            grid[scrollBottom] = blankRow(cols)
        }
    }

    private fun scrollDown(count: Int) {
        val n = count.coerceIn(1, scrollBottom - scrollTop + 1)
        for (i in 0 until n) {
            for (r in scrollBottom downTo scrollTop + 1) {
                grid[r] = grid[r - 1]
            }
            grid[scrollTop] = blankRow(cols)
        }
    }

    private fun insertLines(count: Int) {
        if (cursorRow !in scrollTop..scrollBottom) return
        val n = count.coerceIn(1, scrollBottom - cursorRow + 1)
        for (i in 0 until n) {
            for (r in scrollBottom downTo cursorRow + 1) {
                grid[r] = grid[r - 1]
            }
            grid[cursorRow] = blankRow(cols)
        }
    }

    private fun deleteLines(count: Int) {
        if (cursorRow !in scrollTop..scrollBottom) return
        val n = count.coerceIn(1, scrollBottom - cursorRow + 1)
        for (i in 0 until n) {
            for (r in cursorRow until scrollBottom) {
                grid[r] = grid[r + 1]
            }
            grid[scrollBottom] = blankRow(cols)
        }
    }

    private fun deleteChars(count: Int) {
        val row = grid[cursorRow]
        val n = count.coerceIn(1, cols - cursorCol)
        for (c in cursorCol until cols - n) {
            row[c] = row[c + n]
        }
        for (c in cols - n until cols) {
            row[c] = Cell(' ', style)
        }
    }

    private fun insertChars(count: Int) {
        val row = grid[cursorRow]
        val n = count.coerceIn(1, cols - cursorCol)
        for (c in cols - 1 downTo cursorCol + n) {
            row[c] = row[c - n]
        }
        for (c in cursorCol until cursorCol + n) {
            row[c] = Cell(' ', style)
        }
    }

    private fun eraseChars(count: Int) {
        val row = grid[cursorRow]
        val end = (cursorCol + count).coerceAtMost(cols)
        for (c in cursorCol until end) {
            row[c] = Cell(' ', style)
        }
    }

    private fun eraseInDisplay(mode: Int) {
        when (mode) {
            0 -> {
                eraseInLine(0)
                for (r in cursorRow + 1 until rows) grid[r] = blankRow(cols)
            }
            1 -> {
                for (r in 0 until cursorRow) grid[r] = blankRow(cols)
                eraseInLine(1)
            }
            2 -> {
                for (r in 0 until rows) grid[r] = blankRow(cols)
            }
            3 -> {
                for (r in 0 until rows) grid[r] = blankRow(cols)
                scrollback.clear()
            }
        }
    }

    private fun eraseInLine(mode: Int) {
        val row = grid[cursorRow]
        when (mode) {
            0 -> for (c in cursorCol until cols) row[c] = Cell(' ', CellStyle(bg = style.bg))
            1 -> for (c in 0..cursorCol.coerceAtMost(cols - 1)) row[c] = Cell(' ', CellStyle(bg = style.bg))
            2 -> for (c in 0 until cols) row[c] = Cell(' ', CellStyle(bg = style.bg))
        }
    }

    private fun applySgr(params: List<Int>) {
        var i = 0
        while (i < params.size) {
            when (val code = params[i]) {
                0 -> style = CellStyle.Default
                1 -> style = style.copy(bold = true)
                2 -> style = style.copy(dim = true)
                4 -> style = style.copy(underline = true)
                7 -> style = style.copy(inverse = true)
                22 -> style = style.copy(bold = false, dim = false)
                24 -> style = style.copy(underline = false)
                27 -> style = style.copy(inverse = false)
                in 30..37 -> style = style.copy(fg = ANSI_16[code - 30])
                38 -> {
                    val (color, consumed) = parseExtendedColor(params, i + 1)
                    if (color != null) style = style.copy(fg = color)
                    i += consumed
                }
                39 -> style = style.copy(fg = null)
                in 40..47 -> style = style.copy(bg = ANSI_16[code - 40])
                48 -> {
                    val (color, consumed) = parseExtendedColor(params, i + 1)
                    if (color != null) style = style.copy(bg = color)
                    i += consumed
                }
                49 -> style = style.copy(bg = null)
                in 90..97 -> style = style.copy(fg = ANSI_16[8 + (code - 90)])
                in 100..107 -> style = style.copy(bg = ANSI_16[8 + (code - 100)])
            }
            i++
        }
    }

    private fun parseExtendedColor(params: List<Int>, start: Int): Pair<Color?, Int> {
        val mode = params.getOrNull(start) ?: return null to 0
        return when (mode) {
            5 -> {
                val idx = params.getOrNull(start + 1) ?: return null to 1
                xterm256Color(idx) to 2
            }
            2 -> {
                val r = params.getOrNull(start + 1)?.coerceIn(0, 255) ?: return null to 1
                val g = params.getOrNull(start + 2)?.coerceIn(0, 255) ?: return null to 2
                val b = params.getOrNull(start + 3)?.coerceIn(0, 255) ?: return null to 3
                Color(r, g, b) to 4
            }
            else -> null to 0
        }
    }

    companion object {
        private fun blankRow(cols: Int): Array<Cell> = Array(cols) { Cell() }
        private fun newGrid(cols: Int, rows: Int): Array<Array<Cell>> = Array(rows) { blankRow(cols) }

        private fun resizeGrid(old: Array<Array<Cell>>, newCols: Int, newRows: Int): Array<Array<Cell>> {
            val out = newGrid(newCols, newRows)
            val copyRows = minOf(old.size, newRows)
            for (r in 0 until copyRows) {
                val oldRow = old[r]
                val copyCols = minOf(oldRow.size, newCols)
                for (c in 0 until copyCols) {
                    out[r][c] = oldRow[c]
                }
            }
            return out
        }

        private val ANSI_16 = arrayOf(
            Color(0xFF1E1E24), // Black
            Color(0xFFE06C75), // Red
            Color(0xFF98C379), // Green
            Color(0xFFE5C07B), // Yellow
            Color(0xFF61AFEF), // Blue
            Color(0xFFC678DD), // Magenta
            Color(0xFF56B6C2), // Cyan
            Color(0xFFD0D5DD), // White
            Color(0xFF667085), // Bright Black
            Color(0xFFF97066), // Bright Red
            Color(0xFF6CE9A6), // Bright Green
            Color(0xFFFEC84B), // Bright Yellow
            Color(0xFF84CAFF), // Bright Blue
            Color(0xFFD6BBFB), // Bright Magenta
            Color(0xFF67E3F9), // Bright Cyan
            Color(0xFFFFFFFF), // Bright White
        )

        private fun xterm256Color(index: Int): Color {
            val idx = index.coerceIn(0, 255)
            if (idx < 16) return ANSI_16[idx]
            if (idx >= 232) {
                val level = 8 + (idx - 232) * 10
                return Color(level, level, level)
            }
            val cube = idx - 16
            val r = cube / 36
            val g = (cube / 6) % 6
            val b = cube % 6
            fun component(v: Int) = if (v == 0) 0 else 55 + v * 40
            return Color(component(r), component(g), component(b))
        }
    }
}
