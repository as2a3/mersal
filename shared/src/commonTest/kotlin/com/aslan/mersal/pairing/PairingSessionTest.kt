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
import kotlinx.coroutines.delay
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

    private fun pairHello(version: Int = 1, intent: Intent = Intent.pair, nonce: String? = null, commit: String? = null) =
        Hello(version, clientInfo.deviceId, clientInfo.deviceName, clientInfo.platform, intent, nonce, commit)

    private fun serverHello(commit: String?, version: Int = 1, nonce: String? = null) =
        jsonFrame(FrameType.HELLO, Hello(version, "server-id", "Server", "desktop", Intent.pair, nonce, commit))

    private fun commitOf(nonce: ByteArray) = Base64.Default.encode(sha256(nonce))

    private fun reveal(nonce: ByteArray) = jsonFrame(FrameType.PAIR_REVEAL, PairReveal(Base64.Default.encode(nonce)))

    private suspend fun FrameChannel.readReveal(): ByteArray {
        val f = receive()!!
        assertEquals(FrameType.PAIR_REVEAL, f.type)
        return Base64.Default.decode(f.decode<PairReveal>().nonce)
    }

    /** True if [frame]'s payload carries [nonce] in any encoding a peer could read it from. */
    private fun leaks(frame: Frame, nonce: ByteArray): Boolean {
        val text = frame.payload.decodeToString()
        return Base64.Default.encode(nonce) in text || frame.payload.toList().windowed(nonce.size).any { it == nonce.toList() }
    }

    /** Every frame [ch] receives until it goes quiet or closes. */
    private suspend fun FrameChannel.drain(): List<Frame> = buildList {
        while (true) add(withTimeoutOrNull(1.seconds) { receive() } ?: break)
    }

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
        c.send(jsonFrame(FrameType.HELLO, pairHello()))
        c.readHello()
        c.send(reveal(nonce(3)))
        c.readReveal()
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
        s.send(serverHello(commitOf(nonce(4))))
        s.readReveal()
        s.send(reveal(nonce(4)))
        clientAnswered.await()
        s.close()
        assertEquals(PairingResult.Failed("disconnected"), withTimeout(1.seconds) { client.await() })
        assertEquals(Intent.pair, hello.intent)
    }

    @Test
    fun wrongVersionFails() = runTest(timeout = 10.seconds) {
        val (c, s) = inMemoryChannelPair()
        val result = PairingSession.runServer(
            s, pairHello(version = 2), serverInfo, fpS, fpC, nonce(4),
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
        s.send(serverHello(commitOf(nonce(4)), version = 2))
        assertEquals(PairingResult.Failed("version"), client.await())
        assertEquals("version", s.readError().code)
    }

    @Test
    fun clientHelloWithCommitOrNonceIsProtocolError() = runTest(timeout = 10.seconds) {
        val bad = listOf(
            pairHello(commit = commitOf(nonce(3))), // The old client-commits order.
            pairHello(nonce = Base64.Default.encode(nonce(3))),
            pairHello(nonce = Base64.Default.encode(nonce(3)), commit = commitOf(nonce(3))),
            pairHello(commit = ""),
            pairHello(intent = Intent.transfer),
        )
        for (hello in bad) {
            val (c, s) = inMemoryChannelPair()
            val result = PairingSession.runServer(s, hello, serverInfo, fpS, fpC, nonce(4)) { _, _ ->
                error("must not ask the user")
            }
            assertEquals(PairingResult.Failed("protocol"), result, "for $hello")
            assertEquals("protocol", c.readError().code, "nothing but the error is sent for $hello")
        }
    }

    @Test
    fun badServerCommitIsProtocolFailure() = runTest(timeout = 10.seconds) {
        val bad = listOf(
            serverHello(null),
            serverHello("%%% not base64 %%%"),
            serverHello(Base64.Default.encode(ByteArray(31))),
            // The old server HELLO: a plain nonce instead of a commitment.
            serverHello(null, nonce = Base64.Default.encode(nonce(4))),
            serverHello(commitOf(nonce(4)), nonce = Base64.Default.encode(nonce(4))),
        )
        for (hello in bad) {
            val (c, s) = inMemoryChannelPair()
            val client = async {
                PairingSession.runClient(c, clientInfo, fpC, fpS, nonce(3)) { error("must not ask the user") }
            }
            s.readHello()
            s.send(hello)
            assertEquals(PairingResult.Failed("protocol"), client.await(), "for $hello")
            assertEquals("protocol", s.readError().code, "the client nonce is never revealed")
        }
    }

    @Test
    fun badClientRevealIsProtocolFailure() = runTest(timeout = 10.seconds) {
        val badReveals = listOf(
            jsonFrame(FrameType.PAIR_REVEAL, PairReveal("%%%")),
            jsonFrame(FrameType.PAIR_REVEAL, PairReveal(Base64.Default.encode(ByteArray(16)))),
            Frame(FrameType.PAIR_REVEAL, "not json".encodeToByteArray()),
            jsonFrame(FrameType.PAIR_CONFIRM, PairConfirm(true)), // Skipping the reveal.
            jsonFrame(FrameType.HELLO, pairHello()),
        )
        for (bad in badReveals) {
            val (c, s) = inMemoryChannelPair()
            val server = startServer(s) { _, _ -> error("must not ask the user") }
            c.send(jsonFrame(FrameType.HELLO, pairHello()))
            c.readHello()
            c.send(bad)
            assertEquals(PairingResult.Failed("protocol"), server.await(), "for $bad")
            assertEquals("protocol", c.readError().code, "the server nonce is never revealed")
        }
    }

    @Test
    fun revealMismatchIsProtocolFailure() = runTest(timeout = 10.seconds) {
        val badReveals = listOf(
            reveal(nonce(5)), // Not the committed nonce.
            jsonFrame(FrameType.PAIR_REVEAL, PairReveal("%%%")),
            jsonFrame(FrameType.PAIR_REVEAL, PairReveal(Base64.Default.encode(ByteArray(16)))),
            Frame(FrameType.PAIR_REVEAL, "not json".encodeToByteArray()),
            jsonFrame(FrameType.PAIR_CONFIRM, PairConfirm(true)), // Skipping the reveal.
        )
        for (bad in badReveals) {
            val (c, s) = inMemoryChannelPair()
            val client = async {
                PairingSession.runClient(c, clientInfo, fpC, fpS, nonce(3)) { error("must not ask the user") }
            }
            s.readHello()
            s.send(serverHello(commitOf(nonce(4))))
            s.readReveal()
            s.send(bad)
            assertEquals(PairingResult.Failed("protocol"), client.await(), "for $bad")
            assertEquals("protocol", s.readError().code)
        }
    }

    @Test
    fun serverSendsOnlyCommitBeforeClientNonce() = runTest(timeout = 10.seconds) {
        // The test plays the client and records every frame the server sends.
        val (c, s) = inMemoryChannelPair()
        val serverNonce = nonce(4)
        val shownCode = CompletableDeferred<String>()
        val server = startServer(s) { _, code -> shownCode.complete(code); true }
        c.send(jsonFrame(FrameType.HELLO, pairHello()))

        // Before the client's nonce arrives the server sends exactly one frame: a HELLO with a commitment only.
        val before = c.drain()
        assertEquals(listOf(FrameType.HELLO), before.map { it.type })
        assertTrue(before.none { leaks(it, serverNonce) }, "nonceS is not sent before nonceC")
        val hello = before.single().decode<Hello>()
        assertNull(hello.nonce)
        assertContentEquals(sha256(serverNonce), Base64.Default.decode(hello.commit!!))
        assertFalse(shownCode.isCompleted)

        // The reveal follows only the client's nonce, and matches the commitment.
        c.send(reveal(nonce(3)))
        assertContentEquals(serverNonce, c.readReveal())
        assertEquals("1920", shownCode.await())
        c.send(jsonFrame(FrameType.PAIR_CONFIRM, PairConfirm(true)))
        assertEquals(FrameType.PAIR_CONFIRM, c.receive()!!.type)
        assertEquals(PairingResult.Paired(TrustedPeer("client-id", "Client Phone", fpC.hex)), server.await())
    }

    @Test
    fun clientCannotLearnCodeBeforeCommittingItsNonce() = runTest(timeout = 10.seconds) {
        // A client (or a man in the middle posing as one) that tries to get nonceS without
        // handing over a valid nonceC first never sees it, and the server never shows a code.
        val serverNonce = nonce(4)
        val attempts: List<suspend (FrameChannel) -> Unit> = listOf(
            { it.close() },
            { it.send(jsonFrame(FrameType.PAIR_CONFIRM, PairConfirm(true))) },
            { it.send(jsonFrame(FrameType.PAIR_CONFIRM, PairConfirm(false))) },
            { it.send(jsonFrame(FrameType.HELLO, pairHello())) },
            { it.send(jsonFrame(FrameType.PAIR_REVEAL, PairReveal(Base64.Default.encode(ByteArray(31))))) },
            { it.send(jsonFrame(FrameType.ERROR, ErrorMsg("protocol", "bye"))) },
        )
        for ((i, attempt) in attempts.withIndex()) {
            val (c, s) = inMemoryChannelPair()
            val server = startServer(s) { _, _ -> error("must not ask the user") }
            c.send(jsonFrame(FrameType.HELLO, pairHello()))
            val received = mutableListOf(c.receive()!!)
            attempt(c)
            val result = server.await()
            assertTrue(result is PairingResult.Failed, "attempt $i: $result")
            if (i != 0) received += c.drain()
            assertTrue(received.none { it.type == FrameType.PAIR_REVEAL }, "attempt $i")
            assertTrue(received.none { leaks(it, serverNonce) }, "attempt $i leaked nonceS")
        }
    }

    @Test
    fun clientRevealsNonceOnlyAfterServerCommit() = runTest(timeout = 10.seconds) {
        // The test plays a malicious server and records every frame the client sends.
        val (c, s) = inMemoryChannelPair()
        val clientNonce = nonce(3)
        var clientCode: String? = null
        val client = async {
            PairingSession.runClient(c, clientInfo, fpC, fpS, clientNonce) { code -> clientCode = code; true }
        }

        // 1. The client's HELLO carries neither a nonce nor a commitment, and nothing else follows.
        val hello = s.readHello()
        assertNull(hello.nonce)
        assertNull(hello.commit)
        assertNull(withTimeoutOrNull(5.seconds) { s.receive() }, "nothing else is sent before the commitment")

        // 2. The server must fix nonceS now, without knowing nonceC.
        val serverNonce = nonce(4)
        s.send(serverHello(commitOf(serverNonce)))

        // 3. Only then is nonceC revealed; the client still shows no code before nonceS is revealed.
        assertContentEquals(clientNonce, s.readReveal())
        assertNull(withTimeoutOrNull(5.seconds) { s.receive() })
        assertNull(clientCode)
        s.send(reveal(serverNonce))

        s.send(jsonFrame(FrameType.PAIR_CONFIRM, PairConfirm(true)))
        assertEquals(FrameType.PAIR_CONFIRM, s.receive()!!.type)
        assertTrue(client.await() is PairingResult.Paired)
        assertEquals(PairingCode.derive(fpC, fpS, clientNonce, serverNonce), clientCode)
    }

    @Test
    fun confirmNotInvokedBeforeRevealVerified() = runTest(timeout = 10.seconds) {
        // Client side: the commitment and its own reveal are not enough to ask the user.
        run {
            val (c, s) = inMemoryChannelPair()
            val shown = CompletableDeferred<String>()
            val client = async { PairingSession.runClient(c, clientInfo, fpC, fpS, nonce(3)) { shown.complete(it); true } }
            s.readHello()
            s.send(serverHello(commitOf(nonce(4))))
            s.readReveal()
            delay(5.seconds)
            assertFalse(shown.isCompleted, "client asked before nonceS was revealed")
            s.send(reveal(nonce(4)))
            assertEquals("1920", shown.await())
            s.send(jsonFrame(FrameType.PAIR_CONFIRM, PairConfirm(true)))
            assertTrue(client.await() is PairingResult.Paired)
        }
        // Server side: nothing is shown until a valid nonceC has arrived.
        run {
            val (c, s) = inMemoryChannelPair()
            val shown = CompletableDeferred<String>()
            val server = startServer(s) { _, code -> shown.complete(code); true }
            c.send(jsonFrame(FrameType.HELLO, pairHello()))
            c.readHello()
            delay(5.seconds)
            assertFalse(shown.isCompleted, "server asked before nonceC arrived")
            c.send(reveal(nonce(3)))
            c.readReveal()
            assertEquals("1920", shown.await())
            c.send(jsonFrame(FrameType.PAIR_CONFIRM, PairConfirm(true)))
            assertTrue(server.await() is PairingResult.Paired)
        }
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
        s.send(jsonFrame(FrameType.ERROR, ErrorMsg("nope", "go away")))
        assertEquals(PairingResult.Failed("protocol"), client.await())
    }

    @Test
    fun busyReachesClientAsBusy() = runTest(timeout = 10.seconds) {
        val (c, s) = inMemoryChannelPair()
        val client = async {
            PairingSession.runClient(c, clientInfo, fpC, fpS, nonce(3)) { error("must not ask the user") }
        }
        s.readHello()
        s.send(jsonFrame(FrameType.ERROR, ErrorMsg("busy", "Too many failed pairing attempts")))
        assertEquals(PairingResult.Failed("busy"), client.await())
        assertNull(withTimeoutOrNull(1.seconds) { s.receive() }, "nothing is sent back, the nonce least of all")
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
        s.send(serverHello(commitOf(nonce(4))))
        s.readReveal()
        s.send(reveal(nonce(4)))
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
