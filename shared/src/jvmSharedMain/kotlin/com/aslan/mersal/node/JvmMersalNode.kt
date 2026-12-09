package com.aslan.mersal.node

import com.aslan.mersal.discovery.Discovery
import com.aslan.mersal.platform.ConnectionLimits
import kotlinx.coroutines.CoroutineScope
import java.io.File
import java.net.InetAddress

/**
 * A [MersalNode] on [JvmNodePlatform]: persists `identity.p12`, `trust.json` and `settings.json`
 * under [dataDir]; received files go to [saveDir]. [platform] is the advertised platform name.
 */
fun MersalNode(
    dataDir: File,
    saveDir: File,
    platform: String,
    defaultName: String,
    discovery: Discovery,
    scope: CoroutineScope,
    limits: ConnectionLimits = ConnectionLimits(),
    /** Address to listen on; null (production) means all interfaces. Tests pass 127.0.0.1. */
    listenHost: InetAddress? = null,
): MersalNode = MersalNode(JvmNodePlatform(dataDir, saveDir, limits, listenHost), platform, defaultName, discovery, scope, limits)
