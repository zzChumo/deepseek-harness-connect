package com.labteto.dshmobile.runtime

import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket

/**
 * Loopback port occupancy, reusing the upstream (Android) decision byte for byte.
 *
 * Upstream `HarnessRuntimeController.isPortFree` binds a `ServerSocket` on `127.0.0.1:<port>` with
 * `SO_REUSEADDR` set, because Node binds the same way and a port in TIME_WAIT is therefore free for
 * it too. The desktop local harness runs `dsh web` on 127.0.0.1, so the same test applies verbatim.
 */
object PortGuard {

    /** The harness's default port, matching `ConnectController.DEFAULT_PORT`. */
    const val DEFAULT_PORT = 3080

    fun isPortFree(port: Int): Boolean = try {
        ServerSocket().use { socket ->
            socket.reuseAddress = true
            socket.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), port))
        }
        true
    } catch (e: java.io.IOException) {
        false
    }
}
