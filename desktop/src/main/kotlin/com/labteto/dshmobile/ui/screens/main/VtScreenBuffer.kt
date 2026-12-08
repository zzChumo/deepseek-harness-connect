package com.labteto.dshmobile.ui.screens.main

import java.util.ArrayDeque

/**
 * Pure-JVM VT100 / xterm-256color screen buffer and ANSI escape sequence parser (zero Compose
 * dependencies so the entire state machine is directly unit-testable headlessly).
 *
 * Colors are stored as nullable 32-bit ARGB ints (`0xAARRGGBB`) so rendering layers can map them to
 * Compose `Color` or any other target.
 */
internal class VtScreenBuffer(
    initialCols: Int = 80,
    initialRows: Int = 24,
    private val maxScrollback: Int = 2000,
) {
    data class CellStyle(
        val fgArgb: Int? = null,
        val bgArgb: Int? = null,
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

    var cols: Int = initialCols.coerceIn(2, 500)
        private set
    var rows: Int = initialRows.coerceIn(1, 200)
        private set

    var bracketedPaste: Boolean = false
        private set
    var cursorVisible: Boolean = true
        private set
    var altScreen: Boolean = false
        private set
    var cursorRow: Int = 0
        private set
    var cursorCol: Int = 0
        private set

    internal var grid: Array<Array<Cell>> = newGrid(cols, rows)
        private set
    internal val scrollback = ArrayDeque<Array<Cell>>()

    private var pendingWrap = false
    private var style = CellStyle.Default
    private var scrollTop = 0
    private var scrollBottom = rows - 1

    private var savedRow = 0
    private var savedCol = 0
    private var savedStyle = CellStyle.Default

    private var mainGrid: Array<Array<Cell>>? = null
    private var mainCursorRow = 0
    private var mainCursorCol = 0
    private var mainScrollTop = 0
    private var mainScrollBottom = rows - 1

    private var parserState = ParserState.NORMAL
    private val csiBuf = StringBuilder(32)

    fun resetAndWrite(newCols: Int, newRows: Int, screen: String) {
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
        feed(screen)
    }

    fun write(data: String) {
        if (data.isEmpty()) return
        feed(data)
    }

    fun resize(newCols: Int, newRows: Int): Boolean {
        val c = newCols.coerceIn(2, 500)
        val r = newRows.coerceIn(1, 200)
        if (c == cols && r == rows) return false
        grid = resizeGrid(grid, c, r)
        mainGrid = mainGrid?.let { resizeGrid(it, c, r) }
        cols = c
        rows = r
        scrollTop = 0
        scrollBottom = rows - 1
        cursorRow = cursorRow.coerceIn(0, rows - 1)
        cursorCol = cursorCol.coerceIn(0, cols - 1)
        pendingWrap = false
        return true
    }

    fun plainText(): String {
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
        return sb.toString().trimEnd()
    }

    fun rowText(rowIndex: Int): String = rowToTrimmedString(grid[rowIndex])

    private fun rowToTrimmedString(row: Array<Cell>): String {
        var last = row.size - 1
        while (last >= 0 && row[last].ch == ' ') last--
        if (last < 0) return ""
        val chars = CharArray(last + 1) { row[it].ch }
        return String(chars)
    }

    // ---- VT100 / ANSI parser ---------------------------------------------------------------

    private fun feed(text: String) {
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
                ParserState.CHARSET -> parserState = ParserState.NORMAL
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
                if (ch.code >= 0x20) putChar(ch)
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
        } else if (csiBuf.length < 128) {
            csiBuf.append(ch)
        }
    }

    private fun executeCsi(rawParams: String, cmd: Char) {
        val isPrivate = rawParams.startsWith("?")
        val clean = if (isPrivate || rawParams.startsWith(">") || rawParams.startsWith("!")) {
            rawParams.substring(1)
        } else {
            rawParams
        }
        val params = if (clean.isEmpty()) emptyList() else clean.split(';').map { it.toIntOrNull() ?: 0 }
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
        for (c in cursorCol until cols - n) row[c] = row[c + n]
        for (c in cols - n until cols) row[c] = Cell(' ', style)
    }

    private fun insertChars(count: Int) {
        val row = grid[cursorRow]
        val n = count.coerceIn(1, cols - cursorCol)
        for (c in cols - 1 downTo cursorCol + n) row[c] = row[c - n]
        for (c in cursorCol until cursorCol + n) row[c] = Cell(' ', style)
    }

    private fun eraseChars(count: Int) {
        val row = grid[cursorRow]
        val end = (cursorCol + count).coerceAtMost(cols)
        for (c in cursorCol until end) row[c] = Cell(' ', style)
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
            0 -> for (c in cursorCol until cols) row[c] = Cell(' ', CellStyle(bgArgb = style.bgArgb))
            1 -> for (c in 0..cursorCol.coerceAtMost(cols - 1)) row[c] = Cell(' ', CellStyle(bgArgb = style.bgArgb))
            2 -> for (c in 0 until cols) row[c] = Cell(' ', CellStyle(bgArgb = style.bgArgb))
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
                in 30..37 -> style = style.copy(fgArgb = ANSI_16_ARGB[code - 30])
                38 -> {
                    val (color, consumed) = parseExtendedColor(params, i + 1)
                    if (color != null) style = style.copy(fgArgb = color)
                    i += consumed
                }
                39 -> style = style.copy(fgArgb = null)
                in 40..47 -> style = style.copy(bgArgb = ANSI_16_ARGB[code - 40])
                48 -> {
                    val (color, consumed) = parseExtendedColor(params, i + 1)
                    if (color != null) style = style.copy(bgArgb = color)
                    i += consumed
                }
                49 -> style = style.copy(bgArgb = null)
                in 90..97 -> style = style.copy(fgArgb = ANSI_16_ARGB[8 + (code - 90)])
                in 100..107 -> style = style.copy(bgArgb = ANSI_16_ARGB[8 + (code - 100)])
            }
            i++
        }
    }

    private fun parseExtendedColor(params: List<Int>, start: Int): Pair<Int?, Int> {
        val mode = params.getOrNull(start) ?: return null to 0
        return when (mode) {
            5 -> {
                val idx = params.getOrNull(start + 1) ?: return null to 1
                xterm256Argb(idx) to 2
            }
            2 -> {
                val r = params.getOrNull(start + 1)?.coerceIn(0, 255) ?: return null to 1
                val g = params.getOrNull(start + 2)?.coerceIn(0, 255) ?: return null to 2
                val b = params.getOrNull(start + 3)?.coerceIn(0, 255) ?: return null to 3
                argb(r, g, b) to 4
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

        internal fun argb(r: Int, g: Int, b: Int): Int =
            (0xFF shl 24) or ((r and 0xFF) shl 16) or ((g and 0xFF) shl 8) or (b and 0xFF)

        internal val ANSI_16_ARGB = intArrayOf(
            0xFF1E1E24.toInt(), // Black
            0xFFE06C75.toInt(), // Red
            0xFF98C379.toInt(), // Green
            0xFFE5C07B.toInt(), // Yellow
            0xFF61AFEF.toInt(), // Blue
            0xFFC678DD.toInt(), // Magenta
            0xFF56B6C2.toInt(), // Cyan
            0xFFD0D5DD.toInt(), // White
            0xFF667085.toInt(), // Bright Black
            0xFFF97066.toInt(), // Bright Red
            0xFF6CE9A6.toInt(), // Bright Green
            0xFFFEC84B.toInt(), // Bright Yellow
            0xFF84CAFF.toInt(), // Bright Blue
            0xFFD6BBFB.toInt(), // Bright Magenta
            0xFF67E3F9.toInt(), // Bright Cyan
            0xFFFFFFFF.toInt(), // Bright White
        )

        internal fun xterm256Argb(index: Int): Int {
            val idx = index.coerceIn(0, 255)
            if (idx < 16) return ANSI_16_ARGB[idx]
            if (idx >= 232) {
                val level = 8 + (idx - 232) * 10
                return argb(level, level, level)
            }
            val cube = idx - 16
            val r = cube / 36
            val g = (cube / 6) % 6
            val b = cube % 6
            fun component(v: Int) = if (v == 0) 0 else 55 + v * 40
            return argb(component(r), component(g), component(b))
        }
    }
}
