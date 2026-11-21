package com.labteto.dshmobile.update

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** One file attached to a release, by the name GitHub lists it under. */
data class ReleaseAsset(val name: String, val url: String)

/** A release newer than the running build. */
data class AvailableUpdate(
    val version: String,
    val url: String,
    val apk: ReleaseAsset? = null,
    val checksums: ReleaseAsset? = null,
)

/**
 * Desktop counterpart of the APK update checker.
 *
 * The phone app asks GitHub for a newer release and hands the APK to Termux. Windows updates come
 * from a new installer download, not from inside the app, so this checker is deliberately inert:
 * no release is ever offered and the manual "check now" reports the running version as current.
 * The Settings row and the update dialog stay compiled against the same API as the phone app.
 */
class UpdateChecker {

    private val _available = MutableStateFlow<AvailableUpdate?>(null)
    val available: StateFlow<AvailableUpdate?> = _available.asStateFlow()
    val latest: StateFlow<AvailableUpdate?> = _available.asStateFlow()

    suspend fun checkOnce(currentVersion: String) = Unit

    suspend fun checkNow(currentVersion: String): CheckOutcome = CheckOutcome.UpToDate(currentVersion)

    suspend fun dismiss(version: String) = Unit

    sealed interface CheckOutcome {
        data class Available(val update: AvailableUpdate) : CheckOutcome
        data class UpToDate(val latest: String) : CheckOutcome
        data class Dismissed(val version: String) : CheckOutcome
        data object Unreachable : CheckOutcome
    }
}
