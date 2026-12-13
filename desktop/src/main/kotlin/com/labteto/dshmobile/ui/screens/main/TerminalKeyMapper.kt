package com.labteto.dshmobile.ui.screens.main

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint

/**
 * Pure keyboard-to-VT100 escape sequence mapper for the desktop terminal panel.
 */
internal object TerminalKeyMapper {

    fun isCopyShortcut(event: KeyEvent): Boolean =
        event.isCtrlPressed && event.isShiftPressed && !event.isAltPressed && !event.isMetaPressed && event.key == Key.C

    fun isPasteShortcut(event: KeyEvent): Boolean =
        event.isCtrlPressed && event.isShiftPressed && !event.isAltPressed && !event.isMetaPressed && event.key == Key.V

    fun handleKeyEvent(
        event: KeyEvent,
        writable: Boolean,
        onCopy: (() -> Unit)? = null,
        onPaste: () -> Unit,
        onSend: (String) -> Unit,
    ): Boolean {
        if (event.type != KeyEventType.KeyDown) return false
        val ctrl = event.isCtrlPressed
        val shift = event.isShiftPressed
        val alt = event.isAltPressed
        val meta = event.isMetaPressed

        // Ctrl+Shift+C copies selected terminal text (delegated to SelectionContainer when onCopy is null).
        if (isCopyShortcut(event)) {
            if (onCopy != null) {
                onCopy()
                return true
            }
            return false
        }
        // Ctrl+Shift+V pastes clipboard content; plain Ctrl+V is forwarded to the terminal as 0x16.
        if (isPasteShortcut(event)) {
            if (writable) onPaste()
            return true
        }

        if (!writable) return false

        val sequence = mapKeyToVtSequence(
            key = event.key,
            utf16CodePoint = event.utf16CodePoint,
            ctrl = ctrl,
            shift = shift,
            alt = alt,
            meta = meta,
        ) ?: return false
        onSend(sequence)
        return true
    }

    fun mapKeyToVtSequence(
        key: Key,
        utf16CodePoint: Int,
        ctrl: Boolean,
        shift: Boolean,
        alt: Boolean,
        meta: Boolean,
    ): String? {
        val special = when (key) {
            Key.Enter, Key.NumPadEnter -> "\r"
            Key.Backspace -> "\u007F"
            Key.Tab -> if (shift) "\u001B[Z" else "\t"
            Key.Escape -> "\u001B"
            Key.DirectionUp -> "\u001B[A"
            Key.DirectionDown -> "\u001B[B"
            Key.DirectionRight -> "\u001B[C"
            Key.DirectionLeft -> "\u001B[D"
            Key.MoveHome -> "\u001B[H"
            Key.MoveEnd -> "\u001B[F"
            Key.PageUp -> "\u001B[5~"
            Key.PageDown -> "\u001B[6~"
            Key.Delete -> "\u001B[3~"
            Key.Insert -> "\u001B[2~"
            Key.F1 -> "\u001BOP"
            Key.F2 -> "\u001BOQ"
            Key.F3 -> "\u001BOR"
            Key.F4 -> "\u001BOS"
            Key.F5 -> "\u001B[15~"
            Key.F6 -> "\u001B[17~"
            Key.F7 -> "\u001B[18~"
            Key.F8 -> "\u001B[19~"
            Key.F9 -> "\u001B[20~"
            Key.F10 -> "\u001B[21~"
            Key.F11 -> "\u001B[23~"
            Key.F12 -> "\u001B[24~"
            else -> null
        }
        if (special != null) return special

        if (ctrl && !alt && !meta) {
            ctrlKeyToAscii(key)?.let { return it.toChar().toString() }
        }

        if (!ctrl && !meta && utf16CodePoint >= 0x20 && utf16CodePoint != 0xFFFF) {
            val text = String(Character.toChars(utf16CodePoint))
            return if (alt) "\u001B$text" else text
        }
        return null
    }

    internal fun ctrlKeyToAscii(key: Key): Int? = when (key) {
        Key.A -> 1
        Key.B -> 2
        Key.C -> 3
        Key.D -> 4
        Key.E -> 5
        Key.F -> 6
        Key.G -> 7
        Key.H -> 8
        Key.I -> 9
        Key.J -> 10
        Key.K -> 11
        Key.L -> 12
        Key.M -> 13
        Key.N -> 14
        Key.O -> 15
        Key.P -> 16
        Key.Q -> 17
        Key.R -> 18
        Key.S -> 19
        Key.T -> 20
        Key.U -> 21
        Key.V -> 22
        Key.W -> 23
        Key.X -> 24
        Key.Y -> 25
        Key.Z -> 26
        Key.LeftBracket -> 27
        Key.Backslash -> 28
        Key.RightBracket -> 29
        else -> null
    }
}
