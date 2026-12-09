package com.aslan.mersal.pairing

import com.aslan.mersal.protocol.ErrorMsg
import com.aslan.mersal.protocol.Fingerprint
import com.aslan.mersal.protocol.Frame
import com.aslan.mersal.protocol.FrameChannel
import com.aslan.mersal.protocol.FrameType
import com.aslan.mersal.protocol.Hello
import com.aslan.mersal.protocol.Intent
import com.aslan.mersal.protocol.MAX_DEVICE_NAME
import com.aslan.mersal.protocol.PairConfirm
import com.aslan.mersal.protocol.PairReveal
import com.aslan.mersal.protocol.ProtocolException
import com.aslan.mersal.protocol.decode
import com.aslan.mersal.protocol.inMemoryChannelPair
import com.aslan.mersal.protocol.jsonFrame
import com.aslan.mersal.protocol.sha256
import com.aslan.mersal.trust.TrustedPeer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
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

    private fun pairHello(commit: String?, version: Int = 1, intent: Intent = Intent.pair) =
        Hello(version, clientInfo.deviceId, clientInfo.deviceName, clientInfo.platform, intent, commit = commit)

    private fun commitOf(nonce: ByteArray) = Base64.Default.encode(sha256(nonce))

    private fun reveal(nonce: ByteArray) = jsonFrame(FrameType.PAIR_REVEAL, PairReveal(Base64.Default.encode(nonce)))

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
        c.send(jsonFrame(FrameType.HELLO, pairHello(commitOf(nonce(3)))))
        c.readHello()
        c.send(reveal(nonce(3)))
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
            s, pairHello(commitOf(nonce(3)), version = 2), serverInfo, fpS, fpC, nonce(4),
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
    fun badCommitIsProtocolFailure() = runTest(timeout = 10.seconds) {
        val bad = listOf(
            pairHello(null),
            pairHello("%%% not base64 %%%"),
            pairHello(Base64.Default.encode(ByteArray(16))),
            pairHello(commitOf(nonce(3)), intent = Intent.transfer),
            // The old protocol's plain nonce is not a commitment.
            Hello(1, clientInfo.deviceId, clientInfo.deviceName, clientInfo.platform, Intent.pair, Base64.Default.encode(nonce(3))),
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
    fun badServerNonceIsProtocolFailure() = runTest(timeout = 10.seconds) {
        for (serverNonce in listOf(null, "%%%", Base64.Default.encode(ByteArray(31)))) {
            val (c, s) = inMemoryChannelPair()
            val client = async {
                PairingSession.runClient(c, clientInfo, fpC, fpS, nonce(3)) { error("must not ask the user") }
            }
            s.readHello()
            s.send(jsonFrame(FrameType.HELLO, Hello(1, "server-id", "Server", "desktop", Intent.pair, serverNonce)))
            assertEquals(PairingResult.Failed("protocol"), client.await(), "for $serverNonce")
            assertEquals("protocol", s.readError().code, "the nonce is never revealed")
        }
    }

    @Test
    fun revealMismatchIsProtocolFailure() = runTest(timeout = 10.seconds) {
        val badReveals = listOf(
            reveal(nonce(5)), // Not the committed nonce.
            jsonFrame(FrameType.PAIR_REVEAL, PairReveal("%%%")),
            Frame(FrameType.PAIR_REVEAL, "not json".encodeToByteArray()),
            jsonFrame(FrameType.PAIR_CONFIRM, PairConfirm(true)), // Skipping the reveal.
        )
        for (bad in badReveals) {
            val (c, s) = inMemoryChannelPair()
            val server = startServer(s) { _, _ -> error("must not ask the user") }
            c.send(jsonFrame(FrameType.HELLO, pairHello(commitOf(nonce(3)))))
            c.readHello()
            c.send(bad)
            assertEquals(PairingResult.Failed("protocol"), server.await(), "for $bad")
            assertEquals("protocol", c.readError().code)
        }
    }

    @Test
    fun serverWaitsForRevealBeforeShowingCode() = runTest(timeout = 10.seconds) {
        val (c, s) = inMemoryChannelPair()
        val shownCode = CompletableDeferred<String>()
        val server = startServer(s) { _, code -> shownCode.complete(code); true }
        c.send(jsonFrame(FrameType.HELLO, pairHello(commitOf(nonce(3)))))
        assertEquals(Base64.Default.encode(nonce(4)), c.readHello().nonce)
        // Nothing more arrives and no code is shown while the reveal is outstanding.
        assertNull(withTimeoutOrNull(5.seconds) { c.receive() })
        assertFalse(shownCode.isCompleted)

        c.send(reveal(nonce(3)))
        assertEquals("1920", shownCode.await())
        c.send(jsonFrame(FrameType.PAIR_CONFIRM, PairConfirm(true)))
        assertEquals(PairingResult.Paired(TrustedPeer("client-id", "Client Phone", fpC.hex)), server.await())
    }

    @Test
    fun maliciousServerCannotChooseCodeAfterSeeingClientNonce() = runTest(timeout = 10.seconds) {
        // The test plays a malicious server and records every frame the client sends.
        val (c, s) = inMemoryChannelPair()
        val clientNonce = nonce(3)
        var clientCode: String? = null
        val client = async {
            PairingSession.runClient(c, clientInfo, fpC, fpS, clientNonce) { code -> clientCode = code; true }
        }

        // 1. Before seeing nonceS the client sends exactly one frame: a HELLO with a commitment only.
        val hello = s.readHello()
        assertNull(hello.nonce, "the client must not reveal its nonce in HELLO")
        val commit = Base64.Default.decode(hello.commit!!)
        assertEquals(32, commit.size)
        assertFalse(commit.contentEquals(clientNonce))
        assertNull(withTimeoutOrNull(5.seconds) { s.receive() }, "nothing else is sent before nonceS")
        assertNull(clientCode)

        // 2. The server must fix nonceS now, knowing only the commitment.
        val serverNonce = nonce(4)
        s.send(jsonFrame(FrameType.HELLO, Hello(1, "server-id", "Server", "desktop", Intent.pair, Base64.Default.encode(serverNonce))))

        // 3. Only then is nonceC revealed, and it is bound to the earlier commitment.
        val revealFrame = s.receive()!!
        assertEquals(FrameType.PAIR_REVEAL, revealFrame.type)
        val revealed = Base64.Default.decode(revealFrame.decode<PairReveal>().nonce)
        assertContentEquals(clientNonce, revealed)
        assertContentEquals(commit, sha256(revealed))

        s.send(jsonFrame(FrameType.PAIR_CONFIRM, PairConfirm(true)))
        assertEquals(FrameType.PAIR_CONFIRM, s.receive()!!.type)
        assertTrue(client.await() is PairingResult.Paired)
        assertEquals(PairingCode.derive(fpC, fpS, clientNonce, serverNonce), clientCode)
    }

    @Test
    fun receivedPeerNamesAreCapped() = runTest(timeout = 10.seconds) {
        val (c, s) = inMemoryChannelPair()
        val longName = "N".repeat(500)
        var serverSawName = ""
        val server = async {
            PairingSession.runServer(s, s.readHello(), serverInfo.copy(deviceName = longName), fpS, fpC, nonce(4)) { name, _ ->
                serverSawName = name
                true
            }
        }
        val client = PairingSession.runClient(c, clientInfo.copy(deviceName = longName), fpC, fpS, nonce(3)) { true }
        assertEquals(MAX_DEVICE_NAME, serverSawName.length)
        assertEquals(MAX_DEVICE_NAME, (client as PairingResult.Paired).peer.name.length)
        assertEquals(MAX_DEVICE_NAME, (server.await() as PairingResult.Paired).peer.name.length)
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
