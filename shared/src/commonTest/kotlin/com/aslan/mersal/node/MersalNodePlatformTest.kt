package com.aslan.mersal.node

import com.aslan.mersal.discovery.Advert
import com.aslan.mersal.discovery.Discovery
import com.aslan.mersal.discovery.PeerEndpoint
import com.aslan.mersal.platform.Listener
import com.aslan.mersal.platform.SecureConnection
import com.aslan.mersal.platform.SecureTransport
import com.aslan.mersal.protocol.Fingerprint
import com.aslan.mersal.transfer.FileSink
import com.aslan.mersal.transfer.MemoryFileSink
import com.aslan.mersal.trust.MemoryTextStorage
import com.aslan.mersal.trust.TextStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The common node runs on any [NodePlatform]: identity, storage and the transport come from it. */
class MersalNodePlatformTest {
    private class FakeTransport : SecureTransport {
        override val localFingerprint = Fingerprint(ByteArray(32) { 7 })

        override suspend fun listen(port: Int, onConnection: suspend (SecureConnection) -> Unit): Listener =
            object : Listener {
                override val port = 4242

                override fun close() = Unit
            }

        override suspend fun connect(host: String, port: Int): SecureConnection = error("offline")
    }

    private class FakePlatform : NodePlatform {
        val settings = MemoryTextStorage()
        val trust = MemoryTextStorage()

        override suspend fun loadIdentity() = NodeIdentity("dev-1", FakeTransport())

        override fun trustStorage(): TextStorage = trust

        override fun settingsStorage(): TextStorage = settings

        override fun fileSink(): FileSink = MemoryFileSink()
    }

    private class FakeDiscovery : Discovery {
        override val peers: StateFlow<List<PeerEndpoint>> = MutableStateFlow(emptyList())
        val adverts = mutableListOf<Advert>()

        override suspend fun start(self: Advert) {
            adverts += self
        }

        override suspend fun stop() = Unit
    }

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
}
