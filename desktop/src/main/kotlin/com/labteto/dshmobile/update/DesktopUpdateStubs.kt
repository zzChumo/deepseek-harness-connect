package com.labteto.dshmobile.update

import android.content.Intent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject

enum class PauseReason { Interrupted, Metered }

sealed interface UpdaterState {
    val update: AvailableUpdate? get() = null
    data object Idle : UpdaterState
    data class Installing(val confirm: Intent? = null, val confirmShown: Boolean = false) : UpdaterState
    data object ConfirmMetered : UpdaterState
    data object ConfirmUnverified : UpdaterState
    data object NeedsPermission : UpdaterState
    data object Rejected : UpdaterState
    data class InstallFailed(val detail: String = "") : UpdaterState
    data class Paused(val reason: PauseReason) : UpdaterState
}


class InAppUpdater @Inject constructor() {
    private val _state = MutableStateFlow<UpdaterState>(UpdaterState.Idle)
    val state: StateFlow<UpdaterState> = _state.asStateFlow()

    fun download(update: AvailableUpdate, allowMetered: Boolean) = Unit
    fun cancel() = Unit
    fun installAnyway() = Unit
    fun install() = Unit
    fun acknowledge() = Unit
    fun permissionRequested() = Unit
    fun permissionReturned() = Unit
    fun confirmShown() = Unit
    fun confirmReturned() = Unit
    fun permissionIntent(): Intent = Intent()
}

data class JustUpdated(val version: String, val notes: String? = null, val releaseUrl: String = "")

class JustUpdatedTracker {
    fun consume(): JustUpdated? = null
}

class AppJustUpdatedTracker @Inject constructor() {
    val tracker: JustUpdatedTracker = JustUpdatedTracker()
}
