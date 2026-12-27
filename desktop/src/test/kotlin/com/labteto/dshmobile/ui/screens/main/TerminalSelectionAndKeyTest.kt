package com.labteto.dshmobile.ui.screens.main

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.unit.Density
import com.labteto.dshmobile.ui.theme.DsType
import com.labteto.dshmobile.ui.theme.DshTheme
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.swing.SwingUtilities

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class TerminalSelectionAndKeyTest {

    private class FakeClipboard : Clipboard {
        private var entry: ClipEntry? = null
        val copiedTexts = mutableListOf<String>()

        override val nativeClipboard: Any get() = this

        override suspend fun getClipEntry(): ClipEntry? = entry

        override suspend fun setClipEntry(clipEntry: ClipEntry?) {
            entry = clipEntry
            val transferable = clipEntry?.nativeClipEntry as? Transferable ?: return
            if (transferable.isDataFlavorSupported(DataFlavor.stringFlavor)) {
                val text = transferable.getTransferData(DataFlavor.stringFlavor) as? String
                if (text != null) copiedTexts.add(text)
            }
        }
    }

    private fun keyDown(
        key: Key,
        ctrl: Boolean = false,
        shift: Boolean = false,
        alt: Boolean = false,
        meta: Boolean = false,
        utf16CodePoint: Int = 0,
    ): KeyEvent = KeyEvent(
        key = key,
        type = KeyEventType.KeyDown,
        codePoint = utf16CodePoint,
        isCtrlPressed = ctrl,
        isShiftPressed = shift,
        isAltPressed = alt,
        isMetaPressed = meta,
    )

    @Test
    fun keyMapperUsesCtrlShiftForCopyPasteAndForwardsCtrlCAndCtrlV() {
        val sent = mutableListOf<String>()
        var pasted = 0

        // Ctrl+Shift+C with onCopy=null is left unhandled so SelectionContainer can copy selection.
        assertFalse(
            TerminalKeyMapper.handleKeyEvent(
                event = keyDown(Key.C, ctrl = true, shift = true),
                writable = true,
                onCopy = null,
                onPaste = { pasted++ },
                onSend = { sent.add(it) },
            ),
        )
        assertTrue(sent.isEmpty())

        // Ctrl+Shift+V triggers paste and does not forward 0x16.
        assertTrue(
            TerminalKeyMapper.handleKeyEvent(
                event = keyDown(Key.V, ctrl = true, shift = true),
                writable = true,
                onCopy = null,
                onPaste = { pasted++ },
                onSend = { sent.add(it) },
            ),
        )
        assertEquals(1, pasted)
        assertTrue(sent.isEmpty())

        // Plain Ctrl+C forwards SIGINT (\u0003).
        assertTrue(
            TerminalKeyMapper.handleKeyEvent(
                event = keyDown(Key.C, ctrl = true),
                writable = true,
                onCopy = null,
                onPaste = { pasted++ },
                onSend = { sent.add(it) },
            ),
        )
        assertEquals(listOf("\u0003"), sent)

        // Plain Ctrl+V forwards literal 0x16 instead of pasting.
        assertTrue(
            TerminalKeyMapper.handleKeyEvent(
                event = keyDown(Key.V, ctrl = true),
                writable = true,
                onCopy = null,
                onPaste = { pasted++ },
                onSend = { sent.add(it) },
            ),
        )
        assertEquals(1, pasted)
        assertEquals(listOf("\u0003", "\u0016"), sent)
    }

    @Test
    fun mouseDragSelectsTerminalTextAndCtrlShiftCCopiesOnlySelection() {
        val emulator = DesktopTerminalEmulator(initialCols = 40, initialRows = 6)
        emulator.write("alpha beta gamma\r\nsecond line")
        emulator.publishRevision()

        val clipboard = FakeClipboard()
        val sent = mutableListOf<String>()
        var pasteCount = 0
        var copiesAfterSelection = 0
        var sentAfterCopy = emptyList<String>()
        var copiesBeforeCtrlC = 0
        var sentAfterCtrlC = emptyList<String>()
        var copiesAfterCtrlC = 0
        var pasteCountAfterCtrlShiftV = 0
        var sentAfterCtrlShiftV = emptyList<String>()

        SwingUtilities.invokeAndWait {
            val scene = ImageComposeScene(width = 480, height = 200, density = Density(1f)) {
                DshTheme {
                    CompositionLocalProvider(LocalClipboard provides clipboard) {
                        val focusRequester = remember { FocusRequester() }
                        val listState = rememberLazyListState()
                        var focused by remember { mutableStateOf(false) }

                        Box(
                            Modifier
                                .fillMaxSize()
                                .terminalKeyboardAndFocus(
                                    focusRequester = focusRequester,
                                    writable = true,
                                    isFocused = { focused },
                                    onFocusChanged = { focused = it },
                                    onPaste = { pasteCount++ },
                                    onSend = { sent.add(it) },
                                ),
                        ) {
                            TerminalViewport(
                                emulator = emulator,
                                listState = listState,
                                textStyle = DsType.mono13,
                                writable = true,
                            )
                        }
                    }
                }
            }

            try {
                scene.render(0L)

                // Drag across the beginning of the first line ("alpha").
                scene.sendPointerEvent(
                    eventType = PointerEventType.Press,
                    position = Offset(2f, 8f),
                    type = PointerType.Mouse,
                    button = PointerButton.Primary,
                    timeMillis = 10L,
                )
                scene.render(10_000_000L)
                scene.sendPointerEvent(
                    eventType = PointerEventType.Move,
                    position = Offset(44f, 8f),
                    type = PointerType.Mouse,
                    button = PointerButton.Primary,
                    timeMillis = 30L,
                )
                scene.render(30_000_000L)
                scene.sendPointerEvent(
                    eventType = PointerEventType.Release,
                    position = Offset(44f, 8f),
                    type = PointerType.Mouse,
                    button = PointerButton.Primary,
                    timeMillis = 50L,
                )
                scene.render(50_000_000L)

                // Ctrl+Shift+C must copy only the selected text (not the whole buffer, not send SIGINT).
                scene.sendKeyEvent(keyDown(Key.C, ctrl = true, shift = true))
                scene.render(70_000_000L)
                copiesAfterSelection = clipboard.copiedTexts.size
                sentAfterCopy = sent.toList()

                // Plain Ctrl+C must still forward SIGINT (\u0003) and not overwrite the clipboard.
                copiesBeforeCtrlC = clipboard.copiedTexts.size
                scene.sendKeyEvent(keyDown(Key.C, ctrl = true))
                scene.render(90_000_000L)
                sentAfterCtrlC = sent.toList()
                copiesAfterCtrlC = clipboard.copiedTexts.size

                // Ctrl+Shift+V must trigger paste.
                scene.sendKeyEvent(keyDown(Key.V, ctrl = true, shift = true))
                scene.render(110_000_000L)
                pasteCountAfterCtrlShiftV = pasteCount
                sentAfterCtrlShiftV = sent.toList()

                // Plain Ctrl+V must forward 0x16 without pasting.
                scene.sendKeyEvent(keyDown(Key.V, ctrl = true))
                scene.render(130_000_000L)
            } finally {
                scene.close()
            }
        }

        assertTrue("Expected Ctrl+Shift+C to copy selected text, got: ${clipboard.copiedTexts}", copiesAfterSelection > 0)
        val copied = clipboard.copiedTexts.last()
        assertTrue("Expected partial selection from first line, got: '$copied'", copied.contains("alph") && !copied.contains("second"))
        assertTrue("Ctrl+Shift+C must not send SIGINT, sent=$sentAfterCopy", sentAfterCopy.isEmpty())
        assertEquals(listOf("\u0003"), sentAfterCtrlC)
        assertEquals(copiesBeforeCtrlC, copiesAfterCtrlC)
        assertEquals(1, pasteCountAfterCtrlShiftV)
        assertEquals(listOf("\u0003"), sentAfterCtrlShiftV)
        assertEquals(1, pasteCount)
        assertEquals(listOf("\u0003", "\u0016"), sent)
    }
}
