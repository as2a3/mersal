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
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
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

    /** Records every write, so tests can assert that nothing was persisted. */
    private class RecordingStorage(initial: String? = null) : TextStorage {
        private val inner = MemoryTextStorage().also { if (initial != null) it.write(initial) }
        val writes = mutableListOf<String>()

        override fun read(): String? = inner.read()

        override fun write(text: String) {
            writes += text
            inner.write(text)
        }
    }

    private inner class FakePlatform(
        trustJson: String? = null,
        settingsJson: String? = null,
        onConnect: (suspend (String, Int) -> SecureConnection)? = null,
    ) : NodePlatform {
        val settings = RecordingStorage(settingsJson)
        val trust = RecordingStorage(trustJson)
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
            val event = async(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) { node.events.first() }
            node.pair("peer-1")
            assertTrue(event.await() is NodeEvent.Error)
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
            node.start()
            // Reads state...
            assertEquals("Saved", node.localName.value)
            assertEquals(ReceivePolicy.ONLY_MY_DEVICES, node.policy.value)

            // ...but every write path is a no-op.
            node.setName("Renamed")
            node.setPolicy(ReceivePolicy.ASK)
            node.unpair("peer-1")
            node.stop()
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
            node.start()
            assertEquals("Phone", node.localName.value)
            assertEquals(ReceivePolicy.ASK, node.policy.value)
            node.stop()
            assertEquals(emptyList(), platform.trust.writes)
            assertEquals(emptyList(), platform.settings.writes)
        } finally {
            scope.cancel()
        }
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
            assertEquals(listOf(NearbyDevice("peer-1", "Laptop", "desktop", paired = true)), node.nearby.first { it.isNotEmpty() })

            val event = async(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) { node.events.first() }
            node.send("peer-1", listOf(OutgoingItem.Text("hello")))
            assertEquals(NodeEvent.Sent("Laptop", 1), event.await())
            val result = received.await()
            assertTrue(result is TransferResult.Received)
            assertEquals(listOf<ReceivedItem>(ReceivedItem.Text("hello")), result.items)
            node.stop()
            assertEquals(emptyList(), platform.trust.writes, "a send writes nothing")
            assertEquals(emptyList(), platform.settings.writes)
        } finally {
            scope.cancel()
        }
    }
}
