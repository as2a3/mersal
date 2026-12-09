package com.aslan.mersal.node

import com.aslan.mersal.discovery.Advert
import com.aslan.mersal.discovery.Discovery
import com.aslan.mersal.discovery.PeerEndpoint
import com.aslan.mersal.pairing.LocalInfo
import com.aslan.mersal.platform.Listener
import com.aslan.mersal.platform.SecureConnection
import com.aslan.mersal.platform.SecureTransport
import com.aslan.mersal.protocol.Fingerprint
import com.aslan.mersal.protocol.FrameChannel
import com.aslan.mersal.protocol.Hello
import com.aslan.mersal.protocol.ProtocolJson
import com.aslan.mersal.protocol.decode
import com.aslan.mersal.protocol.inMemoryChannelPair
import com.aslan.mersal.transfer.FileSink
import com.aslan.mersal.transfer.MemoryFileSink
import com.aslan.mersal.transfer.OfferDecision
import com.aslan.mersal.transfer.OutgoingItem
import com.aslan.mersal.transfer.ReceivePolicy
import com.aslan.mersal.transfer.ReceivedItem
import com.aslan.mersal.transfer.TransferResult
import com.aslan.mersal.transfer.TransferSession
import com.aslan.mersal.trust.MemoryTextStorage
import com.aslan.mersal.trust.TextStorage
import com.aslan.mersal.trust.TrustStore
import com.aslan.mersal.trust.TrustedPeer
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

/** The common node runs on any [NodePlatform]: identity, storage and the transport come from it. */
class MersalNodePlatformTest {
    /** The fingerprint every [FakeTransport] presents (the local node's). */
    private val localFp = Fingerprint(ByteArray(32) { 7 })
    private val peerFp = Fingerprint(ByteArray(32) { 9 })

    private inner class FakeTransport(
        private val onConnect: (suspend (host: String, port: Int) -> SecureConnection)?,
    ) : SecureTransport {
        override val localFingerprint = localFp
        var listens = 0
        var connects = 0

        override suspend fun listen(port: Int, onConnection: suspend (SecureConnection) -> Unit): Listener {
            listens++
            return object : Listener {
                override val port = 4242

                override fun close() = Unit
            }
        }

        override suspend fun connect(host: String, port: Int): SecureConnection {
            connects++
            return onConnect?.invoke(host, port) ?: error("offline")
        }
    }

    /** Records every write, so tests can assert that nothing was persisted; [failRead] makes reads throw. */
    private class RecordingStorage(initial: String? = null, private val failRead: Boolean = false) : TextStorage {
        private val inner = MemoryTextStorage().also { if (initial != null) it.write(initial) }
        val writes = mutableListOf<String>()

        override fun read(): String? = if (failRead) throw IllegalStateException("disk on fire") else inner.read()

        override fun write(text: String) {
            writes += text
            inner.write(text)
        }
    }

    private inner class FakePlatform(
        trustJson: String? = null,
        settingsJson: String? = null,
        failReads: Boolean = false,
        onConnect: (suspend (String, Int) -> SecureConnection)? = null,
    ) : NodePlatform {
        val settings = RecordingStorage(settingsJson, failReads)
        val trust = RecordingStorage(trustJson, failReads)
        val transport = FakeTransport(onConnect)

        override suspend fun loadIdentity() = NodeIdentity("dev-1", transport)

        override fun trustStorage(): TextStorage = trust

        override fun settingsStorage(): TextStorage = settings

        override fun fileSink(): FileSink = MemoryFileSink()
    }

    private class FakeDiscovery : Discovery {
        override val peers = MutableStateFlow<List<PeerEndpoint>>(emptyList())
        val adverts = mutableListOf<Advert>()
        val browseOnly = mutableListOf<String>()
        var stops = 0

        override suspend fun start(self: Advert) {
            adverts += self
        }

        override suspend fun startBrowsingOnly(selfId: String) {
            browseOnly += selfId
        }

        override suspend fun stop() {
            stops++
        }
    }

    private class SecureChannel(
        ch: FrameChannel,
        override val peerFingerprint: Fingerprint,
        override val peerDeviceId: String?,
    ) : SecureConnection, FrameChannel by ch

    /**
     * Every event [node] emits from now on. The collector subscribes before this returns and runs
     * unconfined, i.e. in the emitting thread before the emit returns, so an event is recorded as
     * soon as whatever emitted it (e.g. a persist job that stop() joins) is done.
     */
    private fun CoroutineScope.recordEvents(node: MersalNode): MutableStateFlow<List<NodeEvent>> {
        val events = MutableStateFlow<List<NodeEvent>>(emptyList())
        launch(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) {
            node.events.collect { e -> events.update { it + e } }
        }
        return events
    }

    private fun MutableStateFlow<List<NodeEvent>>.errors() = value.filterIsInstance<NodeEvent.Error>()

    private fun trustJson(vararg peers: TrustedPeer) = ProtocolJson.encodeToString(peers.toList())

    private val laptop = TrustedPeer("peer-1", "Laptop", peerFp.hex)
    private val laptopEndpoint = PeerEndpoint(Advert("peer-1", "Laptop", "desktop", 5000), "10.0.0.2")

    @Test
    fun startUsesThePlatformIdentityAndStopFlushesSettings() = runTest {
        val platform = FakePlatform()
        val discovery = FakeDiscovery()
        val scope = CoroutineScope(SupervisorJob())
        try {
            val node = MersalNode(platform, "ios", "Phone", discovery, scope)
            node.start()
            assertEquals("dev-1", node.deviceId)
            assertEquals(4242, node.port)
            assertEquals(listOf(Advert("dev-1", "Phone", "ios", 4242)), discovery.adverts)

            node.setName("Renamed")
            node.stop()
            assertTrue(platform.settings.read()!!.contains("Renamed"), "stop() waits for the settings write")
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun sendOnlyNeverListensOrAdvertises() = runTest {
        val platform = FakePlatform()
        val discovery = FakeDiscovery()
        val scope = CoroutineScope(SupervisorJob())
        try {
            val node = MersalNode(platform, "ios", "Phone", discovery, scope, mode = NodeMode.SendOnly)
            node.start()
            assertEquals("dev-1", node.deviceId)
            assertEquals(0, platform.transport.listens, "never listens")
            assertFailsWith<IllegalStateException> { node.port }
            assertEquals(listOf("dev-1"), discovery.browseOnly)

            // Pause and resume browse again, without advertising.
            node.setDiscoveryActive(false)
            assertEquals(1, discovery.stops)
            node.setDiscoveryActive(true)
            assertEquals(listOf("dev-1", "dev-1"), discovery.browseOnly)

            // Renaming never re-advertises.
            node.setName("Renamed")
            assertEquals("Phone", node.localName.value)
            node.stop()
            assertTrue(discovery.adverts.isEmpty(), "never advertises")
            assertEquals(listOf("dev-1", "dev-1"), discovery.browseOnly)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun sendOnlyRejectsPair() = runTest(timeout = 10.seconds) {
        val platform = FakePlatform()
        val discovery = FakeDiscovery().apply { peers.value = listOf(laptopEndpoint) }
        val scope = CoroutineScope(SupervisorJob())
        try {
            val node = MersalNode(platform, "ios", "Phone", discovery, scope, mode = NodeMode.SendOnly)
            node.start()
            val events = scope.recordEvents(node)
            node.pair("peer-1")
            assertEquals(1, events.value.size)
            assertTrue(events.value.single() is NodeEvent.Error)
            assertEquals(0, platform.transport.connects, "never connects to pair")
            assertEquals(null, node.pairingPrompt.value)
            node.stop()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun sendOnlyNeverWritesState() = runTest {
        val settingsJson = """{"name":"Saved","policy":"ONLY_MY_DEVICES"}"""
        val platform = FakePlatform(trustJson = trustJson(laptop), settingsJson = settingsJson)
        val discovery = FakeDiscovery()
        val scope = CoroutineScope(SupervisorJob())
        try {
            val node = MersalNode(platform, "ios", "Phone", discovery, scope, mode = NodeMode.SendOnly)
            val events = scope.recordEvents(node)
            node.start()
            // Reads state...
            assertEquals("Saved", node.localName.value)
            assertEquals(ReceivePolicy.ONLY_MY_DEVICES, node.policy.value)

            // ...but every write path is a no-op.
            node.setName("Renamed")
            node.setPolicy(ReceivePolicy.ASK)
            node.unpair("peer-1")
            node.stop() // Joins pending persist jobs: a write attempt would have reported an error by now.
            assertEquals(emptyList(), events.errors(), "no write was attempted")
            assertEquals("Saved", node.localName.value)
            assertEquals(ReceivePolicy.ONLY_MY_DEVICES, node.policy.value)
            assertEquals(emptyList(), platform.settings.writes)
            assertEquals(emptyList(), platform.trust.writes)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun sendOnlyToleratesMissingOrPartialState() = runTest {
        val platform = FakePlatform(trustJson = """[{"deviceId":"peer-1","na""", settingsJson = """{"name":""")
        val scope = CoroutineScope(SupervisorJob())
        try {
            val node = MersalNode(platform, "ios", "Phone", FakeDiscovery(), scope, mode = NodeMode.SendOnly)
            val events = scope.recordEvents(node)
            node.start()
            assertEquals("Phone", node.localName.value)
            assertEquals(ReceivePolicy.ASK, node.policy.value)
            node.stop()
            assertEquals(emptyList(), events.errors())
            assertEquals(emptyList(), platform.trust.writes)
            assertEquals(emptyList(), platform.settings.writes)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun sendOnlyReportsUnreadableStateAndStartsEmpty() = runTest {
        val platform = FakePlatform(failReads = true)
        val scope = CoroutineScope(SupervisorJob())
        try {
            val node = MersalNode(platform, "ios", "Phone", FakeDiscovery(), scope, mode = NodeMode.SendOnly)
            val events = scope.recordEvents(node)
            node.start()
            assertEquals("Phone", node.localName.value)
            assertEquals(ReceivePolicy.ASK, node.policy.value)
            assertEquals(
                listOf("could not read saved trust: disk on fire", "could not read saved settings: disk on fire"),
                events.errors().map { it.message },
            )
            node.stop()
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun readOnlyStorageWriteThrowsWithoutReachingTheDelegate() {
        val inner = RecordingStorage("x")
        val storage = ReadOnlyTextStorage(inner) { error("unexpected read error") }
        assertEquals("x", storage.read())
        assertFailsWith<IllegalStateException> { storage.write("y") }
        assertEquals(emptyList(), inner.writes)
        assertEquals("x", inner.read())
    }

    @Test
    fun sendOnlyCanSendToTrustedPeer() = runTest(timeout = 10.seconds) {
        val scope = CoroutineScope(SupervisorJob())
        val received = CompletableDeferred<TransferResult>()
        val platform = FakePlatform(trustJson = trustJson(laptop)) { _, _ ->
            val (local, remote) = inMemoryChannelPair()
            // The receiving laptop trusts this node's certificate.
            val laptopTrust = TrustStore(MemoryTextStorage()).apply { add(TrustedPeer("dev-1", "Phone", localFp.hex)) }
            scope.launch(Dispatchers.Default) {
                val result = remote.use {
                    val hello = remote.receive()!!.decode<Hello>()
                    TransferSession.receive(
                        remote, hello, LocalInfo("peer-1", "Laptop", "desktop"), localFp, laptopTrust,
                        ReceivePolicy.ASK, MemoryFileSink(),
                    ) { _, _ -> OfferDecision.DECLINE }
                }
                received.complete(result)
            }
            SecureChannel(local, peerFp, "peer-1")
        }
        val discovery = FakeDiscovery().apply { peers.value = listOf(laptopEndpoint) }
        try {
            val node = MersalNode(platform, "ios", "Phone", discovery, scope, mode = NodeMode.SendOnly)
            node.start()
            // Wait for the exact list: nearby may first show the peer before trust is applied (paired = false).
            val expected = listOf(NearbyDevice("peer-1", "Laptop", "desktop", paired = true))
            assertEquals(expected, node.nearby.first { it == expected })

            val events = scope.recordEvents(node)
            // Unpairing does nothing in send-only mode: the peer stays trusted and can be sent to.
            node.unpair("peer-1")
            node.setName("Renamed")
            node.setPolicy(ReceivePolicy.ONLY_MY_DEVICES)
            node.send("peer-1", listOf(OutgoingItem.Text("hello")))
            events.first { list -> list.any { it is NodeEvent.Sent || it is NodeEvent.Error } }
            val result = received.await()
            assertTrue(result is TransferResult.Received)
            assertEquals(listOf<ReceivedItem>(ReceivedItem.Text("hello")), result.items)
            node.stop()
            assertEquals(listOf<NodeEvent>(NodeEvent.Sent("Laptop", 1)), events.value)
            assertEquals(emptyList(), platform.trust.writes, "a send writes nothing")
            assertEquals(emptyList(), platform.settings.writes)
        } finally {
            scope.cancel()
        }
    }
}
