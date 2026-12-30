package com.labteto.dshmobile.notify

import android.content.Context
import com.labteto.dshmobile.R
import com.labteto.dshmobile.connection.AppSettings
import com.labteto.dshmobile.connection.ConnectionManager
import com.labteto.dshmobile.connection.ConnectionUiState
import com.labteto.dshmobile.connection.HostsStore
import com.labteto.dshmobile.core.notify.CompletionClassifier
import com.labteto.dshmobile.core.notify.CompletionEvent
import com.labteto.dshmobile.core.permission.ApprovalPrompt
import com.labteto.dshmobile.core.permission.approvalPromptOf
import com.labteto.dshmobile.core.session.SessionEventEnvelope
import com.labteto.dshmobile.core.wire.dto.RemoteEventFrame
import com.labteto.dshmobile.data.SessionRow
import com.labteto.dshmobile.data.SessionStore
import com.labteto.dshmobile.desktop.DesktopRuntime
import com.labteto.dshmobile.desktop.DesktopWindowFocus
import com.labteto.dshmobile.ui.OpenNotificationSession
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Desktop counterpart of upstream's `NotificationObserver`.
 *
 * Key desktop adaptations over the excluded Android implementation:
 * 1. Connects [SessionStore.notificationSink] to [onSessionEvent] inside [start] so `turn/end`
 *    and `goal/change` events actually flow from per-session `session/follow` streams.
 * 2. Replaces Android `ActivityLifecycleCallbacks` with [DesktopWindowFocus.isPrimaryWindowFocused]
 *    so notifications are suppressed only when the main window is visible, focused, not minimized,
 *    and currently displaying the notified session.
 * 3. Handles notification clicks by restoring/focusing the primary window and opening the session.
 * 4. Synchronizes access to [CompletionClassifier] since `eventFrames` and `notificationSink` run
 *    on different coroutines.
 */
@Singleton
class NotificationObserver @Inject constructor(
    private val store: SessionStore,
    private val connectionManager: ConnectionManager,
    private val notifications: DshNotifications,
    private val hostsStore: HostsStore,
    @ApplicationContext private val context: Context,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val classifierLock = Any()
    private val classifier = CompletionClassifier()
    private val seen = LinkedHashSet<String>()
    private val pendingIdleJobs = HashMap<String, Job>()
    private val notifiedCompletionSessions = HashSet<String>()
    private val syncedRunningSessions = HashSet<String>()
    private val endedCompletionSessions = HashSet<String>()
    private var lastConnectedGeneration = 0

    @Volatile
    internal var idleGraceMs: Long = DEFAULT_IDLE_GRACE_MS

    @Volatile
    private var settings = AppSettings()

    @Volatile
    private var settingsOverriddenForTest = false

    private var settingsJob: Job? = null

    @Volatile
    private var started = false

    @Volatile
    internal var isWindowFocused: () -> Boolean = DesktopWindowFocus::isPrimaryWindowFocused

    @Volatile
    internal var restoreWindow: () -> Unit = DesktopWindowFocus::restoreAndFocusPrimaryWindow

    fun start() {
        if (started) return
        started = true
        notifications.ensureChannels()
        notifications.onNotificationClick = ::handleNotificationClick
        store.notificationSink = ::onSessionEvent
        settingsJob = launchCollector("settings") {
            hostsStore.settings.collect {
                if (!settingsOverriddenForTest) settings = it
            }
        }
        launchCollector("eventFrames") {
            connectionManager.eventFrames.collect { handleEventFrame(it) }
        }
        launchCollector("sessions") {
            store.sessions.collect { handleSessions(it) }
        }
        launchCollector("connectionState") {
            connectionManager.state.collect { handleConnectionState(it) }
        }
    }

    private fun launchCollector(name: String, block: suspend () -> Unit): Job =
        scope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                DesktopRuntime.logEvent(
                    "NotificationObserver $name collector failed: ${e.javaClass.simpleName}: ${e.message}",
                )
            }
        }

    private fun handleSessions(rows: List<SessionRow>) {
        synchronized(classifierLock) {
            syncRunningSessionsLocked(rows)
        }
    }

    private fun syncRunningSessionsLocked(rows: List<SessionRow>) {
        val runningIds = LinkedHashSet<String>()
        for (row in rows) {
            if (row.running) runningIds.add(row.sessionId)
        }
        endedCompletionSessions.retainAll(runningIds)
        for (sessionId in runningIds) {
            if (sessionId in syncedRunningSessions || sessionId in endedCompletionSessions) continue
            classifier.markSessionRunning(sessionId)
            DesktopRuntime.logEvent("notification running seeded session=$sessionId source=sessions")
        }
        syncedRunningSessions.clear()
        syncedRunningSessions.addAll(runningIds)
    }

    private fun handleConnectionState(state: ConnectionUiState) {
        val generation = state.connectedGeneration
        synchronized(classifierLock) {
            if (generation <= lastConnectedGeneration) return
            lastConnectedGeneration = generation
            classifier.resetRunning()
            notifiedCompletionSessions.clear()
            endedCompletionSessions.clear()
            for (sessionId in pendingIdleJobs.keys.toList()) {
                pendingIdleJobs.remove(sessionId)?.let { job ->
                    job.cancel()
                    DesktopRuntime.logEvent(
                        "SessionIdle pending canceled session=$sessionId reason=reconnect",
                    )
                }
            }
            syncedRunningSessions.clear()
            DesktopRuntime.logEvent("notification generation reset generation=$generation")
        }
    }

    internal fun setSettingsForTest(next: AppSettings) {
        settingsOverriddenForTest = true
        settingsJob?.cancel()
        settings = next
    }

    internal fun isRunningSyncedForTest(sessionId: String): Boolean =
        synchronized(classifierLock) { sessionId in syncedRunningSessions }

    internal fun hasPendingIdleForTest(sessionId: String): Boolean =
        synchronized(classifierLock) { pendingIdleJobs.containsKey(sessionId) }

    internal fun connectedGenerationForTest(): Int =
        synchronized(classifierLock) { lastConnectedGeneration }

    internal fun handleNotificationClick(sessionId: String?) {
        restoreWindow()
        if (!sessionId.isNullOrBlank()) {
            OpenNotificationSession.request(sessionId)
            if (store.currentSessionId.value != sessionId || store.currentConversation.value == null) {
                scope.launch {
                    runCatching { store.openSession(sessionId) }
                }
            }
        }
    }

    internal fun handleEventFrame(frame: RemoteEventFrame) {
        val event = synchronized(classifierLock) {
            when (frame) {
                is RemoteEventFrame.Waterfall ->
                    classifier.classifyWaterfall(frame.event, frame.eventId, frame.agentId, frame.request)

                is RemoteEventFrame.Emit -> {
                    if (frame.event == "api-session/status") {
                        val sessionId = frame.args.getOrNull(0)?.jsonPrimitive?.contentOrNull
                        val isRunning = frame.args.getOrNull(1)?.jsonPrimitive
                            ?.let { runCatching { it.content.toBoolean() }.getOrNull() } ?: false
                        if (sessionId != null) {
                            if (isRunning) {
                                resetCompletionStateLocked(sessionId, "status-true")
                            } else {
                                endedCompletionSessions.add(sessionId)
                            }
                            DesktopRuntime.logEvent(
                                "notification raw event api-session/status session=$sessionId running=$isRunning",
                            )
                        }
                    }
                    classifier.classifyNotification(frame.event, frame.args)
                }

                is RemoteEventFrame.Cancel,
                is RemoteEventFrame.Ready,
                is RemoteEventFrame.Unknown,
                -> null
            }
        }
        if (event != null) maybeNotify(event)
    }

    /**
     * One session event, forwarded by [SessionStore.notificationSink] from the session's follow
     * stream.
     */
    fun onSessionEvent(sessionId: String, envelope: SessionEventEnvelope) {
        if (envelope.type == "turn/start" || envelope.type == "turn/end" || envelope.type == "goal/change") {
            DesktopRuntime.logEvent("notification raw event ${envelope.type} session=$sessionId")
        }
        val event = synchronized(classifierLock) {
            when (envelope.type) {
                "turn/start" -> {
                    resetCompletionStateLocked(sessionId, "new-run")
                    classifier.markSessionRunning(sessionId)
                    null
                }
                "turn/end" -> {
                    val classified = classifier.classifyEvent(sessionId, envelope)
                    // Cancel any pending idle alert on turn/end (including aborted turns).
                    endedCompletionSessions.add(sessionId)
                    cancelPendingIdleLocked(sessionId, "turn/end")
                    classified
                }
                "goal/change" -> classifier.classifyEvent(sessionId, envelope)
                else -> null
            }
        }
        if (event != null) maybeNotify(event)
    }

    private fun resetCompletionStateLocked(sessionId: String, reason: String) {
        cancelPendingIdleLocked(sessionId, reason)
        notifiedCompletionSessions.remove(sessionId)
        endedCompletionSessions.remove(sessionId)
    }

    private fun cancelPendingIdleLocked(sessionId: String, reason: String) {
        pendingIdleJobs.remove(sessionId)?.let { job ->
            job.cancel()
            DesktopRuntime.logEvent("SessionIdle pending canceled session=$sessionId reason=$reason")
        }
    }

    private fun maybeNotify(event: CompletionEvent) {
        DesktopRuntime.logEvent("notification event ${eventType(event)} session=${event.sessionId}")
        when (event) {
            is CompletionEvent.TurnComplete -> {
                val spec = resolveSpec(event) ?: return
                val shouldDeliver = synchronized(classifierLock) {
                    cancelPendingIdleLocked(event.sessionId, "turn-complete")
                    when {
                        event.sessionId in notifiedCompletionSessions -> {
                            DesktopRuntime.logEvent(
                                "notification suppressed reason=duplicate event=${eventType(event)} session=${event.sessionId}",
                            )
                            false
                        }
                        isDuplicate(event.dedupKey) -> {
                            DesktopRuntime.logEvent(
                                "notification suppressed reason=duplicate event=${eventType(event)} session=${event.sessionId}",
                            )
                            false
                        }
                        else -> {
                            notifiedCompletionSessions.add(event.sessionId)
                            true
                        }
                    }
                }
                if (shouldDeliver) {
                    postSpec(event.sessionId, spec)
                }
            }
            is CompletionEvent.SessionIdle -> {
                val graceMs = idleGraceMs
                synchronized(classifierLock) {
                    if (event.sessionId in notifiedCompletionSessions) {
                        DesktopRuntime.logEvent(
                            "notification suppressed reason=duplicate event=${eventType(event)} session=${event.sessionId}",
                        )
                        return
                    }
                    cancelPendingIdleLocked(event.sessionId, "new-idle")
                    lateinit var job: Job
                    job = scope.launch {
                        delay(graceMs)
                        val spec = resolveSpec(event)
                        val shouldDeliver = synchronized(classifierLock) {
                            if (pendingIdleJobs[event.sessionId] !== job) {
                                false
                            } else {
                                pendingIdleJobs.remove(event.sessionId)
                                if (spec == null) {
                                    false
                                } else if (event.sessionId in notifiedCompletionSessions) {
                                    DesktopRuntime.logEvent(
                                        "notification suppressed reason=duplicate event=${eventType(event)} session=${event.sessionId}",
                                    )
                                    false
                                } else if (isDuplicate(event.dedupKey)) {
                                    DesktopRuntime.logEvent(
                                        "notification suppressed reason=duplicate event=${eventType(event)} session=${event.sessionId}",
                                    )
                                    false
                                } else {
                                    notifiedCompletionSessions.add(event.sessionId)
                                    true
                                }
                            }
                        }
                        if (shouldDeliver && spec != null) {
                            postSpec(event.sessionId, spec)
                        }
                    }
                    pendingIdleJobs[event.sessionId] = job
                    DesktopRuntime.logEvent(
                        "SessionIdle pending scheduled session=${event.sessionId} graceMs=$graceMs",
                    )
                }
            }
            else -> {
                val spec = resolveSpec(event) ?: return
                if (isDuplicate(event.dedupKey)) {
                    DesktopRuntime.logEvent(
                        "notification suppressed reason=duplicate event=${eventType(event)} session=${event.sessionId}",
                    )
                    return
                }
                postSpec(event.sessionId, spec)
            }
        }
    }

    private fun resolveSpec(event: CompletionEvent): Spec? {
        if (!notifications.canPost()) {
            DesktopRuntime.logEvent(
                "notification suppressed reason=canPost=false event=${eventType(event)} session=${event.sessionId}",
            )
            return null
        }
        // Suppress only the completion the user can already see happening.
        if (isWindowFocused() && store.isSessionOpen(event.sessionId)) {
            DesktopRuntime.logEvent(
                "notification suppressed reason=windowFocused+openSession event=${eventType(event)} session=${event.sessionId}",
            )
            return null
        }

        return when (event) {
            is CompletionEvent.TurnComplete -> {
                if (!settings.notifyTurnComplete) {
                    logSettingSuppressed(event, "notifyTurnComplete")
                    return null
                }
                Spec(
                    channel = DshNotifications.CHANNEL_COMPLETIONS,
                    title = context.getString(R.string.notif_turn_complete, sessionTitle(event.sessionId).orEmpty()),
                )
            }
            is CompletionEvent.GoalComplete -> {
                if (!settings.notifyGoal) {
                    logSettingSuppressed(event, "notifyGoal")
                    return null
                }
                Spec(
                    channel = DshNotifications.CHANNEL_COMPLETIONS,
                    title = context.getString(R.string.notif_goal_complete, event.objective.orEmpty()),
                )
            }
            is CompletionEvent.GoalBlocked -> {
                if (!settings.notifyGoal) {
                    logSettingSuppressed(event, "notifyGoal")
                    return null
                }
                Spec(
                    channel = DshNotifications.CHANNEL_COMPLETIONS,
                    title = context.getString(R.string.notif_goal_blocked, event.reason.orEmpty()),
                )
            }
            is CompletionEvent.ReviewRequested -> {
                if (!settings.notifyNeedsAction) {
                    logSettingSuppressed(event, "notifyNeedsAction")
                    return null
                }
                val prompt = approvalPromptOf(event.toolName, event.reason)
                Spec(
                    channel = DshNotifications.CHANNEL_ACTION,
                    title = if (prompt.kind == ApprovalPrompt.Kind.Command && event.toolName == "bash") {
                        context.getString(R.string.approval_command_title)
                    } else {
                        context.getString(R.string.notif_review_requested, event.toolName)
                    },
                    actionLabel = context.getString(R.string.notif_open),
                    text = prompt.detail?.take(NOTIFICATION_DETAIL_CHARS),
                )
            }
            is CompletionEvent.QuestionRequested -> {
                if (!settings.notifyNeedsAction) {
                    logSettingSuppressed(event, "notifyNeedsAction")
                    return null
                }
                Spec(
                    channel = DshNotifications.CHANNEL_ACTION,
                    title = context.getString(R.string.notif_question, event.firstQuestion.orEmpty()),
                )
            }
            is CompletionEvent.SessionIdle -> {
                if (!settings.notifyTurnComplete) {
                    logSettingSuppressed(event, "notifyTurnComplete")
                    return null
                }
                Spec(
                    channel = DshNotifications.CHANNEL_COMPLETIONS,
                    title = context.getString(R.string.notif_session_idle, sessionTitle(event.sessionId).orEmpty()),
                )
            }
        }
    }

    private fun logSettingSuppressed(event: CompletionEvent, setting: String) {
        DesktopRuntime.logEvent(
            "notification suppressed reason=settingDisabled event=${eventType(event)} " +
                "session=${event.sessionId} setting=$setting",
        )
    }

    private fun eventType(event: CompletionEvent): String = event.javaClass.simpleName ?: "CompletionEvent"

    private fun postSpec(sessionId: String, spec: Spec) {
        val text = spec.text ?: context.getString(R.string.notif_open)
        val id = notificationId(sessionId, spec.channel)
        DesktopRuntime.logEvent("notification dispatch channel=${spec.channel} id=$id session=$sessionId")
        notifications.postSession(spec.channel, id, spec.title, text, sessionId, spec.actionLabel)
    }

    private data class Spec(
        val channel: String,
        val title: String,
        val actionLabel: String? = null,
        /** The body; localized "Open" when null. */
        val text: String? = null,
    )

    private fun sessionTitle(sessionId: String): String? =
        store.sessions.value.firstOrNull { it.sessionId == sessionId }?.title

    private fun notificationId(sessionId: String, channel: String): Int {
        val offset = when (channel) {
            DshNotifications.CHANNEL_ACTION -> CHANNEL_ACTION_OFFSET
            DshNotifications.CHANNEL_CONNECTION -> CHANNEL_CONNECTION_OFFSET
            else -> CHANNEL_COMPLETIONS_OFFSET
        }
        val base = ((sessionId.hashCode() % 1000) + 1000) % 1000
        return base + offset
    }

    private fun isDuplicate(key: String): Boolean {
        synchronized(seen) {
            if (key in seen) return true
            seen.add(key)
            while (seen.size > MAX_DEDUP_KEYS) {
                val it = seen.iterator()
                if (it.hasNext()) {
                    it.next()
                    it.remove()
                } else {
                    break
                }
            }
            return false
        }
    }

    private companion object {
        const val MAX_DEDUP_KEYS = 1024
        const val CHANNEL_COMPLETIONS_OFFSET = 1000
        const val CHANNEL_ACTION_OFFSET = 2000
        const val CHANNEL_CONNECTION_OFFSET = 3000
        const val DEFAULT_IDLE_GRACE_MS = 350L

        /** Enough of a command to recognise it; the app shows all of it. */
        const val NOTIFICATION_DETAIL_CHARS = 400
    }
}
