package com.aslan.mersal.platform

import com.aslan.mersal.protocol.AwaitingUserDecision
import com.aslan.mersal.protocol.Fingerprint
import com.aslan.mersal.protocol.Frame
import com.aslan.mersal.protocol.FrameCodec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.asSink
import kotlinx.io.asSource
import kotlinx.io.buffered
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLSocket
import kotlin.time.Duration

/**
 * [SecureConnection] over a handshaken [SSLSocket]. Blocking I/O runs on [dispatcher]; if the
 * calling coroutine is cancelled mid-I/O the socket is closed, which unblocks the I/O thread.
 * Concurrent [send] calls are serialized; [receive] expects a single reader.
 *
 * Each send and receive must complete within [ConnectionLimits.idleTimeout], or within
 * [ConnectionLimits.decisionTimeout] for a receive running under [AwaitingUserDecision]. On
 * timeout the socket is closed and a [SocketTimeoutException] is thrown.
 */
internal class SocketFrameChannel(
    private val socket: SSLSocket,
    override val peerFingerprint: Fingerprint,
    override val peerDeviceId: String?,
    private val dispatcher: CoroutineDispatcher,
    private val limits: ConnectionLimits = ConnectionLimits(),
) : SecureConnection {
    private val source = socket.inputStream.asSource().buffered()
    private val sink = socket.outputStream.asSink().buffered()
    private val sendMutex = Mutex()
    private val closed = AtomicBoolean(false)

    val isClosed: Boolean get() = closed.get()

    override val remoteAddress: String? = socket.inetAddress?.hostAddress

    /** Negotiated TLS protocol version, e.g. "TLSv1.3". */
    val protocol: String get() = socket.session.protocol

    override suspend fun send(frame: Frame) {
        sendMutex.withLock {
            withIoTimeout(limits.idleTimeout) { FrameCodec.write(sink, frame) }
        }
    }

    override suspend fun receive(): Frame? {
        val awaitingUser = currentCoroutineContext()[AwaitingUserDecision] != null
        val limit = if (awaitingUser) limits.decisionTimeout else limits.idleTimeout
        return try {
            withIoTimeout(limit) { FrameCodec.read(source) }
        } catch (e: SocketTimeoutException) {
            throw e
        } catch (e: IOException) {
            if (closed.get()) null else throw e
        }
    }

    /** Runs blocking [block]; if it takes longer than [limit], closes the socket and throws. */
    private suspend fun <T> withIoTimeout(limit: Duration, block: () -> T): T {
        // Boxed so that a null result (EOF) is told apart from the timeout.
        val result = withTimeoutOrNull(limit) { Box(runBlockingIo(dispatcher, this@SocketFrameChannel, block)) }
            ?: throw SocketTimeoutException("No progress from peer within $limit")
        return result.value
    }

    private class Box<T>(val value: T)

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            socket.closeQuietly()
        }
    }
}

/**
 * Runs blocking [block] on [dispatcher]. Coroutine cancellation cannot interrupt blocking socket
 * I/O, so if the caller is cancelled, [resource] is always closed: to unblock the I/O thread, and
 * because a result that completed concurrently with the cancellation (e.g. a frame already read)
 * is discarded, leaving the stream in an unusable state.
 */
internal suspend fun <T> runBlockingIo(dispatcher: CoroutineDispatcher, resource: AutoCloseable, block: () -> T): T {
    // Unparented on purpose: the caller awaits it, and a failure stays inside the Deferred.
    val io = CoroutineScope(dispatcher).async { block() }
    try {
        return io.await()
    } catch (e: CancellationException) {
        resource.closeQuietly()
        throw e
    }
}

internal fun AutoCloseable.closeQuietly() {
    try {
        close()
    } catch (_: Exception) {
        // Best effort.
    }
}
