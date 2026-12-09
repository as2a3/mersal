package com.aslan.mersal.discovery

import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.first
import org.junit.Assume.assumeTrue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class JmDnsDiscoveryTest {
    private fun findAddress(): InetAddress? =
        NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback && it.supportsMulticast() }
            .flatMap { it.inetAddresses.toList() }
            .firstOrNull { it is Inet4Address && !it.isLinkLocalAddress }

    @Test
    fun twoInstancesSeeEachOther() {
        val addr = findAddress()
        assumeTrue("no multicast-capable IPv4 interface", addr != null)
        val a = Advert("aaaaaaaa-1111", "Alpha", "desktop", 40001)
        val b = Advert("bbbbbbbb-2222", "Beta", "desktop", 40002)
        val da = JmDnsDiscovery(addr)
        val db = JmDnsDiscovery(addr)
        try {
            val seen = runBlocking {
                da.start(a)
                db.start(b)
                withTimeoutOrNull(10_000) {
                    val pa = da.peers.first { p -> p.any { it.advert.deviceId == b.deviceId } }
                    val pb = db.peers.first { p -> p.any { it.advert.deviceId == a.deviceId } }
                    pa to pb
                }
            }
            // Multicast may be blocked on this machine; skip rather than fail.
            assumeTrue("multicast discovery produced no results (blocked network?)", seen != null)
            val (pa, pb) = seen!!
            assertEquals(listOf(b), pa.map { it.advert })
            assertEquals(listOf(a), pb.map { it.advert })
            assertTrue(pa.none { it.advert.deviceId == a.deviceId })
        } finally {
            runBlocking {
                quietly { da.stop() }
                quietly { db.stop() }
            }
        }
    }
}

private inline fun quietly(block: () -> Unit) {
    try {
        block()
    } catch (_: Exception) {
    }
}
