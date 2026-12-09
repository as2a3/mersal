package com.aslan.mersal.node

import com.aslan.mersal.platform.ConnectionLimits
import com.aslan.mersal.discovery.Advert
import com.aslan.mersal.discovery.Discovery
import com.aslan.mersal.discovery.PeerEndpoint
import com.aslan.mersal.platform.iosOutgoingFile
import com.aslan.mersal.platform.newTempDir
import com.aslan.mersal.platform.withKeychainStores
import com.aslan.mersal.transfer.OutgoingItem
import com.aslan.mersal.transfer.ReceivedItem
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readByteArray
import platform.Foundation.NSFileManager
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Nodes listen on, and are dialed at, 127.0.0.1: a wildcard listener on P loses dials to
 * 127.0.0.1:P to any other local process holding that address. */
private const val LOOPBACK = "127.0.0.1"

@OptIn(ExperimentalForeignApi::class)
class IosNodeTest {
    private class StubDiscovery : Discovery {
        override val peers = MutableStateFlow<List<PeerEndpoint>>(emptyList())

        override suspend fun start(self: Advert) = Unit

        override suspend fun stop() = Unit
    }

    private class TestNode(val name: String, root: String, platform: IosNodePlatform, scope: CoroutineScope) {
        val saveDir = "$root/$name-save"
        val node = MersalNode(platform, "ios", name, StubDiscovery(), scope)
        val events = MutableStateFlow<List<NodeEvent>>(emptyList())

        init {
            scope.launch(start = CoroutineStart.UNDISPATCHED) { node.events.collect { e -> events.update { it + e } } }
        }

        fun endpoint() = PeerEndpoint(Advert(node.deviceId, name, "ios", node.port), LOOPBACK)
    }

    @Test
    fun pairThenSendFileAndText() = withKeychainStores("pairThenSendFileAndText", count = 2) { stores ->
        val root = newTempDir("mersal-node")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val nodes = listOf("A", "B").mapIndexed { i, name ->
            TestNode(name, root, IosNodePlatform("$root/$name-data", "$root/$name-save", stores[i], ConnectionLimits(), listenHost = LOOPBACK), scope)
        }
        val (a, b) = nodes
        try {
            runBlocking {
                withTimeout(60_000) {
                    nodes.forEach { it.node.start() }
                    a.node.addManualPeer(b.endpoint())
                    b.node.addManualPeer(a.endpoint())
                    val codes = MutableStateFlow<List<String>>(emptyList())
                    nodes.forEach { n ->
                        scope.launch {
                            n.node.pairingPrompt.filterNotNull().collect { p ->
                                codes.update { it + p.code }
                                p.respond(true)
                            }
                        }
                    }
                    a.node.pair(b.node.deviceId)
                    a.events.await { list -> list.firstOrNull { it is NodeEvent.Paired || it is NodeEvent.Error } }
                        .let { assertEquals(NodeEvent.Paired("B"), it, "A: ${a.events.value}") }
                    b.events.await { list -> list.firstOrNull { it is NodeEvent.Paired || it is NodeEvent.Error } }
                        .let { assertEquals(NodeEvent.Paired("A"), it, "B: ${b.events.value}") }
                    assertEquals(2, codes.value.size)
                    assertEquals(codes.value[0], codes.value[1])

                    val bytes = Random.nextBytes(200 * 1024)
                    val file = "$root/photo.bin"
                    SystemFileSystem.sink(Path(file)).buffered().use { it.write(bytes) }
                    a.node.send(b.node.deviceId, listOf(iosOutgoingFile(file), OutgoingItem.Text("hello")))

                    a.events.await { list -> list.firstOrNull { it is NodeEvent.Sent || it is NodeEvent.Error } }
                        .let { assertEquals(NodeEvent.Sent("B", 2), it, "A: ${a.events.value}; B: ${b.events.value}") }
                    val received = b.events.await { list ->
                        list.filterIsInstance<NodeEvent.Received>().takeIf { it.size == 2 }
                    }
                    assertTrue(received.all { it.from == "A" })
                    val saved = assertIs<ReceivedItem.File>(received[0].item)
                    assertEquals("photo.bin", saved.name)
                    assertEquals("${b.saveDir}/photo.bin", saved.path)
                    assertContentEquals(bytes, SystemFileSystem.source(Path(saved.path)).buffered().use { it.readByteArray() })
                    assertEquals(ReceivedItem.Text("hello"), received[1].item)
                    assertEquals(listOf("photo.bin"), SystemFileSystem.list(Path(b.saveDir)).map { it.name })
                    assertTrue(SystemFileSystem.exists(Path("$root/B-data/trust.json")), "trust persisted")
                }
            }
        } finally {
            runBlocking {
                nodes.forEach {
                    try {
                        it.node.stop()
                    } catch (e: Exception) {
                        // Best effort; keep cleaning up.
                    }
                }
            }
            scope.cancel()
            NSFileManager.defaultManager.removeItemAtPath(root, null)
        }
    }

    private suspend fun <T, R : Any> StateFlow<T>.await(pick: (T) -> R?): R = map(pick).filterNotNull().first()
}
