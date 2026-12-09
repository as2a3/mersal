package com.aslan.mersal.discovery

import com.aslan.mersal.platform.IosListener
import com.aslan.mersal.platform.endpointAddress
import com.aslan.mersal.platform.nw.mersal_nw_parameters_create_plain_tcp
import com.aslan.mersal.platform.txtRecordToMap
import com.aslan.mersal.platform.describe
import com.aslan.mersal.platform.nwLog
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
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
import platform.Network.nw_browser_set_state_changed_handler
import platform.Network.nw_browser_start
import platform.Network.nw_browser_state_failed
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
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Bonjour service type and domain as Network.framework spells them (cf. [SERVICE_TYPE]). */
internal const val NW_SERVICE_TYPE = "_mersal._tcp"
internal const val NW_SERVICE_DOMAIN = "local."

private val RESOLVE_TIMEOUT = 5.seconds
private val IPV4_GRACE = 300.milliseconds
private val BROWSER_RETRY_DELAY = 2.seconds
private const val MAX_CONCURRENT_RESOLVES = 4

/**
 * Bonjour discovery with Network.framework; the iOS counterpart of `JmDnsDiscovery` / `NsdDiscovery`.
 *
 * **Advertising.** Network.framework only advertises through an `NWListener`, so [start] publishes
 * `_mersal._tcp` (instance name [serviceInstanceName], TXT [Advert.toTxt]) on the listener returned by
 * [listener] via [IosListener.advertise]; the advertised port is that listener's port. [start] throws
 * [IllegalStateException] if there is no listener yet (MersalNode listens before it starts discovery).
 * [stop] calls [IosListener.stopAdvertising]. If the listener is replaced, [listenerChanged] moves the advert.
 * [startBrowsingOnly] (send-only nodes) browses without advertising and never touches [listener];
 * [listenerChanged] is then a no-op.
 *
 * **Browsing.** An `NWBrowser` with TXT records. If the browser fails it is recreated once, after
 * [BROWSER_RETRY_DELAY]; after a second failure browsing stays off until the next [start]. A Bonjour
 * result carries no address, so each found service is resolved by opening a short plain-TCP (no TLS)
 * `NWConnection` to it, reading the effective remote endpoint once it is ready, and cancelling it
 * (see [resolve]: any address family first, then a short IPv4-only attempt if that gave IPv6). A
 * resolve takes at most 5 s and at most 4 run at a time. Side effect: the peer's TLS listener sees a
 * TCP connection that closes without a handshake, which it treats like any failed handshake (drops it).
 *
 * Same rules as the other platforms: our own deviceId is ignored, peers are deduped by deviceId in a
 * stable order ([InstanceTable]), a peer is removed when its last service instance is lost or turns
 * invalid / changes deviceId, callbacks from an earlier start are dropped (generation guard), and it can
 * be started again after [stop]. Adverts are untrusted LAN input: no exception escapes a
 * Network.framework callback (that would abort the process); failures are logged and skipped.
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
    private var advertisedSelf: Advert? = null
    private var scope: CoroutineScope? = null
    private val table = InstanceTable()

    /** Pending resolve per service instance name; a newer result for the name replaces it. */
    private val resolving = HashMap<String, Job>()

    /** What one start browses with: [selfId] is ignored; [gen] is its generation. */
    private class Session(val selfId: String, val gen: Int, val scope: CoroutineScope, val semaphore: Semaphore)

    override suspend fun start(self: Advert) = begin(self.deviceId, advert = self)

    override suspend fun startBrowsingOnly(selfId: String) = begin(selfId, advert = null)

    /** Starts browsing (ignoring [selfId]) and, if [advert] is non-null, advertises it on [listener]. */
    private fun begin(selfId: String, advert: Advert?) {
        val gen = lock.locked {
            check(!started) { "Discovery already started" }
            started = true
            ++generation
        }
        try {
            val resolveScope = CoroutineScope(
                SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> nwLog("discovery: $e") },
            )
            // Read the listener under the lock, as listenerChanged() does: a listener replaced before
            // this block is picked up here, one replaced after it is moved to by listenerChanged().
            lock.locked {
                scope = resolveScope
                if (advert != null) {
                    val target = listener() ?: throw IllegalStateException("No IosListener to advertise on; listen first")
                    advertisedOn = target
                    advertisedSelf = advert
                    target.advertise(serviceInstanceName(advert.name, advert.deviceId), NW_SERVICE_TYPE, advert.toTxt())
                }
            }
            startBrowser(Session(selfId, gen, resolveScope, Semaphore(MAX_CONCURRENT_RESOLVES)), retriesLeft = 1)
        } catch (t: Throwable) {
            teardown()
            throw t
        }
    }

    private fun active(gen: Int) = started && generation == gen

    private fun startBrowser(session: Session, retriesLeft: Int) {
        val descriptor = nw_browse_descriptor_create_bonjour_service(NW_SERVICE_TYPE, NW_SERVICE_DOMAIN)
            ?: error("nw_browse_descriptor_create_bonjour_service failed")
        nw_browse_descriptor_set_include_txt_record(descriptor, true)
        val b = nw_browser_create(descriptor, nw_parameters_create()) ?: error("nw_browser_create failed")
        lock.locked {
            if (!active(session.gen)) return // Stopped meanwhile (only possible on a retry).
            browser = b
        }
        nw_browser_set_queue(b, dispatch_queue_create("com.aslan.mersal.discovery.browser", null))
        nw_browser_set_state_changed_handler(b) { state, error ->
            guarded("browser state") {
                if (state == nw_browser_state_failed) onBrowserFailed(b, session, retriesLeft, error?.describe())
            }
        }
        nw_browser_set_browse_results_changed_handler(b) { old, new, _ ->
            guarded("browse result") { onResultChanged(old, new, session) }
        }
        nw_browser_start(b)
    }

    private fun onBrowserFailed(failed: nw_browser_t, session: Session, retriesLeft: Int, error: String?) {
        val current = lock.locked { active(session.gen) && browser === failed }
        if (!current) return
        nw_browser_cancel(failed)
        if (retriesLeft <= 0) {
            nwLog("discovery: browser failed again ($error); browsing stays off until restart")
            return
        }
        nwLog("discovery: browser failed ($error); recreating in $BROWSER_RETRY_DELAY")
        session.scope.launch {
            delay(BROWSER_RETRY_DELAY)
            if (lock.locked { active(session.gen) }) startBrowser(session, retriesLeft - 1)
        }
    }

    private fun onResultChanged(old: nw_browse_result_t, new: nw_browse_result_t, session: Session) {
        val changes = nw_browse_result_get_changes(old, new)
        if ((changes and nw_browse_result_change_result_removed.toULong()) != 0uL) {
            instanceName(old)?.let { removeInstance(it, session.gen) }
            return
        }
        if ((changes and (nw_browse_result_change_result_added or nw_browse_result_change_txt_record_changed).toULong()) == 0uL) return
        val endpoint = nw_browse_result_copy_endpoint(new) ?: return
        val name = nw_endpoint_get_bonjour_service_name(endpoint)?.toKString() ?: return
        val txt = nw_browse_result_copy_txt_record_object(new)?.let { txtRecordToMap(it) } ?: emptyMap()
        // Null for an invalid advert or our own: such an instance is dropped and not resolved.
        val id = Advert.fromTxt(txt, 0)?.deviceId?.takeIf { it != session.selfId }
        lock.locked {
            if (!active(session.gen)) return
            resolving.remove(name)?.cancel()
            val resolveIt = table.advertChanged(name, id)
            _peers.value = table.peers
            if (!resolveIt) return
            val job = session.scope.launch(start = CoroutineStart.LAZY) {
                val job = currentCoroutineContext()[Job]
                try {
                    val resolved = session.semaphore.withPermit { resolve(endpoint) } ?: return@launch
                    val advert = Advert.fromTxt(txt, resolved.second) ?: return@launch
                    publish(name, PeerEndpoint(advert, resolved.first), session.gen, job)
                } finally {
                    lock.locked { if (resolving[name] === job) resolving.remove(name) }
                }
            }
            resolving[name] = job
            job.start()
        }
    }

    private fun publish(name: String, peer: PeerEndpoint, gen: Int, job: Job?) {
        lock.locked {
            if (!active(gen) || resolving[name] !== job) return
            table.put(name, peer)
            _peers.value = table.peers
        }
    }

    private fun removeInstance(name: String, gen: Int) {
        lock.locked {
            if (!active(gen)) return
            resolving.remove(name)?.cancel()
            table.remove(name)
            _peers.value = table.peers
        }
    }

    override suspend fun stop() = teardown()

    /**
     * Call after the listener that [listener] returns was replaced (e.g. the old one failed): while
     * started, the advert moves to the new listener (and so to its port). No-op when stopped or
     * browsing only.
     */
    fun listenerChanged() {
        lock.locked {
            val self = advertisedSelf ?: return // Not started, browsing only, or start is still running.
            val target = listener() ?: return
            if (target === advertisedOn) return
            advertisedOn?.stopAdvertising()
            advertisedOn = target
            // Under the lock, so a concurrent stop() cannot run between this and its stopAdvertising().
            target.advertise(serviceInstanceName(self.name, self.deviceId), NW_SERVICE_TYPE, self.toTxt())
        }
    }

    /** The listener currently advertised on, for tests. */
    internal val advertisingOn: IosListener? get() = lock.locked { advertisedOn }

    private fun teardown() {
        val (b, target, resolveScope) = lock.locked {
            Triple(browser, advertisedOn, scope).also {
                started = false
                generation++
                browser = null
                advertisedOn = null
                advertisedSelf = null
                scope = null
                resolving.clear()
                table.clear()
                _peers.value = emptyList()
            }
        }
        resolveScope?.cancel()
        if (b != null) nw_browser_cancel(b)
        target?.stopAdvertising()
    }
}

/**
 * Published peers per Bonjour service instance (not thread-safe; [NwDiscovery] holds its lock). A
 * deviceId stays listed while any of its instances does; [peers] keeps a stable order ([upsert]).
 */
internal class InstanceTable {
    private val instanceToId = HashMap<String, String>()

    var peers: List<PeerEndpoint> = emptyList()
        private set

    fun put(instance: String, peer: PeerEndpoint) {
        if (instanceToId[instance].let { it != null && it != peer.advert.deviceId }) remove(instance)
        instanceToId[instance] = peer.advert.deviceId
        peers = peers.upsert(peer)
    }

    fun remove(instance: String) {
        val id = instanceToId.remove(instance) ?: return
        if (instanceToId.containsValue(id)) return
        peers = peers.filterNot { it.advert.deviceId == id }
    }

    /**
     * [instance]'s TXT now announces [id] (null: invalid, or ourselves). Drops what the instance
     * published unless it is still [id]; returns whether the instance should be (re)resolved.
     */
    fun advertChanged(instance: String, id: String?): Boolean {
        if (instanceToId[instance].let { it != null && it != id }) remove(instance)
        return id != null
    }

    fun clear() {
        instanceToId.clear()
        peers = emptyList()
    }
}

/** Runs a Network.framework callback body: nothing may escape to C (Kotlin/Native would abort). */
private inline fun guarded(what: String, block: () -> Unit) {
    try {
        block()
    } catch (e: Throwable) {
        nwLog("discovery: $what callback failed: $e")
    }
}

@OptIn(ExperimentalForeignApi::class)
private fun instanceName(result: nw_browse_result_t): String? =
    nw_browse_result_copy_endpoint(result)?.let { nw_endpoint_get_bonjour_service_name(it)?.toKString() }

/**
 * Resolves a Bonjour service [endpoint] to (host, port) within [RESOLVE_TIMEOUT]. Connects with any
 * address family first (one probe when that already reaches IPv4); if it reached IPv6, an IPv4-only
 * attempt gets [IPV4_GRACE] to win, else the IPv6 address is used ([pickAddress]).
 */
@OptIn(ExperimentalForeignApi::class)
private suspend fun resolve(endpoint: nw_endpoint_t): Pair<String, Int>? = withTimeoutOrNull(RESOLVE_TIMEOUT) {
    val any = connectOnce(endpoint, ipv4Only = false) ?: return@withTimeoutOrNull null
    val v4 = if (isIpv4(any.first)) null else withTimeoutOrNull(IPV4_GRACE) { connectOnce(endpoint, ipv4Only = true) }
    // Both reach the same advertised service, hence the same port.
    pickAddress(listOfNotNull(v4?.first, any.first))?.let { it to any.second }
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
        guarded("resolve state") {
            when (state) {
                nw_connection_state_ready -> ready.complete(true)
                nw_connection_state_waiting, nw_connection_state_failed, nw_connection_state_cancelled -> ready.complete(false)
            }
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
