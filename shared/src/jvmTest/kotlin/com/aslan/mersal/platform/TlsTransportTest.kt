package com.aslan.mersal.platform

import com.aslan.mersal.protocol.AwaitingUserDecision
import com.aslan.mersal.protocol.Fingerprint
import com.aslan.mersal.protocol.Frame
import com.aslan.mersal.protocol.FrameType
import com.aslan.mersal.protocol.Hello
import com.aslan.mersal.protocol.Intent
import com.aslan.mersal.protocol.decode
import com.aslan.mersal.protocol.jsonFrame
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.Socket
import java.nio.file.Files
import java.security.interfaces.ECPublicKey
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private val LOOPBACK: InetAddress = InetAddress.getByName("127.0.0.1")

class TlsTransportTest {
    private val password = "test-password".toCharArray()
    private val dir: File = Files.createTempDirectory("mersal-tls").toFile()

    @AfterTest
    fun cleanup() {
        dir.deleteRecursively()
    }

    private fun identity(name: String) = DeviceIdentity.loadOrCreate(File(dir, "$name.p12"), password)

    private fun <T> withTimeoutBlocking(block: suspend CoroutineScope.() -> T): T = runBlocking { withTimeout(10_000) { block() } }

    @Test
    fun identityPersistsAcrossLoads() {
        val file = File(dir, "id.p12")
        val first = DeviceIdentity.loadOrCreate(file, password)
        val second = DeviceIdentity.loadOrCreate(file, password)
        assertEquals(first.deviceId, second.deviceId)
        assertEquals(first.fingerprint, second.fingerprint)
        assertNotEquals(first.fingerprint, identity("other").fingerprint)
    }

    @Test
    fun identityCertHasCnDeviceIdAndEcKey() {
        val id = identity("a")
        assertEquals("CN=${id.deviceId}", id.certificate.subjectX500Principal.name)
        assertEquals(id.certificate.subjectX500Principal, id.certificate.issuerX500Principal)
        val key = assertIs<ECPublicKey>(id.certificate.publicKey)
        assertEquals(256, key.params.order.bitLength())
        id.certificate.verify(key)
    }

    @Test
    fun mutualTlsExposesPeerFingerprints() = withTimeoutBlocking {
        val a = identity("a")
        val b = identity("b")
        val serverPeer = CompletableDeferred<Fingerprint>()
        val serverReceived = CompletableDeferred<Frame?>()
        val serverPeerId = CompletableDeferred<String?>()
        val serverSawAddress = CompletableDeferred<String?>()
        loopbackServer(a).listen { conn ->
            serverPeer.complete(conn.peerFingerprint)
            serverSawAddress.complete(conn.remoteAddress)
            serverPeerId.complete(conn.peerDeviceId)
            val frame = conn.receive()
            serverReceived.complete(frame)
            if (frame != null) conn.send(frame)
        }.use { listener ->
            TlsTransport(b).connect("127.0.0.1", listener.port).use { client ->
                assertEquals(a.fingerprint, client.peerFingerprint)
                assertEquals(a.deviceId, client.peerDeviceId)
                val hello = jsonFrame(FrameType.HELLO, Hello(deviceId = b.deviceId, deviceName = "B", platform = "desktop", intent = Intent.pair))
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

    @Test
    fun serverSeesEofWhenClientCloses() = withTimeoutBlocking {
        val received = CompletableDeferred<Frame?>()
        loopbackServer(identity("a")).listen { conn -> received.complete(conn.receive()) }.use { listener ->
            val client = TlsTransport(identity("b")).connect("127.0.0.1", listener.port)
            client.close()
            client.close() // idempotent
            assertNull(received.await())
        }
    }

    @Test
    fun connectionCapRejectsExcess() = withTimeoutBlocking {
        val cases = listOf(
            ConnectionLimits(maxConnections = 32, maxConnectionsPerHost = 2) to 2, // Per-IP cap.
            ConnectionLimits(maxConnections = 3, maxConnectionsPerHost = 4) to 3, // Total cap.
        )
        for ((limits, admitted) in cases) {
            val release = CompletableDeferred<Unit>()
            val served = Channel<Unit>(Channel.UNLIMITED)
            loopbackServer(identity("a"), limits).listen { served.send(Unit); release.await() }.use { listener ->
                val client = TlsTransport(identity("b"))
                val held = List(admitted) { client.connect("127.0.0.1", listener.port) }
                repeat(admitted) { served.receive() }

                // The next one is closed on accept, so its handshake fails and no handler runs.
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
    fun idleReceiveTimesOutUnlessAwaitingUserDecision() = withTimeoutBlocking {
        val limits = ConnectionLimits(idleTimeout = 500.milliseconds, decisionTimeout = 5.seconds)
        val idleResult = CompletableDeferred<Throwable?>()
        val decisionFrame = CompletableDeferred<Frame?>()
        val hello = jsonFrame(FrameType.HELLO, Hello(deviceId = "b", deviceName = "B", platform = "desktop", intent = Intent.pair))
        loopbackServer(identity("a"), limits).listen { conn ->
            idleResult.complete(runCatching { conn.receive() }.exceptionOrNull())
        }.use { listener ->
            TlsTransport(identity("b")).connect("127.0.0.1", listener.port).use {
                // Silent client: the server's receive gives up after the idle timeout.
                assertIs<SocketTimeoutException>(idleResult.await())
            }
        }
        loopbackServer(identity("a"), limits).listen { conn ->
            decisionFrame.complete(withContext(AwaitingUserDecision) { conn.receive() })
        }.use { listener ->
            TlsTransport(identity("b")).connect("127.0.0.1", listener.port).use { client ->
                delay(1_500) // Longer than the idle timeout, within the decision timeout.
                client.send(hello)
                assertEquals(hello, decisionFrame.await())
            }
        }
    }

    @Test
    fun negotiatesTls13() = withTimeoutBlocking {
        val serverProtocol = CompletableDeferred<String>()
        loopbackServer(identity("a")).listen { conn ->
            serverProtocol.complete((conn as SocketFrameChannel).protocol)
        }.use { listener ->
            TlsTransport(identity("b")).connect("127.0.0.1", listener.port).use { client ->
                assertEquals("TLSv1.3", (client as SocketFrameChannel).protocol)
                assertEquals("TLSv1.3", serverProtocol.await())
            }
        }
    }

    @Test
    fun handshakeFailureDoesNotKillListener() = withTimeoutBlocking {
        val b = identity("b")
        val served = CompletableDeferred<Fingerprint>()
        loopbackServer(identity("a")).listen { conn -> served.complete(conn.peerFingerprint) }.use { listener ->
            Socket("127.0.0.1", listener.port).use { raw ->
                raw.getOutputStream().apply { write("GET / HTTP/1.0\r\n\r\n garbage".toByteArray()); flush() }
                raw.soTimeout = 5_000
                // Server must drop the bad connection (EOF or reset), not hang.
                try {
                    raw.getInputStream().readAllBytes()
                } catch (_: java.io.IOException) {
                    // Reset is as good as EOF here.
                }
            }
            TlsTransport(b).connect("127.0.0.1", listener.port).use { client ->
                assertEquals(b.fingerprint, served.await())
                assertNotEquals(client.peerFingerprint, b.fingerprint)
            }
        }
    }

    /**
     * Server side of the tests here: bound to 127.0.0.1, which the clients dial. A wildcard
     * listener on port P lets connections to 127.0.0.1:P reach any other process on this machine
     * holding 127.0.0.1:P (Gradle daemons, the IDE, a concurrently running iOS simulator), and the
     * TLS client then fails with "Unsupported or unrecognized SSL message".
     */
    private fun loopbackServer(identity: DeviceIdentity, limits: ConnectionLimits = ConnectionLimits()) =
        TlsTransport(identity, limits = limits, listenHost = LOOPBACK)

    @Test
    fun loopbackListenerRefusesAPortAnotherSocketHoldsOnLoopback(): Unit = withTimeoutBlocking {
        ServerSocket(0, 0, LOOPBACK).use { foreign ->
            assertFailsWith<IOException> { loopbackServer(identity("a")).listen(foreign.localPort) { }.close() }
        }
        Unit
    }

    @Test
    fun closingListenerStopsAccepting() = withTimeoutBlocking {
        val listener = loopbackServer(identity("a")).listen { }
        val port = listener.port
        listener.close()
        listener.close()
        val result = runCatching { TlsTransport(identity("b")).connect("127.0.0.1", port).close() }
        assert(result.isFailure) { "connect should fail after listener close" }
    }

    /**
     * Listener.close() both closes the handler's channel and cancels the handler, so the blocked
     * receive() ends either by returning null (channel closed) or by the handler being cancelled,
     * depending on which wins. It must never hang or surface a raw SocketException.
     */
    @Test
    fun closingListenerUnblocksActiveHandlers() = withTimeoutBlocking {
        val outcome = CompletableDeferred<String>()
        val started = CompletableDeferred<Unit>()
        val listener = loopbackServer(identity("a")).listen { conn ->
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
        TlsTransport(identity("b")).connect("127.0.0.1", listener.port).use { client ->
            started.await()
            listener.close()
            assertContains(listOf("null", "cancelled"), outcome.await())
            assertNull(client.receive()) // server side went away
        }
    }

    @Test
    fun closingConnectionUnblocksPendingReceive() = withTimeoutBlocking {
        loopbackServer(identity("a")).listen { conn -> conn.receive() }.use { listener ->
            val client = TlsTransport(identity("b")).connect("127.0.0.1", listener.port)
            val pending = async { client.receive() }
            delay(100)
            client.close()
            assertNull(pending.await())
        }
    }

    @Test
    fun cancellingReceiveClosesConnection() = withTimeoutBlocking {
        loopbackServer(identity("a")).listen { conn -> conn.receive() }.use { listener ->
            val client = TlsTransport(identity("b")).connect("127.0.0.1", listener.port)
            assertNull(withTimeoutOrNull(100) { client.receive() })
            assertTrue((client as SocketFrameChannel).isClosed)
            assertNull(client.receive())
            assertFailsWith<java.io.IOException> { client.send(Frame(FrameType.DONE, ByteArray(0))) }
            client.close()
        }
    }

    @Test
    fun concurrentSendsDoNotInterleave() = withTimeoutBlocking {
        val received = CompletableDeferred<List<Frame>>()
        val count = 50
        loopbackServer(identity("a")).listen { conn ->
            received.complete(List(count) { conn.receive()!! })
        }.use { listener ->
            TlsTransport(identity("b")).connect("127.0.0.1", listener.port).use { client ->
                val frames = List(count) { i -> Frame(FrameType.CHUNK, ByteArray(40_000) { i.toByte() }) }
                frames.map { f -> async(Dispatchers.Default) { client.send(f) } }.awaitAll()
                assertEquals(frames.toSet(), received.await().toSet())
            }
        }
    }

    /**
     * Cancellation racing a completed read: the result is discarded, so the resource must still be
     * closed or the stream silently skips a frame. The caller's single thread is kept busy while the
     * I/O finishes, so the cancellation lands after completion but before the caller resumes.
     */
    @Test
    fun cancellationAfterIoCompletedStillClosesResource() = withTimeoutBlocking {
        val closed = AtomicBoolean(false)
        val ioDone = CountDownLatch(1)
        val job = launch {
            runBlockingIo(Dispatchers.IO, { closed.set(true) }) { "frame".also { ioDone.countDown() } }
        }
        yield() // let job start and suspend in await()
        assertTrue(ioDone.await(5, TimeUnit.SECONDS))
        Thread.sleep(100) // the Deferred completes; its continuation is queued on this busy thread
        job.cancel()
        job.join()
        assertTrue(job.isCancelled)
        assertTrue(closed.get(), "resource must be closed when the caller is cancelled")
    }
}
