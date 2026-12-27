package com.labteto.dshmobile.ui.screens.main

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.labteto.dshmobile.connection.WorkStepDisplay
import com.labteto.dshmobile.core.session.AssistantMessageNode
import com.labteto.dshmobile.core.session.ChatBlock
import com.labteto.dshmobile.core.session.ChatNode
import com.labteto.dshmobile.core.session.ConversationSnapshot
import com.labteto.dshmobile.core.session.ToolCallNode
import com.labteto.dshmobile.core.session.ToolResultNode
import com.labteto.dshmobile.core.session.TurnEndNode
import com.labteto.dshmobile.core.session.TurnStartNode
import com.labteto.dshmobile.core.session.UserMessageNode
import com.labteto.dshmobile.ui.theme.DsAnimations
import com.labteto.dshmobile.ui.theme.DsSpacing
import com.labteto.dshmobile.ui.theme.DshTheme
import com.labteto.dshmobile.ui.theme.ThemePreference
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.swing.SwingUtilities

@OptIn(ExperimentalComposeUiApi::class)
class SubagentSheetRenderTest {

    @Test
    fun nestedLazyChildTranscriptFiltersBookkeepingAndVirtualizesRows() {
        val nodes = buildList<ChatNode> {
            var seq = 1L
            repeat(20) { turn ->
                val t = turn + 1
                add(TurnStartNode(seq = seq++, turn = t))
                add(
                    UserMessageNode(
                        seq = seq++,
                        messageId = "u-$t",
                        blocks = listOf(ChatBlock("text", "Prompt number $t")),
                        sourceKind = "user",
                    ),
                )
                add(
                    ToolCallNode(
                        seq = seq++,
                        callId = "call-$t",
                        name = "read",
                        arguments = """{"path":"file_$t.kt"}""",
                        turn = t,
                        step = 1,
                    ),
                )
                add(
                    ToolResultNode(
                        seq = seq++,
                        callId = "call-$t",
                        content = JsonPrimitive("contents of file_$t.kt"),
                        isError = false,
                        turn = t,
                        step = 1,
                    ),
                )
                add(
                    AssistantMessageNode(
                        seq = seq++,
                        messageId = "a-$t",
                        turn = t,
                        step = 1,
                        blocks = listOf(ChatBlock("text", "Answer number $t with detailed summary text.")),
                    ),
                )
                add(TurnEndNode(seq = seq++, turn = t, reasonKind = "completed"))
            }
        }
        val snapshot = ConversationSnapshot(sessionId = "child-1", nodes = nodes, running = false)
        SwingUtilities.invokeAndWait {
            val childListState = LazyListState()
            var expanded by mutableStateOf(false)

            val scene = ImageComposeScene(width = 480, height = 720, density = Density(1f)) {
                DshTheme(ThemePreference.LIGHT) {
                    LazyColumn(
                        modifier = Modifier.fillMaxWidth().heightIn(max = 560.dp),
                        verticalArrangement = Arrangement.spacedBy(DsSpacing.small),
                    ) {
                        item(key = "child-card") {
                            Column(Modifier.fillMaxWidth()) {
                                AnimatedVisibility(
                                    visible = expanded,
                                    enter = expandVertically(DsAnimations.expand) + fadeIn(DsAnimations.fade),
                                ) {
                                    ChildTranscriptBox(
                                        child = snapshot,
                                        hostKey = "host-1",
                                        workStepDisplay = WorkStepDisplay.Compact,
                                        onOpenFile = {},
                                        listState = childListState,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            try {
                scene.render(0L)
                expanded = true
                Snapshot.sendApplyNotifications()
                // Advance past the expand animation cleanly without throwing infinite-constraint errors.
                scene.render(16_000_000L)
                scene.render(500_000_000L)

                // 20 turns x 3 renderable rows (user, tool-call, assistant) = 60 rows (TurnStart,
                // ToolResult, completed TurnEnd are filtered out of the list).
                assertEquals(60, childListState.layoutInfo.totalItemsCount)
                val visible = childListState.layoutInfo.visibleItemsInfo.size
                assertTrue("expected lazy viewport to compose a bounded subset, got $visible", visible in 1..20)
            } finally {
                scene.close()
            }
        }
    }
}
