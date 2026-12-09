package com.aslan.mersal.platform

import com.aslan.mersal.protocol.AwaitingUserDecision
import com.aslan.mersal.protocol.Fingerprint
import com.aslan.mersal.protocol.Frame
import com.aslan.mersal.protocol.FrameType
import com.aslan.mersal.protocol.MAX_PAYLOAD
import com.aslan.mersal.protocol.ProtocolException
import com.aslan.mersal.platform.nw.mersal_nw_connection_receive
import com.aslan.mersal.platform.nw.mersal_nw_connection_send_final
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.pin
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.IOException
import platform.Network.nw_connection_cancel
import platform.Network.nw_connection_send
import platform.Network.nw_connection_t
import platform.Network.nw_content_context_create
import platform.Network.nw_content_context_t
import platform.Network.nw_error_get_error_code
import platform.Network.nw_error_get_error_domain
import platform.Network.nw_error_t
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.NSEC_PER_MSEC
import platform.darwin.dispatch_after
import platform.darwin.dispatch_data_apply
import platform.darwin.dispatch_data_create
import platform.darwin.dispatch_data_get_size
import platform.darwin.dispatch_data_t
import platform.darwin.dispatch_get_global_queue
import platform.darwin.dispatch_time
import platform.posix.memcpy
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** A send or receive made no progress within its limit; the connection has been closed. */
class TransportTimeoutException(message: String) : IOException(message)

/**
 * [SecureConnection] over a ready Network.framework TLS connection, mirroring the JVM
 * `SocketFrameChannel`:
 * - Concurrent [send] calls are serialized; [receive] expects a single reader.
 * - Each send and receive must complete within [ConnectionLimits.idleTimeout], or within
 *   [ConnectionLimits.decisionTimeout] for a receive running under [AwaitingUserDecision]. On
 *   timeout the connection is closed and a [TransportTimeoutException] is thrown.
 * - If the calling coroutine is cancelled mid-I/O the connection is closed (a partially read frame
 *   would leave the stream unusable).
 * - [receive] returns null on EOF at a frame boundary or once closed locally, and throws
 *   [ProtocolException] on EOF inside a frame.
 */
@OptIn(ExperimentalForeignApi::class, ExperimentalAtomicApi::class)
internal class NwFrameChannel(
    private val connection: nw_connection_t,
    override val peerFingerprint: Fingerprint,
    override val peerDeviceId: String?,
    override val remoteAddress: String?,
    /** Negotiated TLS version, a `tls_protocol_version_t` value (0x0304 = TLS 1.3). */
    val negotiatedTlsVersion: UShort,
    private val limits: ConnectionLimits = ConnectionLimits(),
    /**
     * True once our whole TLS handshake flight is known to have reached the peer: from the start
     * on the server (it is ready only after the client's Finished), and on the client from the
     * first application data received (the server sends only once it is ready).
     */
    handshakeConfirmed: Boolean = false,
    /** Longest wait for the peer's EOF after closing with unanswered data; see [close]. */
    private val drainBackstop: Duration = DEFAULT_DRAIN_BACKSTOP,
) : SecureConnection {
    private val readyAt = TimeSource.Monotonic.markNow()
    private val confirmed = AtomicBoolean(handshakeConfirmed)

    /** We sent something the peer has not answered yet (no data received since); see [close]. */
    private val sentSinceRead = AtomicBoolean(false)
    private val sendMutex = Mutex()
    private val closed = AtomicBoolean(false)

    /** The read or write in flight, completed early by [close] so that it never hangs. */
    private val pendingRead = AtomicReference<CompletableDeferred<ReadResult>?>(null)
    private val pendingWrite = AtomicReference<CompletableDeferred<String?>?>(null)

    /** The peer ended its stream; later reads see EOF without asking Network.framework again. */
    private var eof = false

    val isClosed: Boolean get() = closed.load()

    override suspend fun send(frame: Frame) {
        val len = frame.payload.size
        if (len > MAX_PAYLOAD) throw ProtocolException("Payload too large: $len")
        val bytes = ByteArray(HEADER_SIZE + len)
        bytes[0] = frame.type.code.toByte()
        bytes[1] = (len ushr 24).toByte()
        bytes[2] = (len ushr 16).toByte()
        bytes[3] = (len ushr 8).toByte()
        bytes[4] = len.toByte()
        frame.payload.copyInto(bytes, HEADER_SIZE)
        sendRaw(bytes)
    }

    /** Writes [bytes] as-is (serialized with [send]); [send] encodes frames through it. */
    internal suspend fun sendRaw(bytes: ByteArray) {
        sendMutex.withLock {
            withIoTimeout(limits.idleTimeout) { write(bytes) }
        }
    }

    override suspend fun receive(): Frame? {
        val awaitingUser = currentCoroutineContext()[AwaitingUserDecision] != null
        val limit = if (awaitingUser) limits.decisionTimeout else limits.idleTimeout
        return try {
            withIoTimeout(limit) { readFrame() }
        } catch (e: TransportTimeoutException) {
            throw e
        } catch (e: IOException) {
            if (closed.load()) null else throw e
        }
    }

    private suspend fun readFrame(): Frame? {
        val header = ByteArray(HEADER_SIZE)
        if (!readFully(header, eofAllowed = true)) return null
        val code = header[0].toInt() and 0xFF
        val len = ((header[1].toInt() and 0xFF) shl 24) or ((header[2].toInt() and 0xFF) shl 16) or
            ((header[3].toInt() and 0xFF) shl 8) or (header[4].toInt() and 0xFF)
        if (len < 0 || len > MAX_PAYLOAD) throw ProtocolException("Invalid payload length: $len")
        val type = FrameType.fromCode(code) ?: throw ProtocolException("Unknown frame type: 0x${code.toString(16)}")
        val payload = ByteArray(len)
        readFully(payload, eofAllowed = false)
        return Frame(type, payload)
    }

    /**
     * Fills [dst] exactly. Returns false on EOF before the first byte when [eofAllowed]; any other
     * EOF is a truncated frame. Each receive asks for at most the bytes still missing, so nothing is
     * ever read past the current frame.
     */
    private suspend fun readFully(dst: ByteArray, eofAllowed: Boolean): Boolean {
        var filled = 0
        while (filled < dst.size) {
            if (eof) {
                if (filled == 0 && eofAllowed) return false
                throw ProtocolException("Truncated frame")
            }
            when (val r = readSome(dst.size - filled)) {
                is ReadResult.Data -> {
                    r.bytes.copyInto(dst, filled)
                    filled += r.bytes.size
                    eof = r.isComplete
                }
                ReadResult.Eof -> eof = true
                ReadResult.Closed -> throw IOException("Connection closed")
                is ReadResult.Failed -> throw IOException("Receive failed: ${r.reason}")
            }
        }
        return true
    }

    /** One `nw_connection_receive` of 1..[max] bytes. */
    private suspend fun readSome(max: Int): ReadResult {
        val result = CompletableDeferred<ReadResult>()
        pendingRead.store(result)
        try {
            if (closed.load()) return ReadResult.Closed // close() may have missed the store above
            // Not nw_connection_receive itself: see nwshim.def.
            mersal_nw_connection_receive(connection, 1u, max.convert()) { content, isComplete, error ->
                result.complete(
                    when {
                        content != null && dispatch_data_get_size(content) > 0u -> {
                            confirmed.store(true)
                            sentSinceRead.store(false)
                            ReadResult.Data(content.toByteArray(), isComplete)
                        }
                        error != null -> ReadResult.Failed(error.describe())
                        isComplete -> ReadResult.Eof
                        else -> ReadResult.Failed("empty receive")
                    },
                )
            }
            return result.await()
        } finally {
            pendingRead.store(null)
        }
    }

    private suspend fun write(bytes: ByteArray) {
        val result = CompletableDeferred<String?>()
        pendingWrite.store(result)
        try {
            if (closed.load()) throw IOException("Connection closed")
            sentSinceRead.store(true)
            val data = bytes.toDispatchData()
            nw_connection_send(connection, data, streamContext(), true) { error ->
                result.complete(error?.describe())
            }
            result.await()?.let { throw IOException("Send failed: $it") }
        } finally {
            pendingWrite.store(null)
        }
    }

    /** Runs [block]; closes and throws on timeout, and closes if the caller is cancelled. */
    private suspend fun <T> withIoTimeout(limit: Duration, block: suspend () -> T): T {
        try {
            // Boxed so that a null result (EOF) is told apart from the timeout.
            val result = withTimeoutOrNull(limit) { Box(block()) }
            if (result == null) {
                close(abort = true)
                throw TransportTimeoutException("No progress from peer within $limit")
            }
            return result.value
        } catch (e: CancellationException) {
            close(abort = true)
            throw e
        }
    }

    private class Box<T>(val value: T)

    /**
     * Closes like the JVM's SSLSocket.close(): what we sent is delivered, and the peer's pending
     * read returns EOF. Pending reads and writes complete at once.
     *
     * Network.framework sends close_notify + FIN only when the connection is cancelled; a final
     * send (even NW_CONNECTION_FINAL_MESSAGE_CONTEXT) does not half-close a TLS stream, and a
     * cancel may discard what TLS still holds. A send completion only means the stack took the
     * data. So, after a final send (which queues behind everything we sent):
     * - If we sent anything since the last data we received, the peer may still be reading it:
     *   wait for the peer's EOF, then cancel ([drainBackstop] at most). In the protocol the reader
     *   closes after the last frame (e.g. DONE), so that EOF comes promptly. If the peer sends
     *   anything instead, it is not reading: cancel at once (see drainThenCancel).
     * - Else, if we are a client whose handshake is not yet confirmed: a TLS 1.3 client reports
     *   ready before its own flight (Certificate, CertificateVerify, Finished) is on the wire, and
     *   a cancel then discards it (server: errSSLClosedNoNotify). Cancel [HANDSHAKE_SETTLE_MS]
     *   after ready. (Draining here would deadlock with a peer that waits for our EOF.)
     * - Else cancel as soon as the final send completes, so the peer sees EOF at once.
     * The peer's EOF also triggers the cancel, and [GRACEFUL_CLOSE_MS] bounds the prompt paths.
     */
    override fun close() = close(abort = false)

    /** [abort]: the stream is broken (timeout, cancelled I/O); never wait on the peer. */
    private fun close(abort: Boolean) {
        if (!closed.compareAndSet(false, true)) return
        pendingRead.load()?.complete(ReadResult.Closed)
        pendingWrite.load()?.complete("connection closed")
        val connection = connection
        val cancelNow = { nw_connection_cancel(connection) }
        when {
            !abort && sentSinceRead.load() -> {
                mersal_nw_connection_send_final(connection) { _ -> } // see nwshim.def
                drainThenCancel(connection, cancelNow)
                cancelAfter(connection, drainBackstop.inWholeMilliseconds)
            }
            !abort && !confirmed.load() -> {
                val settle = {
                    val wait = HANDSHAKE_SETTLE_MS.milliseconds - readyAt.elapsedNow()
                    cancelAfter(connection, wait.inWholeMilliseconds.coerceAtLeast(0))
                }
                mersal_nw_connection_send_final(connection) { _ -> settle() }
                drainThenCancel(connection, settle)
                cancelAfter(connection, GRACEFUL_CLOSE_MS)
            }
            else -> {
                mersal_nw_connection_send_final(connection) { _ -> cancelNow() }
                drainThenCancel(connection, cancelNow)
                cancelAfter(connection, GRACEFUL_CLOSE_MS)
            }
        }
    }

    private sealed interface ReadResult {
        class Data(val bytes: ByteArray, val isComplete: Boolean) : ReadResult
        data object Eof : ReadResult
        data object Closed : ReadResult
        class Failed(val reason: String) : ReadResult
    }

    private companion object {
        const val HEADER_SIZE = 5
        const val GRACEFUL_CLOSE_MS = 2_000L
        const val HANDSHAKE_SETTLE_MS = 250L
    }
}

/** Default for [NwFrameChannel]'s drain backstop. */
internal val DEFAULT_DRAIN_BACKSTOP: Duration = 10.seconds

/** Copies the bytes of a dispatch_data_t (possibly non-contiguous) into a ByteArray. */
@OptIn(ExperimentalForeignApi::class)
internal fun dispatch_data_t.toByteArray(): ByteArray {
    val out = ByteArray(dispatch_data_get_size(this).toInt())
    if (out.isEmpty()) return out
    out.usePinned { pinned ->
        dispatch_data_apply(this) { _, offset, buffer, size ->
            if (size > 0u) memcpy(pinned.addressOf(offset.toInt()), buffer, size)
            true
        }
    }
    return out
}

/**
 * A plain (non-final) content context for one send on a TCP stream: it does not close the stream.
 * Stands in for NW_CONNECTION_DEFAULT_MESSAGE_CONTEXT, which Kotlin/Native cannot read: its getter
 * aborts with "Converting Obj-C blocks with non-reference-typed return value to kotlin.Any".
 */
@OptIn(ExperimentalForeignApi::class)
internal fun streamContext(): nw_content_context_t =
    nw_content_context_create("mersal.send") ?: throw IOException("nw_content_context_create failed")

/**
 * Waits after our close for what the peer does next. EOF or an error runs [onEof]. Any content
 * means the peer is still sending, so it is not reading our tail: cancel at once, which fails its
 * writes promptly as on the JVM, rather than swallowing them (e.g. a receiver aborting
 * mid-stream). In normal protocol paths the drainer only ever gets EOF.
 */
@OptIn(ExperimentalForeignApi::class)
private fun drainThenCancel(connection: nw_connection_t, onEof: () -> Unit) {
    mersal_nw_connection_receive(connection, 1u, 65536u) { content, isComplete, error ->
        when {
            content != null && dispatch_data_get_size(content) > 0u -> nw_connection_cancel(connection)
            isComplete || error != null -> onEof()
            else -> drainThenCancel(connection, onEof)
        }
    }
}

/** Cancels [connection] after [delayMs] (cancelling twice is harmless). */
@OptIn(ExperimentalForeignApi::class)
private fun cancelAfter(connection: nw_connection_t, delayMs: Long) {
    dispatch_after(
        dispatch_time(DISPATCH_TIME_NOW, delayMs * NSEC_PER_MSEC.toLong()),
        dispatch_get_global_queue(0, 0u), // DISPATCH_QUEUE_PRIORITY_DEFAULT
    ) { nw_connection_cancel(connection) }
}

/** A new dispatch_data_t holding a copy of these bytes (the default destructor copies). */
@OptIn(ExperimentalForeignApi::class)
internal fun ByteArray.toDispatchData(): dispatch_data_t {
    val pinned = pin()
    try {
        return dispatch_data_create(pinned.addressOf(0), size.convert(), null, null)
    } finally {
        pinned.unpin()
    }
}

@OptIn(ExperimentalForeignApi::class)
internal fun nw_error_t.describe(): String =
    "nw_error(domain=${nw_error_get_error_domain(this)}, code=${nw_error_get_error_code(this)})"
