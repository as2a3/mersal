package com.aslan.mersal.platform

import com.aslan.mersal.protocol.Fingerprint
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.IO
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.IOException
import platform.CoreFoundation.CFRelease
import platform.Foundation.NSLock
import platform.Network.nw_advertise_descriptor_create_bonjour_service
import platform.Network.nw_advertise_descriptor_set_txt_record_object
import platform.Network.nw_connection_cancel
import platform.Network.nw_connection_copy_current_path
import platform.Network.nw_connection_copy_endpoint
import platform.Network.nw_connection_copy_protocol_metadata
import platform.Network.nw_connection_create
import platform.Network.nw_connection_set_queue
import platform.Network.nw_connection_set_state_changed_handler
import platform.Network.nw_connection_start
import platform.Network.nw_connection_state_cancelled
import platform.Network.nw_connection_state_failed
import platform.Network.nw_connection_state_ready
import platform.Network.nw_connection_state_waiting
import platform.Network.nw_connection_t
import platform.Network.nw_endpoint_copy_address_string
import platform.Network.nw_endpoint_create_host
import platform.Network.nw_endpoint_get_hostname
import platform.Network.nw_endpoint_get_type
import platform.Network.nw_endpoint_t
import platform.Network.nw_endpoint_type_address
import platform.Network.nw_endpoint_type_host
import platform.Network.nw_listener_cancel
import platform.Network.nw_listener_create
import platform.Network.nw_listener_create_with_port
import platform.Network.nw_parameters_set_local_endpoint
import platform.Network.nw_listener_get_port
import platform.Network.nw_listener_set_advertise_descriptor
import platform.Network.nw_listener_set_new_connection_handler
import platform.Network.nw_listener_set_queue
import platform.Network.nw_listener_set_state_changed_handler
import platform.Network.nw_listener_start
import platform.Network.nw_listener_state_cancelled
import platform.Network.nw_listener_state_failed
import platform.Network.nw_listener_state_ready
import platform.Network.nw_listener_t
import platform.Network.nw_parameters_create_secure_tcp
import platform.Network.nw_parameters_t
import platform.Network.nw_path_copy_effective_remote_endpoint
import platform.Network.nw_protocol_copy_tls_definition
import platform.Network.nw_tls_copy_sec_protocol_metadata
import platform.Network.nw_tls_copy_sec_protocol_options
import platform.Security.SecCertificateCopyData
import platform.Security.SecTrustGetCertificateCount
import platform.Security.sec_certificate_copy_ref
import platform.Security.sec_identity_create
import platform.Security.sec_identity_t
import platform.Security.sec_protocol_metadata_access_peer_certificate_chain
import platform.Security.sec_protocol_metadata_get_negotiated_tls_protocol_version
import platform.Security.sec_protocol_options_set_local_identity
import platform.Security.sec_protocol_options_set_max_tls_protocol_version
import platform.Security.sec_protocol_options_set_min_tls_protocol_version
import platform.Security.sec_protocol_options_set_peer_authentication_required
import platform.Security.sec_protocol_options_set_tls_resumption_enabled
import platform.Security.sec_protocol_options_set_tls_tickets_enabled
import platform.Security.sec_protocol_options_set_verify_block
import platform.Security.sec_trust_copy_ref
import platform.Security.tls_protocol_version_TLSv13
import platform.darwin.dispatch_queue_create
import platform.darwin.dispatch_queue_t
import platform.posix.free
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/**
 * Mutually authenticated TLS 1.3 over TCP with Network.framework; the iOS counterpart of the JVM
 * `TlsTransport`. The TLS layer accepts any peer certificate; callers enforce trust using
 * [SecureConnection.peerFingerprint] (SHA-256 of the leaf the peer presented in this connection's
 * handshake) and [SecureConnection.peerDeviceId] (its CN). Incoming connections obey [limits].
 *
 * Known divergence from the JVM transport: connection slots (caps) are freed as soon as a handler
 * returns or a handshake fails, but the OS-level flow can linger. A client closing within
 * 250 ms of connecting, before it has received anything, holds its close that long so its TLS
 * handshake flight is not discarded (see NwFrameChannel.close). A side that closes with data the
 * peer has not answered keeps its flow until the peer's EOF, at most 10 s (so a peer that reads
 * the last frame and then waits for EOF instead of closing sees it only then); otherwise at most
 * 2 s. After a failed TLS handshake Network.framework sends the peer its FIN only ~10 s later.
 */
@OptIn(ExperimentalForeignApi::class)
class IosTlsTransport internal constructor(
    /** Null only in tests: a client that presents no certificate. */
    private val identity: IosIdentity?,
    private val limits: ConnectionLimits,
    /** Highest TLS version offered; below TLS 1.3 only in tests (min is lowered to match). */
    private val maxTlsVersion: UShort,
    /** How long a close waits for the peer's EOF after sending (see NwFrameChannel); tests shorten it. */
    private val drainBackstop: Duration = DEFAULT_DRAIN_BACKSTOP,
    /**
     * Address the listener binds to; null (production) listens on all interfaces. Tests that
     * connect over loopback bind to 127.0.0.1: a wildcard listener on port P does not stop another
     * process from holding 127.0.0.1:P, and connections to 127.0.0.1:P then reach that process.
     */
    private val listenHost: String? = null,
) : SecureTransport {
    constructor(identity: IosIdentity, limits: ConnectionLimits = ConnectionLimits()) :
        this(identity, limits, tls_protocol_version_TLSv13)

    override val localFingerprint: Fingerprint get() = checkNotNull(identity) { "no local identity" }.fingerprint

    /** Our identity for TLS; `sec_identity_create` retains the SecIdentity it is given. */
    private val secIdentity: sec_identity_t by lazy {
        val ref = identity?.retainedIdentity() ?: return@lazy null
        try {
            sec_identity_create(ref) ?: throw IOException("sec_identity_create failed")
        } finally {
            CFRelease(ref)
        }
    }

    /** Queue for the TLS verify block. */
    private val verifyQueue: dispatch_queue_t = dispatch_queue_create("com.aslan.mersal.tls.verify", null)

    override suspend fun listen(port: Int, onConnection: suspend (SecureConnection) -> Unit): IosListener {
        val parameters = tlsParameters(server = true)
        val listener = if (listenHost == null) {
            nw_listener_create_with_port(port.toString(), parameters)
                ?: throw IOException("nw_listener_create_with_port($port) failed")
        } else {
            nw_parameters_set_local_endpoint(parameters, nw_endpoint_create_host(listenHost, port.toString()))
            nw_listener_create(parameters) ?: throw IOException("nw_listener_create($listenHost:$port) failed")
        }
        return IosListener(listener, limits, onConnection, drainBackstop).also { it.start() }
    }

    override suspend fun connect(host: String, port: Int): SecureConnection {
        val connection = nw_connection_create(nw_endpoint_create_host(host, port.toString()), tlsParameters(server = false))
            ?: throw IOException("nw_connection_create($host:$port) failed")
        return try {
            establish(connection, limits, CONNECT_TIMEOUT, isServer = false, drainBackstop)
        } catch (e: IOException) {
            throw IOException("connect($host:$port): ${e.message}", e)
        }
    }

    /**
     * TCP + TLS 1.3 only, presenting our identity. The verify block accepts any chain that has a
     * leaf; the server also requires a client certificate.
     */
    private fun tlsParameters(server: Boolean): nw_parameters_t {
        val identity = secIdentity
        val queue = verifyQueue
        return nw_parameters_create_secure_tcp(
            { tlsOptions ->
                val options = nw_tls_copy_sec_protocol_options(tlsOptions)
                sec_protocol_options_set_min_tls_protocol_version(options, minOf(tls_protocol_version_TLSv13, maxTlsVersion))
                sec_protocol_options_set_max_tls_protocol_version(options, maxTlsVersion)
                if (identity != null) sec_protocol_options_set_local_identity(options, identity)
                if (server) sec_protocol_options_set_peer_authentication_required(options, true)
                // Full handshakes only: a resumed session may expose no peer certificate chain, and
                // establish() needs the peer's leaf from this connection's own handshake.
                sec_protocol_options_set_tls_resumption_enabled(options, false)
                sec_protocol_options_set_tls_tickets_enabled(options, false)
                sec_protocol_options_set_verify_block(
                    options,
                    { _, trust, complete -> complete?.invoke(hasLeafCertificate(trust)) },
                    queue,
                )
            },
            // Default TCP options. Not NW_PARAMETERS_DEFAULT_CONFIGURATION: that is a sentinel block that
            // Kotlin/Native would re-wrap, so Network.framework could no longer recognize it.
            { _ -> },
        ) ?: throw IOException("nw_parameters_create_secure_tcp failed")
    }

    private companion object {
        val CONNECT_TIMEOUT = 10.seconds
    }
}

/** True if [trust] carries at least one certificate (the peer's leaf). */
@OptIn(ExperimentalForeignApi::class)
private fun hasLeafCertificate(trust: platform.Security.sec_trust_t): Boolean {
    val ref = sec_trust_copy_ref(trust) ?: return false
    return try {
        SecTrustGetCertificateCount(ref) > 0
    } finally {
        CFRelease(ref)
    }
}

private val HANDSHAKE_TIMEOUT = 10.seconds

/**
 * Starts [connection] on its own serial queue, waits (up to [timeout]) for TCP + TLS to be ready
 * and wraps it. The peer certificate is read from this connection's own TLS metadata, so it is
 * always the one presented in this handshake. On any failure or cancellation the connection is
 * cancelled; failures surface as [IOException].
 */
@OptIn(ExperimentalForeignApi::class)
private suspend fun establish(
    connection: nw_connection_t,
    limits: ConnectionLimits,
    timeout: Duration,
    isServer: Boolean,
    drainBackstop: Duration,
): NwFrameChannel {
    val ready = CompletableDeferred<Unit>()
    nw_connection_set_queue(connection, dispatch_queue_create("com.aslan.mersal.tls.connection", null))
    nw_connection_set_state_changed_handler(connection) { state, error ->
        when (state) {
            nw_connection_state_ready -> ready.complete(Unit)
            // `waiting` means TCP could not connect (e.g. refused) and would retry: fail fast instead.
            nw_connection_state_waiting, nw_connection_state_failed, nw_connection_state_cancelled ->
                ready.completeExceptionally(IOException("TLS connection not established: state $state ${error?.describe() ?: ""}"))
        }
    }
    nw_connection_start(connection)
    try {
        withTimeoutOrNull(timeout) { ready.await() } ?: throw IOException("TLS handshake timed out after $timeout")
        val tls = nw_connection_copy_protocol_metadata(connection, nw_protocol_copy_tls_definition())
            ?.let { nw_tls_copy_sec_protocol_metadata(it) }
            ?: throw IOException("No TLS metadata")
        var leaf: ByteArray? = null
        sec_protocol_metadata_access_peer_certificate_chain(tls) { certificate ->
            if (leaf == null) {
                val ref = sec_certificate_copy_ref(certificate)
                if (ref != null) {
                    try {
                        leaf = SecCertificateCopyData(ref)?.consumeBytes()
                    } finally {
                        CFRelease(ref)
                    }
                }
            }
        }
        val peerCert = leaf ?: throw IOException("Peer presented no certificate")
        return NwFrameChannel(
            connection = connection,
            peerFingerprint = Fingerprint.ofDer(peerCert),
            peerDeviceId = certificateCommonName(peerCert),
            remoteAddress = remoteAddressOf(connection),
            negotiatedTlsVersion = sec_protocol_metadata_get_negotiated_tls_protocol_version(tls),
            limits = limits,
            // A server is ready only after it received the client's whole flight; see NwFrameChannel.close.
            handshakeConfirmed = isServer,
            drainBackstop = drainBackstop,
        )
    } catch (e: Throwable) {
        nw_connection_cancel(connection)
        throw e
    }
}

/** The connection's remote IP: the resolved endpoint of its current path, else its endpoint. */
@OptIn(ExperimentalForeignApi::class)
private fun remoteAddressOf(connection: nw_connection_t): String? {
    val resolved = nw_connection_copy_current_path(connection)?.let { nw_path_copy_effective_remote_endpoint(it) }
    return resolved?.let { endpointAddress(it) } ?: nw_connection_copy_endpoint(connection)?.let { endpointAddress(it) }
}

/** IP of an address endpoint (IPv4-mapped IPv6 shown as IPv4), or a host endpoint's name. */
@OptIn(ExperimentalForeignApi::class)
internal fun endpointAddress(endpoint: nw_endpoint_t): String? = when (nw_endpoint_get_type(endpoint)) {
    nw_endpoint_type_address -> {
        val raw = nw_endpoint_copy_address_string(endpoint)
        try {
            raw?.toKString()?.let { if (it.startsWith(MAPPED_V4_PREFIX) && '.' in it) it.removePrefix(MAPPED_V4_PREFIX) else it }
        } finally {
            free(raw)
        }
    }
    nw_endpoint_type_host -> nw_endpoint_get_hostname(endpoint)?.toKString()
    else -> null
}

private const val MAPPED_V4_PREFIX = "::ffff:"

/**
 * A bound Network.framework listener. Each admitted connection is handshaken and served in its own
 * coroutine and closed when the handler returns; a failed handshake only drops that connection.
 * Connections over [ConnectionLimits.maxConnections] or [ConnectionLimits.maxConnectionsPerHost]
 * are cancelled before they are started, i.e. before any TLS handshake.
 *
 * iOS-only: [advertise] publishes a Bonjour service on this listener (Network.framework ties
 * advertising to the listener).
 */
@OptIn(ExperimentalForeignApi::class)
class IosListener internal constructor(
    private val listener: nw_listener_t,
    private val limits: ConnectionLimits,
    private val onConnection: suspend (SecureConnection) -> Unit,
    private val drainBackstop: Duration,
) : Listener {
    private var boundPort = 0
    override val port: Int get() = boundPort

    private val _failed = MutableStateFlow(false)

    /**
     * True once the listener stopped working after it was ready (Network.framework reported `failed`,
     * or it was cancelled without [close], e.g. iOS reclaimed its socket while the app was suspended).
     * It accepts nothing more; the owner should [close] it and listen again. Never set by [close].
     */
    val failed: StateFlow<Boolean> = _failed.asStateFlow()

    /**
     * Serves incoming sessions, which do blocking file writes: IO, like the JVM TlsListener. An
     * uncaught exception is logged; on Kotlin/Native it would otherwise abort the process.
     */
    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e -> nwLog("listener: $e") },
    )

    /** Guards every field below; they are touched from the listener queue and handler coroutines. */
    private val lock = NSLock()
    private var closed = false

    /** Established channels, closed by [close]. */
    private val open = mutableSetOf<NwFrameChannel>()

    /** Connections being served, in total and per remote address (for [ConnectionLimits]). */
    private var active = 0
    private val perHost = mutableMapOf<String, Int>()

    internal suspend fun start() {
        val ready = CompletableDeferred<Int>()
        nw_listener_set_queue(listener, dispatch_queue_create("com.aslan.mersal.tls.listener", null))
        nw_listener_set_state_changed_handler(listener) { state, error ->
            when (state) {
                nw_listener_state_ready -> ready.complete(nw_listener_get_port(listener).toInt())
                nw_listener_state_failed, nw_listener_state_cancelled -> {
                    val wasReady = !ready.completeExceptionally(
                        IOException("Listener not started: state $state ${error?.describe() ?: ""}"),
                    )
                    if (wasReady && !lock.locked { closed }) {
                        nwLog("listener on port $boundPort stopped: state $state ${error?.describe() ?: ""}")
                        _failed.value = true
                    }
                }
            }
        }
        nw_listener_set_new_connection_handler(listener) { connection -> if (connection != null) accept(connection) }
        nw_listener_start(listener)
        try {
            boundPort = ready.await()
        } catch (e: Throwable) {
            close()
            throw e
        }
    }

    /** Runs on the listener queue for each incoming connection, before it is started. */
    private fun accept(connection: nw_connection_t) {
        val host = nw_connection_copy_endpoint(connection)?.let { endpointAddress(it) } ?: "?"
        if (!tryAcquire(host)) {
            nw_connection_cancel(connection) // Over the limit (or closed): drop before any handshake.
            return
        }
        // UNDISPATCHED: serve() starts (up to its first suspension) even if close() already cancelled
        // the scope, so the connection is always either cancelled by establish() or closed gracefully
        // by its channel; the slot is released once serve() ends.
        scope.launch(start = CoroutineStart.UNDISPATCHED) { serve(connection) }.invokeOnCompletion { release(host) }
    }

    private suspend fun serve(connection: nw_connection_t) {
        val channel = try {
            establish(connection, limits, HANDSHAKE_TIMEOUT, isServer = true, drainBackstop)
        } catch (e: IOException) {
            return // Not a valid TLS peer; drop it and keep accepting.
        }
        val tracked = lock.locked { if (closed) false else open.add(channel) }
        try {
            if (!tracked) return // Raced with close().
            channel.use { onConnection(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A failing handler must not take down the listener.
        } finally {
            channel.close()
            lock.locked { open.remove(channel) }
        }
    }

    private fun tryAcquire(host: String): Boolean = lock.locked {
        val count = perHost[host] ?: 0
        if (closed || active >= limits.maxConnections || count >= limits.maxConnectionsPerHost) {
            false
        } else {
            active++
            perHost[host] = count + 1
            true
        }
    }

    private fun release(host: String) = lock.locked {
        active--
        val count = perHost[host] ?: 0
        if (count <= 1) perHost.remove(host) else perHost[host] = count - 1
    }

    /**
     * Advertises this listener as the Bonjour service [name] of [type] (e.g. `_mersal._tcp`) with
     * the TXT record [txt], replacing any earlier advertisement.
     */
    fun advertise(name: String, type: String, txt: Map<String, String>) {
        val descriptor = nw_advertise_descriptor_create_bonjour_service(name, type, null)
            ?: throw IOException("nw_advertise_descriptor_create_bonjour_service failed")
        nw_advertise_descriptor_set_txt_record_object(descriptor, txtRecordOf(txt))
        nw_listener_set_advertise_descriptor(listener, descriptor)
    }

    /** Stops advertising; the listener keeps accepting connections. */
    fun stopAdvertising() {
        nw_listener_set_advertise_descriptor(listener, null)
    }

    /** Test seam: cancels the listener as the system would, without [close]; [failed] turns true. */
    internal fun simulateSystemCancel() {
        nw_listener_cancel(listener)
    }

    override fun close() {
        val channels = lock.locked {
            if (closed) return
            closed = true
            open.toList().also { open.clear() }
        }
        nw_listener_cancel(listener)
        scope.cancel()
        // Closing the channels completes their pending reads, so handlers do not hang.
        channels.forEach { it.close() }
    }
}

private inline fun <T> NSLock.locked(block: () -> T): T {
    lock()
    try {
        return block()
    } finally {
        unlock()
    }
}
