package com.aslan.mersal.platform

import com.aslan.mersal.protocol.Fingerprint
import com.aslan.mersal.protocol.FrameChannel

/** An authenticated, encrypted frame channel to a peer. */
interface SecureConnection : FrameChannel {
    /** Fingerprint of the certificate the peer presented during the handshake. */
    val peerFingerprint: Fingerprint

    /**
     * CN of the peer's certificate subject (identities use CN = deviceId), or null if the
     * transport cannot tell. Callers tie the peer's claimed deviceId to its certificate with it.
     */
    val peerDeviceId: String? get() = null

    /** The peer's IP address as text, or null if the transport cannot tell. Used for rate limits. */
    val remoteAddress: String? get() = null
}

/** A bound listening endpoint. Closing it stops accepting new connections. */
interface Listener : AutoCloseable {
    val port: Int
}

interface SecureTransport {
    val localFingerprint: Fingerprint

    /**
     * Binds [port] (0 = ephemeral) and returns once bound. Each accepted connection runs
     * [onConnection] in its own coroutine and is closed when the callback returns.
     */
    suspend fun listen(port: Int = 0, onConnection: suspend (SecureConnection) -> Unit): Listener

    suspend fun connect(host: String, port: Int): SecureConnection
}
