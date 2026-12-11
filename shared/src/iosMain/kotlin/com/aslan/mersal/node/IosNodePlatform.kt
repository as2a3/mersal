package com.aslan.mersal.node

import com.aslan.mersal.discovery.NwDiscovery
import com.aslan.mersal.platform.ConnectionLimits
import com.aslan.mersal.platform.IosDirectoryFileSink
import com.aslan.mersal.platform.IosKeyStore
import com.aslan.mersal.platform.IosListener
import com.aslan.mersal.platform.IosTextStorage
import com.aslan.mersal.platform.DEFAULT_DRAIN_BACKSTOP
import com.aslan.mersal.platform.IosTlsTransport
import com.aslan.mersal.platform.Listener
import com.aslan.mersal.platform.SecureConnection
import com.aslan.mersal.platform.SecureTransport
import com.aslan.mersal.platform.nwLog
import com.aslan.mersal.transfer.FileSink
import com.aslan.mersal.trust.TextStorage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.IO
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import platform.Foundation.NSLock
import kotlin.concurrent.Volatile
import kotlin.time.Duration.Companion.seconds
import platform.Security.tls_protocol_version_TLSv13

/**
 * Files under [stateDir] (`trust.json`, `settings.json`), received files in [saveDir], the identity
 * from [keyStore], and an [IosTlsTransport] that obeys [limits].
 *
 * [MersalNode] keeps its listener private, but [NwDiscovery] advertises on it, and iOS may kill it:
 * the transport is wrapped so that `listen` returns a self-healing [Listener]. It remembers the
 * current [IosListener] (which [discovery] advertises on) and, when that listener fails (e.g. iOS
 * reclaimed its socket while the app was suspended), listens again with the same connection handler
 * — on the same port if it is free, else on a new one — retrying every 2 s until it
 * succeeds or is closed, and then moves the advert to the new listener. (MersalNode calls `listen`
 * before it starts discovery.)
 */
class IosNodePlatform internal constructor(
    private val stateDir: String,
    private val saveDir: String,
    private val keyStore: IosKeyStore,
    private val limits: ConnectionLimits,
    /** Address to listen on; null (the app) means all interfaces. Tests dial 127.0.0.1 and pass it. */
    private val listenHost: String?,
    /** Builds the sink for each receive session; null means [saveDir]. */
    private val fileSinkFactory: (() -> FileSink)? = null,
) : NodePlatform {
    constructor(
        stateDir: String,
        saveDir: String,
        keyStore: IosKeyStore,
        limits: ConnectionLimits = ConnectionLimits(),
        fileSinkFactory: (() -> FileSink)? = null,
    ) : this(stateDir, saveDir, keyStore, limits, listenHost = null, fileSinkFactory = fileSinkFactory)

    @Volatile
    private var healing: HealingListener? = null

    @Volatile
    private var discovery: NwDiscovery? = null

    /** The listener currently in use, if listening. */
    internal val currentListener: IosListener? get() = healing?.current

    override suspend fun loadIdentity(): NodeIdentity {
        val identity = keyStore.loadOrCreate()
        return NodeIdentity(identity.deviceId, HealingTransport(IosTlsTransport(identity, limits, tls_protocol_version_TLSv13, DEFAULT_DRAIN_BACKSTOP, listenHost)))
    }

    override fun trustStorage(): TextStorage = IosTextStorage("$stateDir/trust.json")

    override fun settingsStorage(): TextStorage = IosTextStorage("$stateDir/settings.json")

    override fun fileSink(): FileSink = fileSinkFactory?.invoke() ?: IosDirectoryFileSink(saveDir)

    /**
     * Bonjour discovery advertising on this platform's current listener (start it only after the node
     * has listened). Create it once: a replaced listener is reported to the last one created.
     */
    fun discovery(): NwDiscovery = NwDiscovery { currentListener }.also { discovery = it }

    private inner class HealingTransport(private val delegate: IosTlsTransport) : SecureTransport by delegate {
        override suspend fun listen(port: Int, onConnection: suspend (SecureConnection) -> Unit): Listener {
            val first = delegate.listen(port, onConnection)
            return HealingListener(delegate, first, onConnection).also { healing = it }
        }
    }

    /** The [Listener] given to [MersalNode]: stable, while the [IosListener] behind it may be replaced. */
    private inner class HealingListener(
        private val transport: IosTlsTransport,
        first: IosListener,
        private val onConnection: suspend (SecureConnection) -> Unit,
    ) : Listener {
        private val lock = NSLock()
        private var closed = false
        private val scope = CoroutineScope(
            SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e -> nwLog("listener watcher: $e") },
        )

        @Volatile
        var current: IosListener = first
            private set

        override val port: Int get() = current.port

        init {
            scope.launch { watch(first) }
        }

        /** Waits until [listener] fails, then replaces it (and watches the replacement). */
        private suspend fun watch(listener: IosListener) {
            listener.failed.first { it }
            listener.close()
            val replacement = relisten(listener.port)
            val swapped = locked {
                if (!closed) current = replacement
                !closed
            }
            if (!swapped) return replacement.close()
            nwLog("listener replaced: port ${listener.port} -> ${replacement.port}")
            try {
                discovery?.listenerChanged()
            } catch (e: Exception) {
                // Keep watching: the new listener accepts connections even if it is not advertised.
                nwLog("could not move the advert to port ${replacement.port}: ${e.message ?: e}")
            }
            watch(replacement)
        }

        private suspend fun relisten(previousPort: Int): IosListener {
            while (true) {
                for (port in listOf(previousPort, 0)) {
                    try {
                        return transport.listen(port, onConnection)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        nwLog("relisten on port $port failed: ${e.message}")
                    }
                }
                delay(RELISTEN_DELAY)
            }
        }

        override fun close() {
            locked { closed = true }
            scope.cancel()
            current.close()
        }

        private inline fun <T> locked(block: () -> T): T {
            lock.lock()
            try {
                return block()
            } finally {
                lock.unlock()
            }
        }
    }

    private companion object {
        val RELISTEN_DELAY = 2.seconds
    }
}
