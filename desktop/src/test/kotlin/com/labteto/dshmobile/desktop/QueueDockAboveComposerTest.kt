package com.labteto.dshmobile.desktop

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import com.labteto.dshmobile.connection.ConnectionUiState
import com.labteto.dshmobile.connection.HarnessConnection
import com.labteto.dshmobile.connection.HostConfig
import com.labteto.dshmobile.core.session.ChatBlock
import com.labteto.dshmobile.core.session.ConversationSnapshot
import com.labteto.dshmobile.core.session.QueueItem
import com.labteto.dshmobile.core.session.UserMessageNode
import com.labteto.dshmobile.core.wire.DshApiClient
import com.labteto.dshmobile.core.wire.HostGeneration
import com.labteto.dshmobile.core.wire.dto.RemoteEventFrame
import com.labteto.dshmobile.data.KeyValueStore
import com.labteto.dshmobile.data.LastSessionStore
import com.labteto.dshmobile.data.SessionStore
import com.labteto.dshmobile.data.StorePlatform
import com.labteto.dshmobile.ui.LocalSessionStore
import com.labteto.dshmobile.ui.adaptive.TabletopSplit
import com.labteto.dshmobile.ui.screens.main.ChatContent
import com.labteto.dshmobile.ui.screens.main.ChatNodeContext
import com.labteto.dshmobile.ui.screens.main.ComposerDraft
import com.labteto.dshmobile.ui.screens.main.ComposerKey
import com.labteto.dshmobile.ui.screens.main.QUEUE_DOCK_TAG
import com.labteto.dshmobile.ui.screens.main.rememberChatActions
import com.labteto.dshmobile.ui.theme.DshTheme
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap
import javax.swing.SwingUtilities

/**
 * The dock stack between the transcript and the lifted composer must stay above the floating card.
 *
 * The composer lifts into a drawer once the draft paints more than one line. It still floats over the
 * transcript (so history scrolls under it), but anything below the transcript — a queue dock, an
 * approval, a question, a timed question — cannot share that floating space. When such content is
 * present, the column reserves the drawer's height for it and the transcript drops its bottom inset,
 * so the content is never painted behind the card and the same room is never reserved twice.
 */
@OptIn(ExperimentalComposeUiApi::class)
class QueueDockAboveComposerTest {

    private class TestLifecycleOwner : LifecycleOwner {
        private val registry = LifecycleRegistry.createUnsafe(this).apply {
            currentState = Lifecycle.State.RESUMED
        }
        override val lifecycle: Lifecycle get() = registry
    }

    private class MemoryStore : KeyValueStore {
        private val values = ConcurrentHashMap<String, String>()
        override fun getString(key: String): String? = values[key]
        override fun edit(changes: Map<String, String?>) {
            changes.forEach { (key, value) -> if (value == null) values.remove(key) else values[key] = value }
        }
    }

    private class TestPlatform : StorePlatform {
        override val noCurrentGoalMessage = "No goal is set"
        override val migrationRequiredMessage = "Migration required"
        override val subagentReadOnlyMessage = "Read only"
        override val timeZoneId = "UTC"
        override val timeZoneOffsetSeconds = 0
        override val languageTag = "en-US"
        override val language = "en"
        override val appVersion = "0.0.0-test"
        override val pluginOperationStore: KeyValueStore = MemoryStore()
        override val composerDraftStore: KeyValueStore = MemoryStore()
        override fun log(message: String, throwable: Throwable?) = Unit
    }

    private class TestConnection : HarnessConnection {
        override val state: StateFlow<ConnectionUiState> = MutableStateFlow(ConnectionUiState())
        override val generation: HostGeneration? = null
        override val connectedApi: DshApiClient? = null
        override val eventFrames: SharedFlow<RemoteEventFrame> = MutableSharedFlow()
        override suspend fun connect(config: HostConfig) = Unit
        override fun disconnect() = Unit
        override fun reconnectIfNeeded() = Unit
    }

    private class TestLastSessionStore : LastSessionStore {
        override suspend fun lastSessionId(host: HostConfig): String? = null
        override suspend fun setLastSessionId(hostKey: String, sessionId: String) = Unit
    }

    // ChatContent reads the store's StateFlows through composition, and SessionStore has no
    // public test setter for the open conversation. Install that state directly instead of adding
    // a production hook that exists only for this regression test.
    private fun SessionStore.setConversationForTest(snapshot: ConversationSnapshot) {
        @Suppress("UNCHECKED_CAST")
        val sessionId = SessionStore::class.java.getDeclaredField("_currentSessionId")
            .apply { isAccessible = true }
            .get(this) as MutableStateFlow<String?>
        @Suppress("UNCHECKED_CAST")
        val conversation = SessionStore::class.java.getDeclaredField("_currentConversation")
            .apply { isAccessible = true }
            .get(this) as MutableStateFlow<ConversationSnapshot?>
        sessionId.value = snapshot.sessionId
        conversation.value = snapshot
    }

    private fun findByTag(root: SemanticsNode, tag: String): SemanticsNode? {
        if (root.config.getOrNull(SemanticsProperties.TestTag) == tag) return root
        for (child in root.children) findByTag(child, tag)?.let { return it }
        return null
    }

    private fun findText(root: SemanticsNode, needle: String): SemanticsNode? {
        if (root.config.getOrNull(SemanticsProperties.Text)?.any { it.text.contains(needle) } == true) return root
        for (child in root.children) findText(child, needle)?.let { return it }
        return null
    }

    private fun ImageComposeScene.bounds(tag: String): Rect? = semanticsOwners
        .asSequence()
        .mapNotNull { findByTag(it.rootSemanticsNode, tag) }
        .firstOrNull()
        ?.boundsInRoot

    private fun ImageComposeScene.textBounds(text: String): Rect? = semanticsOwners
        .asSequence()
        .mapNotNull { findText(it.rootSemanticsNode, text) }
        .firstOrNull()
        ?.boundsInRoot

    private fun renderChat(
        store: SessionStore,
        conversation: ConversationSnapshot,
        composer: ComposerDraft,
        requests: @Composable ColumnScope.(Dp) -> Unit = {},
        tabletop: TabletopSplit? = null,
        width: Int = 480,
        height: Int = 400,
        onComposerLines: (Int) -> Unit,
    ): ImageComposeScene = ImageComposeScene(width = width, height = height, density = Density(1f)) {
        DshTheme {
            val toastState = remember { mutableStateOf<String?>(null) }
            val toast: Pair<State<String?>, (String) -> Unit> = toastState to {}
            val lifecycleOwner = remember { TestLifecycleOwner() }
            CompositionLocalProvider(
                LocalSessionStore provides store,
                androidx.lifecycle.compose.LocalLifecycleOwner provides lifecycleOwner,
            ) {
                ChatContent(
                    composer = composer,
                    actions = rememberChatActions(composer, toast.second),
                    toast = toast,
                    nodeContext = ChatNodeContext(
                        nodes = conversation.nodes,
                        running = conversation.running,
                        cwd = null,
                    ),
                    topBar = {},
                    tabletop = tabletop,
                    chatListState = rememberLazyListState(),
                    onComposerLines = onComposerLines,
                    requests = requests,
                    tabAreaModifier = Modifier.testTag(TAB_AREA_TAG),
                    composerBlockModifier = Modifier.testTag(COMPOSER_BLOCK_TAG),
                )
            }
        }
    }

    private fun conversation(queue: List<QueueItem> = emptyList()) = ConversationSnapshot(
        sessionId = SESSION_ID,
        nodes = listOf(
            UserMessageNode(
                seq = 1,
                messageId = "u1",
                blocks = listOf(ChatBlock("text", "Tail message")),
                sourceKind = "user",
            ),
        ),
        queue = queue,
        running = queue.isNotEmpty(),
        blank = false,
    )

    private fun queueItem(id: String = "q1") = QueueItem(
        id = id,
        placement = "queued",
        previewText = "Queued turn",
        content = JsonPrimitive("Queued turn"),
    )

    private fun newStore(): SessionStore = SessionStore(TestPlatform(), TestConnection(), TestLastSessionStore())

    private fun ImageComposeScene.pumpFrames(startNanos: Long, frames: Int): Long {
        var now = startNanos
        repeat(frames) {
            now += 16_000_000L
            render(now)
        }
        return now
    }

    @Test
    fun queueDockStaysAboveLiftedComposer() {
        SwingUtilities.invokeAndWait {
            var composerLines = 0
            val store = newStore().apply { setConversationForTest(conversation(queue = listOf(queueItem()))) }
            val composer = ComposerDraft(ComposerKey("test-host", SESSION_ID)).apply { text = MULTILINE_DRAFT }
            val scene = renderChat(
                store = store,
                conversation = conversation(queue = listOf(queueItem())),
                composer = composer,
                onComposerLines = { composerLines = it },
            )
            try {
                scene.render(0L)
                var now = scene.pumpFrames(0L, 60)
                for (attempt in 0 until 60) {
                    if (composerLines > 1 && (scene.bounds(QUEUE_DOCK_TAG)?.height ?: 0f) > 0f) break
                    now = scene.pumpFrames(now, 1)
                }
                now = scene.pumpFrames(now, 60)
                assertTrue("Composer should lift once the draft wraps: lines=$composerLines", composerLines > 1)

                val queue = scene.bounds(QUEUE_DOCK_TAG)
                val composerBlock = scene.bounds(COMPOSER_BLOCK_TAG)
                val tabArea = scene.bounds(TAB_AREA_TAG)
                val tail = scene.textBounds("Tail message")
                assertNotNull("Expected the queue dock to be on screen", queue)
                assertNotNull("Expected the composer block to be on screen", composerBlock)
                assertNotNull("Expected the tab area to be on screen", tabArea)
                assertNotNull("Expected the tail message to be on screen", tail)

                val gap = composerBlock!!.top - queue!!.bottom
                assertTrue(
                    "The queue dock must end at or above the lifted composer; gap=$gap",
                    gap >= -0.5f,
                )
                assertTrue(
                    "The lifted composer should leave no extra blank strip below the queue dock; gap=$gap",
                    gap <= 1f,
                )
                assertTrue(
                    "The transcript should end at the queue dock, not somewhere above it",
                    tabArea!!.bottom <= queue.top + 0.5f,
                )
                assertTrue(
                    "The tail should sit just above the queue dock; gap=${queue.top - tail!!.bottom}",
                    queue.top - tail.bottom <= 40f,
                )
            } finally {
                scene.close()
            }
        }
    }

    @Test
    fun liftedComposerStillFloatsOverTranscriptWhenNothingIsBelow() {
        SwingUtilities.invokeAndWait {
            var composerLines = 0
            val initial = conversation()
            val store = newStore().apply { setConversationForTest(initial) }
            val composer = ComposerDraft(ComposerKey("test-host", SESSION_ID)).apply { text = MULTILINE_DRAFT }
            val scene = renderChat(
                store = store,
                conversation = initial,
                composer = composer,
                onComposerLines = { composerLines = it },
            )
            try {
                scene.render(0L)
                scene.pumpFrames(0L, 60)
                assertTrue("Composer should lift: lines=$composerLines", composerLines > 1)
                assertNull("No queue dock should be composed", scene.bounds(QUEUE_DOCK_TAG))

                val composerBlock = scene.bounds(COMPOSER_BLOCK_TAG)
                val tabArea = scene.bounds(TAB_AREA_TAG)
                val tail = scene.textBounds("Tail message")
                assertNotNull(composerBlock)
                assertNotNull(tabArea)
                assertNotNull(tail)
                assertTrue(
                    "With no dock or request the transcript must still run under the lifted drawer",
                    tabArea!!.bottom > composerBlock!!.top + 1f,
                )
                assertTrue(
                    "The bottom inset must still keep the tail above the drawer; tail=${tail!!.bottom}, composer=${composerBlock.top}",
                    tail.bottom <= composerBlock.top + 0.5f,
                )
            } finally {
                scene.close()
            }
        }
    }

    @Test
    fun queueDockEnteringAndLeavingKeepsTheLiftedComposerClear() {
        SwingUtilities.invokeAndWait {
            var composerLines = 0
            val empty = conversation()
            val withQueue = conversation(queue = listOf(queueItem()))
            val store = newStore().apply { setConversationForTest(empty) }
            val composer = ComposerDraft(ComposerKey("test-host", SESSION_ID)).apply { text = MULTILINE_DRAFT }
            val scene = renderChat(
                store = store,
                conversation = empty,
                composer = composer,
                onComposerLines = { composerLines = it },
            )
            try {
                scene.render(0L)
                var now = scene.pumpFrames(0L, 60)
                assertTrue("Composer should lift: lines=$composerLines", composerLines > 1)
                assertNull("Queue dock should start absent", scene.bounds(QUEUE_DOCK_TAG))

                store.setConversationForTest(withQueue)
                for (attempt in 0 until 120) {
                    now = scene.pumpFrames(now, 1)
                    if ((scene.bounds(QUEUE_DOCK_TAG)?.height ?: 0f) > 0f) break
                }
                now = scene.pumpFrames(now, 60)

                val queue = scene.bounds(QUEUE_DOCK_TAG)
                var composerBlock = scene.bounds(COMPOSER_BLOCK_TAG)
                assertNotNull("Queue dock should arrive with the queue", queue)
                assertNotNull(composerBlock)
                val arrivingGap = composerBlock!!.top - queue!!.bottom
                assertTrue(
                    "A newly arriving queue dock must stay above the lifted composer; gap=$arrivingGap",
                    arrivingGap >= -0.5f,
                )
                assertTrue(
                    "An arriving queue dock must not create a double gap; gap=$arrivingGap",
                    arrivingGap <= 1f,
                )

                store.setConversationForTest(empty)
                for (attempt in 0 until 180) {
                    now = scene.pumpFrames(now, 1)
                    if (scene.bounds(QUEUE_DOCK_TAG) == null) break
                }
                now = scene.pumpFrames(now, 20)
                assertNull("Queue dock should leave after its exit animation", scene.bounds(QUEUE_DOCK_TAG))
                composerBlock = scene.bounds(COMPOSER_BLOCK_TAG)
                val tabArea = scene.bounds(TAB_AREA_TAG)
                assertNotNull(composerBlock)
                assertNotNull(tabArea)
                assertTrue(
                    "Once nothing is below, the transcript should run under the lifted drawer again",
                    tabArea!!.bottom > composerBlock!!.top + 1f,
                )
            } finally {
                scene.close()
            }
        }
    }

    @Test
    fun requestContentAlsoKeepsItsPlaceAboveTheLiftedComposer() {
        SwingUtilities.invokeAndWait {
            var composerLines = 0
            val initial = conversation()
            val store = newStore().apply { setConversationForTest(initial) }
            val composer = ComposerDraft(ComposerKey("test-host", SESSION_ID)).apply { text = MULTILINE_DRAFT }
            val scene = renderChat(
                store = store,
                conversation = initial,
                composer = composer,
                requests = {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .weight(1f, fill = false)
                            .testTag(REQUEST_PANEL_TAG),
                    )
                },
                onComposerLines = { composerLines = it },
            )
            try {
                scene.render(0L)
                scene.pumpFrames(0L, 60)
                assertTrue("Composer should lift: lines=$composerLines", composerLines > 1)

                val request = scene.bounds(REQUEST_PANEL_TAG)
                val composerBlock = scene.bounds(COMPOSER_BLOCK_TAG)
                assertNotNull("Expected request content to be laid out", request)
                assertNotNull("Expected composer block", composerBlock)
                assertTrue(
                    "Request content must not be painted behind the lifted composer; gap=${composerBlock!!.top - request!!.bottom}",
                    request.bottom <= composerBlock.top + 0.5f,
                )
            } finally {
                scene.close()
            }
        }
    }

    @Test
    fun crampedPhoneWithKeyboardKeepsQueueDockAboveTheLiftedComposer() {
        SwingUtilities.invokeAndWait {
            var composerLines = 0
            val queueConversation = conversation(queue = listOf(queueItem()))
            val store = newStore().apply { setConversationForTest(queueConversation) }
            val composer = ComposerDraft(ComposerKey("test-host", SESSION_ID)).apply { text = MULTILINE_DRAFT }
            val scene = renderChat(
                store = store,
                conversation = queueConversation,
                composer = composer,
                width = 360,
                height = 300,
                onComposerLines = { composerLines = it },
            )
            try {
                scene.render(0L)
                scene.pumpFrames(0L, 90)
                assertTrue("Composer should lift in the cramped pane: lines=$composerLines", composerLines > 1)
                val queue = scene.bounds(QUEUE_DOCK_TAG)
                val composerBlock = scene.bounds(COMPOSER_BLOCK_TAG)
                assertNotNull("Expected the queue dock in the cramped pane", queue)
                assertNotNull("Expected the composer block in the cramped pane", composerBlock)
                val gap = composerBlock!!.top - queue!!.bottom
                assertTrue("Cramped queue dock must stay above the lifted composer; gap=$gap", gap >= -0.5f)
                assertTrue("Cramped pane must not add a double gap; gap=$gap", gap <= 1f)
            } finally {
                scene.close()
            }
        }
    }

    @Test
    fun tabletopQueueDockStaysAboveLiftedComposer() {
        SwingUtilities.invokeAndWait {
            var composerLines = 0
            val queueConversation = conversation(queue = listOf(queueItem()))
            val store = newStore().apply { setConversationForTest(queueConversation) }
            val composer = ComposerDraft(ComposerKey("test-host", SESSION_ID)).apply { text = MULTILINE_DRAFT }
            val scene = renderChat(
                store = store,
                conversation = queueConversation,
                composer = composer,
                tabletop = TabletopSplit(180.dp, 180.dp),
                onComposerLines = { composerLines = it },
            )
            try {
                scene.render(0L)
                scene.pumpFrames(0L, 90)
                assertTrue("Composer should lift in the tabletop split: lines=$composerLines", composerLines > 1)
                val queue = scene.bounds(QUEUE_DOCK_TAG)
                val composerBlock = scene.bounds(COMPOSER_BLOCK_TAG)
                assertNotNull("Expected the queue dock in the tabletop split", queue)
                assertNotNull("Expected the composer block in the tabletop split", composerBlock)
                val gap = composerBlock!!.top - queue!!.bottom
                assertTrue("Tabletop queue dock must stay above the lifted composer; gap=$gap", gap >= -0.5f)
                assertTrue("Tabletop must not add a double gap; gap=$gap", gap <= 1f)
            } finally {
                scene.close()
            }
        }
    }

    @Test
    fun singleLineDraftRestoresTheColumnWithoutDoubleGap() {
        SwingUtilities.invokeAndWait {
            var composerLines = 0
            val queueConversation = conversation(queue = listOf(queueItem()))
            val store = newStore().apply { setConversationForTest(queueConversation) }
            val composer = ComposerDraft(ComposerKey("test-host", SESSION_ID)).apply { text = MULTILINE_DRAFT }
            val scene = renderChat(
                store = store,
                conversation = queueConversation,
                composer = composer,
                onComposerLines = { composerLines = it },
            )
            try {
                scene.render(0L)
                var now = scene.pumpFrames(0L, 60)
                assertTrue("Initial draft should lift the composer: lines=$composerLines", composerLines > 1)

                composer.text = "one line"
                for (attempt in 0 until 120) {
                    now = scene.pumpFrames(now, 1)
                    if (composerLines == 1) break
                }
                assertTrue("Clearing the line should return the composer to flow: lines=$composerLines", composerLines == 1)
                now = scene.pumpFrames(now, 30)

                val queue = scene.bounds(QUEUE_DOCK_TAG)
                val composerBlock = scene.bounds(COMPOSER_BLOCK_TAG)
                val tabArea = scene.bounds(TAB_AREA_TAG)
                val tail = scene.textBounds("Tail message")
                assertNotNull(queue)
                assertNotNull(composerBlock)
                assertNotNull(tabArea)
                assertNotNull(tail)
                val gap = composerBlock!!.top - queue!!.bottom
                assertTrue("Single-line queue dock must stay above the composer; gap=$gap", gap >= -0.5f)
                assertTrue("Single-line mode must not add a double gap; gap=$gap", gap <= 1f)
                assertTrue(
                    "The transcript should end at the queue dock in single-line mode",
                    tabArea!!.bottom <= queue.top + 0.5f,
                )
                assertTrue(
                    "Single-line mode must not double-count the composer inset; gap=${queue.top - tail!!.bottom}",
                    queue.top - tail.bottom <= 40f,
                )
            } finally {
                scene.close()
            }
        }
    }

    private companion object {
        const val SESSION_ID = "s1"
        const val TAB_AREA_TAG = "chat-tab-area"
        const val COMPOSER_BLOCK_TAG = "chat-composer-block"
        const val REQUEST_PANEL_TAG = "chat-request-panel"
        const val MULTILINE_DRAFT = "first line\nsecond line"
    }
}
