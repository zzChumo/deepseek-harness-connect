package com.labteto.dshmobile.connection

/**
 * Desktop counterpart of the Android foreground service.
 *
 * On a phone the service exists to pin the process while the screen is off, because Android may
 * freeze or kill a background app. A Windows desktop app keeps running while minimised, so there
 * is nothing to pin: [ConnectionManager]'s calls to start/stop it land on the shimmed
 * `ContextCompat.startForegroundService` / `Context.stopService` and do nothing. The class itself
 * stays so the manager's `ConnectionService::class.java` reference compiles unchanged.
 */
class ConnectionService private constructor() {
    companion object {
        const val ACTION_STOP: String = "com.labteto.dshmobile.connection.STOP"
    }
}
