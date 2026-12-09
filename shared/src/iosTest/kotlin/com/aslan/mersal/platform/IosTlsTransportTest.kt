package com.aslan.mersal.platform

import com.aslan.mersal.protocol.AwaitingUserDecision
import com.aslan.mersal.protocol.Fingerprint
import com.aslan.mersal.protocol.Frame
import com.aslan.mersal.protocol.FrameType
import com.aslan.mersal.protocol.Hello
import com.aslan.mersal.protocol.Intent
import com.aslan.mersal.protocol.MAX_PAYLOAD
import com.aslan.mersal.protocol.ProtocolException
import com.aslan.mersal.protocol.decode
import com.aslan.mersal.protocol.jsonFrame
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.sizeOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.IOException
import platform.Security.tls_protocol_version_TLSv12
import platform.Security.tls_protocol_version_TLSv13
import platform.posix.AF_INET
import platform.posix.ECONNRESET
import platform.posix.SOCK_STREAM
import platform.posix.SOL_SOCKET
import platform.posix.SO_RCVTIMEO
import platform.posix.close
import platform.posix.connect
import platform.posix.errno
import platform.posix.recv
import platform.posix.send
import platform.posix.setsockopt
import platform.posix.sockaddr_in
import platform.posix.socket
import platform.posix.timeval
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** Ports of the JVM TlsTransportTest cases to the Network.framework transport. */
class IosTlsTransportTest {

    /** Runs [block] with [count] Keychain identities, bounded by a timeout. */
    private fun tlsTest(name: String, count: Int = 2, block: suspend CoroutineScope.(List<IosIdentity>) -> Unit) =
        withIdentities("IosTlsTransportTest.$name", count) { ids ->
            runBlocking { withTimeout(30_000) { block(ids) } }
        }

    /**
     * Server side of every test here: bound to 127.0.0.1, which the clients dial. A wildcard
     * listener let connections to 127.0.0.1:P reach any other process on this Mac that held
     * 127.0.0.1:P (the simulator shares the host's network stack), failing the handshake.
     */
    private fun loopbackServer(
        identity: IosIdentity,
        limits: ConnectionLimits = ConnectionLimits(),
        drainBackstop: Duration = DEFAULT_DRAIN_BACKSTOP,
    ) = IosTlsTransport(identity, limits, tls_protocol_version_TLSv13, drainBackstop, listenHost = "127.0.0.1")

    private fun hello(deviceId: String) =
        jsonFrame(FrameType.HELLO, Hello(deviceId = deviceId, deviceName = "B", platform = "ios", intent = Intent.pair))

    @Test
    fun mutualTlsExposesPeerFingerprints() = tlsTest("mutualTlsExposesPeerFingerprints") { (a, b) ->
        val serverPeer = CompletableDeferred<Fingerprint>()
        val serverPeerId = CompletableDeferred<String?>()
        val serverSawAddress = CompletableDeferred<String?>()
        val serverReceived = CompletableDeferred<Frame?>()
        loopbackServer(a).listen { conn ->
            serverPeer.complete(conn.peerFingerprint)
            serverPeerId.complete(conn.peerDeviceId)
            serverSawAddress.complete(conn.remoteAddress)
            val frame = conn.receive()
            serverReceived.complete(frame)
            if (frame != null) conn.send(frame)
        }.use { listener ->
            IosTlsTransport(b).connect("127.0.0.1", listener.port).use { client ->
                assertEquals(a.fingerprint, client.peerFingerprint)
                assertEquals(a.deviceId, client.peerDeviceId)
                val hello = hello(b.deviceId)
                client.send(hello)
                val echoed = client.receive()
                assertEquals(hello, echoed)
                assertEquals(b.deviceId, echoed!!.decode<Hello>().deviceId)
                assertEquals(hello, serverReceived.await())
                assertEquals(b.fingerprint, serverPeer.await())
                assertEquals(b.deviceId, serverPeerId.await())
                assertEquals("127.0.0.1", serverSawAddress.await())
                assertEquals("127.0.0.1", client.remoteAddress)
            }
        }
    }

    /** Review focus: the peer fingerprint is per connection, taken from that connection's handshake. */
    @Test
    fun peerFingerprintComesFromHandshake() = tlsTest("peerFingerprintComesFromHandshake", count = 3) { (server, b, c) ->
        val seen = Channel<Pair<Fingerprint, String?>>(Channel.UNLIMITED)
        loopbackServer(server).listen { conn ->
            seen.send(conn.peerFingerprint to conn.peerDeviceId)
            conn.receive()
        }.use { listener ->
            for (client in listOf(b, c, b)) {
                IosTlsTransport(client).connect("127.0.0.1", listener.port).use { conn ->
                    assertEquals(server.fingerprint, conn.peerFingerprint)
                    assertEquals(client.fingerprint to client.deviceId, seen.receive())
                }
            }
            assertNotEquals(b.fingerprint, c.fingerprint)
        }
    }

    @Test
    fun negotiatesTls13() = tlsTest("negotiatesTls13") { (a, b) ->
        val serverVersion = CompletableDeferred<UShort>()
        loopbackServer(a).listen { conn ->
            serverVersion.complete((conn as NwFrameChannel).negotiatedTlsVersion)
        }.use { listener ->
            IosTlsTransport(b).connect("127.0.0.1", listener.port).use { client ->
                assertEquals(tls_protocol_version_TLSv13, (client as NwFrameChannel).negotiatedTlsVersion)
                assertEquals(tls_protocol_version_TLSv13, serverVersion.await())
            }
        }
    }

    @Test
    fun largeFramesArriveIntact() = tlsTest("largeFramesArriveIntact") { (a, b) ->
        val big = Frame(FrameType.CHUNK, ByteArray(MAX_PAYLOAD) { (it * 31 + 7).toByte() })
        val empty = Frame(FrameType.DONE, ByteArray(0))
        loopbackServer(a).listen { conn ->
            repeat(3) { conn.send(conn.receive()!!) }
        }.use { listener ->
            IosTlsTransport(b).connect("127.0.0.1", listener.port).use { client ->
                for (frame in listOf(big, empty, big)) {
                    client.send(frame)
                    assertEquals(frame, client.receive())
                }
            }
        }
    }

    @Test
    fun serverSeesEofWhenClientCloses() = tlsTest("serverSeesEofWhenClientCloses") { (a, b) ->
        val received = CompletableDeferred<Frame?>()
        loopbackServer(a).listen { conn -> received.complete(conn.receive()) }.use { listener ->
            val client = IosTlsTransport(b).connect("127.0.0.1", listener.port)
            client.close()
            client.close() // idempotent
            assertNull(received.await())
        }
    }

    /**
     * A close reaches a peer blocked in receive() promptly as EOF (TLS close_notify + FIN), in both
     * directions: the client closing, and the server handler returning.
     */
    @Test
    fun closeIsSeenPromptlyAsEof() = tlsTest("closeIsSeenPromptlyAsEof") { (a, b) ->
        val limit = 500.milliseconds
        // Client closes; the server's pending receive returns null.
        val serverWaiting = CompletableDeferred<Unit>()
        val serverResult = CompletableDeferred<Pair<Frame?, TimeSource.Monotonic.ValueTimeMark>>()
        loopbackServer(a).listen { conn ->
            serverWaiting.complete(Unit)
            val frame = conn.receive()
            serverResult.complete(frame to TimeSource.Monotonic.markNow())
        }.use { listener ->
            val client = IosTlsTransport(b).connect("127.0.0.1", listener.port)
            serverWaiting.await()
            delay(100) // let the server block in receive()
            client.close()
            val closed = TimeSource.Monotonic.markNow()
            val (frame, sawEof) = serverResult.await()
            assertNull(frame)
            val elapsed = sawEof - closed
            assertTrue(elapsed < limit, "server saw EOF $elapsed after the client's close returned")
        }
        // Server handler returns; the client's pending receive returns null.
        val release = CompletableDeferred<Unit>()
        val handlerReturned = CompletableDeferred<TimeSource.Monotonic.ValueTimeMark>()
        loopbackServer(a).listen {
            release.await()
            handlerReturned.complete(TimeSource.Monotonic.markNow())
        }.use { listener ->
            IosTlsTransport(b).connect("127.0.0.1", listener.port).use { client ->
                val eof = async { client.receive() to TimeSource.Monotonic.markNow() }
                delay(100) // let the client block in receive()
                release.complete(Unit)
                val (frame, sawEof) = eof.await()
                assertNull(frame)
                val elapsed = sawEof - handlerReturned.await()
                assertTrue(elapsed < limit, "client saw EOF $elapsed after the server handler returned")
            }
        }
    }

    /**
     * A receiver that aborts mid-stream (sends ERROR and returns, like TransferSession's
     * guarded/protocolAbort) must stop a sender that keeps streaming without reading: the sender's
     * writes fail promptly, as on the JVM, instead of being swallowed by a lingering close.
     */
    @Test
    fun abortingReceiverStopsStreamingSender() = tlsTest("abortingReceiverStopsStreamingSender") { (a, b) ->
        val handlerReturned = CompletableDeferred<TimeSource.Monotonic.ValueTimeMark>()
        loopbackServer(a).listen { conn ->
            conn.receive()
            conn.send(Frame(FrameType.ERROR, "integrity".encodeToByteArray()))
            handlerReturned.complete(TimeSource.Monotonic.markNow())
        }.use { listener ->
            IosTlsTransport(b).connect("127.0.0.1", listener.port).use { client ->
                val chunk = Frame(FrameType.CHUNK, ByteArray(MAX_PAYLOAD) { 1 })
                val failedAt = streamUntilSendFails(client, chunk)
                val elapsed = failedAt - handlerReturned.await()
                assertTrue(elapsed < 1.seconds, "sender kept writing for $elapsed after the receiver aborted")
            }
        }
    }

    /** Sends [frame] in a loop, without reading, until a send fails; returns when it failed. */
    private suspend fun streamUntilSendFails(conn: SecureConnection, frame: Frame): TimeSource.Monotonic.ValueTimeMark {
        while (true) {
            try {
                conn.send(frame)
            } catch (e: IOException) {
                return TimeSource.Monotonic.markNow()
            }
        }
    }

    /**
     * The TransferSession tail: the sender writes its last CHUNKs and DONE, returns and closes,
     * while the receiver is slow. Nothing it sent may be lost to the close.
     */
    @Test
    fun slowReaderGetsLargeTailBeforeClose() = tlsTest("slowReaderGetsLargeTailBeforeClose") { (a, b) ->
        val chunks = List(16) { i -> Frame(FrameType.CHUNK, ByteArray(MAX_PAYLOAD) { (i * 7 + it).toByte() }) }
        val done = Frame(FrameType.DONE, ByteArray(0))
        loopbackServer(a).listen { conn ->
            chunks.forEach { conn.send(it) }
            conn.send(done)
        }.use { listener ->
            IosTlsTransport(b).connect("127.0.0.1", listener.port).use { client ->
                delay(750) // slow receiver: the server has returned and closed by now
                for (expected in chunks + done) assertEquals(expected, client.receive())
                // Like TransferSession's receiver: close after DONE (the server is waiting on it).
            }
        }
    }

    /** Closing when the handler returns still delivers what it sent last; the reader then closes. */
    @Test
    fun lastFrameBeforeCloseIsDelivered() = tlsTest("lastFrameBeforeCloseIsDelivered") { (a, b) ->
        val reject = Frame(FrameType.REJECT, ByteArray(MAX_PAYLOAD) { 7 })
        loopbackServer(a).listen { conn -> conn.send(reject) }.use { listener ->
            IosTlsTransport(b).connect("127.0.0.1", listener.port).use { client ->
                assertEquals(reject, client.receive())
            }
        }
    }

    /**
     * The one deliberate check of the drain backstop: after sending, a close waits for the peer's
     * EOF, and a peer that reads the last frame but never closes is ended by the backstop.
     */
    @Test
    fun drainBackstopEndsPeerThatNeverCloses() = tlsTest("drainBackstopEndsPeerThatNeverCloses") { (a, b) ->
        val reject = Frame(FrameType.REJECT, ByteArray(16) { 7 })
        val handlerReturned = CompletableDeferred<TimeSource.Monotonic.ValueTimeMark>()
        val server = loopbackServer(a, drainBackstop = 1.seconds)
        server.listen { conn ->
            conn.send(reject)
            handlerReturned.complete(TimeSource.Monotonic.markNow())
        }.use { listener ->
            IosTlsTransport(b).connect("127.0.0.1", listener.port).use { client ->
                assertEquals(reject, client.receive())
                assertNull(client.receive()) // waits for EOF instead of closing
                val elapsed = TimeSource.Monotonic.markNow() - handlerReturned.await()
                assertTrue(elapsed > 500.milliseconds && elapsed < 5.seconds, "EOF came $elapsed after the handler returned")
            }
        }
    }

    @Test
    fun truncatedFrameThrowsProtocolException() = tlsTest("truncatedFrameThrowsProtocolException") { (a, b) ->
        val outcome = CompletableDeferred<Result<Frame?>>()
        loopbackServer(a).listen { conn ->
            conn.send(hello("a"))
            outcome.complete(runCatching { conn.receive() })
        }.use { listener ->
            val client = IosTlsTransport(b).connect("127.0.0.1", listener.port) as NwFrameChannel
            // Reading the greeting confirms the handshake reached the server.
            assertEquals(FrameType.HELLO, client.receive()?.type)
            // CHUNK header announcing 10 bytes, followed by only 3, then EOF.
            client.sendRaw(byteArrayOf(0x20, 0, 0, 0, 10, 1, 2, 3))
            // End the stream the way a broken sender does: a cancelled receive closes at once (a
            // plain close would wait for the server's EOF, which it cannot send mid-frame).
            assertNull(withTimeoutOrNull(100) { client.receive() })
            assertIs<ProtocolException>(outcome.await().exceptionOrNull())
        }
    }

    @Test
    fun handshakeFailureDoesNotKillListener() = tlsTest("handshakeFailureDoesNotKillListener") { (a, b) ->
        val served = CompletableDeferred<Fingerprint>()
        loopbackServer(a).listen { conn -> served.complete(conn.peerFingerprint) }.use { listener ->
            // A plain-TCP client speaking garbage: the server must drop it, not hang.
            assertTrue(plainTcpGarbageIsDropped(listener.port), "server must close a non-TLS peer")
            IosTlsTransport(b).connect("127.0.0.1", listener.port).use { client ->
                assertEquals(b.fingerprint, served.await())
                assertEquals(a.fingerprint, client.peerFingerprint)
            }
        }
    }

    /** The server requires a client certificate: a client without one is refused before any handler. */
    @Test
    fun clientWithoutIdentityIsRejected() = tlsTest("clientWithoutIdentityIsRejected", count = 1) { (a) ->
        val served = Channel<Unit>(Channel.UNLIMITED)
        loopbackServer(a).listen { served.send(Unit) }.use { listener ->
            val anonymous = IosTlsTransport(identity = null, limits = ConnectionLimits(), maxTlsVersion = tls_protocol_version_TLSv13)
            assertFailsWith<IOException> {
                // Under TLS 1.3 the client may report ready before the server rejects it; then the
                // rejection shows up as EOF/failure on the first read.
                anonymous.connect("127.0.0.1", listener.port).use { conn -> conn.receive() ?: throw IOException("EOF") }
            }
            delay(300)
            assertTrue(served.tryReceive().isFailure, "handler must not run for an unauthenticated client")
        }
    }

    /** TLS 1.3 only: a client capped at TLS 1.2 fails the handshake and no handler runs. */
    @Test
    fun tls12ClientIsRejected() = tlsTest("tls12ClientIsRejected") { (a, b) ->
        val served = Channel<Unit>(Channel.UNLIMITED)
        loopbackServer(a).listen { served.send(Unit) }.use { listener ->
            val legacy = IosTlsTransport(identity = b, limits = ConnectionLimits(), maxTlsVersion = tls_protocol_version_TLSv12)
            assertFailsWith<IOException> { legacy.connect("127.0.0.1", listener.port).close() }
            delay(300)
            assertTrue(served.tryReceive().isFailure, "handler must not run for a TLS 1.2 client")
            // The rejection leaves the listener intact: a TLS 1.3 client is served right after.
            IosTlsTransport(b).connect("127.0.0.1", listener.port).use { served.receive() }
        }
    }

    @Test
    fun closingListenerStopsAccepting() = tlsTest("closingListenerStopsAccepting") { (a, b) ->
        val listener = loopbackServer(a).listen { }
        val port = listener.port
        listener.close()
        listener.close()
        delay(200) // Cancellation is asynchronous in Network.framework.
        assertFailsWith<IOException> { IosTlsTransport(b).connect("127.0.0.1", port).close() }
    }

    @Test
    fun closingListenerUnblocksActiveHandlers() = tlsTest("closingListenerUnblocksActiveHandlers") { (a, b) ->
        val outcome = CompletableDeferred<String>()
        val started = CompletableDeferred<Unit>()
        val listener = loopbackServer(a).listen { conn ->
            started.complete(Unit)
            try {
                outcome.complete(if (conn.receive() == null) "null" else "frame")
            } catch (e: CancellationException) {
                outcome.complete("cancelled")
                throw e
            } catch (e: Exception) {
                outcome.complete("threw $e")
            }
        }
        IosTlsTransport(b).connect("127.0.0.1", listener.port).use { client ->
            started.await()
            listener.close()
            assertContains(listOf("null", "cancelled"), outcome.await())
            assertNull(client.receive()) // server side went away
        }
    }

    @Test
    fun closingConnectionUnblocksPendingReceive() = tlsTest("closingConnectionUnblocksPendingReceive") { (a, b) ->
        loopbackServer(a).listen { conn -> conn.receive() }.use { listener ->
            val client = IosTlsTransport(b).connect("127.0.0.1", listener.port)
            val pending = async { client.receive() }
            delay(100)
            client.close()
            assertNull(pending.await())
        }
    }

    @Test
    fun cancellingReceiveClosesConnection() = tlsTest("cancellingReceiveClosesConnection") { (a, b) ->
        loopbackServer(a).listen { conn -> conn.receive() }.use { listener ->
            val client = IosTlsTransport(b).connect("127.0.0.1", listener.port)
            assertNull(withTimeoutOrNull(100) { client.receive() })
            assertTrue((client as NwFrameChannel).isClosed)
            assertNull(client.receive())
            assertFailsWith<IOException> { client.send(Frame(FrameType.DONE, ByteArray(0))) }
            client.close()
        }
    }

    @Test
    fun concurrentSendsDoNotInterleave() = tlsTest("concurrentSendsDoNotInterleave") { (a, b) ->
        val count = 50
        val received = CompletableDeferred<List<Frame>>()
        loopbackServer(a).listen { conn ->
            received.complete(List(count) { conn.receive()!! })
        }.use { listener ->
            IosTlsTransport(b).connect("127.0.0.1", listener.port).use { client ->
                val frames = List(count) { i -> Frame(FrameType.CHUNK, ByteArray(40_000) { i.toByte() }) }
                frames.map { f -> async(Dispatchers.Default) { client.send(f) } }.awaitAll()
                assertEquals(frames.toSet(), received.await().toSet())
            }
        }
    }

    @Test
    fun connectionCapRejectsExcess() = tlsTest("connectionCapRejectsExcess") { (a, b) ->
        val cases = listOf(
            ConnectionLimits(maxConnections = 32, maxConnectionsPerHost = 2) to 2, // Per-IP cap.
            ConnectionLimits(maxConnections = 3, maxConnectionsPerHost = 4) to 3, // Total cap.
        )
        for ((limits, admitted) in cases) {
            val release = CompletableDeferred<Unit>()
            val served = Channel<Unit>(Channel.UNLIMITED)
            loopbackServer(a, limits).listen { served.send(Unit); release.await() }.use { listener ->
                val client = IosTlsTransport(b)
                val held = List(admitted) { client.connect("127.0.0.1", listener.port) }
                repeat(admitted) { served.receive() }

                // The next one is closed before its handshake, so connect fails and no handler runs.
                assertFailsWith<IOException>("over $limits") { client.connect("127.0.0.1", listener.port).close() }
                assertTrue(served.tryReceive().isFailure)

                // Once the held connections end, their slots are free again.
                release.complete(Unit)
                held.forEach { it.close() }
                var admittedAgain = false
                repeat(50) {
                    if (admittedAgain) return@repeat
                    try {
                        client.connect("127.0.0.1", listener.port).use { served.receive() }
                        admittedAgain = true
                    } catch (e: IOException) {
                        delay(100) // Slots are released as the handlers finish.
                    }
                }
                assertTrue(admittedAgain, "a slot frees up after $limits")
            }
        }
    }

    @Test
    fun idleReceiveTimesOutUnlessAwaitingUserDecision() = tlsTest("idleReceiveTimesOutUnlessAwaitingUserDecision") { (a, b) ->
        val limits = ConnectionLimits(idleTimeout = 500.milliseconds, decisionTimeout = 5.seconds)
        val idleResult = CompletableDeferred<Throwable?>()
        loopbackServer(a, limits).listen { conn ->
            idleResult.complete(runCatching { conn.receive() }.exceptionOrNull())
        }.use { listener ->
            IosTlsTransport(b).connect("127.0.0.1", listener.port).use { client ->
                // Silent client: the server's receive gives up after the idle timeout and closes.
                assertIs<TransportTimeoutException>(idleResult.await())
                assertNull(client.receive())
            }
        }
        val decisionFrame = CompletableDeferred<Frame?>()
        val hello = hello("b")
        loopbackServer(a, limits).listen { conn ->
            decisionFrame.complete(withContext(AwaitingUserDecision) { conn.receive() })
        }.use { listener ->
            IosTlsTransport(b).connect("127.0.0.1", listener.port).use { client ->
                delay(1_500) // Longer than the idle timeout, within the decision timeout.
                client.send(hello)
                assertEquals(hello, decisionFrame.await())
            }
        }
    }

    /**
     * Connects over plain TCP (POSIX sockets), sends garbage and waits for the server to end the
     * connection. Returns true if it did (EOF or reset), false if it was still open after 5 s.
     */
    @OptIn(ExperimentalForeignApi::class)
    private suspend fun plainTcpGarbageIsDropped(port: Int): Boolean = withContext(Dispatchers.Default) {
        val fd = socket(AF_INET, SOCK_STREAM, 0)
        check(fd >= 0) { "socket() failed: errno $errno" }
        try {
            memScoped {
                val addr = alloc<sockaddr_in>().apply {
                    sin_family = AF_INET.convert()
                    sin_port = ((port shr 8) or ((port and 0xFF) shl 8)).convert() // htons
                    sin_addr.s_addr = 0x0100007Fu // 127.0.0.1 in network byte order
                }
                check(connect(fd, addr.ptr.reinterpret(), sizeOf<sockaddr_in>().convert()) == 0) { "connect() failed: errno $errno" }
                // Network.framework takes ~10 s to close the TCP flow of a failed TLS handshake.
                val timeout = alloc<timeval>().apply { tv_sec = 20; tv_usec = 0 }
                setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, timeout.ptr, sizeOf<timeval>().convert())
                val garbage = "GET / HTTP/1.0\r\n\r\n garbage".encodeToByteArray()
                garbage.usePinned { send(fd, it.addressOf(0), garbage.size.convert(), 0) }
                val buffer = ByteArray(4096)
                var n: Long
                do {
                    n = buffer.usePinned { recv(fd, it.addressOf(0), buffer.size.convert(), 0) }
                } while (n > 0) // e.g. a TLS alert
                // 0 = EOF, -1 with ECONNRESET = reset: dropped. A timeout (EAGAIN) means it is still open.
                n == 0L || errno == ECONNRESET
            }
        } finally {
            close(fd)
        }
    }
}
