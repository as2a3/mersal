package com.aslan.mersal.interop

import com.aslan.mersal.platform.ConnectionLimits
import com.aslan.mersal.discovery.Advert
import com.aslan.mersal.discovery.Discovery
import com.aslan.mersal.discovery.PeerEndpoint
import com.aslan.mersal.node.IosNodePlatform
import com.aslan.mersal.node.MersalNode
import com.aslan.mersal.node.NodeEvent
import com.aslan.mersal.platform.iosOutgoingFile
import com.aslan.mersal.platform.newTempDir
import com.aslan.mersal.platform.withKeychainStores
import com.aslan.mersal.transfer.OutgoingItem
import com.aslan.mersal.transfer.ReceivedItem
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readByteArray
import kotlinx.io.readString
import kotlinx.io.writeString
import platform.Foundation.NSFileManager
import platform.posix.getenv
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * The iOS half of the cross-process iOS ⇄ JVM interop check; see `JvmInteropPeerTest` (jvmTest) for
 * the sequence and `scripts/ios-jvm-interop.sh` for how both run together. Skipped (passes with a
 * "SKIPPED" line) unless [INTEROP_DIR_ENV] is set (`SIMCTL_CHILD_MERSAL_INTEROP_DIR` from the host).
 * The JVM node is reached over loopback, which the simulator shares with the Mac.
 */
@OptIn(ExperimentalForeignApi::class)
class IosInteropPeerTest {
    @Test
    fun interopWithJvmPeer() {
        val dir = getenv(INTEROP_DIR_ENV)?.toKString()?.takeIf { it.isNotBlank() }
            ?: return println("SKIPPED interopWithJvmPeer: $INTEROP_DIR_ENV not set")
        withKeychainStores("interopWithJvmPeer") { stores ->
            val root = newTempDir("mersal-interop-ios")
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            // Listen on 127.0.0.1, where the JVM dials us: a wildcard listener on P loses dials to
            // 127.0.0.1:P to any other local process holding that address. (Its advert is then
            // loopback-only; see JvmInteropPeerTest.)
            val platform = IosNodePlatform("$root/data", "$root/save", stores[0], ConnectionLimits(), listenHost = "127.0.0.1")
            val bonjour = platform.discovery()
            val node = MersalNode(platform, "ios", "iOS-Interop", NonFatal(bonjour), scope)
            val events = MutableStateFlow<List<NodeEvent>>(emptyList())
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                node.events.collect { e ->
                    log("event $e")
                    events.update { it + e }
                }
            }
            try {
                runBlocking {
                    withTimeout(TOTAL_TIMEOUT_MS) {
                        scope.launch { node.pairingPrompt.filterNotNull().collect { log("pairing code ${it.code}"); it.respond(true) } }
                        scope.launch { node.incomingPrompt.filterNotNull().collect { log("incoming offer"); it.respond(true) } }
                        node.start()
                        val (jvmPort, jvmId) = readPeer(dir, "jvm")
                        log("JVM peer: port $jvmPort id $jvmId")
                        node.addManualPeer(PeerEndpoint(Advert(jvmId, "JVM-Interop", "desktop", jvmPort), "127.0.0.1"))
                        writePeer(dir, "ios", node.port, node.deviceId)
                        log("listening on ${node.port} as ${node.deviceId}")

                        // 1. Pair (iOS client -> JVM server).
                        node.pair(jvmId)
                        assertEquals(NodeEvent.Paired("JVM-Interop"), events.awaitEvent<NodeEvent.Paired>(0))
                        log("RESULT pairing OK")

                        // 2. Two sends of (file, text): two connections and handshakes to the same server.
                        val file = "$root/from-ios.bin"
                        SystemFileSystem.sink(Path(file)).buffered().use { it.write(interopBytes(IOS_FILE_SIZE, IOS_SEED)) }
                        for (i in 1..2) {
                            node.send(jvmId, listOf(iosOutgoingFile(file), OutgoingItem.Text("hello from ios $i")))
                            assertEquals(NodeEvent.Sent("JVM-Interop", 2), events.awaitEvent<NodeEvent.Sent>(i - 1))
                            log("RESULT ios->jvm send $i OK")
                        }

                        // 3. Receive (JVM client -> iOS server).
                        val received = events.await { list ->
                            failOnError(list)
                            list.filterIsInstance<NodeEvent.Received>().takeIf { it.size == 2 }
                        }
                        val saved = assertIs<ReceivedItem.File>(received[0].item)
                        assertEquals("from-jvm.bin", saved.name)
                        assertContentEquals(
                            interopBytes(JVM_FILE_SIZE, JVM_SEED),
                            SystemFileSystem.source(Path(saved.path)).buffered().use { it.readByteArray() },
                        )
                        assertEquals(ReceivedItem.Text("hello from jvm"), received[1].item)
                        log("RESULT jvm->ios receive OK")

                        // Bonjour (informational): did NWBrowser see the JVM's dns-sd advert? Expected "no" here:
                        // NwDiscovery lists a peer only after a TCP connect to the advertised (LAN) address
                        // succeeds, and the JVM node listens on 127.0.0.1 only. With the JVM node on all
                        // interfaces it is seen (checked by hand, 2026-12-10), as the desktop app is.
                        val seen = withTimeoutOrNull(10_000) { bonjour.peers.first { p -> p.any { it.advert.deviceId == jvmId } } }
                        log(
                            "BONJOUR nwbrowser sees JVM advert: " +
                                (seen?.firstOrNull { it.advert.deviceId == jvmId }?.toString()
                                    ?: "no (expected: the JVM node listens on 127.0.0.1 only, and NwDiscovery connects to resolve)"),
                        )

                        SystemFileSystem.sink(Path("$dir/ios.done")).buffered().use { it.writeString("done\n") }
                        log("RESULT done")
                    }
                }
            } finally {
                runBlocking {
                    try {
                        node.stop()
                    } catch (e: Exception) {
                        // Best effort.
                    }
                }
                scope.cancel()
                NSFileManager.defaultManager.removeItemAtPath(root, null)
            }
        }
    }

    private fun failOnError(list: List<NodeEvent>) {
        if (list.any { it is NodeEvent.Error }) throw AssertionError("iOS error: $list")
    }

    /** The [index]-th event of type [E], failing at once on any error event. */
    private suspend inline fun <reified E : NodeEvent> MutableStateFlow<List<NodeEvent>>.awaitEvent(index: Int): E =
        await { list ->
            failOnError(list)
            list.filterIsInstance<E>().getOrNull(index)
        }

    private suspend fun <R : Any> MutableStateFlow<List<NodeEvent>>.await(pick: (List<NodeEvent>) -> R?): R {
        while (true) {
            pick(value)?.let { return it }
            delay(50)
        }
    }

    /** Reports a failed discovery start instead of failing the node: Bonjour is informational here. */
    private class NonFatal(private val delegate: Discovery) : Discovery by delegate {
        override suspend fun start(self: Advert) {
            try {
                delegate.start(self)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("BONJOUR start failed: $e")
            }
        }
    }

    private companion object {
        const val INTEROP_DIR_ENV = "MERSAL_INTEROP_DIR"
        const val TOTAL_TIMEOUT_MS = 600_000L

        // Shared with JvmInteropPeerTest.
        const val IOS_FILE_SIZE = 300 * 1024
        const val IOS_SEED = 1
        const val JVM_FILE_SIZE = 200 * 1024 + 17
        const val JVM_SEED = 2

        fun interopBytes(size: Int, seed: Int) = ByteArray(size) { ((it * 31 + seed * 101 + (it shr 8)) and 0xff).toByte() }

        fun log(message: String) = println("[interop-ios] $message")

        fun writePeer(dir: String, side: String, port: Int, deviceId: String) {
            val tmp = "$dir/$side.peer.tmp"
            SystemFileSystem.sink(Path(tmp)).buffered().use { it.writeString("$port\n$deviceId\n") }
            SystemFileSystem.atomicMove(Path(tmp), Path("$dir/$side.peer"))
        }

        suspend fun readPeer(dir: String, side: String): Pair<Int, String> {
            val path = Path("$dir/$side.peer")
            while (!SystemFileSystem.exists(path)) delay(100)
            val (port, id) = SystemFileSystem.source(path).buffered().use { it.readString() }.lines().filter { it.isNotBlank() }
            return port.trim().toInt() to id.trim()
        }
    }
}
