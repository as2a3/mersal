package com.aslan.mersal.node

import com.aslan.mersal.discovery.Advert
import com.aslan.mersal.discovery.Discovery
import com.aslan.mersal.discovery.PeerEndpoint
import com.aslan.mersal.pairing.LocalInfo
import com.aslan.mersal.pairing.PairingResult
import com.aslan.mersal.pairing.PairingSession
import com.aslan.mersal.platform.ConnectionLimits
import com.aslan.mersal.platform.DeviceIdentity
import com.aslan.mersal.platform.TlsTransport
import com.aslan.mersal.platform.outgoingFile
import com.aslan.mersal.platform.secureRandomBytes
import com.aslan.mersal.protocol.ErrorMsg
import com.aslan.mersal.protocol.Frame
import com.aslan.mersal.protocol.FrameType
import com.aslan.mersal.protocol.Hello
import com.aslan.mersal.protocol.Intent
import com.aslan.mersal.protocol.PairReveal
import com.aslan.mersal.protocol.jsonFrame
import com.aslan.mersal.protocol.decode
import com.aslan.mersal.transfer.OutgoingItem
import com.aslan.mersal.transfer.ReceivePolicy
import com.aslan.mersal.transfer.ReceivedItem
import com.aslan.mersal.transfer.TransferResult
import com.aslan.mersal.transfer.TransferSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.File
import java.net.InetAddress
import java.io.IOException
import java.math.BigInteger
import java.nio.file.Files
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import java.util.Date
import java.util.concurrent.atomic.AtomicLong
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

private const val TIMEOUT_MS = 30_000L

private val LOOPBACK: InetAddress = InetAddress.getByName("127.0.0.1")

class MersalNodeTest {
    private val root: File = Files.createTempDirectory("mersal-node").toFile()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val started = mutableListOf<MersalNode>()
    private val nodes = mutableListOf<TestNode>()

    @AfterTest
    fun cleanup() {
        runBlocking {
            started.forEach {
                try {
                    it.stop()
                } catch (e: Exception) {
                    // Best effort; keep cleaning up.
                }
            }
        }
        scope.cancel()
        root.deleteRecursively()
    }

    private class StubDiscovery : Discovery {
        override val peers = MutableStateFlow<List<PeerEndpoint>>(emptyList())
        var advert: Advert? = null

        @Volatile
        var starts = 0

        override suspend fun start(self: Advert) {
            check(advert == null) { "Discovery already started" } // Like NsdDiscovery.
            starts++
            advert = self
        }

        @Volatile
        var stopDelayMs = 0L

        override suspend fun stop() {
            delay(stopDelayMs)
            advert = null
            peers.value = emptyList() // Like every real Discovery: stopping forgets what it found.
        }
    }

    private inner class TestNode(
        val name: String,
        dataDir: File = File(root, "$name-data"),
        limits: ConnectionLimits = ConnectionLimits(),
    ) {
        val saveDir = File(root, "$name-save")
        val discovery = StubDiscovery()
        // Listen on 127.0.0.1, which every test dials: a wildcard listener on port P loses
        // connections to 127.0.0.1:P to any other local process holding that address.
        val node = MersalNode(dataDir, saveDir, "test", name, discovery, scope, limits, listenHost = LOOPBACK)
        val events = MutableStateFlow<List<NodeEvent>>(emptyList())

        init {
            nodes += this
        }

        suspend fun start(): TestNode {
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                node.events.collect { e -> events.update { it + e } }
            }
            node.start()
            started += node
            return this
        }

        fun endpoint(port: Int = node.port) = PeerEndpoint(Advert(node.deviceId, name, "test", port), "127.0.0.1")

        fun autoAnswerPairing(answer: Boolean) = scope.launch {
            node.pairingPrompt.filterNotNull().collect { it.respond(answer) }
        }

        /** Waits for an [E] matching [pred]; fails at once (with all events) on an unexpected Error. */
        suspend inline fun <reified E : NodeEvent> awaitEvent(crossinline pred: (E) -> Boolean = { true }): E =
            events.awaitValue { list ->
                if (E::class != NodeEvent.Error::class && list.any { it is NodeEvent.Error }) {
                    throw AssertionError("Unexpected error on $name; ${eventDump()}")
                }
                list.filterIsInstance<E>().firstOrNull(pred)
            }

        fun meet(other: TestNode) {
            node.addManualPeer(other.endpoint())
            other.node.addManualPeer(endpoint())
        }
    }

    private fun eventDump(): String = "events: " + nodes.joinToString { "${it.name}=${it.events.value}" }

    private suspend fun <T, R : Any> Flow<T>.awaitValue(pick: (T) -> R?): R =
        withTimeoutOrNull(TIMEOUT_MS) { map(pick).filterNotNull().first() }
            ?: throw AssertionError("Timed out; ${eventDump()}")

    private suspend fun <T> StateFlow<T>.awaitTrue(pred: (T) -> Boolean): T =
        (withTimeoutOrNull(TIMEOUT_MS) { Result.success(first(pred)) }
            ?: throw AssertionError("Timed out; last value $value; ${eventDump()}")).getOrThrow()

    private suspend fun pair(a: TestNode, b: TestNode) {
        a.meet(b)
        val answers = listOf(a.autoAnswerPairing(true), b.autoAnswerPairing(true))
        a.node.pair(b.node.deviceId)
        a.awaitEvent<NodeEvent.Paired> { it.name == b.name }
        b.awaitEvent<NodeEvent.Paired> { it.name == a.name }
        answers.forEach { it.cancel() }
    }

    private fun blocking(block: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(4 * TIMEOUT_MS) { block() } }

    @Test
    fun pairThenSendFileAndText() = blocking {
        val a = TestNode("A").start()
        val b = TestNode("B").start()
        val codes = MutableStateFlow<List<String>>(emptyList())
        a.meet(b)
        listOf(a, b).forEach { n ->
            scope.launch {
                n.node.pairingPrompt.filterNotNull().collect { p ->
                    codes.update { it + p.code }
                    p.respond(true)
                }
            }
        }
        a.node.pair(b.node.deviceId)
        a.awaitEvent<NodeEvent.Paired> { it.name == "B" }
        b.awaitEvent<NodeEvent.Paired> { it.name == "A" }
        assertEquals(2, codes.value.size)
        assertEquals(codes.value[0], codes.value[1])
        a.node.nearby.awaitTrue { list -> list.any { it.deviceId == b.node.deviceId && it.paired } }
        b.node.nearby.awaitTrue { list -> list.any { it.deviceId == a.node.deviceId && it.paired } }

        val bytes = secureRandomBytes(100 * 1024)
        val file = File(root, "photo.bin").apply { writeBytes(bytes) }
        val progress = MutableStateFlow<List<SendProgress>>(emptyList())
        val watcher = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            a.node.activeSends.collect { list -> progress.update { it + list } }
        }
        a.node.send(b.node.deviceId, listOf(outgoingFile(file), OutgoingItem.Text("hello")))

        assertEquals(NodeEvent.Sent("B", 2), a.awaitEvent<NodeEvent.Sent>())
        a.node.activeSends.awaitTrue { it.isEmpty() }
        watcher.cancel()
        assertTrue(progress.value.isNotEmpty(), "the send was listed while running")
        assertTrue(progress.value.all { it.deviceId == b.node.deviceId && it.peerName == "B" && it.totalBytes == 100L * 1024 })
        val received = b.events.awaitValue { list -> list.filterIsInstance<NodeEvent.Received>().takeIf { it.size == 2 } }
        assertTrue(received.all { it.from == "A" })
        val saved = assertIs<ReceivedItem.File>(received[0].item)
        assertEquals("photo.bin", saved.name)
        assertEquals(File(b.saveDir, "photo.bin").absolutePath, saved.path)
        assertContentEquals(bytes, File(saved.path).readBytes())
        assertEquals(ReceivedItem.Text("hello"), received[1].item)
        assertEquals(listOf("photo.bin"), b.saveDir.list()!!.toList(), "no temp files left behind")
        assertNull(b.node.incomingPrompt.value)

        // Settings and trust survive a restart of B.
        b.node.setName("Bee")
        b.node.setPolicy(ReceivePolicy.ONLY_MY_DEVICES)
        b.node.stop()
        val b2 = TestNode("B", File(root, "B-data")).start()
        assertEquals(b.node.deviceId, b2.node.deviceId)
        assertEquals("Bee", b2.node.localName.value)
        assertEquals(ReceivePolicy.ONLY_MY_DEVICES, b2.node.policy.value)
        assertEquals("Bee", b2.discovery.advert?.name)
        b2.node.addManualPeer(a.endpoint())
        b2.node.nearby.awaitTrue { list -> list.any { it.deviceId == a.node.deviceId && it.paired } }
    }

    /**
     * Android pauses discovery while the app is in the background, which a system file picker
     * causes; the pick then sends at once, before discovery has found the peer again.
     */
    @Test
    fun sendRightAfterADiscoveryPauseReachesAPeerSeenBefore() = blocking {
        val a = TestNode("A").start()
        val b = TestNode("B").start()
        a.discovery.peers.value = listOf(b.endpoint()) // A found B by discovery (not a manual peer).
        b.node.addManualPeer(a.endpoint())
        val answers = listOf(a.autoAnswerPairing(true), b.autoAnswerPairing(true))
        a.node.pair(b.node.deviceId)
        a.awaitEvent<NodeEvent.Paired> { it.name == b.name }
        answers.forEach { it.cancel() }

        a.node.setDiscoveryActive(false) // The file picker covers the app...
        a.node.setDiscoveryActive(true) // ...and returns before B is rediscovered.
        a.node.send(b.node.deviceId, listOf(OutgoingItem.Text("after the picker")))
        a.awaitEvent<NodeEvent.Sent>()
    }

    @Test
    fun sendToUnpairedIsRefused() = blocking {
        val a = TestNode("A").start()
        val b = TestNode("B").start()
        a.meet(b)
        a.node.nearby.awaitTrue { list -> list.any { it.deviceId == b.node.deviceId && !it.paired } }
        a.node.send(b.node.deviceId, listOf(OutgoingItem.Text("hi")))
        assertEquals(NodeEvent.Error("not paired"), a.awaitEvent<NodeEvent.Error>())
        delay(300)
        assertEquals(emptyList(), b.events.value)
        assertNull(b.node.incomingPrompt.value)
    }

    @Test
    fun sendChecksPeerFingerprintBeforeSendingData() = blocking {
        val a = TestNode("A").start()
        val b = TestNode("B").start()
        val c = TestNode("C").start()
        pair(a, b)
        // An endpoint claiming to be B, served by C (e.g. spoofed discovery): manual entries win.
        a.node.addManualPeer(b.endpoint(port = c.node.port))
        a.node.send(b.node.deviceId, listOf(OutgoingItem.Text("secret")))
        assertEquals(NodeEvent.Error("fingerprint mismatch"), a.awaitEvent<NodeEvent.Error>())
        delay(300)
        assertEquals(emptyList(), c.events.value)
        assertNull(c.node.incomingPrompt.value)
    }

    @Test
    fun impersonatorWithSameIdIsNotTrusted() = blocking {
        val a = TestNode("A").start()
        val b = TestNode("B").start()
        pair(a, b)
        b.node.setPolicy(ReceivePolicy.ONLY_MY_DEVICES)
        val claimsA = LocalInfo(a.node.deviceId, "A", "test")

        // A different key whose certificate also says CN=<A's id>: passes the CN check, fails trust.
        val forged = identityWithCn(a.node.deviceId)
        TlsTransport(forged).connect("127.0.0.1", b.node.port).use { conn ->
            val result = TransferSession.send(conn, claimsA, listOf(OutgoingItem.Text("x")), "t1")
            assertEquals(TransferResult.Rejected("untrusted"), result)
        }

        // Its own certificate (CN = its own id) but a HELLO claiming A's id: refused outright.
        val other = DeviceIdentity.loadOrCreate(File(root, "other.p12"), "pw".toCharArray())
        TlsTransport(other).connect("127.0.0.1", b.node.port).use { conn ->
            val result = TransferSession.send(conn, claimsA, listOf(OutgoingItem.Text("x")), "t2")
            assertEquals(TransferResult.Failed("protocol"), result)
        }
        delay(300)
        assertTrue(b.events.value.none { it is NodeEvent.Received })
        assertNull(b.node.incomingPrompt.value)
    }

    @Test
    fun garbageFirstFrameGetsErrorAndClose() = blocking {
        val b = TestNode("B").start()
        val other = DeviceIdentity.loadOrCreate(File(root, "other.p12"), "pw".toCharArray())
        val garbage = listOf(
            Frame(FrameType.DONE, ByteArray(0)),
            Frame(FrameType.HELLO, "not json".encodeToByteArray()),
        )
        for (frame in garbage) {
            TlsTransport(other).connect("127.0.0.1", b.node.port).use { conn ->
                conn.send(frame)
                val reply = conn.receive()
                assertEquals(FrameType.ERROR, reply?.type, "reply to $frame")
                assertEquals("protocol", reply!!.decode<ErrorMsg>().code)
                assertNull(conn.receive(), "connection closed after $frame")
            }
        }
    }

    @Test
    fun secondConcurrentIncomingPairIsAnsweredFalseWithoutPrompting() = blocking {
        val a = TestNode("A").start()
        val b = TestNode("B")
        // A and C both connect from 127.0.0.1; let both attempts in to reach the prompt slot.
        b.node.pairThrottle = PairingThrottle(maxInFlightPerHost = 2)
        b.start()
        val c = TestNode("C").start()
        a.meet(b)
        c.meet(b)
        a.autoAnswerPairing(true)
        c.autoAnswerPairing(true)

        a.node.pair(b.node.deviceId)
        val first = b.node.pairingPrompt.awaitValue { it }
        assertEquals("A", first.peerName)

        c.node.pair(b.node.deviceId)
        val error = c.awaitEvent<NodeEvent.Error>()
        assertTrue("peer_rejected" in error.message, error.message)
        assertEquals(first, b.node.pairingPrompt.value)

        first.respond(false)
        first.respond(true) // Idempotent: the first answer wins.
        assertTrue("peer_rejected" in a.awaitEvent<NodeEvent.Error>().message)
        b.node.pairingPrompt.awaitTrue { it == null }
        assertTrue(b.events.value.none { it is NodeEvent.Paired })
        assertTrue(b.node.nearby.value.none { it.paired })
    }

    @Test
    fun untrustedSenderUnderAskShowsIncomingPrompt() = blocking {
        val b = TestNode("B").start()
        val other = DeviceIdentity.loadOrCreate(File(root, "other.p12"), "pw".toCharArray())
        val stranger = LocalInfo(other.deviceId, "Stranger", "test")
        val result = scope.async {
            TlsTransport(other).connect("127.0.0.1", b.node.port).use { conn ->
                TransferSession.send(conn, stranger, listOf(OutgoingItem.Text("hey")), "t1")
            }
        }
        val prompt = b.node.incomingPrompt.awaitValue { it }
        assertEquals("Stranger", prompt.peerName)
        assertFalse(prompt.trusted)
        assertEquals("hey", prompt.items.single().text)
        prompt.respond(true)
        val received = b.awaitEvent<NodeEvent.Received>()
        assertEquals(NodeEvent.Received("Stranger", ReceivedItem.Text("hey")), received)
        b.node.incomingPrompt.awaitTrue { it == null }
        assertEquals(TransferResult.Sent(1), result.await())
    }

    @Test
    fun repairUnderDifferentCertificateWarnsBeforeReplacing() = blocking {
        val a = TestNode("A").start()
        val b = TestNode("B").start()
        a.meet(b)
        val prompts = MutableStateFlow<List<PairingPrompt>>(emptyList())
        val answers = listOf(a, b).map { n ->
            scope.launch {
                n.node.pairingPrompt.filterNotNull().collect { p -> prompts.update { it + p }; p.respond(true) }
            }
        }
        a.node.pair(b.node.deviceId)
        a.awaitEvent<NodeEvent.Paired>()
        b.awaitEvent<NodeEvent.Paired>()
        answers.forEach { it.cancel() }
        assertTrue(prompts.value.none { it.replacesExisting }, "a first pairing replaces nothing")

        // A different key claiming B's deviceId asks A to pair.
        val forged = identityWithCn(b.node.deviceId)
        val result = scope.async {
            TlsTransport(forged).connect("127.0.0.1", a.node.port).use { conn ->
                PairingSession.runClient(conn, LocalInfo(b.node.deviceId, "B", "test"), forged.fingerprint, conn.peerFingerprint) { true }
            }
        }
        val prompt = a.node.pairingPrompt.awaitValue { it }
        assertTrue(prompt.replacesExisting)
        prompt.respond(false)
        assertEquals(PairingResult.Failed("peer_rejected"), result.await())
        // Re-pairing with the same certificate is not a replacement.
        assertTrue(a.node.nearby.value.single { it.deviceId == b.node.deviceId }.paired)
        val again = scope.async {
            val bIdentity = DeviceIdentity.loadOrCreate(File(root, "B-data/identity.p12"), "mersal-identity-v1".toCharArray())
            TlsTransport(bIdentity).connect("127.0.0.1", a.node.port).use { conn ->
                PairingSession.runClient(conn, LocalInfo(b.node.deviceId, "B", "test"), bIdentity.fingerprint, conn.peerFingerprint) { true }
            }
        }
        val samePrompt = a.node.pairingPrompt.awaitValue { it }
        assertFalse(samePrompt.replacesExisting)
        samePrompt.respond(false)
        again.await()
    }

    @Test
    fun peerNamesAreCappedAndTrustedSendersUseStoredName() = blocking {
        val a = TestNode("A").start()
        val b = TestNode("B").start()
        pair(a, b)
        b.node.setName("Renamed B")
        b.node.send(a.node.deviceId, listOf(OutgoingItem.Text("hi")))
        assertEquals("B", a.awaitEvent<NodeEvent.Received>().from)
        assertEquals("A", b.awaitEvent<NodeEvent.Sent>().to)

        val other = DeviceIdentity.loadOrCreate(File(root, "other.p12"), "pw".toCharArray())
        val stranger = LocalInfo(other.deviceId, "S".repeat(500), "test")
        val result = scope.async {
            TlsTransport(other).connect("127.0.0.1", a.node.port).use { conn ->
                TransferSession.send(conn, stranger, listOf(OutgoingItem.Text("hey")), "t1")
            }
        }
        val prompt = a.node.incomingPrompt.awaitValue { it }
        assertEquals("S".repeat(64), prompt.peerName)
        prompt.respond(false)
        assertEquals(TransferResult.Rejected("declined"), result.await())
    }

    @Test
    fun silentPeerAfterHelloIsDroppedAfterIdleTimeout() = blocking {
        val b = TestNode("B", limits = ConnectionLimits(idleTimeout = 1.seconds)).start()
        val other = DeviceIdentity.loadOrCreate(File(root, "other.p12"), "pw".toCharArray())
        TlsTransport(other).connect("127.0.0.1", b.node.port).use { conn ->
            conn.send(jsonFrame(FrameType.HELLO, Hello(1, other.deviceId, "Silent", "test", Intent.transfer)))
            assertEquals(FrameType.HELLO, conn.receive()?.type)
            val started = System.nanoTime()
            // Never send the OFFER: B must give up and close the connection.
            val ended = try {
                conn.receive()
            } catch (e: IOException) {
                null
            }
            assertNull(ended)
            val waitedMs = (System.nanoTime() - started) / 1_000_000
            assertTrue(waitedMs in 500..10_000, "dropped after $waitedMs ms")
        }
        assertTrue("disconnected" in b.awaitEvent<NodeEvent.Error>().message)
    }

    @Test
    fun userDecisionIsNotCutByIdleTimeout() = blocking {
        val short = ConnectionLimits(idleTimeout = 1.seconds)
        val b = TestNode("B", limits = short).start()
        val other = DeviceIdentity.loadOrCreate(File(root, "other.p12"), "pw".toCharArray())
        val result = scope.async {
            TlsTransport(other, limits = short).connect("127.0.0.1", b.node.port).use { conn ->
                TransferSession.send(conn, LocalInfo(other.deviceId, "Stranger", "test"), listOf(OutgoingItem.Text("hey")), "t1")
            }
        }
        val prompt = b.node.incomingPrompt.awaitValue { it }
        delay(2_500) // The user takes longer than the idle timeout on both ends.
        prompt.respond(true)
        assertEquals(TransferResult.Sent(1), result.await())
        assertEquals(ReceivedItem.Text("hey"), b.awaitEvent<NodeEvent.Received>().item)
    }

    @Test
    fun discoveryPausesAndResumesWhileListenerStaysUp() = blocking {
        val a = TestNode("A").start()
        val b = TestNode("B").start()
        pair(a, b)
        assertEquals("A", a.discovery.advert?.name)

        a.node.setDiscoveryActive(false)
        assertNull(a.discovery.advert)
        a.node.setDiscoveryActive(false) // Idempotent.
        a.node.setName("A2") // Paused: nothing is advertised.
        delay(200)
        assertNull(a.discovery.advert)

        // The listener is still up: a paired device can still send while discovery is paused.
        b.node.send(a.node.deviceId, listOf(OutgoingItem.Text("still here")))
        assertEquals(ReceivedItem.Text("still here"), a.awaitEvent<NodeEvent.Received>().item)

        a.node.setDiscoveryActive(true)
        assertEquals("A2", a.discovery.advert?.name)
        val starts = a.discovery.starts
        a.node.setDiscoveryActive(true) // Idempotent: no second start.
        assertEquals(starts, a.discovery.starts)

        a.node.stop()
        a.node.setDiscoveryActive(true) // After stop: nothing.
        assertNull(a.discovery.advert)
    }

    @Test
    fun discoveryPausedBeforeStartIsNotStarted() = blocking {
        val a = TestNode("A")
        a.node.setDiscoveryActive(false)
        a.start()
        assertNull(a.discovery.advert)
        a.node.setDiscoveryActive(true)
        assertEquals("A", a.discovery.advert?.name)
    }

    @Test
    fun secondConcurrentUntrustedOfferIsRejectedBusy() = blocking {
        val b = TestNode("B").start()
        val first = DeviceIdentity.loadOrCreate(File(root, "first.p12"), "pw".toCharArray())
        val second = DeviceIdentity.loadOrCreate(File(root, "second.p12"), "pw".toCharArray())
        fun sendFrom(id: DeviceIdentity, name: String) = scope.async {
            TlsTransport(id).connect("127.0.0.1", b.node.port).use { conn ->
                TransferSession.send(conn, LocalInfo(id.deviceId, name, "test"), listOf(OutgoingItem.Text("hey")), "t1")
            }
        }
        val firstResult = sendFrom(first, "First")
        val prompt = b.node.incomingPrompt.awaitValue { it }
        assertEquals("First", prompt.peerName)

        assertEquals(TransferResult.Rejected("busy"), sendFrom(second, "Second").await())
        assertEquals(prompt, b.node.incomingPrompt.value)

        prompt.respond(false)
        assertEquals(TransferResult.Rejected("declined"), firstResult.await())
    }

    @Test
    fun settingsWithoutNameKeepPolicyAndUseDefaultName() = blocking {
        val dataDir = File(root, "S-data").apply { mkdirs() }
        File(dataDir, "settings.json").writeText("""{"policy":"ONLY_MY_DEVICES"}""")
        val s = TestNode("S", dataDir).start()
        assertEquals("S", s.node.localName.value)
        assertEquals(ReceivePolicy.ONLY_MY_DEVICES, s.node.policy.value)
    }

    @Test
    fun readvertiseQueuedBehindStopDoesNotAdvertiseAndStartTwiceFails() = blocking {
        val a = TestNode("A").start()
        assertFailsWith<IllegalStateException> { a.node.start() }
        a.discovery.stopDelayMs = 300
        val stopping = scope.async { a.node.stop() }
        delay(100) // stop() now holds the discovery lock.
        a.discovery.stopDelayMs = 0
        a.node.setName("Later") // Its re-advertise queues behind stop().
        stopping.await()
        delay(300)
        assertNull(a.discovery.advert)
    }

    private fun pairHelloFrame(id: DeviceIdentity) =
        jsonFrame(FrameType.HELLO, Hello(1, id.deviceId, "Prober", "test", Intent.pair))

    /** Sends a pair HELLO to [b] as [id] and returns the reply; closing aborts the attempt. */
    private suspend fun probe(b: TestNode, id: DeviceIdentity): Frame? =
        TlsTransport(id).connect("127.0.0.1", b.node.port).use { conn ->
            conn.send(pairHelloFrame(id))
            conn.receive().also { reply ->
                if (reply?.type == FrameType.ERROR) assertNull(conn.receive(), "closed after the refusal")
            }
        }

    private fun assertBusy(reply: Frame?) {
        assertEquals(FrameType.ERROR, reply?.type)
        assertEquals("busy", reply!!.decode<ErrorMsg>().code)
    }

    private suspend fun TestNode.awaitErrors(n: Int) =
        events.awaitValue { list -> list.filterIsInstance<NodeEvent.Error>().takeIf { it.size == n } }

    private fun prober() = DeviceIdentity.loadOrCreate(File(root, "other.p12"), "pw".toCharArray())

    @Test
    fun repeatedAbortedPairAttemptsFromSameIpAreThrottled() = blocking {
        val now = AtomicLong(0)
        val b = TestNode("B")
        b.node.pairThrottle = PairingThrottle(clockMs = { now.get() })
        b.start()
        val other = prober()
        repeat(3) { i ->
            assertEquals(FrameType.HELLO, probe(b, other)?.type, "attempt ${i + 1} is served")
            b.awaitErrors(i + 1)
        }
        // The fourth attempt within the minute is refused before any commitment is sent.
        assertBusy(probe(b, other))
        now.set(59_999)
        assertBusy(probe(b, other))
        now.set(60_000)
        assertEquals(FrameType.HELLO, probe(b, other)?.type, "served again after the block")
    }

    @Test
    fun revealThenAbortAttemptsAreThrottled() = blocking {
        // A man in the middle that learns the code (nonceS revealed, prompt raised) and then drops.
        val b = TestNode("B").start()
        val other = prober()
        repeat(3) { i ->
            TlsTransport(other).connect("127.0.0.1", b.node.port).use { conn ->
                conn.send(pairHelloFrame(other))
                val hello = conn.receive()!!.decode<Hello>()
                assertEquals(32, Base64.getDecoder().decode(hello.commit).size)
                conn.send(jsonFrame(FrameType.PAIR_REVEAL, PairReveal(Base64.getEncoder().encodeToString(secureRandomBytes(32)))))
                assertEquals(FrameType.PAIR_REVEAL, conn.receive()?.type)
                b.node.pairingPrompt.awaitValue { it }
            }
            b.node.pairingPrompt.awaitTrue { it == null }
            b.awaitErrors(i + 1)
        }
        assertBusy(probe(b, other))
    }

    @Test
    fun localRejectDoesNotCountAsFailure() = blocking {
        val b = TestNode("B").start()
        val other = prober()
        b.autoAnswerPairing(false)
        repeat(4) {
            val result = TlsTransport(other).connect("127.0.0.1", b.node.port).use { conn ->
                PairingSession.runClient(conn, LocalInfo(other.deviceId, "Prober", "test"), other.fingerprint, conn.peerFingerprint) { true }
            }
            assertEquals(PairingResult.Failed("peer_rejected"), result)
        }
        assertEquals(FrameType.HELLO, probe(b, other)?.type)
    }

    @Test
    fun concurrentAttemptsFromSameIpAreRefused() = blocking {
        val b = TestNode("B").start()
        val other = prober()
        TlsTransport(other).connect("127.0.0.1", b.node.port).use { first ->
            first.send(pairHelloFrame(other))
            assertEquals(FrameType.HELLO, first.receive()?.type) // In flight, awaiting our reveal.
            assertBusy(probe(b, other))
        }
        b.awaitErrors(1) // The first attempt, abandoned, counts as one failure.
        assertEquals(FrameType.HELLO, probe(b, other)?.type, "served again once the first ended")
    }

    @Test
    fun busyReachesClientAsBusy() = blocking {
        val a = TestNode("A").start()
        val b = TestNode("B")
        val throttle = PairingThrottle(maxFailures = 1)
        b.node.pairThrottle = throttle
        b.start()
        assertTrue(throttle.tryAcquire("127.0.0.1"))
        throttle.release("127.0.0.1", failed = true) // 127.0.0.1 is now blocked.
        a.meet(b)
        a.node.pair(b.node.deviceId)
        assertEquals(
            NodeEvent.Error("Pairing refused \u2014 too many attempts, try again in a minute"),
            a.awaitEvent<NodeEvent.Error>(),
        )
        assertNull(b.node.pairingPrompt.value)
    }

    /** A fresh EC identity whose self-signed certificate has CN=[cn]. */
    private fun identityWithCn(cn: String): DeviceIdentity {
        val keyPair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }
            .generateKeyPair()
        val name = X500Name("CN=$cn")
        val now = System.currentTimeMillis()
        val holder = JcaX509v3CertificateBuilder(
            name, BigInteger.ONE, Date(now - 86_400_000), Date(now + 86_400_000), name, keyPair.public,
        ).build(JcaContentSignerBuilder("SHA256withECDSA").build(keyPair.private))
        val cert = JcaX509CertificateConverter().getCertificate(holder)
        val password = "pw".toCharArray()
        val ks = KeyStore.getInstance("PKCS12").apply {
            load(null, null)
            setKeyEntry(DeviceIdentity.ALIAS, keyPair.private, password, arrayOf(cert))
        }
        return DeviceIdentity(cn, ks, cert, password)
    }
}
