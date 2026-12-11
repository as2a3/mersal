package com.aslan.mersal.share

import com.aslan.mersal.platform.ConnectionLimits
import com.aslan.mersal.discovery.Advert
import com.aslan.mersal.discovery.Discovery
import com.aslan.mersal.discovery.PeerEndpoint
import com.aslan.mersal.node.IosNodePlatform
import com.aslan.mersal.node.MersalNode
import com.aslan.mersal.node.NodeEvent
import com.aslan.mersal.node.NodePlatform
import com.aslan.mersal.platform.IosTextStorage
import com.aslan.mersal.platform.KeychainKeyStore
import com.aslan.mersal.platform.markStorageReady
import com.aslan.mersal.platform.migrationMarkerPath
import com.aslan.mersal.platform.newTempDir
import com.aslan.mersal.platform.withKeychainStores
import com.aslan.mersal.protocol.toHex
import com.aslan.mersal.transfer.FileSink
import com.aslan.mersal.transfer.ReceivedItem
import com.aslan.mersal.trust.TrustStore
import com.aslan.mersal.trust.TrustedPeer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.io.Buffer
import kotlinx.io.RawSink
import kotlinx.io.Sink
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readByteArray
import org.kotlincrypto.hash.sha2.SHA256
import platform.Foundation.NSDate
import platform.Foundation.NSFileManager
import platform.Foundation.NSRunLoop
import platform.Foundation.NSThread
import platform.Foundation.dateWithTimeIntervalSinceNow
import platform.Foundation.runUntilDate
import platform.posix.usleep
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.fail
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * [ShareSession] against a real full [MersalNode] peer over loopback that already trusts the
 * session's identity (as after pairing in the app). The session finds the peer as a manual peer;
 * its own discovery is a stub. Callbacks arrive on the main queue: the tests run on the main thread
 * and pump its run loop while they wait.
 */
@OptIn(ExperimentalForeignApi::class, ExperimentalAtomicApi::class)
class ShareSessionTest {
    /** [mayAdvertise]: false for the session's discovery, which must only browse. */
    private class StubDiscovery(private val mayAdvertise: Boolean = false) : Discovery {
        override val peers = MutableStateFlow<List<PeerEndpoint>>(emptyList())
        val browsing = AtomicBoolean(false)

        override suspend fun start(self: Advert) {
            if (!mayAdvertise) fail("a share session must not advertise")
        }

        override suspend fun startBrowsingOnly(selfId: String) {
            browsing.store(true)
        }

        override suspend fun stop() {
            browsing.store(false)
        }
    }

    /** Holds the peer's file writes after the first one until [open]ed. */
    private class Gate {
        val hit = AtomicBoolean(false)
        private val opened = AtomicBoolean(false)

        fun pass() {
            hit.store(true)
            var waited = 0
            while (!opened.load() && waited < 30_000) {
                usleep(10_000u)
                waited += 10
            }
        }

        fun open() = opened.store(true)
    }

    private class GatedSink(private val delegate: FileSink, private val gate: Gate) : FileSink by delegate {
        override fun openTemp(name: String): Sink {
            val inner = delegate.openTemp(name)
            return object : RawSink {
                override fun write(source: Buffer, byteCount: Long) {
                    gate.pass()
                    inner.write(source, byteCount)
                }

                override fun flush() = inner.flush()

                override fun close() = inner.close()
            }.buffered()
        }
    }

    private class GatedPlatform(private val delegate: IosNodePlatform, private val gate: Gate?) : NodePlatform by delegate {
        override fun fileSink(): FileSink = delegate.fileSink().let { if (gate == null) it else GatedSink(it, gate) }
    }

    /** What the session reported, recorded on the main thread. */
    private class Recorder {
        val states = mutableListOf<ShareState>()
        val devices = mutableListOf<List<ShareDevice>>()
        val progress = mutableListOf<Double>()
        var done: Result? = null

        /** Every onDone call; a send must produce exactly one. */
        var doneCalls = 0
        var offMain = 0

        class Result(val message: String?)

        fun onState(s: ShareState) {
            if (!NSThread.isMainThread) offMain++
            states += s
        }

        fun onDevices(list: List<ShareDevice>) {
            if (!NSThread.isMainThread) offMain++
            devices += list
        }

        fun onProgress(p: Double) {
            if (!NSThread.isMainThread) offMain++
            progress += p
        }

        fun onDone(message: String?) {
            if (!NSThread.isMainThread) offMain++
            doneCalls++
            done = Result(message)
        }
    }

    private class Fixture(
        val root: String,
        val sessionStore: KeychainKeyStore,
        val peerName: String,
        val peer: MersalNode,
        val peerEvents: MutableStateFlow<List<NodeEvent>>,
        val peerSaveDir: String,
    ) {
        val sharedDir = "$root/shared"
        val recorder = Recorder()
        val discovery = StubDiscovery()
        var identityLoads = 0

        fun peerEndpoint() = PeerEndpoint(Advert(peer.deviceId, peerName, "ios", peer.port), "127.0.0.1")

        fun session(manualPeer: PeerEndpoint? = peerEndpoint()) = ShareSession(
            locate = {
                ShareStorage(sharedDir) {
                    identityLoads++
                    sessionStore.loadExisting()
                }
            },
            discoveryFor = { discovery },
            deviceName = "Phone",
            manualPeer = manualPeer,
        )

        fun startReady(session: ShareSession) {
            session.start(recorder::onState)
            val state = awaitMain("state") { recorder.states.firstOrNull() }
            assertIs<ShareState.Ready>(state, "state: ${(state as? ShareState.Failed)?.message}")
        }

        fun awaitPeerDevice(session: ShareSession) {
            session.observeDevices(recorder::onDevices)
            awaitMain("peer listed") { recorder.devices.lastOrNull()?.takeIf { list -> list.any { it.deviceId == peer.deviceId } } }
        }

        fun send(session: ShareSession, items: List<ShareItem>): String? {
            recorder.done = null
            val calls = recorder.doneCalls
            session.send(peer.deviceId, items, recorder::onProgress, recorder::onDone)
            val message = awaitMain("onDone", 120.seconds) { recorder.done }.message
            assertEquals(calls + 1, recorder.doneCalls, "onDone exactly once")
            return message
        }

        fun savedFiles(): List<String> =
            if (SystemFileSystem.exists(Path(peerSaveDir))) SystemFileSystem.list(Path(peerSaveDir)).map { it.name }.sorted() else emptyList()
    }

    /**
     * A session store with an identity (as the app made it), a shared dir with trust.json (trusting
     * the peer) and the storage-ready flag, and a started full peer node that trusts the session.
     */
    private fun withFixture(
        name: String,
        gate: Gate? = null,
        ready: Boolean = true,
        block: Fixture.() -> Unit,
    ) = withKeychainStores("ShareSessionTest.$name", count = 2) { stores ->
        check(NSThread.isMainThread) { "these tests pump the main run loop" }
        val (sessionStore, peerStore) = stores
        val root = newTempDir("mersal-share")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val sessionIdentity = sessionStore.loadOrCreate()
        val peerIdentity = peerStore.loadOrCreate()
        val peerData = "$root/peer-data"
        TrustStore(IosTextStorage("$peerData/trust.json")).add(TrustedPeer(sessionIdentity.deviceId, "Phone", sessionIdentity.fingerprint.hex))
        val peerSave = "$root/peer-save"
        val peer = MersalNode(GatedPlatform(IosNodePlatform(peerData, peerSave, peerStore, ConnectionLimits(), listenHost = "127.0.0.1"), gate), "ios", "Laptop", StubDiscovery(mayAdvertise = true), scope)
        val events = MutableStateFlow<List<NodeEvent>>(emptyList())
        scope.launch(start = CoroutineStart.UNDISPATCHED) { peer.events.collect { e -> events.update { it + e } } }
        try {
            runBlocking { peer.start() }
            val f = Fixture(root, sessionStore, "Laptop", peer, events, peerSave)
            NSFileManager.defaultManager.createDirectoryAtPath(f.sharedDir, withIntermediateDirectories = true, attributes = null, error = null)
            TrustStore(IosTextStorage("${f.sharedDir}/trust.json")).add(TrustedPeer(peerIdentity.deviceId, "Laptop", peerIdentity.fingerprint.hex))
            if (ready) assertTrue(markStorageReady(f.sharedDir))
            f.block()
        } finally {
            gate?.open()
            runBlocking {
                try {
                    peer.stop()
                } catch (e: Exception) {
                    // Best effort; keep cleaning up.
                }
            }
            scope.cancel()
            NSFileManager.defaultManager.removeItemAtPath(root, null)
        }
    }

    @Test
    fun sendsFileAndTextToPairedPeer() = withFixture("sendsFileAndTextToPairedPeer") {
        val session = session()
        try {
            startReady(session)
            awaitPeerDevice(session)
            val bytes = Random.nextBytes(300 * 1024)
            val file = "$root/IMG_0001.tmp"
            writeFile(file, bytes)

            val message = send(
                session,
                listOf(
                    ShareItem.fileItem(file, "holiday.jpg", "image/jpeg"),
                    ShareItem.textItem("hello"),
                    ShareItem.linkItem("https://example.com/a"),
                ),
            )

            assertNull(message, "onDone: $message; peer: ${peerEvents.value}")
            assertEquals(1.0, recorder.progress.last())
            assertTrue(recorder.progress.zipWithNext().all { (a, b) -> a <= b }, "progress only grows: ${recorder.progress}")
            val received = awaitMain("received") { peerEvents.value.filterIsInstance<NodeEvent.Received>().takeIf { it.size == 3 } }
            assertTrue(received.all { it.from == "Phone" })
            val saved = assertIs<ReceivedItem.File>(received[0].item)
            assertEquals("holiday.jpg", saved.name)
            assertContentEquals(bytes, readFile(saved.path))
            assertEquals(ReceivedItem.Text("hello"), received[1].item)
            assertEquals(ReceivedItem.Link("https://example.com/a"), received[2].item)
            assertEquals(0, recorder.offMain, "every callback on the main thread")
        } finally {
            session.close()
        }
    }

    @Test
    fun onlyPairedNearbyDevicesListed() = withFixture("onlyPairedNearbyDevicesListed") {
        // Nearby but not paired: never listed. Paired but not nearby ("Ghost"): never listed.
        discovery.peers.value = listOf(PeerEndpoint(Advert("stranger-id", "Stranger", "android", 4000), "127.0.0.2"))
        TrustStore(IosTextStorage("$sharedDir/trust.json")).add(TrustedPeer("ghost-id", "Ghost", "00".repeat(32)))
        val session = session()
        try {
            startReady(session)
            assertTrue(discovery.browsing.load(), "browses")
            awaitPeerDevice(session)
            val expected = listOf(ShareDevice(peer.deviceId, "Laptop", "ios"))
            assertEquals(expected, recorder.devices.last())
            assertTrue(recorder.devices.all { list -> list.all { it in expected } }, "only the paired nearby peer: ${recorder.devices}")

            // A second observer gets the current list; a cancelled one gets nothing more.
            val second = mutableListOf<List<ShareDevice>>()
            val handle = session.observeDevices { second += it }
            awaitMain("second observer") { second.lastOrNull()?.takeIf { it == expected } }
            handle.cancel()
            val seen = second.size
            discovery.peers.value = emptyList()
            session.close()
            pump(0.5.seconds)
            assertEquals(seen, second.size)
            assertEquals(0, recorder.offMain)
        } finally {
            session.close()
        }
    }

    @Test
    fun cancelMidSendEndsCleanly() {
        val gate = Gate()
        withFixture("cancelMidSendEndsCleanly", gate) {
            val session = session()
            try {
                startReady(session)
                awaitPeerDevice(session)
                val file = "$root/big.bin"
                writeRandomFile(file, 20 * 1024 * 1024)
                session.send(peer.deviceId, listOf(ShareItem.fileItem(file, "big.bin", null)), recorder::onProgress, recorder::onDone)
                // Mid-send: the peer holds its first write, so the sender is blocked part-way.
                awaitMain("peer receiving") { gate.hit.load().takeIf { it } }
                awaitMain("progress") { recorder.progress.lastOrNull()?.takeIf { it > 0.0 } }
                assertNull(recorder.done)

                session.cancel()
                val cancelledAt = TimeSource.Monotonic.markNow()
                gate.open()
                assertEquals(ShareSession.CANCELLED, awaitMain("onDone", 5.seconds) { recorder.done }.message)
                val error = awaitMain("peer error", 5.seconds) { peerEvents.value.firstOrNull { it is NodeEvent.Error } }
                assertTrue(cancelledAt.elapsedNow() < 5.seconds, "peer saw the end within 5 s")
                assertTrue("failed" in (error as NodeEvent.Error).message, error.message)
                assertTrue(peerEvents.value.none { it is NodeEvent.Received }, "${peerEvents.value}")
                assertEquals(emptyList(), savedFiles(), "nothing kept on the peer")

                // The session stays usable.
                assertNull(send(session, listOf(ShareItem.textItem("after cancel"))))
                awaitMain("text") { peerEvents.value.firstOrNull { it is NodeEvent.Received && it.from == "Phone" && it.item == ReceivedItem.Text("after cancel") } }
            } finally {
                session.close()
            }
        }
    }

    @Test
    fun missingFileItemReportsError() = withFixture("missingFileItemReportsError") {
        val session = session()
        try {
            startReady(session)
            awaitPeerDevice(session)
            val message = send(session, listOf(ShareItem.fileItem("$root/gone.jpg", "gone.jpg", "image/jpeg"), ShareItem.textItem("hi")))
            assertNotNull(message)
            assertTrue("gone.jpg" in message, message)
            pump(1.seconds)
            assertEquals(emptyList(), peerEvents.value, "nothing reached the peer")
        } finally {
            session.close()
        }
    }

    @Test
    fun largeFileIsStreamed() = withFixture("largeFileIsStreamed") {
        val session = session()
        try {
            startReady(session)
            awaitPeerDevice(session)
            val file = "$root/large.bin"
            val hash = writeRandomFile(file, 50 * 1024 * 1024)

            assertNull(send(session, listOf(ShareItem.fileItem(file, "large.bin", null))))

            val received = awaitMain("received") { peerEvents.value.firstNotNullOfOrNull { (it as? NodeEvent.Received)?.item } }
            val saved = assertIs<ReceivedItem.File>(received)
            assertEquals(50L * 1024 * 1024, saved.size)
            assertEquals(hash, sha256(saved.path))
        } finally {
            session.close()
        }
    }

    @Test
    fun needsSetupWithoutStorageReadyFlag() = withFixture("needsSetupWithoutStorageReadyFlag", ready = false) {
        val session = session()
        try {
            session.start(recorder::onState)
            val state = awaitMain("state") { recorder.states.firstOrNull() }
            assertEquals(ShareSession.SETUP_MESSAGE, assertIs<ShareState.NeedsSetup>(state).message)
            assertEquals(0, identityLoads, "the keychain is not touched")
            assertTrue(!discovery.browsing.load())
        } finally {
            session.close()
        }
    }

    @Test
    fun needsSetupWhileKeychainMigrationIsPending() = withFixture("needsSetupWhileKeychainMigrationIsPending") {
        writeFile(migrationMarkerPath(sharedDir), "DeviceId\tx\n".encodeToByteArray())
        val session = session()
        try {
            session.start(recorder::onState)
            assertIs<ShareState.NeedsSetup>(awaitMain("state") { recorder.states.firstOrNull() })
            assertEquals(0, identityLoads, "the keychain is not touched")
        } finally {
            session.close()
        }
    }

    @Test
    fun needsSetupWithoutIdentityAndCreatesNone() = withFixture("needsSetupWithoutIdentityAndCreatesNone") {
        sessionStore.deleteAll()
        val session = session()
        try {
            session.start(recorder::onState)
            assertIs<ShareState.NeedsSetup>(awaitMain("state") { recorder.states.firstOrNull() })
            assertEquals(1, identityLoads)
            assertNull(sessionStore.loadExisting(), "no identity was created")
        } finally {
            session.close()
        }
    }

    @Test
    fun failsWithoutSharedStorage() {
        val recorder = Recorder()
        val session = ShareSession(locate = { null }, discoveryFor = { StubDiscovery() }, deviceName = "Phone", manualPeer = null)
        try {
            session.start(recorder::onState)
            assertIs<ShareState.Failed>(awaitMain("state") { recorder.states.firstOrNull() })
        } finally {
            session.close()
        }
    }

    @Test
    fun neverCreatesStateFiles() = withFixture("neverCreatesStateFiles") {
        NSFileManager.defaultManager.removeItemAtPath("$sharedDir/trust.json", null)
        val session = session()
        try {
            startReady(session)
            session.observeDevices(recorder::onDevices)
            session.send(peer.deviceId, listOf(ShareItem.textItem("x")), recorder::onProgress, recorder::onDone)
            assertNotNull(awaitMain("onDone") { recorder.done }.message, "not paired without trust.json")
            session.close()
            pump(1.seconds)
            val files = NSFileManager.defaultManager.contentsOfDirectoryAtPath(sharedDir, null)
            assertEquals(listOf(".storage-ready"), files)
        } finally {
            session.close()
        }
    }

    @Test
    fun neverCreatesStateFilesAfterASuccessfulSend() = withFixture("neverCreatesStateFilesAfterASuccessfulSend") {
        val trustBefore = readFile("$sharedDir/trust.json")
        val session = session()
        try {
            startReady(session)
            awaitPeerDevice(session)
            assertNull(send(session, listOf(ShareItem.textItem("x"))))
            session.close()
            pump(1.seconds)
            val files = NSFileManager.defaultManager.contentsOfDirectoryAtPath(sharedDir, null)?.map { it as String }?.sorted()
            assertEquals(listOf(".storage-ready", "trust.json"), files)
            assertContentEquals(trustBefore, readFile("$sharedDir/trust.json"))
        } finally {
            session.close()
        }
    }

    @Test
    fun cancelRightAfterSendStillCallsOnDoneOnce() = withFixture("cancelRightAfterSendStillCallsOnDoneOnce") {
        val session = session()
        try {
            startReady(session)
            awaitPeerDevice(session)
            repeat(30) { i ->
                recorder.done = null
                val calls = recorder.doneCalls
                session.send(peer.deviceId, listOf(ShareItem.textItem("t$i")), recorder::onProgress, recorder::onDone)
                session.cancel() // Usually before the send is even dispatched.
                val message = awaitMain("onDone $i", 10.seconds) { recorder.done }.message
                assertTrue(message == null || message == ShareSession.CANCELLED, "run $i: $message")
                pump(0.05.seconds)
                assertEquals(calls + 1, recorder.doneCalls, "run $i: onDone exactly once")
            }
            // Not stuck: the next send works.
            assertNull(send(session, listOf(ShareItem.textItem("after"))))
        } finally {
            session.close()
        }
    }

    @Test
    fun cancelWithNothingInFlightDoesNothing() = withFixture("cancelWithNothingInFlightDoesNothing") {
        val session = session()
        try {
            session.cancel()
            startReady(session)
            awaitPeerDevice(session)
            session.cancel()
            assertNull(send(session, listOf(ShareItem.textItem("x"))))
            session.cancel()
            pump(0.2.seconds)
            assertEquals(1, recorder.doneCalls)
        } finally {
            session.close()
        }
    }

    @Test
    fun secondStartIsANoOp() = withFixture("secondStartIsANoOp") {
        val session = session()
        try {
            startReady(session)
            session.start(recorder::onState)
            pump(0.5.seconds)
            assertEquals(1, recorder.states.size, "${recorder.states}")
            awaitPeerDevice(session)
        } finally {
            session.close()
        }
    }

    @Test
    fun closeDuringSendEndsItAndNothingStartsAfterwards() {
        val gate = Gate()
        withFixture("closeDuringSendEndsItAndNothingStartsAfterwards", gate) {
            val session = session()
            try {
                startReady(session)
                awaitPeerDevice(session)
                val file = "$root/big.bin"
                writeRandomFile(file, 20 * 1024 * 1024)
                session.send(peer.deviceId, listOf(ShareItem.fileItem(file, "big.bin", null)), recorder::onProgress, recorder::onDone)
                awaitMain("peer receiving") { gate.hit.load().takeIf { it } }

                session.close()
                gate.open()
                val error = awaitMain("peer error", 5.seconds) { peerEvents.value.firstOrNull { it is NodeEvent.Error } }
                assertTrue("failed" in (error as NodeEvent.Error).message, error.message)

                // After close: no transfer starts and no callback runs.
                session.send(peer.deviceId, listOf(ShareItem.textItem("late")), recorder::onProgress, recorder::onDone)
                val late = mutableListOf<List<ShareDevice>>()
                session.observeDevices { late += it }
                session.start(recorder::onState)
                pump(1.seconds)
                assertEquals(0, recorder.doneCalls)
                assertEquals(emptyList(), late)
                assertEquals(1, recorder.states.size)
                assertTrue(peerEvents.value.none { it is NodeEvent.Received }, "${peerEvents.value}")
                assertEquals(emptyList(), savedFiles())
            } finally {
                session.close()
            }
        }
    }

    @Test
    fun deviceLeavingIsRemovedFromTheList() = withFixture("deviceLeavingIsRemovedFromTheList") {
        val session = session(manualPeer = null)
        discovery.peers.value = listOf(peerEndpoint())
        try {
            startReady(session)
            awaitPeerDevice(session)
            discovery.peers.value = emptyList()
            awaitMain("peer gone") { recorder.devices.last().takeIf { it.isEmpty() } }
        } finally {
            session.close()
        }
    }

    @Test
    fun sendBeforeReadyReportsError() {
        val recorder = Recorder()
        val session = ShareSession(locate = { null }, discoveryFor = { StubDiscovery() }, deviceName = "Phone", manualPeer = null)
        try {
            session.send("x", listOf(ShareItem.textItem("x")), recorder::onProgress, recorder::onDone)
            assertNotNull(awaitMain("onDone") { recorder.done }.message)
        } finally {
            session.close()
        }
    }

    private companion object {
        fun <T : Any> awaitMain(what: String, timeout: Duration = 30.seconds, value: () -> T?): T {
            val start = TimeSource.Monotonic.markNow()
            while (true) {
                value()?.let { return it }
                if (start.elapsedNow() > timeout) fail("timed out after $timeout waiting for $what")
                NSRunLoop.mainRunLoop.runUntilDate(NSDate.dateWithTimeIntervalSinceNow(0.02))
            }
        }

        fun pump(duration: Duration) {
            val start = TimeSource.Monotonic.markNow()
            while (start.elapsedNow() < duration) NSRunLoop.mainRunLoop.runUntilDate(NSDate.dateWithTimeIntervalSinceNow(0.02))
        }

        fun writeFile(path: String, bytes: ByteArray) = SystemFileSystem.sink(Path(path)).buffered().use { it.write(bytes) }

        fun readFile(path: String): ByteArray = SystemFileSystem.source(Path(path)).buffered().use { it.readByteArray() }

        /** Writes [size] random bytes to [path] 1 MiB at a time; returns their SHA-256 hex. */
        fun writeRandomFile(path: String, size: Int): String {
            val hasher = SHA256()
            SystemFileSystem.sink(Path(path)).buffered().use { sink ->
                var left = size
                while (left > 0) {
                    val chunk = Random.nextBytes(minOf(left, 1024 * 1024))
                    hasher.update(chunk)
                    sink.write(chunk)
                    left -= chunk.size
                }
            }
            return hasher.digest().toHex()
        }

        /** SHA-256 hex of the file at [path], read 1 MiB at a time. */
        fun sha256(path: String): String {
            val hasher = SHA256()
            val buf = ByteArray(1024 * 1024)
            SystemFileSystem.source(Path(path)).buffered().use { source ->
                while (true) {
                    val n = source.readAtMostTo(buf)
                    if (n <= 0) break
                    hasher.update(buf, 0, n)
                }
            }
            return hasher.digest().toHex()
        }
    }
}
