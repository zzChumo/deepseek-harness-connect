package com.labteto.dshmobile.notify

import android.content.Context
import com.labteto.dshmobile.R
import com.labteto.dshmobile.connection.AppSettings
import com.labteto.dshmobile.connection.ConnectionManager
import com.labteto.dshmobile.connection.HostsStore
import com.labteto.dshmobile.core.notify.CompletionClassifier
import com.labteto.dshmobile.core.notify.CompletionEvent
import com.labteto.dshmobile.core.permission.ApprovalPrompt
import com.labteto.dshmobile.core.permission.approvalPromptOf
import com.labteto.dshmobile.core.session.SessionEventEnvelope
import com.labteto.dshmobile.core.wire.dto.RemoteEventFrame
import com.labteto.dshmobile.data.SessionStore
import com.labteto.dshmobile.desktop.DesktopWindowFocus
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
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
        settingsJob = scope.launch {
            hostsStore.settings.collect {
                if (!settingsOverriddenForTest) settings = it
            }
        }
        scope.launch {
            connectionManager.eventFrames.collect { handleEventFrame(it) }
        }
    }

    internal fun setSettingsForTest(next: AppSettings) {
        settingsOverriddenForTest = true
        settingsJob?.cancel()
        settings = next
    }

    internal fun handleNotificationClick(sessionId: String?) {
        restoreWindow()
        if (!sessionId.isNullOrBlank()) {
            scope.launch {
                runCatching { store.openSession(sessionId) }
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
                        if (sessionId != null && isRunning) {
                            resetCompletionStateLocked(sessionId)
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
        val event = synchronized(classifierLock) {
            when (envelope.type) {
                "turn/start" -> {
                    resetCompletionStateLocked(sessionId)
                    classifier.markSessionRunning(sessionId)
                    null
                }
                "turn/end" -> {
                    val classified = classifier.classifyEvent(sessionId, envelope)
                    // Cancel any pending idle alert on turn/end (including aborted turns).
                    pendingIdleJobs.remove(sessionId)?.cancel()
                    classified
                }
                "goal/change" -> classifier.classifyEvent(sessionId, envelope)
                else -> null
            }
        }
        if (event != null) maybeNotify(event)
    }

    private fun resetCompletionStateLocked(sessionId: String) {
        pendingIdleJobs.remove(sessionId)?.cancel()
        notifiedCompletionSessions.remove(sessionId)
    }

    private fun maybeNotify(event: CompletionEvent) {
        when (event) {
            is CompletionEvent.TurnComplete -> {
                val spec = resolveSpec(event) ?: return
                val shouldDeliver = synchronized(classifierLock) {
                    pendingIdleJobs.remove(event.sessionId)?.cancel()
                    if (event.sessionId in notifiedCompletionSessions) {
                        false
                    } else if (isDuplicate(event.dedupKey)) {
                        false
                    } else {
                        notifiedCompletionSessions.add(event.sessionId)
                        true
                    }
                }
                if (shouldDeliver) {
                    postSpec(event.sessionId, spec)
                }
            }
            is CompletionEvent.SessionIdle -> {
                val graceMs = idleGraceMs
                synchronized(classifierLock) {
                    if (event.sessionId in notifiedCompletionSessions) return
                    pendingIdleJobs.remove(event.sessionId)?.cancel()
                    lateinit var job: Job
                    job = scope.launch {
                        delay(graceMs)
                        val spec = resolveSpec(event)
                        val shouldDeliver = synchronized(classifierLock) {
                            if (pendingIdleJobs[event.sessionId] !== job) {
                                false
                            } else {
                                pendingIdleJobs.remove(event.sessionId)
                                if (spec == null || event.sessionId in notifiedCompletionSessions) {
                                    false
                                } else if (isDuplicate(event.dedupKey)) {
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
                }
            }
            else -> {
                val spec = resolveSpec(event) ?: return
                if (isDuplicate(event.dedupKey)) return
                postSpec(event.sessionId, spec)
            }
        }
    }

    private fun resolveSpec(event: CompletionEvent): Spec? {
        if (!notifications.canPost()) return null
        // Suppress only the completion the user can already see happening.
        if (isWindowFocused() && store.isSessionOpen(event.sessionId)) return null

        return when (event) {
            is CompletionEvent.TurnComplete -> {
                if (!settings.notifyTurnComplete) return null
                Spec(
                    channel = DshNotifications.CHANNEL_COMPLETIONS,
                    title = context.getString(R.string.notif_turn_complete, sessionTitle(event.sessionId).orEmpty()),
                )
            }
            is CompletionEvent.GoalComplete -> {
                if (!settings.notifyGoal) return null
                Spec(
                    channel = DshNotifications.CHANNEL_COMPLETIONS,
                    title = context.getString(R.string.notif_goal_complete, event.objective.orEmpty()),
                )
            }
            is CompletionEvent.GoalBlocked -> {
                if (!settings.notifyGoal) return null
                Spec(
                    channel = DshNotifications.CHANNEL_COMPLETIONS,
                    title = context.getString(R.string.notif_goal_blocked, event.reason.orEmpty()),
                )
            }
            is CompletionEvent.ReviewRequested -> {
                if (!settings.notifyNeedsAction) return null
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
                if (!settings.notifyNeedsAction) return null
                Spec(
                    channel = DshNotifications.CHANNEL_ACTION,
                    title = context.getString(R.string.notif_question, event.firstQuestion.orEmpty()),
                )
            }
            is CompletionEvent.SessionIdle -> {
                if (!settings.notifyTurnComplete) return null
                Spec(
                    channel = DshNotifications.CHANNEL_COMPLETIONS,
                    title = context.getString(R.string.notif_session_idle, sessionTitle(event.sessionId).orEmpty()),
                )
            }
        }
    }

    private fun postSpec(sessionId: String, spec: Spec) {
        val text = spec.text ?: context.getString(R.string.notif_open)
        val id = notificationId(sessionId, spec.channel)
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
