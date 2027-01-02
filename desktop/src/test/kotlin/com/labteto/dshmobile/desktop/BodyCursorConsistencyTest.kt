package com.labteto.dshmobile.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.labteto.dshmobile.ui.components.CodeGutterBlock
import com.labteto.dshmobile.ui.components.DisclosureRow
import com.labteto.dshmobile.ui.components.GutterCell
import com.labteto.dshmobile.ui.components.GutterLine
import com.labteto.dshmobile.ui.components.MarkdownText
import com.labteto.dshmobile.ui.components.UserBubble
import com.labteto.dshmobile.ui.screens.main.browser.DesktopPageView
import com.labteto.dshmobile.ui.screens.main.browser.HtmlBlock
import com.labteto.dshmobile.ui.screens.main.browser.LoadedContent
import com.labteto.dshmobile.ui.screens.main.browser.LoadedPage
import com.labteto.dshmobile.ui.theme.DshTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.lang.reflect.Proxy
import javax.swing.SwingUtilities

@OptIn(ExperimentalComposeUiApi::class)
class BodyCursorConsistencyTest {

    private class RecordingCursor {
        private var current: PointerIcon = PointerIcon.Default
        private var stylus: PointerIcon? = null

        fun getIcon(): PointerIcon = current

        @Suppress("UNCHECKED_CAST")
        fun localProviderValue(): androidx.compose.runtime.ProvidedValue<Any?> {
            val serviceClass = Class.forName("androidx.compose.ui.input.pointer.PointerIconService")
            val proxy = Proxy.newProxyInstance(serviceClass.classLoader, arrayOf(serviceClass)) { _, method, args ->
                when (method.name) {
                    "getIcon" -> current
                    "setIcon" -> {
                        current = (args?.firstOrNull() as? PointerIcon) ?: PointerIcon.Default
                        Unit
                    }
                    "getStylusHoverIcon" -> stylus
                    "setStylusHoverIcon" -> {
                        stylus = args?.firstOrNull() as? PointerIcon
                        Unit
                    }
                    else -> null
                }
            }
            val local = Class.forName("androidx.compose.ui.platform.CompositionLocalsKt")
                .getMethod("getLocalPointerIconService")
                .invoke(null) as ProvidableCompositionLocal<Any?>
            return local provides proxy
        }
    }

    private fun runCursorScene(
        width: Int = 700,
        height: Int = 500,
        content: @Composable () -> Unit,
        assertions: (scene: ImageComposeScene, cursor: RecordingCursor) -> Unit,
    ) {
        SwingUtilities.invokeAndWait {
            val recorder = RecordingCursor()
            val scene = ImageComposeScene(width = width, height = height, density = Density(1f)) {
                CompositionLocalProvider(recorder.localProviderValue()) {
                    DshTheme {
                        content()
                    }
                }
            }
            try {
                scene.render(0L)
                assertions(scene, recorder)
            } finally {
                scene.close()
            }
        }
    }

    private fun hover(scene: ImageComposeScene, x: Float, y: Float, timeMs: Long) {
        scene.sendPointerEvent(
            eventType = PointerEventType.Move,
            position = Offset(x, y),
            type = PointerType.Mouse,
            timeMillis = timeMs,
        )
        scene.render(timeMs * 1_000_000L)
    }

    private fun findNodeByText(root: SemanticsNode, predicate: (String) -> Boolean): SemanticsNode? {
        val text = root.config.getOrNull(SemanticsProperties.Text)
            ?.joinToString("") { it.text }
        if (text != null && predicate(text)) return root
        val contentDesc = root.config.getOrNull(SemanticsProperties.ContentDescription)
            ?.joinToString("")
        if (contentDesc != null && predicate(contentDesc)) return root
        for (child in root.children) {
            findNodeByText(child, predicate)?.let { return it }
        }
        return null
    }

    private fun findSemantics(scene: ImageComposeScene, predicate: (String) -> Boolean): SemanticsNode? =
        scene.semanticsOwners
            .asSequence()
            .mapNotNull { findNodeByText(it.rootSemanticsNode, predicate) }
            .firstOrNull()

    @Test
    fun markdownParagraphGapCodeBannerWrapToggleAndUnwrappedSpaceKeepExpectedCursors() {
        val longCode = "val a = 1\n" + "val veryLongLine = \"" + "x".repeat(120) + "\""
        val markdown = """
            First paragraph line.

            Second paragraph line.

            ```kotlin
            $longCode
            ```
        """.trimIndent()

        runCursorScene(
            content = {
                Box(Modifier.fillMaxSize().padding(16.dp)) {
                    MarkdownText(markdown)
                }
            },
        ) { scene, cursor ->
            val p1 = findSemantics(scene) { it.contains("First paragraph line.") }
            val p2 = findSemantics(scene) { it.contains("Second paragraph line.") }
            val langLabel = findSemantics(scene) { it == "kotlin" }
            val wrapToggle = findSemantics(scene) { it.contains("Wrap", ignoreCase = true) || it.contains("换行") }
            val codeText = findSemantics(scene) { it.contains("val a = 1") }
            assertNotNull("Paragraph 1 node missing", p1)
            assertNotNull("Paragraph 2 node missing", p2)
            assertNotNull("Code banner language node missing", langLabel)
            assertNotNull("WrapToggle node missing", wrapToggle)
            assertNotNull("Code body node missing", codeText)

            // Sweep vertically from paragraph 1 through the 8dp inter-block gap into paragraph 2:
            // cursor stays I-beam with zero Default arrow flicker.
            val gapY = (p1!!.boundsInRoot.bottom + p2!!.boundsInRoot.top) / 2f
            hover(scene, 60f, p1.boundsInRoot.center.y, 10L)
            assertEquals("Paragraph 1 should use Text cursor", PointerIcon.Text, cursor.getIcon())
            hover(scene, 60f, gapY, 20L)
            assertEquals("Gap between paragraphs must stay Text cursor", PointerIcon.Text, cursor.getIcon())
            hover(scene, 60f, p2.boundsInRoot.center.y, 30L)
            assertEquals("Paragraph 2 should use Text cursor", PointerIcon.Text, cursor.getIcon())

            // CodeBlock banner label/empty strip resets to Default arrow (does not inherit Text).
            hover(scene, langLabel!!.boundsInRoot.left + 8f, langLabel.boundsInRoot.center.y, 40L)
            assertEquals("Code banner non-interactive label must use Default cursor", PointerIcon.Default, cursor.getIcon())

            // WrapToggle inside the banner uses Hand cursor.
            hover(scene, wrapToggle!!.boundsInRoot.center.x, wrapToggle.boundsInRoot.center.y, 50L)
            assertEquals("WrapToggle must use Hand cursor", PointerIcon.Hand, cursor.getIcon())

            // Unwrapped code body empty space to the right of short line "val a = 1" stays Text cursor.
            val shortLineY = codeText!!.boundsInRoot.top + 6f
            hover(scene, 560f, shortLineY, 60L)
            assertEquals("Empty space right of short unwrapped code line must stay Text cursor", PointerIcon.Text, cursor.getIcon())
        }
    }

    @Test
    fun codeGutterBlockUsesDefaultOverGutterAndTextAcrossShortUnwrappedCodeRows() {
        val lines = listOf(
            GutterLine(listOf(GutterCell("1", Color.Gray)), AnnotatedString("short"), Color.White),
            GutterLine(listOf(GutterCell("2", Color.Gray)), AnnotatedString("x".repeat(120)), Color.White),
        )
        runCursorScene(
            content = {
                Box(Modifier.fillMaxSize().padding(16.dp)) {
                    CodeGutterBlock(lines = lines, blockId = "test-gutter", fadeColor = Color.Black)
                }
            },
        ) { scene, cursor ->
            val gutterCell = findSemantics(scene) { it == "1" }
            val shortCode = findSemantics(scene) { it == "short" }
            assertNotNull("Gutter cell missing", gutterCell)
            assertNotNull("Short code cell missing", shortCode)

            hover(scene, gutterCell!!.boundsInRoot.center.x, gutterCell.boundsInRoot.center.y, 10L)
            assertEquals("Gutter line numbers must use Default cursor", PointerIcon.Default, cursor.getIcon())

            // Move far to the right of the short "short" token on line 1 (unwrapped mode).
            hover(scene, 560f, shortCode!!.boundsInRoot.center.y, 20L)
            assertEquals("Right whitespace of short gutter code line must stay Text cursor", PointerIcon.Text, cursor.getIcon())
        }
    }

    @Test
    fun userBubblePaddingKeepsTextCursorOnDesktopHover() {
        runCursorScene(
            content = {
                Box(Modifier.fillMaxSize().padding(16.dp)) {
                    UserBubble(text = "Hello world", onHold = {})
                }
            },
        ) { scene, cursor ->
            val textNode = findSemantics(scene) { it == "Hello world" }
            assertNotNull("UserBubble text missing", textNode)
            // 10px to the left of the text sits inside the bubble's 16dp horizontal padding.
            val insideLeftPaddingX = textNode!!.boundsInRoot.left - 10f
            hover(scene, insideLeftPaddingX, textNode.boundsInRoot.center.y, 10L)
            assertEquals("UserBubble inner padding should use Text cursor", PointerIcon.Text, cursor.getIcon())
        }
    }

    @Test
    fun disclosureRowShowsHandOnlyWhenExpandable() {
        runCursorScene(
            content = {
                Column(Modifier.fillMaxSize().padding(16.dp)) {
                    DisclosureRow(
                        title = "Static tool",
                        onToggle = null,
                        onHold = {},
                    )
                    DisclosureRow(
                        title = "Expandable tool",
                        onToggle = {},
                        onHold = {},
                    )
                }
            },
        ) { scene, cursor ->
            val staticRow = findSemantics(scene) { it == "Static tool" }
            val expandableRow = findSemantics(scene) { it == "Expandable tool" }
            assertNotNull("Static row missing", staticRow)
            assertNotNull("Expandable row missing", expandableRow)

            hover(scene, staticRow!!.boundsInRoot.center.x, staticRow.boundsInRoot.center.y, 10L)
            assertEquals("Non-expandable hold-only DisclosureRow must use Default cursor", PointerIcon.Default, cursor.getIcon())

            hover(scene, expandableRow!!.boundsInRoot.center.x, expandableRow.boundsInRoot.center.y, 20L)
            assertEquals("Expandable DisclosureRow must use Hand cursor", PointerIcon.Hand, cursor.getIcon())
        }
    }

    @Test
    fun desktopPageViewLinkRowUsesHandCursorInsideSelectionContainer() {
        val page = LoadedPage(
            url = "http://localhost:3000/docs",
            statusCode = 200,
            statusMessage = "OK",
            contentType = "text/html",
            title = "Docs",
            content = LoadedContent.Html(
                blocks = listOf(
                    HtmlBlock.Paragraph("Reader paragraph one."),
                    HtmlBlock.Paragraph("Reader paragraph two."),
                    HtmlBlock.LinkRow(label = "Open target link", href = "http://localhost:3000/target"),
                ),
                links = emptyList(),
                rawHtml = "<p>Reader paragraph one.</p>",
            ),
        )
        runCursorScene(
            content = {
                Box(Modifier.fillMaxSize()) {
                    DesktopPageView(page = page, onNavigate = {}, onOpenExternal = {})
                }
            },
        ) { scene, cursor ->
            val p1 = findSemantics(scene) { it == "Reader paragraph one." }
            val p2 = findSemantics(scene) { it == "Reader paragraph two." }
            val link = findSemantics(scene) { it == "Open target link" }
            assertNotNull("Reader paragraph 1 missing", p1)
            assertNotNull("Reader paragraph 2 missing", p2)
            assertNotNull("Reader link missing", link)

            val gapY = (p1!!.boundsInRoot.bottom + p2!!.boundsInRoot.top) / 2f
            hover(scene, 40f, gapY, 10L)
            assertEquals("Gap between reader blocks must stay Text cursor", PointerIcon.Text, cursor.getIcon())

            hover(scene, link!!.boundsInRoot.center.x, link.boundsInRoot.center.y, 20L)
            assertEquals("HtmlBlock.LinkRow must use Hand cursor, not Text", PointerIcon.Hand, cursor.getIcon())
        }
    }
}
