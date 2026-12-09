package com.aslan.mersal.discovery

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

private const val NSD_TYPE = "_mersal._tcp"

class NsdDiscovery(context: Context) : Discovery {
    private val appContext = context.applicationContext
    private val nsd = appContext.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val wifi = appContext.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager

    private val _peers = MutableStateFlow<List<PeerEndpoint>>(emptyList())
    override val peers: StateFlow<List<PeerEndpoint>> = _peers.asStateFlow()

    private val lock = Any()
    private var started = false
    private var multicastLock: WifiManager.MulticastLock? = null
    private var registrationListener: NsdManager.RegistrationListener? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private val infoCallbacks = HashMap<String, NsdManager.ServiceInfoCallback>()
    private val instanceToId = HashMap<String, String>()

    override suspend fun start(self: Advert) {
        synchronized(lock) {
            check(!started) { "Discovery already started" }
            started = true
        }
        multicastLock = wifi.createMulticastLock("mersal-discovery").apply {
            setReferenceCounted(false)
            acquire()
        }

        val info = NsdServiceInfo().apply {
            serviceName = "${self.name} (${self.deviceId.take(8)})"
            serviceType = NSD_TYPE
            port = self.port
            self.toTxt().forEach { (k, v) -> setAttribute(k, v) }
        }
        val reg = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {}
            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {}
            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
        }
        registrationListener = reg
        nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, reg)

        val disc = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (Build.VERSION.SDK_INT >= 34) watch(serviceInfo, self) else resolveLegacy(serviceInfo, self)
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                val name = serviceInfo.serviceName
                val cb = synchronized(lock) { infoCallbacks.remove(name) }
                if (cb != null && Build.VERSION.SDK_INT >= 34) quietly { nsd.unregisterServiceInfoCallback(cb) }
                val id = synchronized(lock) { instanceToId.remove(name) } ?: return
                _peers.update { list -> list.filterNot { it.advert.deviceId == id } }
            }
        }
        discoveryListener = disc
        nsd.discoverServices(NSD_TYPE, NsdManager.PROTOCOL_DNS_SD, disc)
    }

    private fun watch(found: NsdServiceInfo, self: Advert) {
        val name = found.serviceName
        if (synchronized(lock) { infoCallbacks.containsKey(name) }) return
        val cb = object : NsdManager.ServiceInfoCallback {
            override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                synchronized(lock) { infoCallbacks.remove(name) }
            }

            override fun onServiceUpdated(serviceInfo: NsdServiceInfo) = handleResolved(serviceInfo, self)

            override fun onServiceLost() {
                val id = synchronized(lock) { instanceToId.remove(name) } ?: return
                _peers.update { list -> list.filterNot { it.advert.deviceId == id } }
            }

            override fun onServiceInfoCallbackUnregistered() {}
        }
        synchronized(lock) { infoCallbacks[name] = cb }
        nsd.registerServiceInfoCallback(found, appContext.mainExecutor, cb)
    }

    @Suppress("DEPRECATION")
    private fun resolveLegacy(found: NsdServiceInfo, self: Advert) {
        nsd.resolveService(found, object : NsdManager.ResolveListener {
            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
            override fun onServiceResolved(serviceInfo: NsdServiceInfo) = handleResolved(serviceInfo, self)
        })
    }

    @Suppress("DEPRECATION")
    private fun handleResolved(si: NsdServiceInfo, self: Advert) {
        val txt = si.attributes.mapValues { (_, v) -> v?.toString(Charsets.UTF_8) ?: "" }
        val advert = Advert.fromTxt(txt, si.port) ?: return
        if (advert.deviceId == self.deviceId) return
        val addrs = if (Build.VERSION.SDK_INT >= 34) si.hostAddresses else listOfNotNull(si.host)
        val host = (addrs.firstOrNull { it is java.net.Inet4Address } ?: addrs.firstOrNull())
            ?.hostAddress ?: return
        synchronized(lock) { instanceToId[si.serviceName] = advert.deviceId }
        val peer = PeerEndpoint(advert, host)
        _peers.update { list -> list.filterNot { it.advert.deviceId == advert.deviceId } + peer }
    }

    override suspend fun stop() {
        val (reg, disc, callbacks, mlock) = synchronized(lock) {
            if (!started) return
            started = false
            val snapshot = Quad(registrationListener, discoveryListener, infoCallbacks.values.toList(), multicastLock)
            registrationListener = null
            discoveryListener = null
            multicastLock = null
            infoCallbacks.clear()
            instanceToId.clear()
            snapshot
        }
        disc?.let { quietly { nsd.stopServiceDiscovery(it) } }
        reg?.let { quietly { nsd.unregisterService(it) } }
        if (Build.VERSION.SDK_INT >= 34) callbacks.forEach { quietly { nsd.unregisterServiceInfoCallback(it) } }
        quietly { if (mlock?.isHeld == true) mlock.release() }
        _peers.value = emptyList()
    }

    private data class Quad(
        val reg: NsdManager.RegistrationListener?,
        val disc: NsdManager.DiscoveryListener?,
        val callbacks: List<NsdManager.ServiceInfoCallback>,
        val lock: WifiManager.MulticastLock?,
    )
}

private inline fun quietly(block: () -> Unit) {
    try {
        block()
    } catch (_: Exception) {
    }
}
