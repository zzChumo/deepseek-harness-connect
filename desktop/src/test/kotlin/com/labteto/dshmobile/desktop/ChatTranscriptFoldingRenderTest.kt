package com.labteto.dshmobile.desktop

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.labteto.dshmobile.connection.WorkStepDisplay
import com.labteto.dshmobile.core.session.AssistantMessageNode
import com.labteto.dshmobile.core.session.ChatBlock
import com.labteto.dshmobile.core.session.ConversationSnapshot
import com.labteto.dshmobile.core.session.ToolCallNode
import com.labteto.dshmobile.core.session.ToolResultNode
import com.labteto.dshmobile.core.session.TurnEndNode
import com.labteto.dshmobile.core.session.TurnStartNode
import com.labteto.dshmobile.core.session.UserMessageNode
import com.labteto.dshmobile.ui.screens.main.ChatNodeContext
import com.labteto.dshmobile.ui.screens.main.ChatTranscript
import com.labteto.dshmobile.ui.screens.main.WorkStepPresentation
import com.labteto.dshmobile.ui.screens.main.workStepPolicyFor
import com.labteto.dshmobile.ui.theme.DsTheme
import com.labteto.dshmobile.ui.theme.DshTheme
import com.labteto.dshmobile.ui.theme.ThemePreference
import kotlinx.serialization.json.JsonPrimitive
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.swing.SwingUtilities

/**
 * Regression test for disappearing ToolCallRow ghost layers when a finished turn folds into a
 * ProcessRow: removed rows must not remain painted behind surviving cards or bleed above the
 * LazyColumn viewport onto the top bar.
 */
@OptIn(ExperimentalComposeUiApi::class)
class ChatTranscriptFoldingRenderTest {

    private fun Image.readPixelsArgb(): IntArray {
        val info = ImageInfo(width, height, ColorType.BGRA_8888, ColorAlphaType.UNPREMUL)
        val bitmap = Bitmap()
        bitmap.allocPixels(info)
        readPixels(bitmap, 0, 0)
        val bytes = bitmap.readPixels() ?: ByteArray(0)
        val out = IntArray(width * height)
        for (i in out.indices) {
            val b = bytes[i * 4].toInt() and 0xFF
            val g = bytes[i * 4 + 1].toInt() and 0xFF
            val r = bytes[i * 4 + 2].toInt() and 0xFF
            val a = bytes[i * 4 + 3].toInt() and 0xFF
            out[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
        }
        return out
    }

    private fun baseTurnNodes() = listOf(
        TurnStartNode(seq = 1, turn = 1),
        UserMessageNode(
            seq = 2,
            messageId = "u1",
            blocks = listOf(ChatBlock(kind = "text", text = "Ignore build artifacts")),
            sourceKind = "user",
        ),
        // Two tool calls before the injected context so folding assigns ProcessRow a key (seq=3)
        // distinct from the second tool call (seq=5), guaranteeing disappearing keys around Context.
        ToolCallNode(seq = 3, callId = "c0", name = "Read", arguments = """{"path":"README.md"}""", turn = 1, step = 1),
        ToolResultNode(seq = 4, callId = "c0", content = JsonPrimitive("ok"), isError = false, turn = 1, step = 1),
        ToolCallNode(
            seq = 5,
            callId = "c1",
            name = "Bash",
            arguments = """{"command":"ls -la && git status --short"}""",
            turn = 1,
            step = 1,
        ),
        ToolResultNode(seq = 6, callId = "c1", content = JsonPrimitive("ok"), isError = false, turn = 1, step = 1),
        // Injected context stays outside ProcessRow, mirroring the real screenshot layout.
        UserMessageNode(
            seq = 7,
            messageId = "ctx1",
            blocks = listOf(ChatBlock(kind = "text", text = "Context payload")),
            sourceKind = "plugin",
        ),
        ToolCallNode(seq = 8, callId = "c2", name = "Write", arguments = """{"path":".gitignore"}""", turn = 1, step = 2),
        ToolResultNode(seq = 9, callId = "c2", content = JsonPrimitive("ok"), isError = false, turn = 1, step = 2),
        AssistantMessageNode(
            seq = 10,
            messageId = "a_mid",
            turn = 1,
            step = 2,
            blocks = listOf(ChatBlock(kind = "text", text = "Verifying ignore rules...")),
            streaming = false,
        ),
        ToolCallNode(
            seq = 11,
            callId = "c3",
            name = "Bash",
            arguments = """{"command":"git check-ignore -v build/"}""",
            turn = 1,
            step = 3,
        ),
        ToolResultNode(seq = 12, callId = "c3", content = JsonPrimitive("ok"), isError = false, turn = 1, step = 3),
        AssistantMessageNode(
            seq = 13,
            messageId = "a1",
            turn = 1,
            step = 4,
            blocks = listOf(
                ChatBlock(kind = "text", text = "Updated .gitignore and verified rules."),
            ),
            streaming = false,
        ),
    )

    private fun renderSettledSnapshot(
        width: Int,
        height: Int,
        settled: ConversationSnapshot,
    ): Image {
        val presentation = WorkStepPresentation(workStepPolicyFor(WorkStepDisplay.Detailed))
        lateinit var rendered: Image
        SwingUtilities.invokeAndWait {
            val scene = ImageComposeScene(width = width, height = height, density = Density(1f)) {
                DshTheme(ThemePreference.DARK) {
                    val bg = DsTheme.colors.bgBase
                    val listState = rememberLazyListState()
                    Column(Modifier.fillMaxSize().background(bg)) {
                        Box(Modifier.fillMaxWidth().height(80.dp).background(bg))
                        ChatTranscript(
                            conversation = settled,
                            loading = false,
                            loadingOlder = false,
                            loadOlderFailed = false,
                            context = ChatNodeContext(
                                nodes = settled.nodes,
                                running = false,
                                cwd = "/repo",
                                presentation = presentation,
                            ),
                            listState = listState,
                            onLoadOlder = {},
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                        )
                    }
                }
            }
            try {
                scene.render(0L)
                rendered = scene.render(16_000_000L)
            } finally {
                scene.close()
            }
        }
        return rendered
    }

    @Test
    fun foldingFinishedTurnLeavesNoGhostRowsOverTopBarOrBetweenCards() {
        val width = 800
        val height = 295
        val topBarHeight = 80
        val runningNodes = baseTurnNodes()
        val settledNodes = runningNodes + TurnEndNode(seq = 14, turn = 1, reasonKind = "completed")
        val runningSnapshot = ConversationSnapshot(
            sessionId = "s1",
            nodes = runningNodes,
            running = true,
            blank = false,
        )
        val settledSnapshot = ConversationSnapshot(
            sessionId = "s1",
            nodes = settledNodes,
            running = false,
            blank = false,
        )

        var topBarBgArgb = 0
        val presentation = WorkStepPresentation(workStepPolicyFor(WorkStepDisplay.Detailed))
        lateinit var runningImage: Image
        lateinit var afterFoldImage: Image
        SwingUtilities.invokeAndWait {
            var snapshot by mutableStateOf(runningSnapshot)
            val scene = ImageComposeScene(width = width, height = height, density = Density(1f)) {
                DshTheme(ThemePreference.DARK) {
                    val bg = DsTheme.colors.bgBase
                    topBarBgArgb = bg.toArgb()
                    val listState = rememberLazyListState()
                    Column(Modifier.fillMaxSize().background(bg)) {
                        Box(Modifier.fillMaxWidth().height(topBarHeight.dp).background(bg))
                        ChatTranscript(
                            conversation = snapshot,
                            loading = false,
                            loadingOlder = false,
                            loadOlderFailed = false,
                            context = ChatNodeContext(
                                nodes = snapshot.nodes,
                                running = snapshot.running,
                                cwd = "/repo",
                                presentation = presentation,
                            ),
                            listState = listState,
                            onLoadOlder = {},
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                        )
                    }
                }
            }

            try {
                // Render the active turn across frames so fade-in settles and ToolCallRows hold layers
                // tracked by LazyLayoutItemAnimator.
                scene.render(0L)
                scene.render(16_000_000L)
                scene.render(200_000_000L)
                scene.render(500_000_000L)
                runningImage = scene.render(600_000_000L)

                // Finish the turn so foldProcessRows collapses tool rows into ProcessRow while keeping Context.
                snapshot = settledSnapshot
                Snapshot.sendApplyNotifications()
                scene.render(616_000_000L)
                afterFoldImage = scene.render(632_000_000L)
            } finally {
                scene.close()
            }
        }

        val runningPixels = runningImage.readPixelsArgb()
        val foldedPixels = afterFoldImage.readPixelsArgb()
        var topBarBleedCount = 0
        for (y in 0 until topBarHeight) {
            for (x in 0 until width) {
                if (foldedPixels[y * width + x] != topBarBgArgb) topBarBleedCount++
            }
        }
        assertEquals("Expected no disappearing row pixels bleeding over top bar", 0, topBarBleedCount)

        val baselinePixels = renderSettledSnapshot(width, height, settledSnapshot).readPixelsArgb()
        var runningVsSettledDiff = 0
        var transcriptDiffCount = 0
        for (y in topBarHeight until height) {
            for (x in 0 until width) {
                val idx = y * width + x
                if (runningPixels[idx] != baselinePixels[idx]) runningVsSettledDiff++
                if (foldedPixels[idx] != baselinePixels[idx]) transcriptDiffCount++
            }
        }
        assertTrue("Expected running turn layout to differ from folded settled turn", runningVsSettledDiff > 0)
        assertEquals(
            "Expected folded transcript to match fresh settled render without ghost rows",
            0,
            transcriptDiffCount,
        )
    }
}
