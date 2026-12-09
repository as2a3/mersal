package com.aslan.mersal.pairing

import com.aslan.mersal.protocol.ErrorMsg
import com.aslan.mersal.protocol.Fingerprint
import com.aslan.mersal.protocol.Frame
import com.aslan.mersal.protocol.FrameChannel
import com.aslan.mersal.protocol.FrameType
import com.aslan.mersal.protocol.Hello
import com.aslan.mersal.protocol.Intent
import com.aslan.mersal.protocol.ProtocolException
import com.aslan.mersal.protocol.decode
import com.aslan.mersal.protocol.inMemoryChannelPair
import com.aslan.mersal.protocol.jsonFrame
import com.aslan.mersal.trust.TrustedPeer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class PairingSessionTest {
    private fun fp(b: Int) = Fingerprint(ByteArray(32) { b.toByte() })
    private fun nonce(b: Int) = ByteArray(32) { b.toByte() }

    private val clientInfo = LocalInfo("client-id", "Client Phone", "android")
    private val serverInfo = LocalInfo("server-id", "Server Laptop", "desktop")
    private val fpC = fp(1)
    private val fpS = fp(2)

    private suspend fun FrameChannel.readHello(): Hello {
        val f = receive()!!
        assertEquals(FrameType.HELLO, f.type)
        return f.decode()
    }

    private suspend fun FrameChannel.readError(): ErrorMsg {
        val f = receive()!!
        assertEquals(FrameType.ERROR, f.type)
        return f.decode()
    }

    private fun CoroutineScope.startServer(
        ch: FrameChannel,
        confirm: suspend (String, String) -> Boolean,
    ) = async {
        val hello = ch.readHello()
        PairingSession.runServer(ch, hello, serverInfo, fpS, fpC, nonce(4), confirm)
    }

    private fun pairHello(nonce: String?, version: Int = 1, intent: Intent = Intent.pair) =
        Hello(version, clientInfo.deviceId, clientInfo.deviceName, clientInfo.platform, intent, nonce)

    @Test
    fun bothAcceptYieldsSameCodeAndPaired() = runTest(timeout = 10.seconds) {
        val (c, s) = inMemoryChannelPair()
        var serverCode = ""
        var serverSawName = ""
        var clientCode = ""
        val server = startServer(s) { name, code -> serverSawName = name; serverCode = code; true }
        val client = PairingSession.runClient(c, clientInfo, fpC, fpS, nonce(3)) { code -> clientCode = code; true }

        assertEquals("1920", clientCode)
        assertEquals(clientCode, serverCode)
        assertEquals("Client Phone", serverSawName)
        assertEquals(
            PairingResult.Paired(TrustedPeer("server-id", "Server Laptop", fpS.hex)),
            client,
        )
        assertEquals(
            PairingResult.Paired(TrustedPeer("client-id", "Client Phone", fpC.hex)),
            server.await(),
        )
    }

    @Test
    fun serverRejects() = runTest(timeout = 10.seconds) {
        val (c, s) = inMemoryChannelPair()
        val server = startServer(s) { _, _ -> false }
        val client = PairingSession.runClient(c, clientInfo, fpC, fpS, nonce(3)) { true }
        assertEquals(PairingResult.Failed("peer_rejected"), client)
        assertEquals(PairingResult.Failed("rejected"), server.await())
    }

    @Test
    fun clientRejects() = runTest(timeout = 10.seconds) {
        val (c, s) = inMemoryChannelPair()
        val server = startServer(s) { _, _ -> true }
        val client = PairingSession.runClient(c, clientInfo, fpC, fpS, nonce(3)) { false }
        assertEquals(PairingResult.Failed("rejected"), client)
        assertEquals(PairingResult.Failed("peer_rejected"), server.await())
    }

    @Test
    fun peerRejectionCancelsPendingLocalConfirm() = runTest(timeout = 10.seconds) {
        val (c, s) = inMemoryChannelPair()
        val serverConfirmCancelled = CompletableDeferred<Boolean>()
        val server = startServer(s) { _, _ ->
            try {
                awaitCancellation()
            } finally {
                serverConfirmCancelled.complete(true)
            }
        }
        val client = PairingSession.runClient(c, clientInfo, fpC, fpS, nonce(3)) { false }
        assertEquals(PairingResult.Failed("rejected"), client)
        assertEquals(PairingResult.Failed("peer_rejected"), withTimeout(1.seconds) { server.await() })
        assertTrue(serverConfirmCancelled.await())
    }

    @Test
    fun clientDisconnectsBeforeConfirm() = runTest(timeout = 10.seconds) {
        val (c, s) = inMemoryChannelPair()
        val server = startServer(s) { _, _ -> awaitCancellation() }
        c.send(jsonFrame(FrameType.HELLO, pairHello(Base64.Default.encode(nonce(3)))))
        c.readHello()
        c.close()
        assertEquals(PairingResult.Failed("disconnected"), withTimeout(1.seconds) { server.await() })
    }

    @Test
    fun serverDisconnectsAfterLocalAccept() = runTest(timeout = 10.seconds) {
        val (c, s) = inMemoryChannelPair()
        val clientAnswered = CompletableDeferred<Unit>()
        val client = async {
            PairingSession.runClient(c, clientInfo, fpC, fpS, nonce(3)) { clientAnswered.complete(Unit); true }
        }
        val hello = s.readHello()
        s.send(jsonFrame(FrameType.HELLO, Hello(1, "server-id", "Server", "desktop", Intent.pair, Base64.Default.encode(nonce(4)))))
        clientAnswered.await()
        s.close()
        assertEquals(PairingResult.Failed("disconnected"), withTimeout(1.seconds) { client.await() })
        assertEquals(Intent.pair, hello.intent)
    }

    @Test
    fun wrongVersionFails() = runTest(timeout = 10.seconds) {
        val (c, s) = inMemoryChannelPair()
        val result = PairingSession.runServer(
            s, pairHello(Base64.Default.encode(nonce(3)), version = 2), serverInfo, fpS, fpC, nonce(4),
        ) { _, _ -> error("must not ask the user") }
        assertEquals(PairingResult.Failed("version"), result)
        assertEquals("version", c.readError().code)
    }

    @Test
    fun clientSeesVersionError() = runTest(timeout = 10.seconds) {
        val (c, s) = inMemoryChannelPair()
        val client = async {
            PairingSession.runClient(c, clientInfo, fpC, fpS, nonce(3)) { error("must not ask the user") }
        }
        s.readHello()
        s.send(jsonFrame(FrameType.HELLO, Hello(2, "server-id", "Server", "desktop", Intent.pair, Base64.Default.encode(nonce(4)))))
        assertEquals(PairingResult.Failed("version"), client.await())
        assertEquals("version", s.readError().code)
    }

    @Test
    fun badNonceIsProtocolFailure() = runTest(timeout = 10.seconds) {
        val bad = listOf(
            pairHello(null),
            pairHello("%%% not base64 %%%"),
            pairHello(Base64.Default.encode(ByteArray(16))),
            pairHello(Base64.Default.encode(nonce(3)), intent = Intent.transfer),
        )
        for (hello in bad) {
            val (c, s) = inMemoryChannelPair()
            val result = PairingSession.runServer(s, hello, serverInfo, fpS, fpC, nonce(4)) { _, _ ->
                error("must not ask the user")
            }
            assertEquals(PairingResult.Failed("protocol"), result, "for $hello")
            assertEquals("protocol", c.readError().code)
        }
    }

    @Test
    fun peerErrorFrameIsProtocolFailure() = runTest(timeout = 10.seconds) {
        val (c, s) = inMemoryChannelPair()
        val client = async {
            PairingSession.runClient(c, clientInfo, fpC, fpS, nonce(3)) { error("must not ask the user") }
        }
        s.readHello()
        s.send(jsonFrame(FrameType.ERROR, ErrorMsg("busy", "go away")))
        assertEquals(PairingResult.Failed("protocol"), client.await())
    }

    @Test
    fun unexpectedFrameIsProtocolFailure() = runTest(timeout = 10.seconds) {
        val (c, s) = inMemoryChannelPair()
        val client = async {
            PairingSession.runClient(c, clientInfo, fpC, fpS, nonce(3)) { error("must not ask the user") }
        }
        s.readHello()
        s.send(Frame(FrameType.DONE, ByteArray(0)))
        assertEquals(PairingResult.Failed("protocol"), client.await())
        assertEquals("protocol", s.readError().code)
    }

    @Test
    fun sendFailureWithCancellationExceptionIsDisconnected() = runTest(timeout = 10.seconds) {
        // Mimics a channel cancelled by the peer's close(): send throws a CancellationException
        // although the calling coroutine itself is still active.
        val broken = object : FrameChannel {
            override suspend fun send(frame: Frame) = throw CancellationException("channel was cancelled")
            override suspend fun receive(): Frame? = null
            override fun close() {}
        }
        val result = PairingSession.runClient(broken, clientInfo, fpC, fpS, nonce(3)) { true }
        assertEquals(PairingResult.Failed("disconnected"), result)
    }

    @Test
    fun callerCancellationPropagates() = runTest(timeout = 10.seconds) {
        val (c, s) = inMemoryChannelPair()
        val inConfirm = CompletableDeferred<Unit>()
        val client = async {
            PairingSession.runClient(c, clientInfo, fpC, fpS, nonce(3)) {
                inConfirm.complete(Unit)
                awaitCancellation()
            }
        }
        s.readHello()
        s.send(jsonFrame(FrameType.HELLO, Hello(1, "server-id", "Server", "desktop", Intent.pair, Base64.Default.encode(nonce(4)))))
        inConfirm.await()
        client.cancelAndJoin()
        assertTrue(client.isCancelled)
        assertFailsWith<CancellationException> { client.await() }
    }

    @Test
    fun malformedFrameIsProtocolFailure() = runTest(timeout = 10.seconds) {
        // A transport whose decoder rejects the incoming bytes (unknown type, oversized, ...).
        val sent = mutableListOf<Frame>()
        val malformed = object : FrameChannel {
            override suspend fun send(frame: Frame) {
                sent += frame
            }
            override suspend fun receive(): Frame? = throw ProtocolException("Unknown frame type 0x55")
            override fun close() {}
        }
        val result = PairingSession.runClient(malformed, clientInfo, fpC, fpS, nonce(3)) { true }
        assertEquals(PairingResult.Failed("protocol"), result)
        assertEquals(listOf(FrameType.HELLO, FrameType.ERROR), sent.map { it.type })
        assertEquals("protocol", sent.last().decode<ErrorMsg>().code)
    }

    @Test
    fun confirmThrowingCancellationIsLocalReject() = runTest(timeout = 10.seconds) {
        val (c, s) = inMemoryChannelPair()
        val server = startServer(s) { _, _ -> true }
        val client = PairingSession.runClient(c, clientInfo, fpC, fpS, nonce(3)) {
            throw CancellationException("dialog dismissed")
        }
        assertEquals(PairingResult.Failed("rejected"), client)
        assertEquals(PairingResult.Failed("peer_rejected"), server.await())
    }

    @Test
    fun randomNonceIs32Bytes() {
        assertEquals(32, randomNonce().size)
    }
}
