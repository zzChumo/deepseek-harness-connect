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
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.channels.Channel

/**
 * Thread-safe Compose adapter over [VtScreenBuffer] with:
 * - an immutable-row [AnnotatedString] cache for scrollback lines,
 * - a [SpanStyle] lookup cache keyed by [VtScreenBuffer.CellStyle] (skipping repeated allocations
 *   across runs of same-styled characters), and
 * - conflated change signaling (`updates`) so burst terminal output can be coalesced to ~40 fps
 *   in the UI while keeping single-keystroke latency at 0 ms.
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
    // WeakHashMap keyed by Row reference identity: evicted scrollback lines are reclaimed automatically.
    private val scrollbackCache = WeakHashMap<VtScreenBuffer.Row, AnnotatedString>()
    private val spanCache = HashMap<VtScreenBuffer.CellStyle, SpanStyle>(32)

    private val rawVersion = AtomicInteger(0)
    internal val updates = Channel<Unit>(Channel.CONFLATED)

    var revision by mutableIntStateOf(0)
        private set

    val cols: Int get() = synchronized(lock) { buffer.cols }
    val rows: Int get() = synchronized(lock) { buffer.rows }
    val bracketedPaste: Boolean get() = synchronized(lock) { buffer.bracketedPaste }

    /** Publishes the latest [buffer] mutation to Compose observers. Called from a coalescing collector. */
    fun publishRevision() {
        val next = rawVersion.get()
        if (revision != next) {
            revision = next
        }
    }

    private fun markDirty() {
        rawVersion.incrementAndGet()
        updates.trySend(Unit)
    }

    fun resetAndWrite(newCols: Int, newRows: Int, screen: String) {
        synchronized(lock) {
            buffer.resetAndWrite(newCols, newRows, screen)
            scrollbackCache.clear()
        }
        markDirty()
    }

    fun write(data: String) {
        if (data.isEmpty()) return
        synchronized(lock) {
            buffer.write(data)
        }
        markDirty()
    }

    fun resize(newCols: Int, newRows: Int) {
        val changed = synchronized(lock) { buffer.resize(newCols, newRows) }
        if (changed) markDirty()
    }

    data class RenderedScreen(
        val lines: List<AnnotatedString>,
        val cursorLineIndex: Int,
        val cursorRow: Int,
        val cursorCol: Int,
        val cursorVisible: Boolean,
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
            spanCache.clear()
            cachedFg = defaultFg
            cachedBg = defaultBg
        }
        val historyCount = if (buffer.altScreen) 0 else buffer.scrollback.size
        val out = ArrayList<AnnotatedString>(historyCount + buffer.rows)
        val cursorSpan = if (showCursor && buffer.cursorVisible) {
            SpanStyle(color = cursorFg, background = cursorBg, fontWeight = FontWeight.SemiBold)
        } else {
            null
        }
        if (!buffer.altScreen) {
            for (row in buffer.scrollback) {
                val cached = scrollbackCache.getOrPut(row) {
                    buildLine(row, -1, defaultFg, defaultBg, null)
                }
                out.add(cached)
            }
        }
        val activeCursorRow = if (cursorSpan != null) buffer.cursorRow else -1
        for (r in 0 until buffer.rows) {
            val activeCursorCol = if (r == activeCursorRow) buffer.cursorCol.coerceIn(0, buffer.cols - 1) else -1
            out.add(buildLine(buffer.grid[r], activeCursorCol, defaultFg, defaultBg, cursorSpan))
        }
        RenderedScreen(
            lines = out,
            cursorLineIndex = historyCount + buffer.cursorRow,
            cursorRow = buffer.cursorRow,
            cursorCol = buffer.cursorCol,
            cursorVisible = buffer.cursorVisible,
            isAltScreen = buffer.altScreen,
        )
    }

    fun plainText(): String = synchronized(lock) { buffer.plainText() }

    private fun buildLine(
        row: VtScreenBuffer.Row,
        cursorColIdx: Int,
        defaultFg: Color,
        defaultBg: Color,
        cursorSpan: SpanStyle?,
    ): AnnotatedString {
        val chars = row.chars
        val styles = row.styles
        var lastNonBlank = chars.size - 1
        while (lastNonBlank >= 0) {
            val st = styles?.get(lastNonBlank) ?: VtScreenBuffer.CellStyle.Default
            if (chars[lastNonBlank] != ' ' || st.bgArgb != null || st.inverse || lastNonBlank == cursorColIdx) break
            lastNonBlank--
        }
        val length = maxOf(lastNonBlank + 1, if (cursorColIdx >= 0) cursorColIdx + 1 else 0)
        if (length == 0) return BLANK_LINE
        // Fast path: completely unstyled row with no cursor on it.
        if (styles == null && cursorColIdx < 0) {
            return AnnotatedString(String(chars, 0, length))
        }
        return buildAnnotatedString {
            var runStart = 0
            var runStyle: SpanStyle? = null
            var prevCellStyle: VtScreenBuffer.CellStyle? = null
            var prevWasCursor = false
            for (i in 0 until length) {
                val isCursor = i == cursorColIdx && cursorSpan != null
                val rawCh = if (i < chars.size) chars[i] else ' '
                val cellStyle = if (i < chars.size) (styles?.get(i) ?: VtScreenBuffer.CellStyle.Default) else VtScreenBuffer.CellStyle.Default
                // Skia's Paragraph skips painting SpanStyle.background on trailing ASCII spaces
                // (U+0020). Substituting NBSP (U+00A0) for space cells with a painted background
                // (the cursor block, or bg-colored/inverse spaces) keeps monospace cell width
                // intact while ensuring Skia actually renders the highlight.
                val hasBg = isCursor || cellStyle.bgArgb != null || cellStyle.inverse
                val ch = if (rawCh == ' ' && hasBg) '\u00A0' else rawCh
                if (i == 0) {
                    runStyle = if (isCursor) cursorSpan else cellStyleToSpan(cellStyle, defaultFg, defaultBg)
                    prevCellStyle = cellStyle
                    prevWasCursor = isCursor
                } else if (isCursor != prevWasCursor || (!isCursor && cellStyle !== prevCellStyle && cellStyle != prevCellStyle)) {
                    val span = if (isCursor) cursorSpan else cellStyleToSpan(cellStyle, defaultFg, defaultBg)
                    if (span != runStyle) {
                        runStyle?.let { addStyle(it, runStart, i) }
                        runStart = i
                        runStyle = span
                    }
                    prevCellStyle = cellStyle
                    prevWasCursor = isCursor
                }
                append(ch)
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
        spanCache[st]?.let { return it }
        val fgColor = st.fgArgb?.let(::Color)
        val bgColor = st.bgArgb?.let(::Color)
        val rawFg = fgColor ?: defaultFg
        val rawBg = bgColor ?: Color.Transparent
        val fg = if (st.inverse) (bgColor ?: defaultBg) else if (st.dim) rawFg.copy(alpha = 0.65f) else rawFg
        val bg = if (st.inverse) (fgColor ?: defaultFg) else rawBg
        val built = SpanStyle(
            color = fg,
            background = bg,
            fontWeight = if (st.bold) FontWeight.Bold else null,
            textDecoration = if (st.underline) TextDecoration.Underline else null,
        )
        if (spanCache.size < MAX_SPAN_CACHE) {
            spanCache[st] = built
        }
        return built
    }

    private companion object {
        val BLANK_LINE = AnnotatedString(" ")
        const val MAX_SPAN_CACHE = 256
    }
}
