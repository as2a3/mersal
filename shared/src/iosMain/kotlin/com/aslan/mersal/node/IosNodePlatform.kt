package com.aslan.mersal.node

import com.aslan.mersal.discovery.NwDiscovery
import com.aslan.mersal.platform.ConnectionLimits
import com.aslan.mersal.platform.IosDirectoryFileSink
import com.aslan.mersal.platform.IosKeyStore
import com.aslan.mersal.platform.IosListener
import com.aslan.mersal.platform.IosTextStorage
import com.aslan.mersal.platform.IosTlsTransport
import com.aslan.mersal.platform.SecureConnection
import com.aslan.mersal.platform.SecureTransport
import com.aslan.mersal.transfer.FileSink
import com.aslan.mersal.trust.TextStorage
import kotlin.concurrent.Volatile

/**
 * Files under [stateDir] (`trust.json`, `settings.json`), received files in [saveDir], the identity
 * from [keyStore], and an [IosTlsTransport] that obeys [limits].
 *
 * [MersalNode] keeps its listener private, but [NwDiscovery] advertises on it; so the transport is
 * wrapped to remember the [IosListener] it returns, and [discovery] reads it from there. (MersalNode
 * calls `listen` before it starts discovery.)
 */
class IosNodePlatform(
    private val stateDir: String,
    private val saveDir: String,
    private val keyStore: IosKeyStore,
    private val limits: ConnectionLimits = ConnectionLimits(),
) : NodePlatform {
    @Volatile
    private var listener: IosListener? = null

    override suspend fun loadIdentity(): NodeIdentity {
        val identity = keyStore.loadOrCreate()
        return NodeIdentity(identity.deviceId, ListenerCapturingTransport(IosTlsTransport(identity, limits)))
    }

    override fun trustStorage(): TextStorage = IosTextStorage("$stateDir/trust.json")

    override fun settingsStorage(): TextStorage = IosTextStorage("$stateDir/settings.json")

    override fun fileSink(): FileSink = IosDirectoryFileSink(saveDir)

    /** Bonjour discovery advertising on this platform's listener; start it only after the node has listened. */
    fun discovery(): NwDiscovery = NwDiscovery { listener }

    private inner class ListenerCapturingTransport(private val delegate: IosTlsTransport) : SecureTransport by delegate {
        override suspend fun listen(port: Int, onConnection: suspend (SecureConnection) -> Unit): IosListener =
            delegate.listen(port, onConnection).also { listener = it }
    }
}
