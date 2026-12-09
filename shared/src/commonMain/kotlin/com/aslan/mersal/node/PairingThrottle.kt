package com.aslan.mersal.node

import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.time.TimeSource

/** Origin of the default throttle clock; only differences between readings matter. */
private val clockOrigin = TimeSource.Monotonic.markNow()

/**
 * Limits incoming pairing attempts. Callers reserve a slot with [tryAcquire] before serving an
 * attempt and hand it back with [release], saying whether the attempt failed (see
 * [IncomingHandler] for what counts).
 *
 * - Per host: at most [maxInFlightPerHost] attempts at once; after [maxFailures] failures within
 *   [windowMs] the host is refused for [blockMs], and its count starts afresh.
 * - Globally: more than [globalMaxFailures] failures within [windowMs] from any hosts refuse
 *   everyone for [blockMs]. Attempts in flight reserve that budget, so a parallel burst cannot
 *   overshoot it.
 * - At most [maxHosts] hosts are tracked; the least recently added idle one is forgotten first.
 *
 * [clockMs] is a monotonic clock in milliseconds. Thread-safe.
 */
@OptIn(ExperimentalAtomicApi::class)
class PairingThrottle(
    private val maxFailures: Int = 3,
    private val globalMaxFailures: Int = 10,
    private val windowMs: Long = 60_000,
    private val blockMs: Long = 60_000,
    private val maxInFlightPerHost: Int = 1,
    private val maxHosts: Int = 1024,
    private val clockMs: () -> Long = { clockOrigin.elapsedNow().inWholeMilliseconds },
) {
    private class Window {
        val failures = ArrayDeque<Long>()
        var blockedUntil: Long? = null
        var inFlight = 0

        /** Drops failures that left the window and a block that ended. */
        fun prune(now: Long, windowMs: Long) {
            while (failures.isNotEmpty() && now - failures.first() >= windowMs) failures.removeFirst()
            if (blockedUntil?.let { now >= it } == true) blockedUntil = null
        }

        val idle: Boolean get() = failures.isEmpty() && blockedUntil == null && inFlight == 0
    }

    private val global = Window()
    private val hosts = LinkedHashMap<String, Window>() // Insertion order: oldest first.

    /** Guards all state. Held only for short, non-suspending sections, so spinning is cheap. */
    private val busy = AtomicBoolean(false)

    private inline fun <T> locked(block: () -> T): T {
        while (true) {
            if (busy.compareAndSet(false, true)) break
        }
        try {
            return block()
        } finally {
            busy.store(false)
        }
    }

    /** Number of hosts currently tracked (for tests). */
    val trackedHosts: Int get() = locked { hosts.size }

    /** Reserves a slot for an attempt from [host], or returns false if it must be refused. */
    fun tryAcquire(host: String): Boolean = locked {
        val now = clockMs()
        prune(now)
        if (global.blockedUntil != null) return@locked false
        if (global.failures.size + global.inFlight > globalMaxFailures) return@locked false
        val state = hosts[host]
        if (state != null && (state.blockedUntil != null || state.inFlight >= maxInFlightPerHost)) return@locked false
        (state ?: newHost(host)).inFlight++
        global.inFlight++
        true
    }

    /** Returns the slot taken by [tryAcquire]; [failed] attempts count toward the limits. */
    fun release(host: String, failed: Boolean): Unit = locked {
        val now = clockMs()
        prune(now)
        global.inFlight--
        val state = hosts[host]?.also { it.inFlight-- }
        if (!failed) return@locked
        record(global, globalMaxFailures + 1, now)
        if (state != null) record(state, maxFailures, now)
    }

    /** Adds a failure to [w]; reaching [limit] failures blocks it and starts the count afresh. */
    private fun record(w: Window, limit: Int, now: Long) {
        if (w.blockedUntil != null) return // Already blocked; the block is not extended.
        w.failures.addLast(now)
        if (w.failures.size >= limit) {
            w.failures.clear()
            w.blockedUntil = now + blockMs
        }
    }

    private fun newHost(host: String): Window {
        if (hosts.size >= maxHosts) {
            // Forget the oldest host not in flight (an in-flight one must find its entry on release).
            val it = hosts.values.iterator()
            while (it.hasNext()) {
                if (it.next().inFlight == 0) {
                    it.remove()
                    break
                }
            }
        }
        return Window().also { hosts[host] = it }
    }

    private fun prune(now: Long) {
        global.prune(now, windowMs)
        val it = hosts.values.iterator()
        while (it.hasNext()) {
            val state = it.next()
            state.prune(now, windowMs)
            if (state.idle) it.remove()
        }
    }
}
