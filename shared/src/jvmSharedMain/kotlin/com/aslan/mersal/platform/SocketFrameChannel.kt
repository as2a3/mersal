package com.aslan.mersal.platform

import com.aslan.mersal.protocol.Fingerprint
import com.aslan.mersal.protocol.Frame
import com.aslan.mersal.protocol.FrameCodec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.io.asSink
import kotlinx.io.asSource
import kotlinx.io.buffered
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLSocket

/**
 * [SecureConnection] over a handshaken [SSLSocket]. Blocking I/O runs on [dispatcher]; if the
 * calling coroutine is cancelled mid-I/O the socket is closed, which unblocks the I/O thread.
 * Concurrent [send] calls are serialized; [receive] expects a single reader.
 */
internal class SocketFrameChannel(
    private val socket: SSLSocket,
    override val peerFingerprint: Fingerprint,
    override val peerDeviceId: String?,
    private val dispatcher: CoroutineDispatcher,
) : SecureConnection {
    private val source = socket.inputStream.asSource().buffered()
    private val sink = socket.outputStream.asSink().buffered()
    private val sendMutex = Mutex()
    private val closed = AtomicBoolean(false)

    val isClosed: Boolean get() = closed.get()

    /** Negotiated TLS protocol version, e.g. "TLSv1.3". */
    val protocol: String get() = socket.session.protocol

    override suspend fun send(frame: Frame) {
        sendMutex.withLock {
            runBlockingIo(dispatcher, this) { FrameCodec.write(sink, frame) }
        }
    }

    override suspend fun receive(): Frame? =
        try {
            runBlockingIo(dispatcher, this) { FrameCodec.read(source) }
        } catch (e: IOException) {
            if (closed.get()) null else throw e
        }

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
