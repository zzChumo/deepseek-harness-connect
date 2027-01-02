package com.labteto.dshmobile.ui

import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * One notification-click request to bring a specific session onto screen.
 *
 * Each click receives a monotonic [requestId] so clicking a second notification for the same
 * session (for example while Settings or the Files tab is open) still triggers navigation.
 */
data class NotificationSessionRequest(
    val sessionId: String,
    val requestId: Long,
)

/**
 * Process-wide bus connecting notification clicks (desktop D-Bus / SystemTray and Android
 * `MainActivity` intents) to `AppRoot`, `MainScreen`, and `ChatScreen`.
 *
 * Modeled after `OpenRuntimeControls`: a single pending request survives route transitions
 * (e.g. closing Settings before `MainScreen` composes) and is cleared once consumed.
 */
object OpenNotificationSession {
    private val nextId = AtomicLong(1L)
    private val _request = MutableStateFlow<NotificationSessionRequest?>(null)
    val request: StateFlow<NotificationSessionRequest?> = _request.asStateFlow()

    fun request(sessionId: String) {
        val trimmed = sessionId.trim()
        if (trimmed.isEmpty()) return
        _request.value = NotificationSessionRequest(trimmed, nextId.getAndIncrement())
    }

    fun clear(requestId: Long) {
        val current = _request.value ?: return
        if (current.requestId == requestId) {
            _request.value = null
        }
    }

    internal fun resetForTest() {
        _request.value = null
    }
}

private const val SESSION_DEEP_LINK_PREFIX = "dshmobile://host/current/session/"

/**
 * Extracts a target session id from either an explicit intent extra (`dsh_session_id`) or the
 * notification deep-link URI (`dshmobile://host/current/session/<sessionId>`).
 */
internal fun extractNotificationSessionId(extraSessionId: String?, dataUri: String?): String? {
    extraSessionId?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
    val uri = dataUri?.trim() ?: return null
    if (!uri.startsWith(SESSION_DEEP_LINK_PREFIX)) return null
    return uri.removePrefix(SESSION_DEEP_LINK_PREFIX)
        .substringBefore('?')
        .substringBefore('#')
        .trim('/')
        .takeIf { it.isNotEmpty() }
}
