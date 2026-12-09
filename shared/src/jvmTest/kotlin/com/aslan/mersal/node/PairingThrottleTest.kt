package com.aslan.mersal.node

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PairingThrottleTest {
    private var now = 0L
    private val throttle = PairingThrottle(clockMs = { now })

    /** One complete attempt from [host]; false if it was refused at the check. */
    private fun PairingThrottle.attempt(host: String, failed: Boolean = true): Boolean {
        if (!tryAcquire(host)) return false
        release(host, failed)
        return true
    }

    @Test
    fun thirdFailureWithinWindowBlocksThatHostForTheBlockTime() {
        repeat(2) { assertTrue(throttle.attempt("10.0.0.1")) }
        now = 59_999
        assertTrue(throttle.attempt("10.0.0.1"))
        assertFalse(throttle.tryAcquire("10.0.0.1"))
        assertTrue(throttle.attempt("10.0.0.2"), "other hosts are not affected")
        now += 59_999
        assertFalse(throttle.tryAcquire("10.0.0.1"))
        now += 1
        assertTrue(throttle.attempt("10.0.0.1"))
    }

    @Test
    fun failuresOlderThanTheWindowDoNotCount() {
        throttle.attempt("10.0.0.1")
        now = 30_000
        throttle.attempt("10.0.0.1")
        now = 60_000 // The first failure has left the window.
        throttle.attempt("10.0.0.1")
        assertTrue(throttle.attempt("10.0.0.1"))
        assertFalse(throttle.tryAcquire("10.0.0.1"))
    }

    @Test
    fun countingStartsAfreshAfterABlock() {
        repeat(3) { throttle.attempt("10.0.0.1") }
        now = 60_000
        assertTrue(throttle.attempt("10.0.0.1"))
        assertTrue(throttle.attempt("10.0.0.1"))
    }

    @Test
    fun successfulAttemptsDoNotCount() {
        repeat(10) { assertTrue(throttle.attempt("10.0.0.1", failed = false)) }
    }

    @Test
    fun globalCapThrottlesAcrossIps() {
        // 10 failures from 10 different hosts: no host reaches its own limit, the global cap is not exceeded.
        for (i in 1..10) assertTrue(throttle.attempt("10.0.1.$i"))
        // The 11th failure within the window, from yet another host, exceeds the global cap.
        now = 59_000
        assertTrue(throttle.attempt("10.0.2.1"))
        assertFalse(throttle.tryAcquire("10.0.3.1"), "every host is refused")
        now = 59_000 + 59_999
        assertFalse(throttle.tryAcquire("10.0.3.1"))
        now += 1
        assertTrue(throttle.attempt("10.0.3.1", failed = false))
    }

    @Test
    fun concurrentAttemptsFromSameIpAreRefused() {
        assertTrue(throttle.tryAcquire("10.0.0.1"))
        assertFalse(throttle.tryAcquire("10.0.0.1"), "one attempt in flight per host")
        assertTrue(throttle.tryAcquire("10.0.0.2"))
        throttle.release("10.0.0.1", failed = false)
        assertTrue(throttle.tryAcquire("10.0.0.1"))
    }

    @Test
    fun inFlightAttemptsReserveTheGlobalBudget() {
        // A parallel burst from many hosts cannot get more attempts in flight than may still fail.
        val admitted = (1..20).count { throttle.tryAcquire("10.0.4.$it") }
        assertTrue(admitted <= 11, "admitted $admitted")
        assertFalse(throttle.tryAcquire("10.0.5.1"))
    }

    @Test
    fun thresholdsAreConfigurable() {
        val strict = PairingThrottle(maxFailures = 1, windowMs = 1_000, blockMs = 5_000, clockMs = { now })
        strict.attempt("h")
        assertFalse(strict.tryAcquire("h"))
        now = 5_000
        assertTrue(strict.tryAcquire("h"))
        val parallel = PairingThrottle(maxInFlightPerHost = 2, clockMs = { now })
        assertTrue(parallel.tryAcquire("h"))
        assertTrue(parallel.tryAcquire("h"))
        assertFalse(parallel.tryAcquire("h"))
    }

    @Test
    fun hostTableIsBounded() {
        val small = PairingThrottle(maxHosts = 4, globalMaxFailures = 1_000, clockMs = { now })
        repeat(2) { small.attempt("first") } // Two failures recorded for "first".
        for (i in 1..4) small.attempt("other-$i") // Evicts "first", the oldest entry.
        assertTrue(small.trackedHosts <= 4)
        // "first" was forgotten: two more failures do not block it.
        repeat(2) { assertTrue(small.attempt("first")) }
        assertTrue(small.tryAcquire("first"))
    }
}
