package com.aslan.mersal.interop

import com.aslan.mersal.discovery.Advert
import com.aslan.mersal.discovery.Discovery
import com.aslan.mersal.discovery.JmDnsDiscovery
import com.aslan.mersal.discovery.PeerEndpoint
import com.aslan.mersal.node.MersalNode
import com.aslan.mersal.node.NodeEvent
import com.aslan.mersal.platform.outgoingFile
import com.aslan.mersal.transfer.OutgoingItem
import com.aslan.mersal.transfer.ReceivedItem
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
import org.junit.Assume.assumeTrue
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * The JVM half of the cross-process iOS ⇄ JVM interop check (see `scripts/ios-jvm-interop.sh`).
 * Skipped unless [INTEROP_DIR_ENV] names a directory shared with the iOS half
 * (`IosInteropPeerTest`, run in the simulator, which shares the Mac's network and file system).
 *
 * Sequence (each side writes `<side>.peer` = "port\ndeviceId" into the directory):
 * 1. iOS (client) pairs with this node (server); both prompts are confirmed automatically.
 * 2. iOS sends a file and a text, twice, on two connections (a second handshake to the same server).
 * 3. This node (client) sends a file and a text to the iOS node (server).
 * 4. iOS writes `ios.done`; this node then stays up [HOLD_ENV] seconds (default 0) and stops.
 * Bonjour (JmDNS seeing the iOS advert) is reported but does not fail the run. Both nodes listen on
 * 127.0.0.1 only, so the iOS advert is not visible on the network and that line reports "no"; the
 * macOS desktop app discovers through dns-sd, not JmDNS, anyway.
 */
class JvmInteropPeerTest {
    @Test
    fun interopWithIosPeer() {
        val dirPath = System.getenv(INTEROP_DIR_ENV)
        assumeTrue("$INTEROP_DIR_ENV not set: interop check skipped", !dirPath.isNullOrBlank())
        val dir = File(dirPath!!)
        val root = Files.createTempDirectory("mersal-interop-jvm").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val bonjour = JmDnsDiscovery(multicastAddress())
        // Listen on 127.0.0.1, where iOS dials us: a wildcard listener on P loses dials to 127.0.0.1:P to
        // any other local process holding that address.
        val node = MersalNode(
            File(root, "data"), File(root, "save"), "desktop", "JVM-Interop", NonFatal(bonjour), scope,
            listenHost = InetAddress.getByName("127.0.0.1"),
        )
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
                    writePeer(dir, "jvm", node.port, node.deviceId)
                    log("listening on ${node.port} as ${node.deviceId}")

                    val (iosPort, iosId) = readPeer(dir, "ios")
                    log("iOS peer: port $iosPort id $iosId")
                    node.addManualPeer(PeerEndpoint(Advert(iosId, "iOS-Interop", "ios", iosPort), "127.0.0.1"))

                    // 1. iOS pairs with us.
                    events.awaitEvent<NodeEvent.Paired> { true }

                    // 2. Two sends of (file, text) from iOS.
                    val received = events.await { list ->
                        if (list.any { it is NodeEvent.Error }) throw AssertionError("JVM error: $list")
                        list.filterIsInstance<NodeEvent.Received>().takeIf { it.size == 4 }
                    }
                    val expected = interopBytes(IOS_FILE_SIZE, IOS_SEED)
                    val files = received.map { it.item }.filterIsInstance<ReceivedItem.File>()
                    assertEquals(2, files.size, "received: $received")
                    files.forEach { assertContentEquals(expected, File(it.path).readBytes(), "content of ${it.path}") }
                    assertEquals(
                        listOf("hello from ios 1", "hello from ios 2"),
                        received.map { it.item }.filterIsInstance<ReceivedItem.Text>().map { it.text },
                    )
                    log("RESULT ios->jvm: 2 sends OK (files ${files.map { it.name }})")

                    // 3. We send to iOS (JVM client -> iOS server).
                    val file = File(root, "from-jvm.bin").apply { writeBytes(interopBytes(JVM_FILE_SIZE, JVM_SEED)) }
                    node.send(iosId, listOf(outgoingFile(file), OutgoingItem.Text("hello from jvm")))
                    val sent = events.awaitEvent<NodeEvent.Sent> { true }
                    assertEquals(2, sent.count)
                    log("RESULT jvm->ios: send OK")

                    // Bonjour (informational): did JmDNS see the iOS advert?
                    val seen = withTimeoutOrNull(10_000) { bonjour.peers.first { p -> p.any { it.advert.deviceId == iosId } } }
                    log("BONJOUR jmdns (bound to ${multicastAddress()}) sees iOS advert: ${seen?.firstOrNull { it.advert.deviceId == iosId } ?: "no"}")

                    // 4. Wait for iOS to finish verifying, then hold.
                    waitForFile(File(dir, "ios.done"))
                    val hold = System.getenv(HOLD_ENV)?.toLongOrNull() ?: 0L
                    if (hold > 0) delay(hold * 1000)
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
            root.deleteRecursively()
        }
    }

    private suspend inline fun <reified E : NodeEvent> MutableStateFlow<List<NodeEvent>>.awaitEvent(
        crossinline pred: (E) -> Boolean,
    ): E = await { list ->
        if (list.any { it is NodeEvent.Error }) throw AssertionError("JVM error: $list")
        list.filterIsInstance<E>().firstOrNull(pred)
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
        const val HOLD_ENV = "MERSAL_INTEROP_HOLD_SECONDS"
        const val TOTAL_TIMEOUT_MS = 600_000L

        // Shared with IosInteropPeerTest.
        const val IOS_FILE_SIZE = 300 * 1024
        const val IOS_SEED = 1
        const val JVM_FILE_SIZE = 200 * 1024 + 17
        const val JVM_SEED = 2

        fun interopBytes(size: Int, seed: Int) = ByteArray(size) { ((it * 31 + seed * 101 + (it shr 8)) and 0xff).toByte() }

        fun log(message: String) = println("[interop-jvm] $message")

        fun multicastAddress(): InetAddress? =
            NetworkInterface.getNetworkInterfaces().toList()
                .filter { it.isUp && !it.isLoopback && it.supportsMulticast() }
                .flatMap { it.inetAddresses.toList() }
                .firstOrNull { it is Inet4Address && !it.isLinkLocalAddress }

        fun writePeer(dir: File, side: String, port: Int, deviceId: String) {
            val tmp = File(dir, "$side.peer.tmp").apply { writeText("$port\n$deviceId\n") }
            Files.move(tmp.toPath(), File(dir, "$side.peer").toPath(), StandardCopyOption.ATOMIC_MOVE)
        }

        suspend fun readPeer(dir: File, side: String): Pair<Int, String> {
            val file = File(dir, "$side.peer")
            waitForFile(file)
            val (port, id) = file.readLines().filter { it.isNotBlank() }
            return port.trim().toInt() to id.trim()
        }

        suspend fun waitForFile(file: File) {
            while (!file.exists()) delay(100)
        }
    }
}
