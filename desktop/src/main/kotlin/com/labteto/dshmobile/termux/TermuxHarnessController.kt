package com.labteto.dshmobile.termux

import android.content.Intent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Desktop counterpart of the Termux harness controls.
 *
 * `StartSignIn`, `HarnessControlFailure` and `HarnessControl` are provided by `:sharedUi`.
 * On a phone these start a harness inside Termux on the same device. On desktop the harness runs
 * natively or is reached over the network, so this controller is inert: it reports no Termux,
 * starts nothing and never emits a state.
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
