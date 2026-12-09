package com.aslan.mersal.node

import com.aslan.mersal.discovery.Discovery
import com.aslan.mersal.platform.ConnectionLimits
import kotlinx.coroutines.CoroutineScope
import java.io.File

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
): MersalNode = MersalNode(JvmNodePlatform(dataDir, saveDir, limits), platform, defaultName, discovery, scope, limits)
