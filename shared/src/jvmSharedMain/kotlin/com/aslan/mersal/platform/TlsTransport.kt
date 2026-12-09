package com.aslan.mersal.platform

import com.aslan.mersal.protocol.Fingerprint
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x500.style.BCStyle
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.cert.Certificate
import java.security.cert.X509Certificate
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509ExtendedTrustManager
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Limits that keep untrusted LAN peers from tying up the node.
 *
 * @property idleTimeout longest wait for any single send or receive on a connection.
 * @property decisionTimeout longest wait for a receive that runs while a user is deciding
 *   (marked with [com.aslan.mersal.protocol.AwaitingUserDecision]).
 * @property maxConnections most incoming connections served at once; more are closed on accept.
 * @property maxConnectionsPerHost most incoming connections served at once from one remote IP.
 */
data class ConnectionLimits(
    val idleTimeout: Duration = 60.seconds,
    val decisionTimeout: Duration = 10.minutes,
    val maxConnections: Int = 32,
    val maxConnectionsPerHost: Int = 4,
)

/**
 * Mutually authenticated TLS 1.3 over TCP. The TLS layer accepts any peer certificate; callers
 * enforce trust using [SecureConnection.peerFingerprint]. Connections obey [limits].
 */
class TlsTransport(
    private val identity: DeviceIdentity,
    private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val limits: ConnectionLimits = ConnectionLimits(),
) : SecureTransport {
    override val localFingerprint: Fingerprint get() = identity.fingerprint

    private val sslContext: SSLContext by lazy {
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(identity.keyStore, identity.keyPassword)
        }
        SSLContext.getInstance(TLS_13).apply { init(kmf.keyManagers, arrayOf(AcceptAllTrustManager), null) }
    }

    override suspend fun listen(port: Int, onConnection: suspend (SecureConnection) -> Unit): Listener =
        withContext(dispatcher) {
            val server = sslContext.serverSocketFactory.createServerSocket(port) as SSLServerSocket
            server.enabledProtocols = arrayOf(TLS_13)
            server.needClientAuth = true
            TlsListener(server, dispatcher, limits, onConnection).also { it.start() }
        }

    override suspend fun connect(host: String, port: Int): SecureConnection {
        val socket = sslContext.socketFactory.createSocket() as SSLSocket
        try {
            return runBlockingIo(dispatcher, socket) {
                socket.enabledProtocols = arrayOf(TLS_13)
                socket.sslParameters = socket.sslParameters.apply { endpointIdentificationAlgorithm = null }
                socket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
                handshake(socket, dispatcher, limits)
            }
        } catch (e: Throwable) {
            socket.closeQuietly()
            throw e
        }
    }

    private companion object {
        const val TLS_13 = "TLSv1.3"
        const val CONNECT_TIMEOUT_MS = 10_000
    }
}

private const val HANDSHAKE_TIMEOUT_MS = 10_000
private const val ACCEPT_RETRY_DELAY_MS = 100L

/**
 * Performs the TLS handshake (bounded by a read timeout) and wraps the socket. Afterwards reads
 * have no socket timeout: [SocketFrameChannel] bounds each operation itself, per [limits].
 */
private fun handshake(socket: SSLSocket, dispatcher: CoroutineDispatcher, limits: ConnectionLimits): SocketFrameChannel {
    socket.soTimeout = HANDSHAKE_TIMEOUT_MS
    socket.startHandshake()
    socket.soTimeout = 0
    val peerCert = socket.session.peerCertificates.first()
    return SocketFrameChannel(socket, Fingerprint.ofDer(peerCert.encoded), subjectCn(peerCert), dispatcher, limits)
}

/** The first CN of an X.509 certificate's subject, or null if absent or unparseable. */
private fun subjectCn(cert: Certificate): String? =
    try {
        val subject = (cert as? X509Certificate)?.subjectX500Principal?.encoded
        subject?.let { X500Name.getInstance(it).getRDNs(BCStyle.CN).firstOrNull()?.first?.value?.toString() }
    } catch (e: IllegalArgumentException) {
        null
    }

private class TlsListener(
    private val server: SSLServerSocket,
    private val dispatcher: CoroutineDispatcher,
    private val limits: ConnectionLimits,
    private val onConnection: suspend (SecureConnection) -> Unit,
) : Listener {
    override val port: Int = server.localPort

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    /** Accepted sockets mid-handshake, and established channels; closed by [close]. */
    private val open = ConcurrentHashMap.newKeySet<AutoCloseable>()
    private val closed = AtomicBoolean(false)

    /** Connections being served, in total and per remote address (for [ConnectionLimits]). */
    private val active = AtomicInteger()
    private val perHost = ConcurrentHashMap<InetAddress, Int>()

    fun start() {
        scope.launch {
            while (isActive) {
                val socket = try {
                    server.accept() as SSLSocket
                } catch (e: IOException) {
                    if (closed.get()) break
                    delay(ACCEPT_RETRY_DELAY_MS) // e.g. out of file descriptors; don't spin.
                    continue
                }
                val host = socket.inetAddress
                if (!tryAcquire(host)) {
                    socket.closeQuietly() // Over the limit: drop before spending a handshake on it.
                    continue
                }
                open += socket
                if (closed.get()) {
                    // Raced with close(): it may already have swept open.
                    socket.closeQuietly()
                    release(host)
                    break
                }
                launch {
                    try {
                        serve(socket)
                    } finally {
                        release(host)
                    }
                }
            }
        }
    }

    private suspend fun serve(socket: SSLSocket) {
        var tracked: AutoCloseable = socket
        try {
            val connection = try {
                handshake(socket, dispatcher, limits)
            } catch (e: IOException) {
                return // Not a valid TLS peer; drop it and keep accepting.
            }
            // Track the channel instead of the raw socket so close() marks it closed and a
            // pending receive() returns null rather than throwing.
            open += connection
            open -= socket
            tracked = connection
            if (closed.get()) connection.close() // Raced with close()'s sweep.
            connection.use { onConnection(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A failing handler must not take down the listener.
        } finally {
            socket.closeQuietly()
            open -= tracked
        }
    }

    private fun tryAcquire(host: InetAddress): Boolean {
        if (active.incrementAndGet() > limits.maxConnections) {
            active.decrementAndGet()
            return false
        }
        var admitted = false
        perHost.compute(host) { _, n ->
            val count = n ?: 0
            if (count < limits.maxConnectionsPerHost) {
                admitted = true
                count + 1
            } else {
                n
            }
        }
        if (!admitted) active.decrementAndGet()
        return admitted
    }

    private fun release(host: InetAddress) {
        perHost.computeIfPresent(host) { _, n -> if (n <= 1) null else n - 1 }
        active.decrementAndGet()
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        server.closeQuietly()
        scope.cancel()
        // Blocking reads ignore cancellation; closing the sockets unblocks the handlers.
        open.forEach { it.closeQuietly() }
        open.clear()
    }
}

/** Accepts every certificate chain: trust is decided by the application via fingerprints. */
private object AcceptAllTrustManager : X509ExtendedTrustManager() {
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) = Unit
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, socket: Socket?) = Unit
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) = Unit
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?, engine: SSLEngine?) = Unit
    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
}
