package com.labteto.dshmobile.ui.screens.main

import androidx.compose.runtime.Stable

/*
 * Up and Down in the message box walk back through what the reader already sent, the way a shell's
 * history does with the same two keys.
 *
 * Two rules keep it out of the way of editing, which is what a message box is for:
 *
 *  - A caret that still has somewhere to go inside the draft goes there first. On a multi-line
 *    draft Up and Down are line movement until the caret has reached the very first or very last
 *    line; only then does the key reach the history behind the draft.
 *  - Whatever was being typed is kept, whole, until the reader comes back for it. Walking up into
 *    the history and then down past the newest message puts that draft back as it was — the same
 *    text, the same chips, the same caret — rather than leaving the reader with the oldest message
 *    they looked at.
 */

/** What one Up or Down press means. */
sealed interface ComposerHistoryMove {
    /** The field keeps the key: there is a line to move to, or nothing to show that way. */
    data object None : ComposerHistoryMove

    /** Show entry [index] of the history, oldest at 0. */
    data class Show(val index: Int) : ComposerHistoryMove

    /** Back past the newest message: the draft that was being edited. */
    data object Restore : ComposerHistoryMove
}

/**
 * Decides what Up ([up]) or Down does with the caret at [caret] in [text].
 *
 * [entries] is how many messages there are to walk, [index] where the reader is now (null while the
 * field holds their own draft rather than a message), and [collapsed] false when something is
 * selected — a selection means the reader is editing, and Up and Down are the field's.
 *
 * The line test is on hard breaks rather than the lines the field wrapped: a press at the end of a
 * paragraph that happens to wrap still belongs to the history, and a virtual line is not somewhere
 * the reader can put a caret on purpose.
 */
fun decideComposerHistory(
    up: Boolean,
    text: String,
    caret: Int,
    collapsed: Boolean,
    entries: Int,
    index: Int?,
): ComposerHistoryMove {
    if (!collapsed) return ComposerHistoryMove.None
    val at = caret.coerceIn(0, text.length)
    if (up) {
        // A line above the caret: Up belongs to the field, however much history lies behind it.
        if (text.lastIndexOf('\n', at - 1) >= 0) return ComposerHistoryMove.None
        return when {
            entries == 0 -> ComposerHistoryMove.None
            index == null -> ComposerHistoryMove.Show(entries - 1)
            index > 0 -> ComposerHistoryMove.Show(index - 1)
            // The oldest message is already on screen; the key has nothing left to do.
            else -> ComposerHistoryMove.None
        }
    }
    // A line below the caret: the field moves down into it.
    if (text.indexOf('\n', at) >= 0) return ComposerHistoryMove.None
    return when {
        index == null -> ComposerHistoryMove.None
        index < entries - 1 -> ComposerHistoryMove.Show(index + 1)
        else -> ComposerHistoryMove.Restore
    }
}

/**
 * Where the reader is in that walk, and the draft they left behind when they started it.
 *
 * Owned by the screen rather than the field, because putting a step back needs the whole draft —
 * the text, the caret and the `@` chips — and only the screen holds all three ([apply]).
 *
 * [entries] is read when a key arrives rather than kept: the conversation is rebuilt on every frame
 * of a turn, and a list rebuilt with it would be recomputed for a key nobody pressed.
 */
@Stable
class ComposerHistorySession(
    private val entries: () -> List<String>,
    private val apply: (draft: SavedComposer, caret: Int) -> Unit,
) {
    /** The message being shown, or null while the field holds the reader's own draft. */
    var index: Int? = null
        private set

    private var saved: SavedComposer? = null
    private var savedCaret: Int = 0

    /**
     * Acts on an Up ([up]) or Down press; true when the key was ours.
     *
     * [text], [caret] and [references] describe the draft as the field has it right now, and are
     * what gets put back when the reader walks past the newest message again.
     */
    fun handle(
        up: Boolean,
        text: String,
        caret: Int,
        collapsed: Boolean,
        references: List<DraftReference>,
    ): Boolean {
        val messages = entries()
        val here = index
        // The conversation moved under the walk (a rewind, another client's prompt): the position
        // no longer names a message, so the reader is back in their own draft.
        if (here != null && here >= messages.size) reset()
        return when (val move = decideComposerHistory(up, text, caret, collapsed, messages.size, index)) {
            ComposerHistoryMove.None -> false
            is ComposerHistoryMove.Show -> {
                if (index == null) {
                    saved = SavedComposer(text, references)
                    savedCaret = caret
                }
                index = move.index
                val message = messages[move.index]
                apply(SavedComposer(message), message.length)
                true
            }
            ComposerHistoryMove.Restore -> {
                val draft = saved
                if (draft == null) {
                    reset()
                    false
                } else {
                    index = null
                    saved = null
                    val at = savedCaret
                    savedCaret = 0
                    apply(draft, at)
                    true
                }
            }
        }
    }

    /** Forget the walk, and the draft it was holding: what a send does to it. */
    fun reset() {
        index = null
        saved = null
        savedCaret = 0
    }
}
