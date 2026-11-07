package com.labteto.dshmobile.termux

import android.content.Intent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** How a start left the sign-in. Kept so the connect screen's copy is the phone app's copy. */
enum class StartSignIn { SIGNED_IN, NO_TOKEN, REFUSED, UNREACHABLE }

/** Why a Termux command did not do what was asked. */
sealed interface HarnessControlFailure {
    data object NotInstalled : HarnessControlFailure
    data object PermissionDenied : HarnessControlFailure
    data object ExternalAppsDisabled : HarnessControlFailure
    data object DshMissing : HarnessControlFailure
    data object NodeMissing : HarnessControlFailure
    data class Exited(val tail: String) : HarnessControlFailure
    data class ReadyTimeout(val tail: String) : HarnessControlFailure
    data class TermuxUnavailable(val detail: String?) : HarnessControlFailure
    data class InstallFailed(val detail: String) : HarnessControlFailure
}

/** What the controller is doing, or last did. */
sealed interface HarnessControl {
    data object Idle : HarnessControl
    data class Starting(val port: Int) : HarnessControl
    data class Stopping(val port: Int) : HarnessControl
    data class Installing(val version: String) : HarnessControl
    data class Started(val port: Int, val signIn: StartSignIn) : HarnessControl
    data class Failed(val reason: HarnessControlFailure) : HarnessControl

    val busy: Boolean get() = this is Starting || this is Stopping || this is Installing
}

/**
 * Desktop counterpart of the Termux harness controls.
 *
 * On a phone these start a harness inside Termux on the same device. On Windows the harness runs on
 * the PC or the phone it is reached over the network, so this controller is inert: it reports no
 * Termux, starts nothing and never emits a state. The connect screen's loopback card therefore stays
 * where it belongs — a phone-only setup — while LAN/relay and manual entry work normally.
 */
class TermuxHarnessController {

    private val _state = MutableStateFlow<HarnessControl>(HarnessControl.Idle)
    val state: StateFlow<HarnessControl> = _state.asStateFlow()

    val termuxInstalled: Boolean get() = false

    fun hasPermission(): Boolean = false

    fun launchTermuxIntent(): Intent? = null

    fun start(port: Int) = Unit

    fun stop(port: Int) = Unit

    fun installUpdate(version: String, url: String, assetName: String, checksumsUrl: String?) = Unit

    fun acknowledge() {
        _state.value = HarnessControl.Idle
    }
}
