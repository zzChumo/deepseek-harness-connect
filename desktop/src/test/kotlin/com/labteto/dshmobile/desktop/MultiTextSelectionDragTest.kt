package com.labteto.dshmobile.desktop

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.collection.mutableLongIntMapOf
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import com.labteto.dshmobile.ui.components.MarkdownText
import com.labteto.dshmobile.ui.components.clearSelectionOnTap
import com.labteto.dshmobile.ui.theme.DshTheme
import com.labteto.dshmobile.ui.theme.ThemePreference
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.datatransfer.DataFlavor
import java.awt.datatransfer.Transferable
import javax.swing.SwingUtilities

@OptIn(ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class MultiTextSelectionDragTest {

    private class TextBox {
        var bounds: Rect = Rect.Zero
        var layout: TextLayoutResult? = null
    }

    private class RecordingClipboard : Clipboard {
        var text: String? = null
        override val nativeClipboard: Any get() = this
        override suspend fun getClipEntry(): ClipEntry? = null
        override suspend fun setClipEntry(clipEntry: ClipEntry?) {
            val transferable = clipEntry?.nativeClipEntry as? Transferable ?: return
            if (transferable.isDataFlavorSupported(DataFlavor.stringFlavor)) {
                text = transferable.getTransferData(DataFlavor.stringFlavor) as? String
            }
        }
    }

    private fun drag(scene: ImageComposeScene, from: Offset, to: Offset, startMillis: Long = 10L) {
        scene.sendPointerEvent(
            eventType = PointerEventType.Press,
            position = from,
            type = PointerType.Mouse,
            button = PointerButton.Primary,
            timeMillis = startMillis,
        )
        scene.render(startMillis * 1_000_000L)
        scene.sendPointerEvent(
            eventType = PointerEventType.Move,
            position = to,
            type = PointerType.Mouse,
            button = PointerButton.Primary,
            timeMillis = startMillis + 40L,
        )
        scene.render((startMillis + 40L) * 1_000_000L)
        scene.sendPointerEvent(
            eventType = PointerEventType.Release,
            position = to,
            type = PointerType.Mouse,
            button = PointerButton.Primary,
            timeMillis = startMillis + 80L,
        )
        scene.render((startMillis + 80L) * 1_000_000L)
    }

    private fun copySelection(scene: ImageComposeScene) {
        val isMac = System.getProperty("os.name").contains("Mac", ignoreCase = true)
        scene.sendKeyEvent(
            androidx.compose.ui.input.key.KeyEvent(
                key = Key.C,
                type = androidx.compose.ui.input.key.KeyEventType.KeyDown,
                isCtrlPressed = !isMac,
                isMetaPressed = isMac,
            ),
        )
        scene.render(500_000_000L)
    }

    private fun captureUncaught(block: () -> Unit): List<Throwable> {
        val caught = java.util.Collections.synchronizedList(mutableListOf<Throwable>())
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> caught.add(e) }
        try {
            block()
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(previous)
        }
        return caught.toList()
    }

    @Test
    fun dragDownAndLeftOutsideMultiLineTextWithTopAlignedSiblingDoesNotCrash() {
        val clipboard = RecordingClipboard()
        val bodyText = "AlphaBetaGamma DeltaEpsilonZeta"
        val body = TextBox()
        val uncaught = captureUncaught {
            SwingUtilities.invokeAndWait {
                val scene = ImageComposeScene(width = 400, height = 300, density = Density(1f)) {
                    CompositionLocalProvider(LocalClipboard provides clipboard) {
                        SelectionContainer {
                            // Top-aligned sibling beside multi-line text produces MultiSelectionLayout
                            // where sibling has yDirection=AFTER while body has xDirection=BEFORE, yDirection=ON.
                            Row(
                                modifier = Modifier.padding(horizontal = 60.dp, vertical = 20.dp),
                                verticalAlignment = Alignment.Top,
                            ) {
                                Text(
                                    text = bodyText,
                                    style = TextStyle(fontSize = 14.sp),
                                    modifier = Modifier
                                        .width(140.dp)
                                        .onGloballyPositioned { body.bounds = it.boundsInRoot() },
                                    onTextLayout = { body.layout = it },
                                )
                                Spacer(Modifier.width(12.dp))
                                Text(text = "tag", style = TextStyle(fontSize = 14.sp))
                            }
                        }
                    }
                }
                try {
                    scene.render(0L)
                    val layout = body.layout!!
                    assertTrue("Expected at least 2 lines", layout.lineCount >= 2)
                    val startBox = layout.getBoundingBox(3)
                    val start = Offset(body.bounds.left + startBox.center.x, body.bounds.top + startBox.center.y)
                    val line1MidY = body.bounds.top + (layout.getLineTop(1) + layout.getLineBottom(1)) / 2f
                    val endOutsideLeft = Offset(body.bounds.left - 25f, line1MidY)

                    drag(scene, start, endOutsideLeft)
                    copySelection(scene)
                } finally {
                    scene.close()
                }
            }
        }
        assertTrue(
            "Unexpected uncaught exception(s) during down-left drag: $uncaught",
            uncaught.isEmpty(),
        )
        assertNotNull("Expected copied text after down-left drag", clipboard.text)
        assertTrue("Expected non-empty copied text", clipboard.text!!.isNotEmpty())
        assertTrue("Expected selection inside body text, got '${clipboard.text}'", bodyText.contains(clipboard.text!!))
    }

    @Test
    fun dragUpAndRightOutsideMultiLineTextWithBottomAlignedSiblingDoesNotCrash() {
        val clipboard = RecordingClipboard()
        val bodyText = "AlphaBetaGamma DeltaEpsilonZeta"
        val body = TextBox()
        val tag = TextBox()
        val uncaught = captureUncaught {
            SwingUtilities.invokeAndWait {
                val scene = ImageComposeScene(width = 400, height = 300, density = Density(1f)) {
                    CompositionLocalProvider(LocalClipboard provides clipboard) {
                        SelectionContainer {
                            // Bottom-aligned sibling to the right has equal bottom and larger right, so
                            // body sorts first (k=0, slot=1) and sibling sorts second (k=1, slot=3).
                            // Dragging up from line 1 of body past tag's right edge at line 0 y gives:
                            // body -> endSlot=2 (NOT_CROSSED), tag -> yDirection=ON, xDirection=AFTER (selected),
                            // while body's raw offsets remain reversed (start > end).
                            Row(
                                modifier = Modifier.padding(horizontal = 60.dp, vertical = 20.dp),
                                verticalAlignment = Alignment.Bottom,
                            ) {
                                Text(
                                    text = bodyText,
                                    style = TextStyle(fontSize = 14.sp),
                                    modifier = Modifier
                                        .width(140.dp)
                                        .onGloballyPositioned { body.bounds = it.boundsInRoot() },
                                    onTextLayout = { body.layout = it },
                                )
                                Spacer(Modifier.width(12.dp))
                                Text(
                                    text = "tag\nend",
                                    style = TextStyle(fontSize = 14.sp),
                                    modifier = Modifier.onGloballyPositioned { tag.bounds = it.boundsInRoot() },
                                )
                            }
                        }
                    }
                }
                try {
                    scene.render(0L)
                    val layout = body.layout!!
                    assertTrue("Expected at least 2 lines", layout.lineCount >= 2)
                    val startOffset = (layout.getLineStart(1) + 3).coerceAtMost(bodyText.length - 1)
                    val startBox = layout.getBoundingBox(startOffset)
                    val start = Offset(body.bounds.left + startBox.center.x, body.bounds.top + startBox.center.y)
                    val line0MidY = body.bounds.top + (layout.getLineTop(0) + layout.getLineBottom(0)) / 2f
                    val endOutsideRight = Offset(tag.bounds.right + 25f, line0MidY)

                    drag(scene, start, endOutsideRight)
                    copySelection(scene)
                } finally {
                    scene.close()
                }
            }
        }
        assertTrue(
            "Unexpected uncaught exception(s) during up-right drag: $uncaught",
            uncaught.isEmpty(),
        )
        assertNotNull("Expected copied text after up-right drag", clipboard.text)
        assertTrue("Expected non-empty copied text", clipboard.text!!.isNotEmpty())
        assertTrue(
            "Expected selection spanning body (and optionally tag), got '${clipboard.text}'",
            clipboard.text!!.contains("Epsilon") || bodyText.contains(clipboard.text!!),
        )
    }

    @Test
    fun normalForwardBackwardSingleAndCrossTextSelectionsStillWork() {
        fun renderThree(
            clipboard: RecordingClipboard,
            block: (ImageComposeScene, TextBox, TextBox, TextBox) -> Unit,
        ) {
            val first = TextBox()
            val middle = TextBox()
            val last = TextBox()
            SwingUtilities.invokeAndWait {
                val scene = ImageComposeScene(width = 400, height = 400, density = Density(1f)) {
                    CompositionLocalProvider(LocalClipboard provides clipboard) {
                        SelectionContainer {
                            Column(modifier = Modifier.padding(horizontal = 60.dp, vertical = 20.dp)) {
                                Text(
                                    text = "Header line",
                                    style = TextStyle(fontSize = 14.sp),
                                    modifier = Modifier.onGloballyPositioned { first.bounds = it.boundsInRoot() },
                                    onTextLayout = { first.layout = it },
                                )
                                Spacer(Modifier.height(12.dp))
                                Text(
                                    text = "AlphaBetaGamma DeltaEpsilonZeta",
                                    style = TextStyle(fontSize = 14.sp),
                                    modifier = Modifier
                                        .width(140.dp)
                                        .onGloballyPositioned { middle.bounds = it.boundsInRoot() },
                                    onTextLayout = { middle.layout = it },
                                )
                                Spacer(Modifier.height(12.dp))
                                Text(
                                    text = "Footer line",
                                    style = TextStyle(fontSize = 14.sp),
                                    modifier = Modifier.onGloballyPositioned { last.bounds = it.boundsInRoot() },
                                    onTextLayout = { last.layout = it },
                                )
                            }
                        }
                    }
                }
                try {
                    scene.render(0L)
                    block(scene, first, middle, last)
                } finally {
                    scene.close()
                }
            }
        }

        // Single text forward drag
        run {
            val clipboard = RecordingClipboard()
            renderThree(clipboard) { scene, _, middle, _ ->
                val layout = middle.layout!!
                val b = middle.bounds
                val p0 = layout.getBoundingBox(0).let { Offset(b.left + it.left + 1f, b.top + it.center.y) }
                val p1 = layout.getBoundingBox(5).let { Offset(b.left + it.left + 1f, b.top + it.center.y) }
                drag(scene, p0, p1)
                copySelection(scene)
                assertEquals("Alpha", clipboard.text)
            }
        }
        // Single text backward drag
        run {
            val clipboard = RecordingClipboard()
            renderThree(clipboard) { scene, _, middle, _ ->
                val layout = middle.layout!!
                val b = middle.bounds
                val p0 = layout.getBoundingBox(5).let { Offset(b.left + it.left + 1f, b.top + it.center.y) }
                val p1 = layout.getBoundingBox(0).let { Offset(b.left + it.left + 1f, b.top + it.center.y) }
                drag(scene, p0, p1)
                copySelection(scene)
                assertEquals("Alpha", clipboard.text)
            }
        }
        // Cross text forward drag
        run {
            val clipboard = RecordingClipboard()
            renderThree(clipboard) { scene, first, middle, _ ->
                drag(scene, Offset(first.bounds.left + 2f, first.bounds.center.y), Offset(middle.bounds.right - 2f, middle.bounds.bottom - 2f))
                copySelection(scene)
                assertNotNull(clipboard.text)
                assertTrue(clipboard.text!!.contains("Header"))
                assertTrue(clipboard.text!!.contains("Delta"))
            }
        }
        // Cross text backward drag
        run {
            val clipboard = RecordingClipboard()
            renderThree(clipboard) { scene, first, _, last ->
                drag(scene, Offset(last.bounds.right - 2f, last.bounds.center.y), Offset(first.bounds.left + 2f, first.bounds.center.y))
                copySelection(scene)
                assertNotNull(clipboard.text)
                assertTrue(clipboard.text!!.contains("Header"))
                assertTrue(clipboard.text!!.contains("AlphaBetaGamma"))
                assertTrue(clipboard.text!!.contains("Footer"))
            }
        }
    }

    @Test
    fun multiSelectionLayoutOverrideLoadsFromDesktopAndFixesMismatchedSingleInfoCrossStatus() {
        val layoutClass = Class.forName("androidx.compose.foundation.text.selection.MultiSelectionLayout")
        val codeSource = layoutClass.protectionDomain?.codeSource?.location?.toString().orEmpty()
        assertFalse(
            "Expected MultiSelectionLayout to load from desktop build/jar, not upstream foundation jar: $codeSource",
            codeSource.contains("foundation-desktop"),
        )

        val measurer = TextMeasurer(
            defaultFontFamilyResolver = createFontFamilyResolver(),
            defaultDensity = Density(1f),
            defaultLayoutDirection = LayoutDirection.Ltr,
        )
        val textLayout = measurer.measure(
            text = AnnotatedString("AlphaBetaGamma DeltaEpsilonZeta"),
            style = TextStyle(fontSize = 14.sp),
            constraints = Constraints(maxWidth = 140),
        )
        val selectionClass = Class.forName("androidx.compose.foundation.text.selection.Selection")
        val anchorClass = Class.forName("androidx.compose.foundation.text.selection.Selection\$AnchorInfo")
        val infoClass = Class.forName("androidx.compose.foundation.text.selection.SelectableInfo")
        val ctor = layoutClass.getDeclaredConstructor(
            androidx.collection.LongIntMap::class.java,
            List::class.java,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Boolean::class.javaPrimitiveType,
            selectionClass,
        ).apply { isAccessible = true }
        val infoCtor = infoClass.getDeclaredConstructor(
            Long::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            Int::class.javaPrimitiveType,
            TextLayoutResult::class.java,
        ).apply { isAccessible = true }
        val anchorCtor = anchorClass.getDeclaredConstructor(
            ResolvedTextDirection::class.java,
            Int::class.javaPrimitiveType,
            Long::class.javaPrimitiveType,
        ).apply { isAccessible = true }
        val selectionCtor = selectionClass.getDeclaredConstructor(
            anchorClass,
            anchorClass,
            Boolean::class.javaPrimitiveType,
        ).apply { isAccessible = true }
        val getCrossStatus = layoutClass.getMethod("getCrossStatus").apply { isAccessible = true }
        val createSubSelections = layoutClass.getMethod("createSubSelections", selectionClass).apply { isAccessible = true }
        val getHandlesCrossed = selectionClass.getMethod("getHandlesCrossed").apply { isAccessible = true }

        fun makeLayout(
            startSlot: Int,
            endSlot: Int,
            rawStart: Int,
            rawEnd: Int,
            targetIndex: Int = 0,
        ): Any {
            val ids = mutableLongIntMapOf().apply {
                set(10L, 0)
                set(20L, 1)
            }
            val info0 = infoCtor.newInstance(
                10L, 1,
                if (targetIndex == 0) rawStart else 0,
                if (targetIndex == 0) rawEnd else 0,
                0, textLayout,
            )
            val info1 = infoCtor.newInstance(
                20L, 3,
                if (targetIndex == 1) rawStart else 0,
                if (targetIndex == 1) rawEnd else 0,
                0, textLayout,
            )
            return ctor.newInstance(ids, listOf(info0, info1), startSlot, endSlot, false, null)
        }

        fun crossName(layout: Any): String = (getCrossStatus.invoke(layout) as Enum<*>).name

        // Same info with slot-vs-offset mismatch across all symmetric pairs.
        assertEquals("NOT_CROSSED", crossName(makeLayout(startSlot = 1, endSlot = 0, rawStart = 4, rawEnd = 15, targetIndex = 0)))
        assertEquals("CROSSED", crossName(makeLayout(startSlot = 1, endSlot = 2, rawStart = 18, rawEnd = 14, targetIndex = 0)))
        assertEquals("CROSSED", crossName(makeLayout(startSlot = 0, endSlot = 1, rawStart = 18, rawEnd = 14, targetIndex = 0)))
        assertEquals("NOT_CROSSED", crossName(makeLayout(startSlot = 2, endSlot = 1, rawStart = 4, rawEnd = 15, targetIndex = 0)))
        assertEquals("NOT_CROSSED", crossName(makeLayout(startSlot = 3, endSlot = 2, rawStart = 4, rawEnd = 15, targetIndex = 1)))
        assertEquals("CROSSED", crossName(makeLayout(startSlot = 0, endSlot = 2, rawStart = 18, rawEnd = 14, targetIndex = 0)))

        // Multi-info selections retain original slot-based crossing status.
        assertEquals("NOT_CROSSED", crossName(makeLayout(startSlot = 1, endSlot = 3, rawStart = 4, rawEnd = 10, targetIndex = 0)))
        assertEquals("CROSSED", crossName(makeLayout(startSlot = 3, endSlot = 1, rawStart = 10, rawEnd = 4, targetIndex = 1)))

        // createSubSelections defensively normalizes miss-crossed single-widget selections.
        val layout = makeLayout(startSlot = 1, endSlot = 0, rawStart = 4, rawEnd = 15, targetIndex = 0)
        val aStart = anchorCtor.newInstance(ResolvedTextDirection.Ltr, 4, 10L)
        val aEnd = anchorCtor.newInstance(ResolvedTextDirection.Ltr, 15, 10L)
        @Suppress("UNCHECKED_CAST")
        val forwardMap = createSubSelections.invoke(layout, selectionCtor.newInstance(aStart, aEnd, true)) as androidx.collection.LongObjectMap<Any>
        val fixedForward = forwardMap.get(10L)!!
        assertFalse("Expected handlesCrossed=false when start(4) < end(15)", getHandlesCrossed.invoke(fixedForward) as Boolean)
        @Suppress("UNCHECKED_CAST")
        val backwardMap = createSubSelections.invoke(layout, selectionCtor.newInstance(aEnd, aStart, false)) as androidx.collection.LongObjectMap<Any>
        val fixedBackward = backwardMap.get(10L)!!
        assertTrue("Expected handlesCrossed=true when start(15) > end(4)", getHandlesCrossed.invoke(fixedBackward) as Boolean)

        // Collapsed gap slots including 2 * infoList.size (after last selectable) must not throw IndexOutOfBoundsException.
        val getStartInfo = layoutClass.getMethod("getStartInfo").apply { isAccessible = true }
        val getEndInfo = layoutClass.getMethod("getEndInfo").apply { isAccessible = true }
        for (slot in listOf(0, 2, 4)) {
            val gapLayout = makeLayout(startSlot = slot, endSlot = slot, rawStart = 0, rawEnd = 0, targetIndex = 0)
            assertEquals("COLLAPSED", crossName(gapLayout))
            assertNotNull(getStartInfo.invoke(gapLayout))
            assertNotNull(getEndInfo.invoke(gapLayout))
        }

        // Multi-selectable createSubSelections populates all selectables between anchors even if handlesCrossed is stale.
        val ids3 = mutableLongIntMapOf().apply {
            set(10L, 0)
            set(20L, 1)
            set(30L, 2)
        }
        val i0 = infoCtor.newInstance(10L, 1, 2, 2, 0, textLayout)
        val i1 = infoCtor.newInstance(20L, 3, 0, textLayout.layoutInput.text.length, 0, textLayout)
        val i2 = infoCtor.newInstance(30L, 5, 0, 8, 0, textLayout)
        val threeLayout = ctor.newInstance(ids3, listOf(i0, i1, i2), 1, 5, false, null)
        val anchor0 = anchorCtor.newInstance(ResolvedTextDirection.Ltr, 2, 10L)
        val anchor2 = anchorCtor.newInstance(ResolvedTextDirection.Ltr, 8, 30L)
        @Suppress("UNCHECKED_CAST")
        val subMap = createSubSelections.invoke(
            threeLayout,
            selectionCtor.newInstance(anchor0, anchor2, true), // intentionally inverted handlesCrossed
        ) as androidx.collection.LongObjectMap<Any>
        assertEquals(3, subMap.size)
        assertNotNull("First selectable must be included", subMap.get(10L))
        assertNotNull("Middle selectable must not be truncated", subMap.get(20L))
        assertNotNull("Last selectable must be included", subMap.get(30L))
    }

    @Test
    fun shortMouseDragInsideClearSelectionOnTapIsNotClearedOnRelease() {
        val clipboard = RecordingClipboard()
        val box = TextBox()
        var dragEvents = 0
        SwingUtilities.invokeAndWait {
            val scene = ImageComposeScene(width = 400, height = 200, density = Density(2f)) {
                CompositionLocalProvider(LocalClipboard provides clipboard) {
                    Column(
                        modifier = Modifier
                            .clearSelectionOnTap(onMouseDragChange = { if (it) dragEvents++ })
                            .padding(20.dp),
                    ) {
                        SelectionContainer {
                            Text(
                                text = "ShortSelectionTarget",
                                style = TextStyle(fontSize = 14.sp),
                                modifier = Modifier.onGloballyPositioned { box.bounds = it.boundsInRoot() },
                                onTextLayout = { box.layout = it },
                            )
                        }
                    }
                }
            }
            try {
                scene.render(0L)
                // Drag 14px (< 18dp = 36px touchSlop at 2x density) across a couple of characters.
                val start = Offset(box.bounds.left + 8f, box.bounds.center.y)
                val end = Offset(box.bounds.left + 22f, box.bounds.center.y)
                scene.sendPointerEvent(
                    eventType = PointerEventType.Press,
                    position = start,
                    type = PointerType.Mouse,
                    button = PointerButton.Primary,
                    buttons = PointerButtons(isPrimaryPressed = true),
                    timeMillis = 10L,
                )
                scene.render(10_000_000L)
                scene.sendPointerEvent(
                    eventType = PointerEventType.Move,
                    position = end,
                    type = PointerType.Mouse,
                    button = PointerButton.Primary,
                    buttons = PointerButtons(isPrimaryPressed = true),
                    timeMillis = 40L,
                )
                scene.render(40_000_000L)
                scene.sendPointerEvent(
                    eventType = PointerEventType.Release,
                    position = end,
                    type = PointerType.Mouse,
                    button = PointerButton.Primary,
                    buttons = PointerButtons(isPrimaryPressed = false),
                    timeMillis = 80L,
                )
                scene.render(80_000_000L)
                copySelection(scene)
            } finally {
                scene.close()
            }
        }
        assertTrue("Expected mouse drag callback to fire", dragEvents >= 1)
        assertNotNull("Short mouse drag selection should survive button release", clipboard.text)
        assertTrue("Expected non-empty short drag selection, got '${clipboard.text}'", clipboard.text!!.isNotEmpty())
    }

    @Test
    fun markdownParagraphWithInlineFilePillDoesNotTruncateDragSelection() {
        val clipboard = RecordingClipboard()
        var rootBounds = Rect.Zero
        val uncaught = captureUncaught {
            SwingUtilities.invokeAndWait {
                val scene = ImageComposeScene(width = 500, height = 300, density = Density(1f)) {
                    DshTheme(ThemePreference.DARK) {
                        CompositionLocalProvider(LocalClipboard provides clipboard) {
                            Column(
                                modifier = Modifier
                                    .padding(20.dp)
                                    .onGloballyPositioned { rootBounds = it.boundsInRoot() },
                            ) {
                                MarkdownText(
                                    text = "PrefixAlpha [SessionStore.kt](sharedUi/SessionStore.kt) MiddleBeta\nTrailingGamma line end",
                                )
                            }
                        }
                    }
                }
                try {
                    scene.render(0L)
                    val start = Offset(rootBounds.left + 4f, rootBounds.top + 8f)
                    val end = Offset(rootBounds.right - 4f, rootBounds.bottom - 4f)
                    drag(scene, start, end)
                    copySelection(scene)
                } finally {
                    scene.close()
                }
            }
        }
        assertTrue("Unexpected uncaught exception(s): $uncaught", uncaught.isEmpty())
        assertNotNull("Expected copied text across MarkdownText with FilePill", clipboard.text)
        val copied = clipboard.text!!
        assertTrue("Expected copied text to keep PrefixAlpha, got '$copied'", copied.contains("PrefixAlpha"))
        assertTrue("Expected copied text to keep MiddleBeta, got '$copied'", copied.contains("MiddleBeta"))
        assertTrue("Expected copied text not to truncate TrailingGamma line end, got '$copied'", copied.contains("TrailingGamma line end"))

        // Also verify dragging strictly AFTER the inline FilePill selects the exact text without offset drift.
        val tailClipboard = RecordingClipboard()
        var tailBounds = Rect.Zero
        SwingUtilities.invokeAndWait {
            val scene = ImageComposeScene(width = 500, height = 300, density = Density(1f)) {
                DshTheme(ThemePreference.DARK) {
                    CompositionLocalProvider(LocalClipboard provides tailClipboard) {
                        Column(
                            modifier = Modifier
                                .padding(20.dp)
                                .onGloballyPositioned { tailBounds = it.boundsInRoot() },
                        ) {
                            MarkdownText(
                                text = "PrefixAlpha [VeryLongWorkspaceFileName.kt](sharedUi/VeryLongWorkspaceFileName.kt) MiddleBeta\nTrailingGamma line end",
                            )
                        }
                    }
                }
            }
            try {
                scene.render(0L)
                val line2Start = Offset(tailBounds.left + 2f, tailBounds.bottom - 6f)
                val line2End = Offset(tailBounds.right - 4f, tailBounds.bottom - 6f)
                drag(scene, line2Start, line2End)
                copySelection(scene)
            } finally {
                scene.close()
            }
        }
        assertEquals("TrailingGamma line end", tailClipboard.text)
    }

    @Test
    fun dragStartingBelowLastTextAndEndingAboveFirstTextDoesNotCrashOrTruncate() {
        val clipboard = RecordingClipboard()
        val first = TextBox()
        val last = TextBox()
        val uncaught = captureUncaught {
            SwingUtilities.invokeAndWait {
                val scene = ImageComposeScene(width = 400, height = 300, density = Density(1f)) {
                    CompositionLocalProvider(LocalClipboard provides clipboard) {
                        SelectionContainer {
                            Column(modifier = Modifier.padding(horizontal = 40.dp, vertical = 20.dp)) {
                                Text(
                                    text = "First block alpha",
                                    style = TextStyle(fontSize = 14.sp),
                                    modifier = Modifier.onGloballyPositioned { first.bounds = it.boundsInRoot() },
                                    onTextLayout = { first.layout = it },
                                )
                                Spacer(Modifier.height(14.dp))
                                Text(
                                    text = "Second block beta",
                                    style = TextStyle(fontSize = 14.sp),
                                )
                                Spacer(Modifier.height(14.dp))
                                Text(
                                    text = "Third block gamma",
                                    style = TextStyle(fontSize = 14.sp),
                                    // Taller than its single-line TextLayoutResult so pressing in the
                                    // lower area hits this Text's pointerInput with y > layout.size.height
                                    // (producing startSlot == endSlot == 2 * infoList.size).
                                    modifier = Modifier
                                        .height(60.dp)
                                        .onGloballyPositioned { last.bounds = it.boundsInRoot() },
                                    onTextLayout = { last.layout = it },
                                )
                            }
                        }
                    }
                }
                try {
                    scene.render(0L)
                    // Start in the empty lower region of the last Text (below its TextLayoutResult,
                    // startSlot == endSlot == 2 * size == 6) and drag upward to the first Text.
                    val belowLast = Offset(last.bounds.right - 2f, last.bounds.bottom - 6f)
                    val aboveStart = Offset(first.bounds.left + 2f, first.bounds.center.y)
                    drag(scene, belowLast, aboveStart)
                    copySelection(scene)
                } finally {
                    scene.close()
                }
            }
        }
        assertTrue("Unexpected uncaught exception(s) starting below last Text: $uncaught", uncaught.isEmpty())
        assertNotNull("Expected copied text after dragging from below last Text", clipboard.text)
        val copied = clipboard.text!!
        assertTrue("Expected First block in selection, got '$copied'", copied.contains("First block"))
        assertTrue("Expected Second block in selection, got '$copied'", copied.contains("Second block"))
        assertTrue("Expected Third block in selection, got '$copied'", copied.contains("Third block"))
    }
}
