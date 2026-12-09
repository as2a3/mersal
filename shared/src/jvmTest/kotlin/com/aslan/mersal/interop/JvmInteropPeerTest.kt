package com.aslan.mersal.interop

import com.aslan.mersal.discovery.Advert
import com.aslan.mersal.discovery.Discovery
import com.aslan.mersal.discovery.DnsSdDiscovery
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
 * 1. iOS (client) finds this node by Bonjour and pairs with it (server); both prompts are confirmed automatically.
 * 2. iOS sends a file and a text, twice, on two connections (a second handshake to the same server).
 * 3. This node (client) sends a file and a text to the iOS node (server).
 * 4. iOS writes `ios.done`; this node then stays up [HOLD_ENV] seconds (default 0) and stops.
 * Discovery is the macOS desktop app's: [DnsSdDiscovery] (the system Bonjour daemon, via dns-sd).
 * iOS must find this node by Bonjour (it has no manual peer for it) and fails the run if it doesn't;
 * this node must find the iOS advert through dns-sd too, though it reaches iOS at 127.0.0.1 (a manual
 * peer, since iOS listens there only).
 */
class JvmInteropPeerTest {
    @Test
    fun interopWithIosPeer() {
        val dirPath = System.getenv(INTEROP_DIR_ENV)
        assumeTrue("$INTEROP_DIR_ENV not set: interop check skipped", !dirPath.isNullOrBlank())
        val dir = File(dirPath!!)
        val root = Files.createTempDirectory("mersal-interop-jvm").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        assumeTrue("dns-sd not available: interop check skipped", DnsSdDiscovery.isAvailable())
        val bonjour = DnsSdDiscovery()
        // Listens on all interfaces, as the desktop app does: iOS finds this node by Bonjour, which it
        // only lists after connecting to the advertised LAN address, and then dials that address (not
        // 127.0.0.1, where another local process could shadow a wildcard listener's port).
        val node = MersalNode(File(root, "data"), File(root, "save"), "desktop", "JVM-Interop", NonFatal(bonjour), scope)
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

                    // Bonjour: dns-sd must see the iOS advert. Checked now, while iOS is certainly up (it
                    // exits soon after step 3). Only discovery is checked: dns-sd resolves without
                    // connecting, and the iOS node listens on 127.0.0.1 only, where we dial it.
                    val seen = withTimeoutOrNull(DISCOVERY_TIMEOUT_MS) {
                        bonjour.peers.first { p -> p.any { it.advert.deviceId == iosId && it.advert.port == iosPort } }
                    }?.first { it.advert.deviceId == iosId }
                        ?: throw AssertionError("dns-sd did not find the iOS node ($iosId, port $iosPort) within ${DISCOVERY_TIMEOUT_MS / 1000} s")
                    log("RESULT bonjour: found iOS node at ${seen.host}:${seen.advert.port}")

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
        const val DISCOVERY_TIMEOUT_MS = 20_000L
        const val TOTAL_TIMEOUT_MS = 600_000L

        // Shared with IosInteropPeerTest.
        const val IOS_FILE_SIZE = 300 * 1024
        const val IOS_SEED = 1
        const val JVM_FILE_SIZE = 200 * 1024 + 17
        const val JVM_SEED = 2

        fun interopBytes(size: Int, seed: Int) = ByteArray(size) { ((it * 31 + seed * 101 + (it shr 8)) and 0xff).toByte() }

        fun log(message: String) = println("[interop-jvm] $message")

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
