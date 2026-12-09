package com.aslan.mersal.discovery

import java.net.Inet4Address
import java.net.InetAddress
import javax.jmdns.JmDNS
import javax.jmdns.ServiceEvent
import javax.jmdns.ServiceInfo
import javax.jmdns.ServiceListener
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext

class JmDnsDiscovery(private val bindAddress: InetAddress? = null) : Discovery {
    private val _peers = MutableStateFlow<List<PeerEndpoint>>(emptyList())
    override val peers: StateFlow<List<PeerEndpoint>> = _peers.asStateFlow()

    private val lock = Any()
    private var jmdns: JmDNS? = null
    private var listener: ServiceListener? = null
    private var registered: ServiceInfo? = null
    private val instanceToId = HashMap<String, String>()

    override suspend fun start(self: Advert) {
        synchronized(lock) {
            check(jmdns == null) { "Discovery already started" }
        }
        withContext(Dispatchers.IO) {
            val dns = if (bindAddress != null) JmDNS.create(bindAddress) else JmDNS.create()
            val instance = "${self.name} (${self.deviceId.take(8)})"
            val info = ServiceInfo.create(SERVICE_TYPE, instance, self.port, 0, 0, self.toTxt())
            val l = object : ServiceListener {
                override fun serviceAdded(event: ServiceEvent) {
                    dns.requestServiceInfo(event.type, event.name, true)
                }

                override fun serviceRemoved(event: ServiceEvent) {
                    val id = synchronized(lock) { instanceToId.remove(event.name) } ?: return
                    _peers.update { list -> list.filterNot { it.advert.deviceId == id } }
                }

                override fun serviceResolved(event: ServiceEvent) {
                    val si = event.info
                    val txt = si.propertyNames.toList().associateWith { si.getPropertyString(it) ?: "" }
                    val advert = Advert.fromTxt(txt, si.port) ?: return
                    if (advert.deviceId == self.deviceId) return
                    val addrs = si.inetAddresses
                    val host = (addrs.firstOrNull { it is Inet4Address } ?: addrs.firstOrNull())
                        ?.hostAddress ?: return
                    synchronized(lock) { instanceToId[event.name] = advert.deviceId }
                    val peer = PeerEndpoint(advert, host)
                    _peers.update { list -> list.filterNot { it.advert.deviceId == advert.deviceId } + peer }
                }
            }
            synchronized(lock) {
                if (jmdns != null) {
                    quietly { dns.close() }
                    throw IllegalStateException("Discovery already started")
                }
                jmdns = dns
                listener = l
                registered = info
            }
            dns.registerService(info)
            dns.addServiceListener(SERVICE_TYPE, l)
        }
    }

    override suspend fun stop() {
        val (dns, l, info) = synchronized(lock) {
            Triple(jmdns, listener, registered).also {
                jmdns = null; listener = null; registered = null; instanceToId.clear()
            }
        }
        if (dns != null) {
            withContext(Dispatchers.IO) {
                quietly { if (l != null) dns.removeServiceListener(SERVICE_TYPE, l) }
                quietly { if (info != null) dns.unregisterService(info) }
                quietly { dns.close() }
            }
        }
        _peers.value = emptyList()
    }
}

private inline fun quietly(block: () -> Unit) {
    try {
        block()
    } catch (_: Exception) {
    }
}
