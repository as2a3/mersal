package com.aslan.mersal.discovery

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

private const val NSD_TYPE = "_mersal._tcp"
private const val TAG = "MersalNsd"

class NsdDiscovery(context: Context) : Discovery {
    private val appContext = context.applicationContext
    private val nsd = appContext.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val wifi = appContext.getSystemService(Context.WIFI_SERVICE) as WifiManager

    private val _peers = MutableStateFlow<List<PeerEndpoint>>(emptyList())
    override val peers: StateFlow<List<PeerEndpoint>> = _peers.asStateFlow()

    private val lock = Any()
    private var started = false
    private var generation = 0
    private var multicastLock: WifiManager.MulticastLock? = null
    private var registrationListener: NsdManager.RegistrationListener? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private val infoCallbacks = HashMap<String, NsdManager.ServiceInfoCallback>()
    private val instanceToId = HashMap<String, String>()

    // Legacy (SDK < 34) resolves must run one at a time.
    private val resolveQueue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false

    override suspend fun start(self: Advert) {
        val gen = synchronized(lock) {
            check(!started) { "Discovery already started" }
            started = true
            ++generation
        }
        try {
            val mlock = wifi.createMulticastLock("mersal-discovery").apply {
                setReferenceCounted(false)
                acquire()
            }
            synchronized(lock) { multicastLock = mlock }

            val info = NsdServiceInfo().apply {
                serviceName = serviceInstanceName(self.name, self.deviceId)
                serviceType = NSD_TYPE
                port = self.port
                self.toTxt().forEach { (k, v) -> setAttribute(k, v) }
            }
            val reg = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {}
                override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    Log.w(TAG, "registration failed: $errorCode")
                }
                override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {}
                override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    Log.w(TAG, "unregistration failed: $errorCode")
                }
            }
            synchronized(lock) { registrationListener = reg }
            nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, reg)

            val disc = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(serviceType: String) {}
                override fun onDiscoveryStopped(serviceType: String) {}
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                    Log.w(TAG, "start discovery failed: $errorCode")
                }
                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                    Log.w(TAG, "stop discovery failed: $errorCode")
                }

                override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                    if (!active(gen)) return
                    if (Build.VERSION.SDK_INT >= 34) watch(serviceInfo, self, gen) else enqueueResolve(serviceInfo, self, gen)
                }

                override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                    val name = serviceInfo.serviceName
                    val cb = synchronized(lock) {
                        resolveQueue.removeAll { it.serviceName == name }
                        infoCallbacks.remove(name)
                    }
                    if (cb != null && Build.VERSION.SDK_INT >= 34) quietly { nsd.unregisterServiceInfoCallback(cb) }
                    removeInstance(name, gen)
                }
            }
            synchronized(lock) { discoveryListener = disc }
            nsd.discoverServices(NSD_TYPE, NsdManager.PROTOCOL_DNS_SD, disc)
        } catch (t: Throwable) {
            teardown()
            throw t
        }
    }

    private fun active(gen: Int) = synchronized(lock) { started && generation == gen }

    private fun removeInstance(name: String, gen: Int) {
        synchronized(lock) {
            if (!started || generation != gen) return
            val id = instanceToId.remove(name) ?: return
            if (instanceToId.containsValue(id)) return
            _peers.value = _peers.value.filterNot { it.advert.deviceId == id }
        }
    }

    private fun watch(found: NsdServiceInfo, self: Advert, gen: Int) {
        val name = found.serviceName
        val cb = object : NsdManager.ServiceInfoCallback {
            override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                Log.w(TAG, "info callback registration failed for $name: $errorCode")
                synchronized(lock) { infoCallbacks.remove(name) }
            }

            override fun onServiceUpdated(serviceInfo: NsdServiceInfo) = handleResolved(serviceInfo, self, gen)

            override fun onServiceLost() = removeInstance(name, gen)

            override fun onServiceInfoCallbackUnregistered() {}
        }
        synchronized(lock) {
            if (infoCallbacks.containsKey(name)) return
            infoCallbacks[name] = cb
        }
        nsd.registerServiceInfoCallback(found, appContext.mainExecutor, cb)
    }

    private fun enqueueResolve(found: NsdServiceInfo, self: Advert, gen: Int) {
        synchronized(lock) {
            if (resolveQueue.none { it.serviceName == found.serviceName }) resolveQueue.addLast(found)
        }
        pumpResolve(self, gen)
    }

    @Suppress("DEPRECATION")
    private fun pumpResolve(self: Advert, gen: Int) {
        val next = synchronized(lock) {
            if (!started || generation != gen || resolving) return
            val n = resolveQueue.removeFirstOrNull() ?: return
            resolving = true
            n
        }
        fun done() {
            synchronized(lock) { resolving = false }
            pumpResolve(self, gen)
        }
        try {
            nsd.resolveService(next, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    Log.w(TAG, "resolve failed for ${serviceInfo.serviceName}: $errorCode")
                    done()
                }

                override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                    handleResolved(serviceInfo, self, gen)
                    done()
                }
            })
        } catch (e: Exception) {
            Log.w(TAG, "resolveService threw", e)
            done()
        }
    }

    @Suppress("DEPRECATION")
    private fun handleResolved(si: NsdServiceInfo, self: Advert, gen: Int) {
        val txt = si.attributes.mapValues { (_, v) -> v?.toString(Charsets.UTF_8) ?: "" }
        val advert = Advert.fromTxt(txt, si.port) ?: return
        if (advert.deviceId == self.deviceId) return
        val addrs = if (Build.VERSION.SDK_INT >= 34) si.hostAddresses else listOfNotNull(si.host)
        val host = (addrs.firstOrNull { it is java.net.Inet4Address } ?: addrs.firstOrNull())
            ?.hostAddress ?: return
        synchronized(lock) {
            if (!started || generation != gen) return
            instanceToId[si.serviceName] = advert.deviceId
            _peers.value = _peers.value.upsert(PeerEndpoint(advert, host))
        }
    }

    override suspend fun stop() = teardown()

    private fun teardown() {
        val snap = synchronized(lock) {
            val s = Snapshot(
                registrationListener, discoveryListener, infoCallbacks.values.toList(), multicastLock,
            )
            started = false
            generation++
            registrationListener = null
            discoveryListener = null
            multicastLock = null
            infoCallbacks.clear()
            instanceToId.clear()
            resolveQueue.clear()
            resolving = false
            _peers.value = emptyList()
            s
        }
        snap.disc?.let { quietly { nsd.stopServiceDiscovery(it) } }
        snap.reg?.let { quietly { nsd.unregisterService(it) } }
        if (Build.VERSION.SDK_INT >= 34) snap.callbacks.forEach { quietly { nsd.unregisterServiceInfoCallback(it) } }
        quietly { if (snap.lock?.isHeld == true) snap.lock.release() }
    }

    private class Snapshot(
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
