package com.aslan.mersal.platform

import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Limits that keep untrusted LAN peers from tying up the node.
 *
 * @property idleTimeout longest wait for any single send or receive on a connection.
 * @property decisionTimeout longest wait for a receive that runs while a user is deciding
 *   (marked with [com.aslan.mersal.protocol.AwaitingUserDecision]).
 * @property maxConnections most incoming connections served at once; more are closed on accept.
 * @property maxConnectionsPerHost most incoming connections served at once from one remote IP.
 */
data class ConnectionLimits(
    val idleTimeout: Duration = 60.seconds,
    val decisionTimeout: Duration = 10.minutes,
    val maxConnections: Int = 32,
    val maxConnectionsPerHost: Int = 4,
)
