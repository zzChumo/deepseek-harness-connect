package com.labteto.dshmobile.notify

import android.content.Context
import com.labteto.dshmobile.R
import com.labteto.dshmobile.connection.AppSettings
import com.labteto.dshmobile.connection.ConnectionManager
import com.labteto.dshmobile.connection.ConnectionPhase
import com.labteto.dshmobile.connection.ConnectionUiState
import com.labteto.dshmobile.connection.HarnessClientFactory
import com.labteto.dshmobile.connection.HarnessSessionStore
import com.labteto.dshmobile.connection.HostsStore
import com.labteto.dshmobile.connection.RelayCredentialStore
import com.labteto.dshmobile.core.session.SessionEventEnvelope
import com.labteto.dshmobile.core.wire.dto.RemoteEventFrame
import com.labteto.dshmobile.data.SessionRow
import com.labteto.dshmobile.data.SessionStore
import com.labteto.dshmobile.desktop.DesktopGraph
import com.labteto.dshmobile.desktop.DesktopPreferencesStore
import com.labteto.dshmobile.desktop.DesktopWindowFocus
import com.labteto.dshmobile.di.AndroidStorePlatform
import com.labteto.dshmobile.ui.OpenNotificationSession
import com.labteto.dshmobile.ui.extractNotificationSessionId
import com.sun.jna.Memory
import java.awt.TrayIcon
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DesktopNotificationObserverTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private class RecordingBackend : DesktopNotificationBackend {
        val delivered = CopyOnWriteArrayList<DesktopNotificationPayload>()
        var lastClick: ((String?) -> Unit)? = null
        var disposed = false

        override fun deliver(payload: DesktopNotificationPayload, onClick: (String?) -> Unit) {
            delivered.add(payload)
            lastClick = onClick
        }

        override fun dispose() {
            disposed = true
        }
    }

    private class TestHarness(
        val context: Context,
        val store: SessionStore,
        val notifications: DshNotifications,
        val backend: RecordingBackend,
        val observer: NotificationObserver,
        val connectionManager: ConnectionManager,
    ) {
        @Suppress("UNCHECKED_CAST")
        fun seedSessions(rows: List<SessionRow>) {
            val field = SessionStore::class.java.getDeclaredField("_sessions").apply { isAccessible = true }
            (field.get(store) as MutableStateFlow<List<SessionRow>>).value = rows
        }

        @Suppress("UNCHECKED_CAST")
        fun setOpenSession(sessionId: String?) {
            val field = SessionStore::class.java.getDeclaredField("_currentSessionId").apply { isAccessible = true }
            (field.get(store) as MutableStateFlow<String?>).value = sessionId
        }

        @Suppress("UNCHECKED_CAST")
        fun setConnectedGeneration(generation: Int) {
            val field = ConnectionManager::class.java.getDeclaredField("_state").apply { isAccessible = true }
            val state = field.get(connectionManager) as MutableStateFlow<ConnectionUiState>
            state.value = ConnectionUiState(
                phase = ConnectionPhase.CONNECTED,
                connectedGeneration = generation,
            )
        }

        fun awaitRunningSynced(sessionId: String, timeoutMs: Long = 1500L) {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                if (observer.isRunningSyncedForTest(sessionId)) return
                Thread.sleep(10L)
            }
            throw AssertionError("session $sessionId was not synced from store.sessions")
        }

        fun awaitPendingIdle(sessionId: String, timeoutMs: Long = 1500L) {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                if (observer.hasPendingIdleForTest(sessionId)) return
                Thread.sleep(10L)
            }
            throw AssertionError("SessionIdle for $sessionId was not scheduled")
        }

        fun awaitConnectedGeneration(generation: Int, timeoutMs: Long = 1500L) {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                if (observer.connectedGenerationForTest() >= generation) return
                Thread.sleep(10L)
            }
            throw AssertionError("notification observer did not observe generation $generation")
        }
    }

    private fun createHarness(windowFocused: () -> Boolean = { false }): TestHarness {
        val context = object : Context() {}
        val dataStore = DesktopPreferencesStore(tempFolder.newFile("prefs-${System.nanoTime()}.preferences"))
        val credentials = RelayCredentialStore(dataStore)
        val hostsStore = HostsStore(dataStore, credentials, context)
        val okHttp = OkHttpClient()
        val harnessSessions = HarnessSessionStore(dataStore, okHttp)
        val clientFactory = HarnessClientFactory(okHttp, credentials, harnessSessions)
        val connectionManager = ConnectionManager(clientFactory, hostsStore)
        val store = SessionStore(AndroidStorePlatform(context), connectionManager, hostsStore)
        val backend = RecordingBackend()
        val notifications = DshNotifications(context).apply { this.backend = backend }
        val observer = NotificationObserver(store, connectionManager, notifications, hostsStore, context).apply {
            isWindowFocused = windowFocused
            start()
        }
        return TestHarness(context, store, notifications, backend, observer, connectionManager)
    }

    private fun awaitDelivered(backend: RecordingBackend, expected: Int, timeoutMs: Long = 1500L) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (backend.delivered.size < expected && System.currentTimeMillis() < deadline) {
            Thread.sleep(10L)
        }
    }

    private fun sessionRow(id: String, title: String) = SessionRow(
        sessionId = id,
        title = title,
        running = false,
        blank = false,
        parentSessionId = null,
        origin = null,
        cwd = null,
        agentPreset = null,
        updatedAt = 0L,
        pendingInteraction = null,
    )

    @Test
    fun turnEndViaSessionStoreNotificationSinkTriggersTurnCompleteWithTitle() {
        val h = createHarness()
        assertNotNull("Expected NotificationObserver.start() to connect SessionStore.notificationSink", h.store.notificationSink)
        h.seedSessions(listOf(sessionRow("s1", "Build Fix")))

        h.store.notificationSink!!.invoke(
            "s1",
            SessionEventEnvelope(
                type = "turn/start",
                seq = 1L,
                time = 1L,
                data = buildJsonObject {},
            ),
        )
        h.store.notificationSink!!.invoke(
            "s1",
            SessionEventEnvelope(
                type = "turn/end",
                seq = 2L,
                time = 2L,
                data = buildJsonObject {
                    put("turn", 1)
                    putJsonObject("reason") { put("kind", "completed") }
                },
            ),
        )

        assertEquals(1, h.backend.delivered.size)
        val payload = h.backend.delivered.single()
        assertEquals(DshNotifications.CHANNEL_COMPLETIONS, payload.channel)
        assertEquals("s1", payload.sessionId)
        assertEquals(h.context.getString(R.string.notif_turn_complete, "Build Fix"), payload.title)
        assertEquals(h.context.getString(R.string.notif_open), payload.text)
        h.notifications.dispose()
    }

    @Test
    fun goalCompleteAndGoalBlockedTriggerNotifications() {
        val h = createHarness()
        val sink = h.store.notificationSink!!

        sink.invoke(
            "s1",
            SessionEventEnvelope(
                type = "goal/change",
                seq = 10L,
                time = 10L,
                data = buildJsonObject {
                    putJsonObject("goal") {
                        put("phase", "complete")
                        put("objective", "Ship desktop notifications")
                    }
                },
            ),
        )
        sink.invoke(
            "s1",
            SessionEventEnvelope(
                type = "goal/change",
                seq = 11L,
                time = 11L,
                data = buildJsonObject {
                    putJsonObject("goal") {
                        put("phase", "blocked")
                        putJsonObject("blockedReason") { put("message", "Missing display server") }
                    }
                },
            ),
        )

        assertEquals(2, h.backend.delivered.size)
        assertEquals(
            h.context.getString(R.string.notif_goal_complete, "Ship desktop notifications"),
            h.backend.delivered[0].title,
        )
        assertEquals(
            h.context.getString(R.string.notif_goal_blocked, "Missing display server"),
            h.backend.delivered[1].title,
        )
        assertEquals(DshNotifications.CHANNEL_COMPLETIONS, h.backend.delivered[0].channel)
        assertEquals(DshNotifications.CHANNEL_COMPLETIONS, h.backend.delivered[1].channel)
        h.notifications.dispose()
    }

    @Test
    fun approvalRequestFormatsBashCommandAndGenericTool() {
        val h = createHarness()
        val longCommand = "echo " + "x".repeat(500)
        h.observer.handleEventFrame(
            RemoteEventFrame.Waterfall(
                event = "approval/request",
                eventId = "evt-bash",
                agentId = "s2",
                request = buildJsonObject {
                    put("toolName", "bash")
                    put("reason", "bash: $longCommand")
                },
            ),
        )
        h.observer.handleEventFrame(
            RemoteEventFrame.Waterfall(
                event = "approval/request",
                eventId = "evt-write",
                agentId = "s2",
                request = buildJsonObject {
                    put("toolName", "write")
                    put("reason", "Needs permission outside workspace")
                },
            ),
        )

        assertEquals(2, h.backend.delivered.size)
        val bash = h.backend.delivered[0]
        assertEquals(DshNotifications.CHANNEL_ACTION, bash.channel)
        assertEquals(h.context.getString(R.string.approval_command_title), bash.title)
        assertEquals(400, bash.text.length)
        assertTrue(bash.text.startsWith("echo xxx"))
        assertEquals(h.context.getString(R.string.notif_open), bash.actionLabel)

        val other = h.backend.delivered[1]
        assertEquals(DshNotifications.CHANNEL_ACTION, other.channel)
        assertEquals(h.context.getString(R.string.notif_review_requested, "write"), other.title)
        h.notifications.dispose()
    }

    @Test
    fun questionRequestedTriggersActionNotification() {
        val h = createHarness()
        h.observer.handleEventFrame(
            RemoteEventFrame.Waterfall(
                event = "user-questions/request",
                eventId = "q-1",
                agentId = "s3",
                request = buildJsonObject {
                    putJsonArray("questions") {
                        add(buildJsonObject {
                            put("id", "id-1")
                            put("question", "Continue with Linux fallback?")
                        })
                    }
                },
            ),
        )

        assertEquals(1, h.backend.delivered.size)
        val payload = h.backend.delivered.single()
        assertEquals(DshNotifications.CHANNEL_ACTION, payload.channel)
        assertEquals("s3", payload.sessionId)
        assertEquals(
            h.context.getString(R.string.notif_question, "Continue with Linux fallback?"),
            payload.title,
        )
        h.notifications.dispose()
    }

    @Test
    fun sessionIdleTriggersWhenRunningTransitionsToIdleWithoutTurnEnd() {
        val h = createHarness()
        h.observer.idleGraceMs = 40L
        h.seedSessions(listOf(sessionRow("s4", "Background Task")))

        h.observer.handleEventFrame(
            RemoteEventFrame.Emit(event = "api-session/status", args = listOf(JsonPrimitive("s4"), JsonPrimitive(true))),
        )
        assertTrue(h.backend.delivered.isEmpty())

        h.observer.handleEventFrame(
            RemoteEventFrame.Emit(event = "api-session/status", args = listOf(JsonPrimitive("s4"), JsonPrimitive(false))),
        )
        awaitDelivered(h.backend, 1)
        assertEquals(1, h.backend.delivered.size)
        val payload = h.backend.delivered.single()
        assertEquals(DshNotifications.CHANNEL_COMPLETIONS, payload.channel)
        assertEquals(h.context.getString(R.string.notif_session_idle, "Background Task"), payload.title)
        h.notifications.dispose()
    }

    @Test
    fun turnEndFollowedBySessionIdleStatusDoesNotDoubleNotify() {
        val h = createHarness()
        h.observer.idleGraceMs = 40L
        h.seedSessions(listOf(sessionRow("s5", "Single Alert")))

        h.observer.handleEventFrame(
            RemoteEventFrame.Emit(event = "api-session/status", args = listOf(JsonPrimitive("s5"), JsonPrimitive(true))),
        )
        h.store.notificationSink!!.invoke(
            "s5",
            SessionEventEnvelope(
                type = "turn/end",
                seq = 7L,
                time = 7L,
                data = buildJsonObject {
                    put("turn", 1)
                    putJsonObject("reason") { put("kind", "completed") }
                },
            ),
        )
        h.observer.handleEventFrame(
            RemoteEventFrame.Emit(event = "api-session/status", args = listOf(JsonPrimitive("s5"), JsonPrimitive(false))),
        )
        Thread.sleep(100L)

        assertEquals(
            "Expected exactly one notification for turn/end followed by api-session/status(false)",
            1,
            h.backend.delivered.size,
        )
        assertEquals(h.context.getString(R.string.notif_turn_complete, "Single Alert"), h.backend.delivered.single().title)
        h.notifications.dispose()
    }

    @Test
    fun sessionIdleBeforeTurnEndEmitsOnlyTurnComplete() {
        val h = createHarness()
        h.observer.idleGraceMs = 150L
        h.seedSessions(listOf(sessionRow("s-race", "Race Session")))

        h.observer.handleEventFrame(
            RemoteEventFrame.Emit(event = "api-session/status", args = listOf(JsonPrimitive("s-race"), JsonPrimitive(true))),
        )
        // Status arrives slightly before turn/end(completed).
        h.observer.handleEventFrame(
            RemoteEventFrame.Emit(event = "api-session/status", args = listOf(JsonPrimitive("s-race"), JsonPrimitive(false))),
        )
        h.store.notificationSink!!.invoke(
            "s-race",
            SessionEventEnvelope(
                type = "turn/end",
                seq = 12L,
                time = 12L,
                data = buildJsonObject {
                    put("turn", 1)
                    putJsonObject("reason") { put("kind", "completed") }
                },
            ),
        )

        // Wait past the idle grace period to confirm the pending SessionIdle never fires.
        Thread.sleep(260L)
        assertEquals(1, h.backend.delivered.size)
        assertEquals(h.context.getString(R.string.notif_turn_complete, "Race Session"), h.backend.delivered.single().title)
        h.notifications.dispose()
    }

    @Test
    fun rapidConsecutiveTurnsEachEmitOneNotification() {
        val h = createHarness()
        h.observer.idleGraceMs = 40L
        h.seedSessions(listOf(sessionRow("s-seq", "Multi Turn")))
        val sink = h.store.notificationSink!!

        // Turn 1: status(true) -> turn/end -> status(false)
        h.observer.handleEventFrame(
            RemoteEventFrame.Emit(event = "api-session/status", args = listOf(JsonPrimitive("s-seq"), JsonPrimitive(true))),
        )
        sink.invoke("s-seq", SessionEventEnvelope("turn/end", 1L, 1L, buildJsonObject {
            put("turn", 1); putJsonObject("reason") { put("kind", "completed") }
        }))
        h.observer.handleEventFrame(
            RemoteEventFrame.Emit(event = "api-session/status", args = listOf(JsonPrimitive("s-seq"), JsonPrimitive(false))),
        )

        // Turn 2 via turn/start: should clear notifiedCompletionSessions.
        sink.invoke("s-seq", SessionEventEnvelope("turn/start", 2L, 2L, buildJsonObject {}))
        sink.invoke("s-seq", SessionEventEnvelope("turn/end", 3L, 3L, buildJsonObject {
            put("turn", 2); putJsonObject("reason") { put("kind", "completed") }
        }))
        h.observer.handleEventFrame(
            RemoteEventFrame.Emit(event = "api-session/status", args = listOf(JsonPrimitive("s-seq"), JsonPrimitive(false))),
        )
        Thread.sleep(100L)

        assertEquals(2, h.backend.delivered.size)
        assertEquals(h.context.getString(R.string.notif_turn_complete, "Multi Turn"), h.backend.delivered[0].title)
        assertEquals(h.context.getString(R.string.notif_turn_complete, "Multi Turn"), h.backend.delivered[1].title)
        h.notifications.dispose()
    }

    @Test
    fun turnCompleteAndGoalCompleteBothEmit() {
        val h = createHarness()
        h.seedSessions(listOf(sessionRow("s-goal", "Goal Session")))
        val sink = h.store.notificationSink!!

        sink.invoke("s-goal", SessionEventEnvelope("turn/end", 1L, 1L, buildJsonObject {
            put("turn", 1); putJsonObject("reason") { put("kind", "completed") }
        }))
        sink.invoke("s-goal", SessionEventEnvelope("goal/change", 2L, 2L, buildJsonObject {
            putJsonObject("goal") {
                put("phase", "complete")
                put("objective", "All checks green")
            }
        }))

        assertEquals(2, h.backend.delivered.size)
        assertEquals(h.context.getString(R.string.notif_turn_complete, "Goal Session"), h.backend.delivered[0].title)
        assertEquals(h.context.getString(R.string.notif_goal_complete, "All checks green"), h.backend.delivered[1].title)
        h.notifications.dispose()
    }

    @Test
    fun turnStartAndStatusTrueCancelPendingSessionIdle() {
        val h = createHarness()
        h.observer.idleGraceMs = 150L
        val sink = h.store.notificationSink!!

        // Cancelled by turn/start.
        h.observer.handleEventFrame(
            RemoteEventFrame.Emit(event = "api-session/status", args = listOf(JsonPrimitive("s-c1"), JsonPrimitive(true))),
        )
        h.observer.handleEventFrame(
            RemoteEventFrame.Emit(event = "api-session/status", args = listOf(JsonPrimitive("s-c1"), JsonPrimitive(false))),
        )
        sink.invoke("s-c1", SessionEventEnvelope("turn/start", 1L, 1L, buildJsonObject {}))

        // Cancelled by api-session/status(true).
        h.observer.handleEventFrame(
            RemoteEventFrame.Emit(event = "api-session/status", args = listOf(JsonPrimitive("s-c2"), JsonPrimitive(true))),
        )
        h.observer.handleEventFrame(
            RemoteEventFrame.Emit(event = "api-session/status", args = listOf(JsonPrimitive("s-c2"), JsonPrimitive(false))),
        )
        h.observer.handleEventFrame(
            RemoteEventFrame.Emit(event = "api-session/status", args = listOf(JsonPrimitive("s-c2"), JsonPrimitive(true))),
        )

        Thread.sleep(260L)
        assertTrue("Expected pending SessionIdle notifications to be cancelled", h.backend.delivered.isEmpty())
        h.notifications.dispose()
    }

    @Test
    fun settingsTogglesDisableEachCategoryIndependently() {
        val h = createHarness()
        h.observer.idleGraceMs = 20L
        val sink = h.store.notificationSink!!

        // Disable turn complete only.
        h.observer.setSettingsForTest(AppSettings(notifyTurnComplete = false, notifyGoal = true, notifyNeedsAction = true))
        sink.invoke("s1", SessionEventEnvelope("turn/end", 1L, 1L, buildJsonObject {
            put("turn", 1); putJsonObject("reason") { put("kind", "completed") }
        }))
        h.observer.handleEventFrame(RemoteEventFrame.Emit(event = "api-session/status", args = listOf(JsonPrimitive("s1"), JsonPrimitive(true))))
        h.observer.handleEventFrame(RemoteEventFrame.Emit(event = "api-session/status", args = listOf(JsonPrimitive("s1"), JsonPrimitive(false))))
        Thread.sleep(60L)
        assertEquals(0, h.backend.delivered.size)

        // Goal still fires.
        sink.invoke("s1", SessionEventEnvelope("goal/change", 2L, 2L, buildJsonObject {
            putJsonObject("goal") { put("phase", "complete"); put("objective", "done") }
        }))
        assertEquals(1, h.backend.delivered.size)

        // Disable goal only.
        h.observer.setSettingsForTest(AppSettings(notifyTurnComplete = true, notifyGoal = false, notifyNeedsAction = true))
        sink.invoke("s1", SessionEventEnvelope("goal/change", 3L, 3L, buildJsonObject {
            putJsonObject("goal") { put("phase", "blocked"); putJsonObject("blockedReason") { put("message", "x") } }
        }))
        assertEquals(1, h.backend.delivered.size)

        // Needs action still fires.
        h.observer.handleEventFrame(
            RemoteEventFrame.Waterfall(
                event = "user-questions/request",
                eventId = "q-1",
                agentId = "s1",
                request = buildJsonObject {
                    putJsonArray("questions") { add(buildJsonObject { put("question", "ok?") }) }
                },
            ),
        )
        assertEquals(2, h.backend.delivered.size)

        // Disable needs action only.
        h.observer.setSettingsForTest(AppSettings(notifyTurnComplete = true, notifyGoal = true, notifyNeedsAction = false))
        h.observer.handleEventFrame(
            RemoteEventFrame.Waterfall(
                event = "approval/request",
                eventId = "a-1",
                agentId = "s1",
                request = buildJsonObject {
                    put("toolName", "bash"); put("reason", "bash: ls")
                },
            ),
        )
        h.observer.handleEventFrame(
            RemoteEventFrame.Waterfall(
                event = "user-questions/request",
                eventId = "q-2",
                agentId = "s1",
                request = buildJsonObject {
                    putJsonArray("questions") { add(buildJsonObject { put("question", "still?") }) }
                },
            ),
        )
        assertEquals(2, h.backend.delivered.size)
        h.notifications.dispose()
    }

    @Test
    fun foregroundSuppressionRespectsWindowFocusAndActiveSession() {
        var focused = true
        val h = createHarness(windowFocused = { focused })
        val sink = h.store.notificationSink!!
        h.setOpenSession("s1")

        // Focused + same open session -> suppressed.
        sink.invoke("s1", SessionEventEnvelope("turn/end", 1L, 1L, buildJsonObject {
            put("turn", 1); putJsonObject("reason") { put("kind", "completed") }
        }))
        assertEquals(0, h.backend.delivered.size)

        // Focused + different session -> posted.
        sink.invoke("s2", SessionEventEnvelope("turn/end", 2L, 2L, buildJsonObject {
            put("turn", 1); putJsonObject("reason") { put("kind", "completed") }
        }))
        assertEquals(1, h.backend.delivered.size)

        // Unfocused / minimized + same open session -> posted.
        focused = false
        sink.invoke("s1", SessionEventEnvelope("turn/end", 3L, 3L, buildJsonObject {
            put("turn", 2); putJsonObject("reason") { put("kind", "completed") }
        }))
        assertEquals(2, h.backend.delivered.size)

        // Null window is never treated as focused.
        assertFalse(DesktopWindowFocus.isWindowFocused(null))
        h.notifications.dispose()
    }

    @Test
    fun duplicateDedupKeyIsDropped() {
        val h = createHarness()
        val sink = h.store.notificationSink!!
        val sameTurnEnd = SessionEventEnvelope("turn/end", 42L, 42L, buildJsonObject {
            put("turn", 1); putJsonObject("reason") { put("kind", "completed") }
        })
        sink.invoke("s1", sameTurnEnd)
        sink.invoke("s1", sameTurnEnd)

        val sameQuestion = RemoteEventFrame.Waterfall(
            event = "user-questions/request",
            eventId = "evt-dup",
            agentId = "s1",
            request = buildJsonObject {
                putJsonArray("questions") { add(buildJsonObject { put("question", "Pick one") }) }
            },
        )
        h.observer.handleEventFrame(sameQuestion)
        h.observer.handleEventFrame(sameQuestion)

        assertEquals(2, h.backend.delivered.size)
        h.notifications.dispose()
    }

    @Test
    fun notifySendCommandIncludesExpectedArgsAndDoubleDash() {
        val actionCmd = buildNotifySendCommand(
            channel = DshNotifications.CHANNEL_ACTION,
            title = "Run this command?",
            text = "-rf /tmp/foo",
            iconPath = "/tmp/dsh-connect-icon.png",
        )
        assertEquals(
            listOf(
                "notify-send",
                "--app-name=DSH Connect",
                "--urgency=critical",
                "--icon=/tmp/dsh-connect-icon.png",
                "--",
                "Run this command?",
                "-rf /tmp/foo",
            ),
            actionCmd,
        )

        val completionCmd = buildNotifySendCommand(
            channel = DshNotifications.CHANNEL_COMPLETIONS,
            title = "Turn complete",
            text = "Open",
            iconPath = null,
        )
        assertEquals(
            listOf(
                "notify-send",
                "--app-name=DSH Connect",
                "--urgency=normal",
                "--",
                "Turn complete",
                "Open",
            ),
            completionCmd,
        )

        assertEquals("DSH Connect", DshNotifications.APP_NAME)
        assertTrue(actionCmd.none { it.contains("desktop-entry") })
        val markupCmd = buildNotifySendCommand(
            channel = DshNotifications.CHANNEL_COMPLETIONS,
            title = "Build complete",
            text = "a < b & c > d",
        )
        assertEquals("a &lt; b &amp; c &gt; d", markupCmd.last())
        assertEquals("low", notifySendUrgencyForChannel(DshNotifications.CHANNEL_CONNECTION))
        assertEquals("low", notifySendUrgencyForChannel(DshNotifications.CHANNEL_UPDATES))
        assertEquals("low", notifySendUrgencyForChannel(DshNotifications.CHANNEL_RUNTIME_UPDATES))
        assertEquals(TrayIcon.MessageType.WARNING, trayMessageTypeForChannel(DshNotifications.CHANNEL_ACTION))
        assertEquals(TrayIcon.MessageType.INFO, trayMessageTypeForChannel(DshNotifications.CHANNEL_COMPLETIONS))
        assertEquals(TrayIcon.MessageType.NONE, trayMessageTypeForChannel(DshNotifications.CHANNEL_CONNECTION))
    }

    @Test
    fun formatGVariantStringAndGdbusCommandHandleEscapingAndExactArgs() {
        val tricky = "-flag 'single' \"double\" \\slash\nline\rret\ttab\bback\u000Cff\u000Bvt 中文"
        assertEquals(
            "'-flag \\'single\\' \"double\" \\\\slash\\nline\\rret\\ttab\\bback\\fff\\vvt 中文'",
            formatGVariantString(tricky),
        )

        val actionCmd = buildGdbusNotifyCommand(
            channel = DshNotifications.CHANNEL_ACTION,
            title = "执行命令？",
            text = tricky,
            iconPath = "/tmp/dsh-connect-icon.png",
        )
        assertEquals(
            listOf(
                "gdbus",
                "call",
                "--session",
                "--timeout",
                "5",
                "--dest",
                "org.freedesktop.Notifications",
                "--object-path",
                "/org/freedesktop/Notifications",
                "--method",
                "org.freedesktop.Notifications.Notify",
                "--",
                "'DSH Connect'",
                "uint32 0",
                "'/tmp/dsh-connect-icon.png'",
                "'执行命令？'",
                "'-flag \\'single\\' \"double\" \\\\slash\\nline\\rret\\ttab\\bback\\fff\\vvt 中文'",
                "@as []",
                "@a{sv} {'urgency': <byte 2>}",
                "int32 -1",
            ),
            actionCmd,
        )
        val sepIndex = actionCmd.indexOf("--")
        assertTrue("Expected -- separator before Notify arguments", sepIndex > 0)
        assertEquals(8, actionCmd.size - sepIndex - 1)

        val completionCmd = buildGdbusNotifyCommand(
            channel = DshNotifications.CHANNEL_COMPLETIONS,
            title = "Turn complete",
            text = "Open",
            iconPath = null,
        )
        assertEquals("''", completionCmd[sepIndex + 3])
        assertEquals(
            "@a{sv} {'urgency': <byte 1>}",
            completionCmd[sepIndex + 7],
        )
        assertEquals("'DSH Connect'", actionCmd[sepIndex + 1])
        assertTrue(actionCmd.none { it.contains("desktop-entry") })
        val markupCmd = buildGdbusNotifyCommand(
            channel = DshNotifications.CHANNEL_COMPLETIONS,
            title = "Build complete",
            text = "a < b & c > d",
        )
        val markupSep = markupCmd.indexOf("--")
        assertEquals("'a &lt; b &amp; c &gt; d'", markupCmd[markupSep + 5])

        assertEquals(2, gdbusUrgencyByteForChannel(DshNotifications.CHANNEL_ACTION))
        assertEquals(1, gdbusUrgencyByteForChannel(DshNotifications.CHANNEL_COMPLETIONS))
        assertEquals(0, gdbusUrgencyByteForChannel(DshNotifications.CHANNEL_CONNECTION))
        assertEquals(0, gdbusUrgencyByteForChannel(DshNotifications.CHANNEL_UPDATES))
        assertEquals(0, gdbusUrgencyByteForChannel(DshNotifications.CHANNEL_RUNTIME_UPDATES))
    }

    @Test
    fun postSessionAndUpdateMethodsAreSafeInHeadlessEnvironment() {
        val context = object : Context() {}
        val notifications = DshNotifications(context)
        assertTrue(notifications.canPost())
        notifications.ensureChannels()
        notifications.postSession(
            channel = DshNotifications.CHANNEL_COMPLETIONS,
            id = 1001,
            title = "Turn complete: Demo",
            text = "Open",
            sessionId = "s1",
            actionLabel = "Open",
        )
        notifications.postUpdateAvailable("0.26.0")
        notifications.postRuntimeUpdate(42, "Harness update", "Restart to apply")
        notifications.dispose()
    }

    @Test
    fun notificationClickRestoresWindowAndHandlesSessionId() {
        val h = createHarness()
        var restored = 0
        h.observer.restoreWindow = { restored++ }
        h.observer.handleNotificationClick(null)
        assertEquals(1, restored)

        h.notifications.postSession(
            DshNotifications.CHANNEL_ACTION,
            2001,
            "Run this command?",
            "ls",
            "s-target",
        )
        h.backend.lastClick?.invoke("s-target")
        assertEquals(2, restored)
        h.notifications.dispose()
        assertTrue(h.backend.disposed)
    }

    @Test
    fun desktopGraphConstructsNotificationObserverAndDshNotifications() {
        val notifications = DesktopGraph.get(DshNotifications::class.java)
        val observer = DesktopGraph.get(NotificationObserver::class.java)
        assertNotNull(notifications)
        assertNotNull(observer)
    }

    @Test
    fun sessionStoreRunningSeedsIdleFallbackWithoutStatusTrue() {
        val h = createHarness()
        h.observer.idleGraceMs = 60L
        h.seedSessions(listOf(sessionRow("s-bg", "Background").copy(running = true)))
        h.awaitRunningSynced("s-bg")

        h.observer.handleEventFrame(
            RemoteEventFrame.Emit(
                event = "api-session/status",
                args = listOf(JsonPrimitive("s-bg"), JsonPrimitive(false)),
            ),
        )
        awaitDelivered(h.backend, 1)

        val payload = h.backend.delivered.single()
        assertEquals(DshNotifications.CHANNEL_COMPLETIONS, payload.channel)
        assertEquals(h.context.getString(R.string.notif_session_idle, "Background"), payload.title)
        assertEquals("s-bg", payload.sessionId)
        h.notifications.dispose()
    }

    @Test
    fun generationChangeClearsRunningNotifiedAndPendingState() {
        val h = createHarness()
        h.observer.idleGraceMs = 300L
        val sessionId = "s-reconnect"
        h.seedSessions(listOf(sessionRow(sessionId, "Reconnect").copy(running = true)))
        h.awaitRunningSynced(sessionId)

        // Schedule an idle alert, then reconnect before its grace expires.
        h.observer.handleEventFrame(
            RemoteEventFrame.Emit(
                event = "api-session/status",
                args = listOf(JsonPrimitive(sessionId), JsonPrimitive(false)),
            ),
        )
        h.awaitPendingIdle(sessionId)
        h.setConnectedGeneration(1)
        h.awaitConnectedGeneration(1)
        Thread.sleep(450L)
        assertTrue("pending SessionIdle should be canceled on reconnect", h.backend.delivered.isEmpty())

        // The old classifier running state is gone: a repeated status(false) does not fire.
        h.observer.handleEventFrame(
            RemoteEventFrame.Emit(
                event = "api-session/status",
                args = listOf(JsonPrimitive(sessionId), JsonPrimitive(false)),
            ),
        )
        Thread.sleep(350L)
        assertTrue(h.backend.delivered.isEmpty())

        // The new generation can still notify normally after a fresh run starts and ends.
        h.observer.handleEventFrame(
            RemoteEventFrame.Emit(
                event = "api-session/status",
                args = listOf(JsonPrimitive(sessionId), JsonPrimitive(true)),
            ),
        )
        h.observer.handleEventFrame(
            RemoteEventFrame.Emit(
                event = "api-session/status",
                args = listOf(JsonPrimitive(sessionId), JsonPrimitive(false)),
            ),
        )
        awaitDelivered(h.backend, 1)
        assertEquals(
            h.context.getString(R.string.notif_session_idle, "Reconnect"),
            h.backend.delivered.single().title,
        )

        // A new generation clears notifiedCompletionSessions, so the next TurnComplete is not
        // mistaken for a duplicate of the prior SessionIdle.
        h.setConnectedGeneration(2)
        h.awaitConnectedGeneration(2)
        // Clearing endedCompletionSessions on generation change allows a fresh post-reconnect
        // session/list snapshot to re-seed a session that started running while disconnected.
        h.seedSessions(listOf(sessionRow(sessionId, "Reconnect").copy(running = true, updatedAt = 2L)))
        h.awaitRunningSynced(sessionId)
        h.store.notificationSink!!.invoke(
            sessionId,
            SessionEventEnvelope(
                type = "turn/end",
                seq = 12L,
                time = 12L,
                data = buildJsonObject {
                    put("turn", 1)
                    putJsonObject("reason") { put("kind", "completed") }
                },
            ),
        )
        awaitDelivered(h.backend, 2)
        assertEquals(
            h.context.getString(R.string.notif_turn_complete, "Reconnect"),
            h.backend.delivered[1].title,
        )
        h.notifications.dispose()
    }

    @Test
    fun testNotificationDeliversExpectedPayload() {
        val h = createHarness()
        h.notifications.postTestNotification()
        awaitDelivered(h.backend, 1)

        val payload = h.backend.delivered.single()
        assertEquals(DshNotifications.CHANNEL_COMPLETIONS, payload.channel)
        assertEquals(DshNotifications.TEST_NOTIFICATION_ID, payload.id)
        assertEquals(h.context.getString(R.string.notif_test_title), payload.title)
        assertEquals(h.context.getString(R.string.notif_test_text), payload.text)
        assertNull(payload.sessionId)
        h.notifications.dispose()
    }

    @Test
    fun desktopConnectionManagerDoesNotSupportBackgroundService() {
        val h = createHarness()
        assertFalse(h.connectionManager.supportsBackgroundService)
        h.notifications.dispose()
    }

    @Test
    fun notificationClickPublishesSessionJumpRequestAndExtractsDeepLinks() {
        OpenNotificationSession.resetForTest()
        try {
            assertEquals(
                "sess-extra",
                extractNotificationSessionId("sess-extra", "dshmobile://host/current/session/sess-uri"),
            )
            assertEquals(
                "sess-uri",
                extractNotificationSessionId(null, "dshmobile://host/current/session/sess-uri"),
            )
            assertEquals(
                "sess-q",
                extractNotificationSessionId("  ", "dshmobile://host/current/session/sess-q?from=notif#top"),
            )
            assertNull(extractNotificationSessionId(null, "dshmobile://host/other/foo"))
            assertNull(extractNotificationSessionId(" ", null))

            var restored = 0
            val h = createHarness()
            h.observer.restoreWindow = { restored++ }
            h.observer.handleNotificationClick("sess-target")
            val first = OpenNotificationSession.request.value
            assertNotNull(first)
            assertEquals("sess-target", first!!.sessionId)
            assertEquals(1, restored)

            // Repeated click for the same session produces a new monotonic requestId.
            h.observer.handleNotificationClick("sess-target")
            val second = OpenNotificationSession.request.value!!
            assertEquals("sess-target", second.sessionId)
            assertTrue(second.requestId > first.requestId)
            assertEquals(2, restored)

            // Clearing an older requestId must not wipe a newer pending jump.
            OpenNotificationSession.clear(first.requestId)
            assertEquals(second, OpenNotificationSession.request.value)
            OpenNotificationSession.clear(second.requestId)
            assertNull(OpenNotificationSession.request.value)

            // Clicking a test notification (null sessionId) restores the window without jumping sessions.
            h.observer.handleNotificationClick(null)
            assertEquals(3, restored)
            assertNull(OpenNotificationSession.request.value)
            h.notifications.dispose()
        } finally {
            OpenNotificationSession.resetForTest()
        }
    }

    @Test
    fun clickRegistryRoutesNormalAndOutOfOrderClosedActions() {
        var now = 1_000L
        val registry = NotificationClickRegistry(
            maxActive = 2,
            maxRecentlyClosed = 2,
            closedGraceMs = 5_000L,
            nowMs = { now },
        )
        val clicked = mutableListOf<String?>()
        registry.register(10, "s1") { clicked.add(it) }
        registry.register(11, "s2") { clicked.add(it) }
        // Exceeding maxActive evicts the oldest entry (10).
        registry.register(12, "s3") { clicked.add(it) }
        assertNull(registry.consumeAction(10))

        // Normal ActionInvoked consumes entry once.
        val hit11 = registry.consumeAction(11)
        assertNotNull(hit11)
        hit11!!.onClick(hit11.sessionId)
        assertEquals(listOf("s2"), clicked)
        assertNull(registry.consumeAction(11))

        // Out-of-order NotificationClosed followed by ActionInvoked within grace window still routes.
        registry.markClosed(12)
        now += 1_000L
        val hit12 = registry.consumeAction(12)
        assertNotNull(hit12)
        hit12!!.onClick(hit12.sessionId)
        assertEquals(listOf("s2", "s3"), clicked)

        // Closed entry past grace window is dropped.
        registry.register(13, "s4") { clicked.add(it) }
        registry.markClosed(13)
        now += 6_000L
        assertNull(registry.consumeAction(13))
    }

    @Test
    fun libdbusNotifyMarshalingAndSignalParsingMatchFreedesktopSpec() {
        val lib = LinuxDbusNotificationClient.loadedLib ?: return
        val payload = DesktopNotificationPayload(
            channel = DshNotifications.CHANNEL_COMPLETIONS,
            id = 1001,
            title = "Turn complete",
            text = "a < b & c > d",
            sessionId = "sess-42",
            actionLabel = "Open",
        )
        val notifyMsg = LinuxDbusNotificationClient.buildNotifyMessage(
            lib = lib,
            payload = payload,
            iconPath = "/tmp/dsh-connect-icon.png",
        )
        assertNotNull("Expected Notify DBusMessage to build via libdbus-1", notifyMsg)
        try {
            assertEquals("susssasa{sv}i", lib.dbus_message_get_signature(notifyMsg!!))
        } finally {
            lib.dbus_message_unref(notifyMsg!!)
        }

        val actionSig = lib.dbus_message_new_signal(
            "/org/freedesktop/Notifications",
            "org.freedesktop.Notifications",
            "ActionInvoked",
        )!!
        try {
            val iter = Memory(256L)
            lib.dbus_message_iter_init_append(actionSig, iter)
            assertTrue(LinuxDbusNotificationClient.appendUint32(lib, iter, 77))
            assertTrue(LinuxDbusNotificationClient.appendString(lib, iter, "default"))
            val parsed = LinuxDbusNotificationClient.parseActionInvoked(lib, actionSig)
            assertEquals(LinuxDbusNotificationClient.ActionInvokedSignal(77, "default"), parsed)
            assertNull(LinuxDbusNotificationClient.parseNotificationClosed(lib, actionSig))
        } finally {
            lib.dbus_message_unref(actionSig)
        }

        val closedSig = lib.dbus_message_new_signal(
            "/org/freedesktop/Notifications",
            "org.freedesktop.Notifications",
            "NotificationClosed",
        )!!
        try {
            val iter = Memory(256L)
            lib.dbus_message_iter_init_append(closedSig, iter)
            assertTrue(LinuxDbusNotificationClient.appendUint32(lib, iter, 77))
            assertTrue(LinuxDbusNotificationClient.appendUint32(lib, iter, 2))
            assertEquals(77, LinuxDbusNotificationClient.parseNotificationClosed(lib, closedSig))
            assertNull(LinuxDbusNotificationClient.parseActionInvoked(lib, closedSig))
        } finally {
            lib.dbus_message_unref(closedSig)
        }
    }
}
