package com.aslan.mersal.node

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PairingThrottleTest {
    private var now = 0L
    private val throttle = PairingThrottle(clockMs = { now })

    @Test
    fun thirdFailureWithinWindowBlocksThatHostForTheBlockTime() {
        repeat(2) { throttle.recordFailure("10.0.0.1") }
        assertFalse(throttle.isBlocked("10.0.0.1"))
        now = 59_999
        throttle.recordFailure("10.0.0.1")
        assertTrue(throttle.isBlocked("10.0.0.1"))
        assertFalse(throttle.isBlocked("10.0.0.2"), "other hosts are not affected")
        now += 59_999
        assertTrue(throttle.isBlocked("10.0.0.1"))
        now += 1
        assertFalse(throttle.isBlocked("10.0.0.1"))
    }

    @Test
    fun failuresOlderThanTheWindowDoNotCount() {
        throttle.recordFailure("10.0.0.1")
        now = 30_000
        throttle.recordFailure("10.0.0.1")
        now = 60_000 // The first failure has left the window.
        throttle.recordFailure("10.0.0.1")
        assertFalse(throttle.isBlocked("10.0.0.1"))
        throttle.recordFailure("10.0.0.1")
        assertTrue(throttle.isBlocked("10.0.0.1"))
    }

    @Test
    fun countingStartsAfreshAfterABlock() {
        repeat(3) { throttle.recordFailure("10.0.0.1") }
        now = 60_000
        assertFalse(throttle.isBlocked("10.0.0.1"))
        throttle.recordFailure("10.0.0.1")
        assertFalse(throttle.isBlocked("10.0.0.1"))
    }

    @Test
    fun thresholdsAreConfigurable() {
        val strict = PairingThrottle(maxFailures = 1, windowMs = 1_000, blockMs = 5_000, clockMs = { now })
        strict.recordFailure("h")
        assertTrue(strict.isBlocked("h"))
        now = 5_000
        assertFalse(strict.isBlocked("h"))
    }
}
