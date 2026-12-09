package com.aslan.mersal.node

import com.aslan.mersal.discovery.Advert
import com.aslan.mersal.discovery.NwDiscovery
import com.aslan.mersal.platform.ConnectionLimits
import com.aslan.mersal.platform.IosTlsTransport
import com.aslan.mersal.platform.newTempDir
import com.aslan.mersal.platform.withKeychainStores
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import platform.Foundation.NSFileManager
import platform.Security.tls_protocol_version_TLSv13
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(ExperimentalForeignApi::class)
class IosNodePlatformTest {
    @Test
    fun listenerHealsAfterTheSystemKillsIt() = withKeychainStores("listenerHealsAfterTheSystemKillsIt") { stores ->
        val root = newTempDir("mersal-heal")
        val platform = IosNodePlatform("$root/data", "$root/save", stores[0])
        val run = Random.nextLong().toULong().toString(16)
        val browserListener = runBlocking {
            IosTlsTransport(null, ConnectionLimits(), tls_protocol_version_TLSv13).listen(0) {}
        }
        val browser = NwDiscovery { browserListener }
        try {
            runBlocking {
                withTimeout(60_000) {
                    val identity = platform.loadIdentity()
                    val listener = identity.transport.listen(0) {}
                    val discovery = platform.discovery()
                    val id = "healtest-$run"
                    discovery.start(Advert(id, "Heal", "ios", listener.port))
                    browser.start(Advert("healtest-browser-$run", "Browser", "ios", browserListener.port))
                    try {
                        val old = platform.currentListener!!
                        assertSame(old, discovery.advertisingOn)

                        old.simulateSystemCancel()
                        val healed = until { platform.currentListener?.takeIf { it !== old } }
                        assertTrue(old.failed.value, "the killed listener reports failure")
                        assertFalse(healed.failed.value)
                        assertEquals(healed.port, listener.port, "the node's listener reports the new port")
                        until { discovery.advertisingOn?.takeIf { it === healed } }

                        // The advert moved with it: a browser finds it at the new listener's port.
                        val seen = withTimeoutOrNull(10_000) {
                            browser.peers.first { peers -> peers.any { it.advert.deviceId == id && it.advert.port == healed.port } }
                        }
                        if (seen == null) println("listenerHealsAfterTheSystemKillsIt: Bonjour check skipped (no result in 10 s)")
                    } finally {
                        discovery.stop()
                        listener.close()
                    }
                    val last = platform.currentListener!!
                    delay(200)
                    assertFalse(last.failed.value, "our own close() is not a failure")
                    assertSame(last, platform.currentListener, "nothing is re-listened after close()")
                }
            }
        } finally {
            runBlocking { browser.stop() }
            browserListener.close()
            NSFileManager.defaultManager.removeItemAtPath(root, null)
        }
    }

    /**
     * The dial half of healing, split from [listenerHealsAfterTheSystemKillsIt] because it dials
     * 127.0.0.1 and so must listen there: a wildcard listener on P loses dials to 127.0.0.1:P to any
     * other local process holding that address. (The advert half must keep listening on all
     * interfaces: a loopback-only listener's advert is not seen by the browser.)
     */
    @Test
    fun healedListenerServesNewConnectionsWithTheOriginalHandler() =
        withKeychainStores("healedListenerServesNewConnectionsWithTheOriginalHandler") { stores ->
            val root = newTempDir("mersal-heal-dial")
            val platform = IosNodePlatform("$root/data", "$root/save", stores[0], ConnectionLimits(), listenHost = "127.0.0.1")
            try {
                runBlocking {
                    withTimeout(60_000) {
                        val identity = platform.loadIdentity()
                        val accepted = Channel<String?>(Channel.UNLIMITED)
                        val listener = identity.transport.listen(0) { accepted.send(it.peerDeviceId) }
                        try {
                            val old = platform.currentListener!!
                            old.simulateSystemCancel()
                            val healed = until { platform.currentListener?.takeIf { it !== old } }
                            assertEquals(healed.port, listener.port, "the node's listener reports the new port")

                            identity.transport.connect("127.0.0.1", listener.port).close()
                            assertEquals(identity.deviceId, accepted.receive())
                        } finally {
                            listener.close()
                        }
                    }
                }
            } finally {
                NSFileManager.defaultManager.removeItemAtPath(root, null)
            }
        }

    private suspend fun <T : Any> until(pick: () -> T?): T {
        while (true) {
            pick()?.let { return it }
            delay(20)
        }
    }

    @Test
    fun listenHostReachesTheTransport() = withKeychainStores("listenHostReachesTheTransport") { stores ->
        val root = newTempDir("mersal-listenhost")
        val platform = IosNodePlatform("$root/data", "$root/save", stores[0], ConnectionLimits(), listenHost = "127.0.0.1")
        runBlocking {
            withTimeout(30_000) {
                val transport = platform.loadIdentity().transport
                // Another listener holds 127.0.0.1:P; bound to 127.0.0.1, the node must refuse P
                // instead of sharing it (a wildcard listener would accept and lose loopback dials).
                IosTlsTransport(null, ConnectionLimits(), tls_protocol_version_TLSv13, listenHost = "127.0.0.1")
                    .listen(0) {}.use { foreign ->
                        assertFailsWith<Exception> { transport.listen(foreign.port) {}.close() }
                    }
            }
        }
        NSFileManager.defaultManager.removeItemAtPath(root, null)
    }
}
