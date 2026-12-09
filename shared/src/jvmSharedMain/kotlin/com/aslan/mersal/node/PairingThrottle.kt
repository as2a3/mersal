package com.aslan.mersal.node

/**
 * Limits failed incoming pairing attempts per remote host: after [maxFailures] failures within
 * [windowMs], the host is blocked for [blockMs] and its failure count starts afresh. A failure
 * is an attempt that ended before the confirm phase, i.e. without a prompt the local user saw;
 * see [IncomingHandler]. [clockMs] is a monotonic clock in milliseconds. Thread-safe.
 */
internal class PairingThrottle(
    private val maxFailures: Int = 3,
    private val windowMs: Long = 60_000,
    private val blockMs: Long = 60_000,
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private class HostState {
        val failures = ArrayDeque<Long>()
        var blockedUntil: Long? = null
    }

    private val hosts = HashMap<String, HostState>()

    @Synchronized
    fun isBlocked(host: String): Boolean {
        val now = clockMs()
        prune(now)
        return hosts[host]?.blockedUntil != null
    }

    @Synchronized
    fun recordFailure(host: String) {
        val now = clockMs()
        prune(now)
        val state = hosts.getOrPut(host) { HostState() }
        if (state.blockedUntil != null) return // Already refused; the block is not extended.
        state.failures.addLast(now)
        if (state.failures.size >= maxFailures) {
            state.failures.clear()
            state.blockedUntil = now + blockMs
        }
    }

    /** Drops failures that left the window and blocks that ended; forgets hosts with neither. */
    private fun prune(now: Long) {
        val it = hosts.values.iterator()
        while (it.hasNext()) {
            val state = it.next()
            while (state.failures.isNotEmpty() && now - state.failures.first() >= windowMs) state.failures.removeFirst()
            if (state.blockedUntil?.let { now >= it } == true) state.blockedUntil = null
            if (state.failures.isEmpty() && state.blockedUntil == null) it.remove()
        }
    }
}
