package com.aslan.mersal.discovery

import com.aslan.mersal.platform.IosListener
import com.aslan.mersal.platform.endpointAddress
import com.aslan.mersal.platform.nw.mersal_nw_parameters_create_plain_tcp
import com.aslan.mersal.platform.txtRecordToMap
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import platform.Foundation.NSLock
import platform.Network.nw_browse_descriptor_create_bonjour_service
import platform.Network.nw_browse_descriptor_set_include_txt_record
import platform.Network.nw_browse_result_change_result_added
import platform.Network.nw_browse_result_change_result_removed
import platform.Network.nw_browse_result_change_txt_record_changed
import platform.Network.nw_browse_result_copy_endpoint
import platform.Network.nw_browse_result_copy_txt_record_object
import platform.Network.nw_browse_result_get_changes
import platform.Network.nw_browse_result_t
import platform.Network.nw_browser_cancel
import platform.Network.nw_browser_create
import platform.Network.nw_browser_set_browse_results_changed_handler
import platform.Network.nw_browser_set_queue
import platform.Network.nw_browser_start
import platform.Network.nw_browser_t
import platform.Network.nw_connection_cancel
import platform.Network.nw_connection_copy_current_path
import platform.Network.nw_connection_create
import platform.Network.nw_connection_set_queue
import platform.Network.nw_connection_set_state_changed_handler
import platform.Network.nw_connection_start
import platform.Network.nw_connection_state_cancelled
import platform.Network.nw_connection_state_failed
import platform.Network.nw_connection_state_ready
import platform.Network.nw_connection_state_waiting
import platform.Network.nw_endpoint_get_bonjour_service_name
import platform.Network.nw_endpoint_get_port
import platform.Network.nw_endpoint_t
import platform.Network.nw_parameters_create
import platform.Network.nw_path_copy_effective_remote_endpoint
import platform.darwin.dispatch_queue_create
import kotlin.time.Duration.Companion.seconds

/** Bonjour service type and domain as Network.framework spells them (cf. [SERVICE_TYPE]). */
internal const val NW_SERVICE_TYPE = "_mersal._tcp"
internal const val NW_SERVICE_DOMAIN = "local."

private val RESOLVE_TIMEOUT = 5.seconds
private const val MAX_CONCURRENT_RESOLVES = 4

/**
 * Bonjour discovery with Network.framework; the iOS counterpart of `JmDnsDiscovery` / `NsdDiscovery`.
 *
 * **Advertising.** Network.framework only advertises through an `NWListener`, so [start] publishes
 * `_mersal._tcp` (instance name [serviceInstanceName], TXT [Advert.toTxt]) on the listener returned by
 * [listener] via [IosListener.advertise]; the advertised port is that listener's port. [start] throws
 * [IllegalStateException] if there is no listener yet (MersalNode listens before it starts discovery).
 * [stop] calls [IosListener.stopAdvertising].
 *
 * **Browsing.** An `NWBrowser` with TXT records. A Bonjour result carries no address, so each found
 * service is resolved by opening a short plain-TCP (no TLS) `NWConnection` to it, reading the
 * effective remote endpoint once it is ready, and cancelling it: first restricted to IPv4, then any
 * family, so IPv4 is preferred (see [pickAddress], [peerHost]). A resolve takes at most 5 s and at most
 * 4 run at a time. Side effect: the peer's TLS listener sees a TCP connection that closes without a
 * handshake, which it treats like any failed handshake (drops it).
 *
 * Same rules as the other platforms: our own deviceId is ignored, peers are deduped by deviceId in a
 * stable order ([upsert]), a peer is removed when its last service instance is lost, callbacks from an
 * earlier start are dropped (generation guard), and it can be started again after [stop].
 */
@OptIn(ExperimentalForeignApi::class)
class NwDiscovery(private val listener: () -> IosListener?) : Discovery {
    private val _peers = MutableStateFlow<List<PeerEndpoint>>(emptyList())
    override val peers: StateFlow<List<PeerEndpoint>> = _peers.asStateFlow()

    /** Guards every field below; they are touched from the browser queue and resolve coroutines. */
    private val lock = NSLock()
    private var started = false
    private var generation = 0
    private var browser: nw_browser_t = null
    private var advertisedOn: IosListener? = null
    private var scope: CoroutineScope? = null
    private val instanceToId = HashMap<String, String>()

    /** Pending resolve per service instance name; a newer result for the name replaces it. */
    private val resolving = HashMap<String, Job>()

    override suspend fun start(self: Advert) {
        val gen = lock.locked {
            check(!started) { "Discovery already started" }
            started = true
            ++generation
        }
        try {
            val target = listener() ?: throw IllegalStateException("No IosListener to advertise on; listen first")
            val resolveScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            lock.locked {
                advertisedOn = target
                scope = resolveScope
            }
            target.advertise(serviceInstanceName(self.name, self.deviceId), NW_SERVICE_TYPE, self.toTxt())

            val descriptor = nw_browse_descriptor_create_bonjour_service(NW_SERVICE_TYPE, NW_SERVICE_DOMAIN)
                ?: error("nw_browse_descriptor_create_bonjour_service failed")
            nw_browse_descriptor_set_include_txt_record(descriptor, true)
            val b = nw_browser_create(descriptor, nw_parameters_create()) ?: error("nw_browser_create failed")
            lock.locked { browser = b }
            val semaphore = Semaphore(MAX_CONCURRENT_RESOLVES)
            nw_browser_set_queue(b, dispatch_queue_create("com.aslan.mersal.discovery.browser", null))
            nw_browser_set_browse_results_changed_handler(b) { old, new, _ ->
                onResultChanged(old, new, self, gen, resolveScope, semaphore)
            }
            nw_browser_start(b)
        } catch (t: Throwable) {
            teardown()
            throw t
        }
    }

    private fun onResultChanged(
        old: nw_browse_result_t,
        new: nw_browse_result_t,
        self: Advert,
        gen: Int,
        resolveScope: CoroutineScope,
        semaphore: Semaphore,
    ) {
        val changes = nw_browse_result_get_changes(old, new)
        if ((changes and nw_browse_result_change_result_removed.toULong()) != 0uL) {
            instanceName(old)?.let { removeInstance(it, gen) }
            return
        }
        if ((changes and (nw_browse_result_change_result_added or nw_browse_result_change_txt_record_changed).toULong()) == 0uL) return
        val endpoint = nw_browse_result_copy_endpoint(new) ?: return
        val name = nw_endpoint_get_bonjour_service_name(endpoint)?.toKString() ?: return
        val txt = nw_browse_result_copy_txt_record_object(new)?.let { txtRecordToMap(it) } ?: emptyMap()
        val id = Advert.fromTxt(txt, 0)?.deviceId ?: return // Not a valid Mersal advert: don't resolve it.
        if (id == self.deviceId) return
        lock.locked {
            if (!started || generation != gen) return
            resolving.remove(name)?.cancel()
            val job = resolveScope.launch(start = CoroutineStart.LAZY) {
                val resolved = semaphore.withPermit { resolve(endpoint) } ?: return@launch
                publish(name, Advert.fromTxt(txt, resolved.second) ?: return@launch, resolved.first, gen)
            }
            resolving[name] = job
            job.start()
        }
    }

    private suspend fun publish(name: String, advert: Advert, host: String, gen: Int) {
        val self = currentCoroutineContext()[Job]
        lock.locked {
            if (!started || generation != gen || resolving[name] !== self) return
            resolving.remove(name)
            instanceToId[name] = advert.deviceId
            _peers.value = _peers.value.upsert(PeerEndpoint(advert, host))
        }
    }

    private fun removeInstance(name: String, gen: Int) {
        lock.locked {
            if (!started || generation != gen) return
            resolving.remove(name)?.cancel()
            val id = instanceToId.remove(name) ?: return
            if (instanceToId.containsValue(id)) return
            _peers.value = _peers.value.filterNot { it.advert.deviceId == id }
        }
    }

    override suspend fun stop() = teardown()

    private fun teardown() {
        val (b, target, resolveScope) = lock.locked {
            Triple(browser, advertisedOn, scope).also {
                started = false
                generation++
                browser = null
                advertisedOn = null
                scope = null
                resolving.clear()
                instanceToId.clear()
                _peers.value = emptyList()
            }
        }
        resolveScope?.cancel()
        if (b != null) nw_browser_cancel(b)
        target?.stopAdvertising()
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun instanceName(result: nw_browse_result_t): String? =
    nw_browse_result_copy_endpoint(result)?.let { nw_endpoint_get_bonjour_service_name(it)?.toKString() }

/**
 * Resolves a Bonjour service [endpoint] to (host, port) within [RESOLVE_TIMEOUT]: an IPv4-only
 * attempt and an any-family attempt run side by side; IPv4 wins if it connects.
 */
@OptIn(ExperimentalForeignApi::class)
private suspend fun resolve(endpoint: nw_endpoint_t): Pair<String, Int>? = withTimeoutOrNull(RESOLVE_TIMEOUT) {
    coroutineScope {
        val v4 = async { connectOnce(endpoint, ipv4Only = true) }
        val any = async { connectOnce(endpoint, ipv4Only = false) }
        val first = v4.await()
        val second = if (first != null) null.also { any.cancel() } else any.await()
        val candidates = listOfNotNull(first, second)
        // Both attempts reach the same advertised service, hence the same port.
        pickAddress(candidates.map { it.first })?.let { it to candidates.first().second }
    }
}

/**
 * Opens a plain TCP connection to [endpoint], waits until it is ready, and returns the address and
 * port it reached; null if it could not connect. The connection is always cancelled.
 */
@OptIn(ExperimentalForeignApi::class)
private suspend fun connectOnce(endpoint: nw_endpoint_t, ipv4Only: Boolean): Pair<String, Int>? {
    val connection = nw_connection_create(endpoint, mersal_nw_parameters_create_plain_tcp(ipv4Only)) ?: return null
    val ready = CompletableDeferred<Boolean>()
    nw_connection_set_queue(connection, dispatch_queue_create("com.aslan.mersal.discovery.resolve", null))
    nw_connection_set_state_changed_handler(connection) { state, _ ->
        when (state) {
            nw_connection_state_ready -> ready.complete(true)
            nw_connection_state_waiting, nw_connection_state_failed, nw_connection_state_cancelled -> ready.complete(false)
        }
    }
    nw_connection_start(connection)
    try {
        if (!ready.await()) return null
        val remote = nw_connection_copy_current_path(connection)?.let { nw_path_copy_effective_remote_endpoint(it) }
            ?: return null
        val address = endpointAddress(remote) ?: return null
        return address to nw_endpoint_get_port(remote).toInt()
    } finally {
        nw_connection_cancel(connection)
    }
}

/** The address to use among resolved [candidates]: the first IPv4 one, else the first; see [peerHost]. */
internal fun pickAddress(candidates: List<String>): String? =
    (candidates.firstOrNull { isIpv4(it) } ?: candidates.firstOrNull())?.let { peerHost(it) }

/**
 * [address] as a [PeerEndpoint.host]. A `%scope` is kept only on link-local IPv6 (fe80::/10), which
 * cannot be reached without it; this matches the JVM/Android `InetAddress.hostAddress` the other
 * discoveries publish, and Network.framework parses it back (`nw_endpoint_create_host`).
 */
internal fun peerHost(address: String): String {
    val percent = address.indexOf('%')
    if (percent < 0 || ':' !in address || isLinkLocalV6(address)) return address
    return address.substring(0, percent)
}

private fun isIpv4(address: String) = address.isNotEmpty() && address.all { it.isDigit() || it == '.' }

private fun isLinkLocalV6(address: String): Boolean {
    val a = address.lowercase()
    return a.startsWith("fe8") || a.startsWith("fe9") || a.startsWith("fea") || a.startsWith("feb")
}

private inline fun <T> NSLock.locked(block: () -> T): T {
    lock()
    try {
        return block()
    } finally {
        unlock()
    }
}
