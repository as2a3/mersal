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
import kotlinx.coroutines.withContext

class JmDnsDiscovery(private val bindAddress: InetAddress? = null) : Discovery {
    private val _peers = MutableStateFlow<List<PeerEndpoint>>(emptyList())
    override val peers: StateFlow<List<PeerEndpoint>> = _peers.asStateFlow()

    private val lock = Any()
    private var jmdns: JmDNS? = null
    private var listener: ServiceListener? = null
    private var registered: ServiceInfo? = null
    private var generation = 0
    private val instanceToId = HashMap<String, String>()

    override suspend fun start(self: Advert) {
        val gen = synchronized(lock) {
            check(jmdns == null) { "Discovery already started" }
            ++generation
        }
        withContext(Dispatchers.IO) {
            val dns = if (bindAddress != null) JmDNS.create(bindAddress) else JmDNS.create()
            var l: ServiceListener? = null
            var info: ServiceInfo? = null
            try {
                info = ServiceInfo.create(
                    SERVICE_TYPE, serviceInstanceName(self.name, self.deviceId), self.port, 0, 0, self.toTxt(),
                )
                l = object : ServiceListener {
                    override fun serviceAdded(event: ServiceEvent) {
                        if (synchronized(lock) { generation == gen && jmdns != null }) {
                            dns.requestServiceInfo(event.type, event.name, true)
                        }
                    }

                    override fun serviceRemoved(event: ServiceEvent) {
                        synchronized(lock) {
                            if (generation != gen) return
                            val id = instanceToId.remove(event.name) ?: return
                            if (instanceToId.containsValue(id)) return
                            _peers.value = _peers.value.filterNot { it.advert.deviceId == id }
                        }
                    }

                    override fun serviceResolved(event: ServiceEvent) {
                        val si = event.info
                        val txt = si.propertyNames.toList().associateWith { si.getPropertyString(it) ?: "" }
                        val advert = Advert.fromTxt(txt, si.port) ?: return
                        if (advert.deviceId == self.deviceId) return
                        val addrs = si.inetAddresses
                        val host = (addrs.firstOrNull { it is Inet4Address } ?: addrs.firstOrNull())
                            ?.hostAddress ?: return
                        synchronized(lock) {
                            if (generation != gen || jmdns == null) return
                            instanceToId[event.name] = advert.deviceId
                            _peers.value = _peers.value.upsert(PeerEndpoint(advert, host))
                        }
                    }
                }
                synchronized(lock) {
                    check(generation == gen && jmdns == null) { "Discovery already started" }
                    jmdns = dns
                    listener = l
                    registered = info
                }
                dns.registerService(info)
                dns.addServiceListener(SERVICE_TYPE, l)
            } catch (t: Throwable) {
                synchronized(lock) {
                    if (jmdns === dns) {
                        jmdns = null; listener = null; registered = null; instanceToId.clear()
                    }
                }
                quietly { if (l != null) dns.removeServiceListener(SERVICE_TYPE, l) }
                quietly { if (info != null) dns.unregisterService(info) }
                quietly { dns.close() }
                _peers.value = emptyList()
                throw t
            }
        }
    }

    override suspend fun stop() {
        val (dns, l, info) = synchronized(lock) {
            Triple(jmdns, listener, registered).also {
                generation++
                jmdns = null; listener = null; registered = null; instanceToId.clear()
                _peers.value = emptyList()
            }
        }
        if (dns != null) {
            withContext(Dispatchers.IO) {
                quietly { if (l != null) dns.removeServiceListener(SERVICE_TYPE, l) }
                quietly { if (info != null) dns.unregisterService(info) }
                quietly { dns.close() }
            }
        }
    }
}

private inline fun quietly(block: () -> Unit) {
    try {
        block()
    } catch (_: Exception) {
    }
}
