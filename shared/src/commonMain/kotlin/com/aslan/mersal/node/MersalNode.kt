package com.aslan.mersal.node

import com.aslan.mersal.discovery.Advert
import com.aslan.mersal.discovery.Discovery
import com.aslan.mersal.discovery.PeerEndpoint
import com.aslan.mersal.discovery.upsert
import com.aslan.mersal.pairing.LocalInfo
import com.aslan.mersal.pairing.PairingResult
import com.aslan.mersal.pairing.PairingSession
import com.aslan.mersal.platform.ConnectionLimits
import com.aslan.mersal.platform.Listener
import com.aslan.mersal.platform.SecureConnection
import com.aslan.mersal.platform.SecureTransport
import com.aslan.mersal.protocol.Fingerprint
import com.aslan.mersal.protocol.ProtocolJson
import com.aslan.mersal.protocol.capDeviceName
import com.aslan.mersal.transfer.FileSink
import com.aslan.mersal.transfer.OutgoingItem
import com.aslan.mersal.transfer.ReceivePolicy
import com.aslan.mersal.transfer.TransferResult
import com.aslan.mersal.transfer.TransferSession
import com.aslan.mersal.trust.TextStorage
import com.aslan.mersal.trust.TrustStore
import com.aslan.mersal.trust.TrustedPeer
import kotlinx.coroutines.IO
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlin.concurrent.Volatile
import kotlin.uuid.Uuid

private const val MAX_NAME_LENGTH = 64

/** A missing or blank name falls back to the default name; a missing policy to ASK. */
@Serializable
private data class Settings(val name: String? = null, val policy: ReceivePolicy = ReceivePolicy.ASK)

/** What [start] loads; immutable afterwards. */
internal class NodeCore(val deviceId: String, val transport: SecureTransport, val trust: TrustStore) {
    val fingerprint: Fingerprint get() = transport.localFingerprint
}

/**
 * The local Mersal node: identity, secure transport, discovery, trust store, settings, and the
 * pairing/transfer sessions, behind [NodeController]. Identity, persistence and the save
 * location come from [platform]; [platformName] is advertised to peers.
 *
 * All work runs in a child of [scope] on [Dispatchers.IO]. A node is started once; [stop] is final.
 * [limits] are the connection limits this node was configured with; the platform's transport
 * applies them. [throttle] limits incoming pairing attempts.
 *
 * In [NodeMode.SendOnly] the node only sends to already-paired devices: [start] reads identity,
 * trust and settings but never listens and only browses ([Discovery.startBrowsingOnly]); [pair]
 * reports an error; [setName], [setPolicy] and [unpair] do nothing; [port] throws. Nothing is
 * ever written to the trust or settings storage.
 */
class MersalNode(
    private val platform: NodePlatform,
    private val platformName: String,
    private val defaultName: String,
    private val discovery: Discovery,
    scope: CoroutineScope,
    val limits: ConnectionLimits = ConnectionLimits(),
    throttle: PairingThrottle = PairingThrottle(),
    val mode: NodeMode = NodeMode.Full,
) : NodeController {
    private val sendOnly = mode == NodeMode.SendOnly

    private val job = SupervisorJob(scope.coroutineContext[Job])
    private val scope = CoroutineScope(scope.coroutineContext + job + Dispatchers.IO)

    /** Parent of pending settings/trust writes, which [stop] lets finish before cancelling. */
    private val persistJob = SupervisorJob(job)
    private val persistScope = CoroutineScope(this.scope.coroutineContext + persistJob)
    private val startCalled = MutableStateFlow(false)

    /** Set under [discoveryLock] by [stop]; nothing is advertised afterwards. */
    private var stopped = false

    /** Under [discoveryLock]: whether discovery should run (see [setDiscoveryActive]). */
    private var discoveryWanted = true

    /** Under [discoveryLock]: whether [discovery] is currently started. */
    private var discoveryRunning = false

    @Volatile
    private var core: NodeCore? = null

    @Volatile
    private var listener: Listener? = null

    private val settingsStorage = readable(platform.settingsStorage(), "settings")
    private val settingsLock = Mutex()
    private val discoveryLock = Mutex()
    private val incoming = IncomingHandler(this)

    /** Limits incoming pairing attempts per IP and overall. Replaceable before [start] (tests inject a clock). */
    internal var pairThrottle = throttle

    private val _localName = MutableStateFlow(defaultName)
    private val _policy = MutableStateFlow(ReceivePolicy.ASK)
    private val manualPeers = MutableStateFlow<List<PeerEndpoint>>(emptyList())
    private val trusted = MutableStateFlow<List<TrustedPeer>>(emptyList())
    private val selfId = MutableStateFlow<String?>(null)
    internal val pairingSlot = MutableStateFlow<PairingPrompt?>(null)
    internal val incomingSlot = MutableStateFlow<IncomingPrompt?>(null)
    private val _events = MutableSharedFlow<NodeEvent>(
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    override val localName: StateFlow<String> = _localName.asStateFlow()
    override val policy: StateFlow<ReceivePolicy> = _policy.asStateFlow()
    override val pairingPrompt: StateFlow<PairingPrompt?> = pairingSlot.asStateFlow()
    override val incomingPrompt: StateFlow<IncomingPrompt?> = incomingSlot.asStateFlow()
    override val events: SharedFlow<NodeEvent> = _events.asSharedFlow()
    private val _activeSends = MutableStateFlow<List<SendProgress>>(emptyList())
    override val activeSends: StateFlow<List<SendProgress>> = _activeSends.asStateFlow()

    /** Visible devices (discovered plus manual; a manual entry wins), excluding this one. */
    override val nearby: StateFlow<List<NearbyDevice>> =
        combine(discovery.peers, manualPeers, trusted, selfId) { found, manual, trustedPeers, self ->
            val byId = LinkedHashMap<String, PeerEndpoint>()
            (found + manual).forEach { byId[it.advert.deviceId] = it }
            byId.values.filter { it.advert.deviceId != self }.map { peer ->
                val id = peer.advert.deviceId
                NearbyDevice(id, peer.advert.name, peer.advert.platform, trustedPeers.any { it.deviceId == id })
            }
        }.stateIn(this.scope, SharingStarted.Eagerly, emptyList())

    /**
     * The last address discovery reported for each device, kept when discovery stops (which clears
     * [Discovery.peers]). Android pauses discovery whenever the app is covered, e.g. by the system
     * file picker, and the pick sends straight away, before the peer is rediscovered. A stale address
     * just fails to connect; the paired certificate is still checked.
     */
    private val lastSeen: StateFlow<Map<String, PeerEndpoint>> =
        discovery.peers
            .runningFold(emptyMap<String, PeerEndpoint>()) { seen, peers -> seen + peers.associateBy { it.advert.deviceId } }
            .stateIn(this.scope, SharingStarted.Eagerly, emptyMap())

    /** This device's id. Only valid after [start]. */
    val deviceId: String get() = started().deviceId

    /** The bound listening port. Only valid after [start]; a [NodeMode.SendOnly] node has none. */
    val port: Int
        get() = listener?.port ?: error(if (sendOnly) "A send-only MersalNode does not listen" else "MersalNode is not started")

    /**
     * Loads identity, trust and settings, starts listening on an ephemeral port and starts
     * advertising (SendOnly: neither; it only browses). Throws if called twice (also concurrently).
     */
    suspend fun start() {
        check(startCalled.compareAndSet(false, true)) { "MersalNode already started" }
        val started = withContext(Dispatchers.IO) {
            val identity = platform.loadIdentity()
            val trust = TrustStore(readable(platform.trustStorage(), "trust"))
            loadSettings()
            val c = NodeCore(identity.deviceId, identity.transport, trust)
            if (!sendOnly) listener = c.transport.listen(0) { conn -> incoming.handle(c, conn) }
            c
        }
        core = started
        trusted.value = started.trust.peers.value
        scope.launch { started.trust.peers.collect { trusted.value = it } }
        selfId.value = started.deviceId
        discoveryLock.withLock { syncDiscovery() }
    }

    /**
     * Stops advertising, closes the listener (ending incoming sessions), lets pending settings
     * writes finish and cancels all other work.
     */
    suspend fun stop() {
        try {
            discoveryLock.withLock {
                stopped = true
                discoveryRunning = false
                discovery.stop()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Best effort; keep shutting down.
        }
        listener?.close()
        persistJob.complete()
        persistJob.join()
        job.cancelAndJoin()
    }

    /**
     * Pauses (false) or resumes (true) advertising and browsing, e.g. while the app is in the
     * background. The listener keeps running. Before [start] this only sets whether start()
     * advertises; after [stop] it does nothing.
     */
    suspend fun setDiscoveryActive(active: Boolean) {
        discoveryLock.withLock {
            discoveryWanted = active
            syncDiscovery()
        }
    }

    /** Starts or stops [discovery] to match [discoveryWanted]. Call with [discoveryLock] held. */
    private suspend fun syncDiscovery() {
        val c = core?.takeIf { discoveryWanted && !stopped } // Non-null iff discovery should run.
        if (c != null && !discoveryRunning) {
            if (sendOnly) discovery.startBrowsingOnly(c.deviceId) else discovery.start(advert(c))
            discoveryRunning = true
        } else if (c == null && discoveryRunning) {
            discoveryRunning = false
            discovery.stop()
        }
    }

    /** Adds or replaces (by deviceId) a peer reachable at a known address, e.g. typed by the user. */
    fun addManualPeer(endpoint: PeerEndpoint) {
        manualPeers.update { it.upsert(endpoint) }
    }

    override fun pair(deviceId: String) {
        if (sendOnly) return emit(NodeEvent.Error(NodeError.PairInApp))
        launchAction { runPair(it, deviceId) }
    }

    override fun send(deviceId: String, items: List<OutgoingItem>, onResult: (delivered: Boolean) -> Unit) =
        launchAction(onFailure = { onResult(false) }) { core ->
            val outcome = runSend(core, deviceId, items)
            emit(outcome)
            onResult(outcome is NodeEvent.Sent)
        }

    /**
     * Like [send], but runs in the caller's coroutine and returns the outcome ([NodeEvent.Sent] or
     * [NodeEvent.Error]), which is also emitted. Cancelling the caller ends the transfer: the
     * connection is closed, so the peer sees it end. [onProgress] gets the file bytes sent so far
     * and the total (0 when only text or links are sent).
     */
    internal suspend fun sendAndAwait(
        deviceId: String,
        items: List<OutgoingItem>,
        onProgress: (sentBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ): NodeEvent {
        val c = core
        val outcome = if (c == null) {
            NodeEvent.Error(NodeError.NotStarted)
        } else {
            try {
                withContext(Dispatchers.IO) { runSend(c, deviceId, items, onProgress) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                NodeEvent.Error(NodeError.Unexpected(e.message ?: e.toString()))
            }
        }
        emit(outcome)
        return outcome
    }

    /** Updates and persists the receive policy; a no-op in [NodeMode.SendOnly]. */
    override fun setPolicy(p: ReceivePolicy) {
        if (sendOnly) return
        _policy.value = p
        persist("settings") { saveSettings() }
    }

    /**
     * Updates [localName] (trimmed, at most 64 chars; blank is ignored), persists and re-advertises.
     * A no-op in [NodeMode.SendOnly], which neither persists nor advertises.
     */
    override fun setName(name: String) {
        if (sendOnly) return
        val clean = name.trim().take(MAX_NAME_LENGTH)
        if (clean.isEmpty()) return
        _localName.value = clean
        persist("settings") { saveSettings() }
        val c = core ?: return
        scope.launch {
            try {
                discoveryLock.withLock {
                    if (stopped || !discoveryRunning) return@withLock // Paused: start() will use the new name.
                    discoveryRunning = false
                    discovery.stop()
                    discovery.start(advert(c))
                    discoveryRunning = true
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emit(NodeEvent.Error(NodeError.AdvertiseFailed((e.message ?: e).toString())))
            }
        }
    }

    /** Forgets a paired device; a no-op in [NodeMode.SendOnly], which never writes trust. */
    override fun unpair(deviceId: String) {
        if (sendOnly) return
        val c = core ?: return
        trusted.update { list -> list.filterNot { it.deviceId == deviceId } } // Immediate; the store follows.
        persist("trust") { c.trust.remove(deviceId) }
    }

    /** Runs a disk write on the node scope (IO); failures are reported as [NodeEvent.Error]. */
    private fun persist(what: String, write: suspend () -> Unit) {
        persistScope.launch {
            try {
                write()
            } catch (e: Exception) {
                emit(NodeEvent.Error(NodeError.SaveStateFailed(what, (e.message ?: e).toString())))
            }
        }
    }

    // --- Outgoing ---

    private suspend fun runPair(core: NodeCore, deviceId: String) {
        val endpoint = endpoint(deviceId) ?: return emit(NodeEvent.Error(NodeError.DeviceNotFound))
        val conn = connect(core, endpoint) ?: return emit(NodeEvent.Error(NodeError.ConnectFailed(endpoint.advert.name)))
        conn.use {
            // The certificate must belong to the device we meant to pair with (CN = deviceId).
            if (conn.peerDeviceId != deviceId) return emit(NodeEvent.Error(NodeError.DeviceIdMismatch))
            val result = PairingSession.runClient(
                conn, localInfo(core), core.fingerprint, conn.peerFingerprint,
            ) { code ->
                prompt(pairingSlot) {
                    PairingPrompt(
                        capDeviceName(endpoint.advert.name), code, it,
                        replacesPairing(core, deviceId, conn.peerFingerprint),
                    )
                }
                    ?: false.also { emit(NodeEvent.Error(NodeError.PairingInProgress)) }
            }
            onPairingResult(core, result, deviceId)
        }
    }

    /** Sends [items] to [deviceId]; returns the outcome as the event to report. */
    private suspend fun runSend(
        core: NodeCore,
        deviceId: String,
        items: List<OutgoingItem>,
        onProgress: (sentBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ): NodeEvent {
        if (core.trust.peers.value.none { it.deviceId == deviceId }) return NodeEvent.Error(NodeError.NotPaired)
        val endpoint = endpoint(deviceId) ?: return NodeEvent.Error(NodeError.DeviceNotFound)
        val conn = connect(core, endpoint) ?: return NodeEvent.Error(NodeError.ConnectFailed(endpoint.advert.name))
        conn.use {
            // Before any data: the peer must present the certificate we paired with.
            if (!core.trust.isTrusted(deviceId, conn.peerFingerprint)) return NodeEvent.Error(NodeError.FingerprintMismatch)
            val peerName = trustedName(core, deviceId, conn.peerFingerprint) ?: capDeviceName(endpoint.advert.name)
            val transferId = Uuid.random().toString()
            val totalBytes = items.sumOf { (it as? OutgoingItem.File)?.size ?: 0L }
            fun progress(sent: Long) = SendProgress(transferId, deviceId, peerName, sent, totalBytes)
            _activeSends.update { it + progress(0) }
            val result = try {
                TransferSession.send(conn, localInfo(core), items, transferId) { sent, total ->
                    _activeSends.update { list -> list.map { if (it.transferId == transferId) progress(sent) else it } }
                    onProgress(sent, total)
                }
            } finally {
                _activeSends.update { list -> list.filterNot { it.transferId == transferId } }
            }
            return when (result) {
                is TransferResult.Sent -> NodeEvent.Sent(peerName, result.count)
                is TransferResult.Rejected -> NodeEvent.Error(NodeError.Rejected(result.reason))
                is TransferResult.Failed -> NodeEvent.Error(NodeError.TransferFailed(result.reason))
                is TransferResult.Received -> NodeEvent.Error(NodeError.TransferFailed("protocol")) // Not produced by send.
            }
        }
    }

    /** Connects to [endpoint]; null if that fails (the caller reports it). */
    private suspend fun connect(core: NodeCore, endpoint: PeerEndpoint): SecureConnection? =
        try {
            core.transport.connect(endpoint.host, endpoint.advert.port)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }

    private fun endpoint(deviceId: String): PeerEndpoint? =
        manualPeers.value.firstOrNull { it.advert.deviceId == deviceId }
            ?: discovery.peers.value.firstOrNull { it.advert.deviceId == deviceId }
            ?: lastSeen.value[deviceId]

    /**
     * Runs [block] in the node scope, reporting unexpected failures as [NodeEvent.Error]; [onFailure]
     * runs after such a report (and when the node is not started), not after a cancellation.
     */
    private fun launchAction(onFailure: () -> Unit = {}, block: suspend (NodeCore) -> Unit) {
        scope.launch {
            val c = core ?: run {
                emit(NodeEvent.Error(NodeError.NotStarted))
                return@launch onFailure()
            }
            try {
                block(c)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                emit(NodeEvent.Error(NodeError.Unexpected(e.message ?: e.toString())))
                onFailure()
            }
        }
    }

    // --- Shared with IncomingHandler ---

    internal val currentPolicy: ReceivePolicy get() = _policy.value

    /** Where an incoming transfer saves its files. */
    internal fun fileSink(): FileSink = platform.fileSink()

    internal fun localInfo(core: NodeCore) = LocalInfo(core.deviceId, _localName.value, platformName)

    internal fun emit(event: NodeEvent) {
        _events.tryEmit(event)
    }

    /** The name stored at pairing if [deviceId] is trusted under [fp], else null. */
    internal fun trustedName(core: NodeCore, deviceId: String, fp: Fingerprint): String? =
        if (core.trust.isTrusted(deviceId, fp)) core.trust.peers.value.firstOrNull { it.deviceId == deviceId }?.name else null

    /** True if [deviceId] is already trusted, but under a certificate other than [fp]. */
    internal fun replacesPairing(core: NodeCore, deviceId: String, fp: Fingerprint): Boolean =
        core.trust.peers.value.any { it.deviceId == deviceId } && !core.trust.isTrusted(deviceId, fp)

    /** Trusts the peer on success; reports failures other than the local user's own reject. */
    internal fun onPairingResult(core: NodeCore, result: PairingResult, expectedId: String) {
        when (result) {
            is PairingResult.Paired -> {
                if (result.peer.deviceId != expectedId) return emit(NodeEvent.Error(NodeError.DeviceIdMismatch))
                try {
                    core.trust.add(result.peer)
                } catch (e: Exception) {
                    return emit(NodeEvent.Error(NodeError.SavePairingFailed(result.peer.name, (e.message ?: e).toString())))
                }
                emit(NodeEvent.Paired(result.peer.name))
            }
            is PairingResult.Failed -> when (result.reason) {
                "rejected" -> Unit
                "busy" -> emit(NodeEvent.Error(NodeError.PairingThrottled))
                else -> emit(NodeEvent.Error(NodeError.PairingFailed(result.reason)))
            }
        }
    }

    /**
     * Shows a prompt in [slot] and waits (cancellably) for its answer. Returns null without
     * showing anything if another prompt is already visible there. The prompt's respond is
     * idempotent (first answer wins); the slot is cleared when this returns or is cancelled.
     */
    internal suspend fun <P : Any> prompt(slot: MutableStateFlow<P?>, build: ((Boolean) -> Unit) -> P): Boolean? {
        val answer = CompletableDeferred<Boolean>()
        val shown = build { answer.complete(it) }
        if (!slot.compareAndSet(null, shown)) return null
        try {
            return answer.await()
        } finally {
            slot.compareAndSet(shown, null)
        }
    }

    // --- Settings ---

    private fun advert(core: NodeCore) = Advert(core.deviceId, _localName.value, platformName, port)

    private fun loadSettings() {
        val text = settingsStorage.read() ?: return
        val settings = try {
            ProtocolJson.decodeFromString<Settings>(text)
        } catch (e: SerializationException) {
            return
        } catch (e: IllegalArgumentException) {
            return
        }
        settings.name?.trim()?.take(MAX_NAME_LENGTH)?.takeIf { it.isNotEmpty() }?.let { _localName.value = it }
        _policy.value = settings.policy
    }

    /** Writes the current values; the lock makes the last write reflect the latest update. */
    private suspend fun saveSettings() = settingsLock.withLock {
        settingsStorage.write(ProtocolJson.encodeToString(Settings(_localName.value, _policy.value)))
    }

    /**
     * [storage] as this node may use it: read-only in [NodeMode.SendOnly], where a read error is
     * reported as [NodeEvent.Error] and the state ([what]) loads as empty or default.
     */
    private fun readable(storage: TextStorage, what: String): TextStorage =
        if (!sendOnly) {
            storage
        } else {
            ReadOnlyTextStorage(storage) { e -> emit(NodeEvent.Error(NodeError.ReadStateFailed(what, (e.message ?: e).toString()))) }
        }

    private fun started(): NodeCore = core ?: error("MersalNode is not started")
}
