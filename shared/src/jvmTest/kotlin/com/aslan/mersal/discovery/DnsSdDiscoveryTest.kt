package com.aslan.mersal.discovery

import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assume.assumeTrue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Runs the real system daemon via /usr/bin/dns-sd; skipped where it is not available (non-macOS). */
class DnsSdDiscoveryTest {
    private fun dnsSdChildren() =
        ProcessHandle.current().descendants().filter { h ->
            h.isAlive && h.info().command().orElse("").endsWith("dns-sd")
        }.count()

    @Test
    fun twoInstancesSeeEachOtherAndStopRemovesPeerWithoutLeaks() {
        assumeTrue("dns-sd not available", DnsSdDiscovery.isAvailable())
        val a = Advert(UUID.randomUUID().toString(), "Alpha Test", "desktop", 40011)
        val b = Advert(UUID.randomUUID().toString(), "Beta \\ Test (x)", "desktop", 40012)
        val da = DnsSdDiscovery()
        val db = DnsSdDiscovery()
        try {
            runBlocking {
                da.start(a)
                assertFailsWith<IllegalStateException> { da.start(a) }
                db.start(b)
                val seen = withTimeoutOrNull(10_000) {
                    val pa = da.peers.first { p -> p.any { it.advert.deviceId == b.deviceId } }
                    val pb = db.peers.first { p -> p.any { it.advert.deviceId == a.deviceId } }
                    pa to pb
                }
                assertNotNull(seen, "instances did not discover each other within 10 s")
                val (pa, pb) = seen
                assertEquals(b, pa.single { it.advert.deviceId == b.deviceId }.advert)
                assertEquals(a, pb.single { it.advert.deviceId == a.deviceId }.advert)
                assertTrue(dnsSdChildren() > 0, "child-process check sees the running dns-sd processes")
                assertTrue(pa.none { it.advert.deviceId == a.deviceId }, "own advert must be ignored")
                assertTrue(pa.first { it.advert.deviceId == b.deviceId }.host.matches(Regex("""\d+\.\d+\.\d+\.\d+""")))

                db.stop()
                assertTrue(db.peers.value.isEmpty(), "stop() clears peers")
                val gone = withTimeoutOrNull(10_000) {
                    da.peers.first { p -> p.none { it.advert.deviceId == b.deviceId } }
                }
                assertNotNull(gone, "stopped instance was not removed from the other's peers")

                da.stop()
                // stop() is idempotent.
                da.stop()
            }
            var left = dnsSdChildren()
            val deadline = System.currentTimeMillis() + 2_000
            while (left > 0 && System.currentTimeMillis() < deadline) {
                runBlocking { delay(100) }
                left = dnsSdChildren()
            }
            assertEquals(0L, left, "dns-sd child processes left after stop()")
        } finally {
            runBlocking {
                stopQuietly(da)
                stopQuietly(db)
            }
        }
    }

    @Test
    fun restartAfterStop() {
        assumeTrue("dns-sd not available", DnsSdDiscovery.isAvailable())
        val a = Advert(UUID.randomUUID().toString(), "Gamma", "desktop", 40013)
        val d = DnsSdDiscovery()
        try {
            runBlocking {
                d.start(a)
                d.stop()
                d.start(a)
                d.stop()
            }
            assertEquals(0L, dnsSdChildren())
        } finally {
            runBlocking { stopQuietly(d) }
        }
    }
}

private suspend fun stopQuietly(d: Discovery) {
    try {
        d.stop()
    } catch (_: Exception) {
    }
}
