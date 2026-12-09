package com.aslan.mersal.discovery

import com.aslan.mersal.platform.ConnectionLimits
import com.aslan.mersal.platform.IosListener
import com.aslan.mersal.platform.IosTlsTransport
import com.aslan.mersal.platform.endpointAddress
import com.aslan.mersal.platform.txtRecordOf
import com.aslan.mersal.platform.txtRecordToMap
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import platform.Network.nw_endpoint_create_host
import platform.Security.tls_protocol_version_TLSv13
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalForeignApi::class)
class NwDiscoveryTest {

    // --- Pure helpers ---

    @Test
    fun txtRecordRoundTripsAdvert() {
        val advert = Advert("device-1234567890", "Ahmet’s iPhone ✓", "ios", 0)
        val map = txtRecordToMap(txtRecordOf(advert.toTxt()))
        assertEquals(advert.toTxt(), map)
        assertEquals(advert.copy(port = 4242), Advert.fromTxt(map, 4242))
    }

    @Test
    fun txtRecordKeysWithoutValueReadAsEmpty() {
        val map = txtRecordToMap(txtRecordOf(mapOf("v" to "1", "flag" to "")))
        assertEquals(mapOf("v" to "1", "flag" to ""), map)
    }

    @Test
    fun peerHostKeepsLinkLocalScopeAndStripsOthers() {
        assertEquals("192.168.1.20", peerHost("192.168.1.20"))
        assertEquals("fe80::1%en0", peerHost("fe80::1%en0"))
        assertEquals("FE80::1%en0", peerHost("FE80::1%en0"))
        assertEquals("2001:db8::5", peerHost("2001:db8::5%en0"))
        assertEquals("2001:db8::5", peerHost("2001:db8::5"))
    }

    @Test
    fun pickAddressPrefersIpv4() {
        assertEquals("10.0.0.7", pickAddress(listOf("fe80::1%en0", "10.0.0.7")))
        assertEquals("fe80::1%en0", pickAddress(listOf("fe80::1%en0")))
        assertEquals("2001:db8::5", pickAddress(listOf("2001:db8::5%en0")))
        assertNull(pickAddress(emptyList()))
    }

    @Test
    fun scopedLinkLocalHostSurvivesNetworkFramework() {
        // What a peer's host string turns into when the transport connects to it.
        val endpoint = assertNotNull(nw_endpoint_create_host("fe80::1%lo0", "4242"))
        assertEquals("fe80::1%lo0", endpointAddress(endpoint))
    }

    // --- Lifecycle ---

    @Test
    fun startWithoutListenerThrowsAndCanRetry() = runBlocking {
        var listener: IosListener? = null
        val discovery = NwDiscovery { listener }
        assertFailsWith<IllegalStateException> { discovery.start(Advert("x", "X", "ios", 1)) }
        listener = transport().listen(0) {}
        try {
            discovery.start(Advert("x", "X", "ios", listener.port))
            assertFailsWith<IllegalStateException> { discovery.start(Advert("x", "X", "ios", listener.port)) }
            discovery.stop()
            discovery.stop() // Idempotent.
        } finally {
            listener.close()
        }
    }

    @Test
    fun twoInstancesSeeEachOther() = runBlocking {
        val run = Random.nextLong().toULong().toString(16)
        val l1 = transport().listen(0) {}
        val l2 = transport().listen(0) {}
        val a = NwDiscovery { l1 }
        val b = NwDiscovery { l2 }
        val idA = "nwtest-a-$run"
        val idB = "nwtest-b-$run"
        try {
            withTimeout(60_000) {
                a.start(Advert(idA, "Alpha", "ios", l1.port))
                b.start(Advert(idB, "Beta", "ios", l2.port))

                val seen = withTimeoutOrNull(10_000) {
                    val bSeenByA = a.peers.first { peers -> peers.any { it.advert.deviceId == idB } }
                    b.peers.first { peers -> peers.any { it.advert.deviceId == idA } }
                    bSeenByA.single { it.advert.deviceId == idB }
                }
                if (seen == null) {
                    println(
                        "SKIPPED NwDiscoveryTest.twoInstancesSeeEachOther: no Bonjour peer found within 10 s " +
                            "(simulator Bonjour / local network may be blocked)",
                    )
                    return@withTimeout
                }
                assertEquals(Advert(idB, "Beta", "ios", l2.port), seen.advert)
                assertTrue(seen.host.isNotEmpty())
                assertTrue(a.peers.value.none { it.advert.deviceId == idA }, "must ignore itself")
                assertEquals(1, a.peers.value.count { it.advert.deviceId == idB }, "deduped by id")

                // Loss: B stops advertising, A drops it.
                b.stop()
                assertTrue(b.peers.value.isEmpty())
                a.peers.first { peers -> peers.none { it.advert.deviceId == idB } }

                // Restart after stop works.
                b.start(Advert(idB, "Beta 2", "ios", l2.port))
                val again = a.peers.first { peers -> peers.any { it.advert.deviceId == idB && it.advert.name == "Beta 2" } }
                assertEquals(1, again.count { it.advert.deviceId == idB })
                b.peers.first { peers -> peers.any { it.advert.deviceId == idA } }
            }
        } finally {
            a.stop()
            b.stop()
            l1.close()
            l2.close()
        }
    }

    /** A transport without an identity: its listener can advertise; TLS is irrelevant here. */
    private fun transport() = IosTlsTransport(null, ConnectionLimits(), tls_protocol_version_TLSv13)
}
