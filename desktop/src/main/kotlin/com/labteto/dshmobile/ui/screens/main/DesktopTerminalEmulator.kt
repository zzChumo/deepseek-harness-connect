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
import java.util.WeakHashMap

/**
 * Thread-safe Compose adapter over [VtScreenBuffer] with an immutable-row [AnnotatedString] cache
 * for scrollback lines so appending output only rebuilds the active viewport rows instead of
 * re-styling thousands of scrollback lines on every frame.
 */
internal class DesktopTerminalEmulator(
    initialCols: Int = 80,
    initialRows: Int = 24,
    maxScrollback: Int = 2000,
) {
    private val lock = Any()
    private val buffer = VtScreenBuffer(initialCols, initialRows, maxScrollback)

    private var cachedFg: Color? = null
    private var cachedBg: Color? = null
    // WeakHashMap keyed by row array identity (Array<Cell> uses reference equality), automatically
    // dropping evicted scrollback lines once VtScreenBuffer removes them.
    private val scrollbackCache = WeakHashMap<Array<VtScreenBuffer.Cell>, AnnotatedString>()

    var revision by mutableIntStateOf(0)
        private set

    val cols: Int get() = synchronized(lock) { buffer.cols }
    val rows: Int get() = synchronized(lock) { buffer.rows }
    val bracketedPaste: Boolean get() = synchronized(lock) { buffer.bracketedPaste }

    fun resetAndWrite(newCols: Int, newRows: Int, screen: String) {
        synchronized(lock) {
            buffer.resetAndWrite(newCols, newRows, screen)
            scrollbackCache.clear()
        }
        revision++
    }

    fun write(data: String) {
        if (data.isEmpty()) return
        synchronized(lock) {
            buffer.write(data)
        }
        revision++
    }

    fun resize(newCols: Int, newRows: Int) {
        val changed = synchronized(lock) { buffer.resize(newCols, newRows) }
        if (changed) revision++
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
        if (cachedFg != defaultFg || cachedBg != defaultBg) {
            scrollbackCache.clear()
            cachedFg = defaultFg
            cachedBg = defaultBg
        }
        val historyCount = if (buffer.altScreen) 0 else buffer.scrollback.size
        val out = ArrayList<AnnotatedString>(historyCount + buffer.rows)
        if (!buffer.altScreen) {
            for (row in buffer.scrollback) {
                val cached = scrollbackCache.getOrPut(row) {
                    buildLine(row, -1, defaultFg, defaultBg, cursorBg, cursorFg)
                }
                out.add(cached)
            }
        }
        val activeCursorRow = if (showCursor && buffer.cursorVisible) buffer.cursorRow else -1
        for (r in 0 until buffer.rows) {
            val activeCursorCol = if (r == activeCursorRow) buffer.cursorCol.coerceIn(0, buffer.cols - 1) else -1
            out.add(buildLine(buffer.grid[r], activeCursorCol, defaultFg, defaultBg, cursorBg, cursorFg))
        }
        RenderedScreen(
            lines = out,
            cursorLineIndex = historyCount + buffer.cursorRow,
            isAltScreen = buffer.altScreen,
        )
    }

    fun plainText(): String = synchronized(lock) { buffer.plainText() }

    private fun buildLine(
        row: Array<VtScreenBuffer.Cell>,
        cursorColIdx: Int,
        defaultFg: Color,
        defaultBg: Color,
        cursorBg: Color,
        cursorFg: Color,
    ): AnnotatedString {
        var lastNonBlank = row.size - 1
        while (lastNonBlank >= 0) {
            val cell = row[lastNonBlank]
            if (cell.ch != ' ' || cell.style.bgArgb != null || cell.style.inverse || lastNonBlank == cursorColIdx) break
            lastNonBlank--
        }
        val length = maxOf(lastNonBlank + 1, if (cursorColIdx >= 0) cursorColIdx + 1 else 0)
        if (length == 0) return AnnotatedString(" ")
        return buildAnnotatedString {
            var runStart = 0
            var runStyle: SpanStyle? = null
            for (i in 0 until length) {
                val cell = if (i < row.size) row[i] else VtScreenBuffer.Cell()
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
                append(cell.ch)
            }
            runStyle?.let { addStyle(it, runStart, length) }
        }
    }

    private fun cellStyleToSpan(
        st: VtScreenBuffer.CellStyle,
        defaultFg: Color,
        defaultBg: Color,
    ): SpanStyle? {
        if (st == VtScreenBuffer.CellStyle.Default) return null
        val fgColor = st.fgArgb?.let(::Color)
        val bgColor = st.bgArgb?.let(::Color)
        val rawFg = fgColor ?: defaultFg
        val rawBg = bgColor ?: Color.Transparent
        val fg = if (st.inverse) (bgColor ?: defaultBg) else if (st.dim) rawFg.copy(alpha = 0.65f) else rawFg
        val bg = if (st.inverse) (fgColor ?: defaultFg) else rawBg
        return SpanStyle(
            color = fg,
            background = bg,
            fontWeight = if (st.bold) FontWeight.Bold else null,
            textDecoration = if (st.underline) TextDecoration.Underline else null,
        )
    }
}
