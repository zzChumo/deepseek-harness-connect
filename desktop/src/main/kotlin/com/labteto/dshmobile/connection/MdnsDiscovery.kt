package com.labteto.dshmobile.connection

import java.net.Inet4Address
import java.util.concurrent.CopyOnWriteArrayList
import javax.jmdns.JmDNS
import javax.jmdns.ServiceEvent
import javax.jmdns.ServiceInfo
import javax.jmdns.ServiceListener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Desktop counterpart of Android's NSD-based relay discovery, on JmDNS.
 *
 * Android's `NsdManager` is a platform browser for the same DNS-SD records; on Windows the JVM has
 * no such browser, so JmDNS does the browsing. The record contract is unchanged: only services that
 * declare `relay=dsh-relay` and a version this build understands are offered, because `_dsh._tcp`
 * belongs to the ecosystem, not to this client.
 */
class MdnsDiscovery {

    suspend fun browse(
        windowMs: Long = DEFAULT_WINDOW_MS,
        onFound: (DiscoveredHost) -> Unit = {},
    ): List<DiscoveredHost> = withContext(Dispatchers.IO) {
        val found = CopyOnWriteArrayList<DiscoveredHost>()
        val jmdns = runCatching { JmDNS.create() }.getOrNull() ?: return@withContext emptyList()
        val listener = object : ServiceListener {
            override fun serviceAdded(event: ServiceEvent) = Unit
            override fun serviceRemoved(event: ServiceEvent) = Unit
            override fun serviceResolved(event: ServiceEvent) {
                val relay = asRelay(event.info) ?: return
                if (found.none { it.host == relay.host && it.port == relay.port }) {
                    found.add(relay)
                    onFound(relay)
                }
            }
        }
        try {
            jmdns.addServiceListener(SERVICE_TYPE, listener)
            delay(windowMs)
        } finally {
            runCatching { jmdns.removeServiceListener(SERVICE_TYPE, listener) }
            runCatching { jmdns.close() }
        }
        found.toList()
    }

    private fun asRelay(info: ServiceInfo): DiscoveredHost? {
        if (info.getPropertyString("relay") != RELAY_SERVICE) return null
        if (info.getPropertyString("v") != SUPPORTED_VERSION) return null
        val address = info.inet4Addresses.firstOrNull { it is Inet4Address } ?: return null
        val host = (address as Inet4Address).hostAddress ?: return null
        val port = info.port.takeIf { it in 1..65535 } ?: return null
        val tls = info.getPropertyString("tls") ?: TLS_OFF
        val pin = info.getPropertyString("pin")?.takeIf { it.isNotBlank() }
        return DiscoveredHost(
            host = host,
            port = port,
            description = null,
            useTls = tls != TLS_OFF,
            fingerprint = pin,
            isRelay = true,
        )
    }

    companion object {
        private const val SERVICE_TYPE = "_dsh._tcp.local."
        private const val RELAY_SERVICE = "dsh-relay"
        private const val SUPPORTED_VERSION = "1"
        private const val TLS_OFF = "off"
        const val DEFAULT_WINDOW_MS: Long = 4_000L
    }
}
