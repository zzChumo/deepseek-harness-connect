package com.labteto.dshmobile.ui.screens.main

import com.labteto.dshmobile.core.session.ChatBlock
import com.labteto.dshmobile.core.session.ChatNode
import com.labteto.dshmobile.core.session.TurnStartNode
import com.labteto.dshmobile.core.session.UserMessageNode
import com.labteto.dshmobile.testing.assertEquals
import com.labteto.dshmobile.testing.assertFalse
import com.labteto.dshmobile.testing.assertNull
import com.labteto.dshmobile.testing.assertTrue
import kotlin.test.Test

/**
 * Up and Down in the message box: the field's own caret movement first, and the messages already
 * sent once there is nowhere left inside the draft for the caret to go.
 *
 * The habit being copied is the shell's, and editing is what it must not get in the way of, so both
 * halves are pinned here: a multi-line draft is never jumped away from mid-edit, and a draft being
 * typed is never lost to a walk through the history.
 */
class ComposerHistoryTest {

    private fun move(
        up: Boolean,
        text: String,
        caret: Int = text.length,
        collapsed: Boolean = true,
        entries: Int = 2,
        index: Int? = null,
    ) = decideComposerHistory(up, text, caret, collapsed, entries, index)

    // ---- The field first ---------------------------------------------------------------------

    @Test fun upInTheMiddleOfAMultiLineDraftIsTheFields() {
        // Caret at the end of the second line: there is a line above it to move into.
        assertEquals(ComposerHistoryMove.None, move(up = true, text = "first\nsecond\nthird", caret = 12))
    }

    @Test fun downWithALineBelowIsTheFields() {
        assertEquals(ComposerHistoryMove.None, move(up = false, text = "first\nsecond\nthird", caret = 6))
    }

    @Test fun upOnTheFirstLineReachesTheHistory() {
        assertEquals(ComposerHistoryMove.Show(1), move(up = true, text = "first\nsecond", caret = 3))
        assertEquals(ComposerHistoryMove.Show(1), move(up = true, text = "first\nsecond", caret = 0))
    }

    @Test fun downOnTheLastLineReachesTheHistory() {
        assertEquals(ComposerHistoryMove.Show(1), move(up = false, text = "first\nsecond", caret = 14, index = 0))
        assertEquals(ComposerHistoryMove.Restore, move(up = false, text = "first\nsecond", caret = 12, index = 1))
    }

    @Test fun aSelectionIsAlwaysTheFields() {
        // Selecting text with Shift+Up is editing, whatever line the caret happens to be on.
        assertEquals(ComposerHistoryMove.None, move(up = true, text = "short", caret = 2, collapsed = false))
        assertEquals(ComposerHistoryMove.None, move(up = false, text = "short", caret = 2, collapsed = false, index = 1))
    }

    // ---- The walk ----------------------------------------------------------------------------

    @Test fun upFromTheOwnDraftShowsTheNewestMessage() {
        assertEquals(ComposerHistoryMove.Show(2), move(up = true, text = "", caret = 0, entries = 3))
    }

    @Test fun upWalksTowardsTheOldestAndStops() {
        assertEquals(ComposerHistoryMove.Show(1), move(up = true, text = "three", entries = 3, index = 2))
        assertEquals(ComposerHistoryMove.Show(0), move(up = true, text = "two", entries = 3, index = 1))
        assertEquals(ComposerHistoryMove.None, move(up = true, text = "one", entries = 3, index = 0))
    }

    @Test fun downWalksBackAndEndsAtTheDraft() {
        assertEquals(ComposerHistoryMove.Show(1), move(up = false, text = "one", entries = 3, index = 0))
        assertEquals(ComposerHistoryMove.Show(2), move(up = false, text = "two", entries = 3, index = 1))
        assertEquals(ComposerHistoryMove.Restore, move(up = false, text = "three", entries = 3, index = 2))
    }

    @Test fun nothingToWalkToLeavesBothKeysToTheField() {
        assertEquals(ComposerHistoryMove.None, move(up = true, text = "", caret = 0, entries = 0))
        assertEquals(ComposerHistoryMove.None, move(up = false, text = "", caret = 0, entries = 0))
        // In the own draft, Down is the end of the box, not the start of a walk.
        assertEquals(ComposerHistoryMove.None, move(up = false, text = "typing", entries = 3))
    }

    @Test fun anOutOfRangeCaretIsClampedRatherThanCrashing() {
        assertEquals(ComposerHistoryMove.Show(1), move(up = true, text = "abc", caret = 99, entries = 2))
        assertEquals(ComposerHistoryMove.None, move(up = false, text = "abc", caret = -5, entries = 2))
    }

    // ---- The draft the walk started from -----------------------------------------------------

    private val chip = DraftReference(0, 5, "@src/", "src/main.kt", "file", "src/main.kt")

    /** A session over a history that the test can replace, and the drafts it hands back. */
    private fun session(messages: List<String>, applied: MutableList<Pair<String, Int>>) =
        ComposerHistorySession(entries = { messages }, apply = { draft, at -> applied.add(draft.text to at) })

    @Test fun walkingUpAndBackDownReturnsTheDraftUntouched() {
        val applied = mutableListOf<Pair<String, Int>>()
        val history = session(listOf("oldest", "newest"), applied)

        assertTrue(
            history.handle(up = true, text = "@src/ half-written", caret = 7, collapsed = true, references = listOf(chip)),
        )
        assertEquals("newest" to 6, applied.last())
        assertEquals(1, history.index)

        assertTrue(history.handle(up = true, text = "newest", caret = 6, collapsed = true, references = emptyList()))
        assertEquals("oldest" to 6, applied.last())
        assertEquals(0, history.index)

        // Down twice: past the newest message is the draft the walk started from, at its caret.
        assertTrue(history.handle(up = false, text = "oldest", caret = 6, collapsed = true, references = emptyList()))
        assertTrue(history.handle(up = false, text = "newest", caret = 6, collapsed = true, references = emptyList()))
        assertEquals("@src/ half-written" to 7, applied.last())
        assertNull(history.index)
    }

    @Test fun theSavedDraftIsHandedBackWithItsChips() {
        // `ComposerDraft.restore` writes this snapshot; the session must not strip it on the way.
        val applied = mutableListOf<Pair<String, Int>>()
        var handedBack: SavedComposer? = null
        val history = ComposerHistorySession(
            entries = { listOf("a message") },
            apply = { draft, at ->
                applied.add(draft.text to at)
                handedBack = draft
            },
        )
        history.handle(up = true, text = "@src/ draft", caret = 7, collapsed = true, references = listOf(chip))
        history.handle(up = false, text = "a message", caret = 9, collapsed = true, references = emptyList())
        assertEquals(listOf(chip), handedBack?.references)
        assertEquals("@src/ draft", handedBack?.text)
    }

    @Test fun aKeyTheFieldOwnsIsNotSwallowed() {
        val applied = mutableListOf<Pair<String, Int>>()
        val history = session(listOf("m"), applied)
        // A caret with a line above it: the field moves the caret, the history does not move at all.
        assertFalse(
            history.handle(up = true, text = "line one\nline two", caret = 12, collapsed = true, references = emptyList()),
        )
        assertTrue(applied.isEmpty())
        assertFalse(history.handle(up = true, text = "", caret = 0, collapsed = false, references = emptyList()))
        assertNull(history.index)
    }

    @Test fun sendingForgetsTheWalk() {
        val applied = mutableListOf<Pair<String, Int>>()
        val history = session(listOf("m"), applied)
        history.handle(up = true, text = "draft", caret = 5, collapsed = true, references = emptyList())
        assertEquals(0, history.index)

        history.reset()

        assertNull(history.index)
        // Nothing to walk back to any more: Down is the field's, not a restore of a sent draft.
        assertFalse(history.handle(up = false, text = "m", caret = 1, collapsed = true, references = emptyList()))
        assertEquals(1, applied.size)
    }

    @Test fun aHistoryThatShrankUnderTheWalkStartsOver() {
        // A rewind, or another client's prompt: the index no longer names a message, so the walk
        // starts again at the newest one instead of pointing at a message that is gone.
        val applied = mutableListOf<Pair<String, Int>>()
        var messages = listOf("one", "two")
        val history = ComposerHistorySession(entries = { messages }, apply = { draft, at -> applied.add(draft.text to at) })
        history.handle(up = true, text = "draft", caret = 5, collapsed = true, references = emptyList())
        assertEquals(1, history.index)

        messages = listOf("one")

        assertTrue(history.handle(up = true, text = "two", caret = 3, collapsed = true, references = emptyList()))
        assertEquals("one" to 3, applied.last())
        assertEquals(0, history.index)
    }

    // ---- What the walk is given ---------------------------------------------------------------

    @Test fun theWalkListsTheReadersOwnPromptsOldestFirst() {
        val nodes: List<ChatNode> = listOf(
            TurnStartNode(1, 1),
            UserMessageNode(2, "u2", listOf(ChatBlock("text", "first")), "user"),
            UserMessageNode(3, "u3", listOf(ChatBlock("text", "injected")), "skill-invocation"),
            UserMessageNode(4, "u4", listOf(ChatBlock("text", "second")), "user"),
        )
        assertEquals(listOf("first", "second"), composerHistoryTexts(nodes, running = false))
    }

    @Test fun aPromptWithNoTextIsNotAHistoryEntry() {
        val nodes: List<ChatNode> = listOf(
            UserMessageNode(1, "u1", listOf(ChatBlock("image")), "user"),
            UserMessageNode(2, "u2", listOf(ChatBlock("file", text = "spec.pdf")), "user"),
            UserMessageNode(3, "u3", listOf(ChatBlock("text", "typed")), "user"),
        )
        assertEquals(listOf("typed"), composerHistoryTexts(nodes, running = false))
    }
}
