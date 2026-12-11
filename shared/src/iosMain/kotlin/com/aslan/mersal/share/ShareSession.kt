package com.aslan.mersal.share

import com.aslan.mersal.discovery.Discovery
import com.aslan.mersal.discovery.PeerEndpoint
import com.aslan.mersal.i18n.ShareLocale
import com.aslan.mersal.node.IosNodePlatform
import com.aslan.mersal.node.MersalNode
import com.aslan.mersal.node.NodeEvent
import com.aslan.mersal.node.NodeMode
import com.aslan.mersal.platform.IosIdentity
import com.aslan.mersal.platform.IosKeyStore
import com.aslan.mersal.platform.KeychainException
import com.aslan.mersal.platform.KeychainKeyStore
import com.aslan.mersal.platform.iosOutgoingFile
import com.aslan.mersal.platform.isStorageReady
import com.aslan.mersal.platform.migrationMarkerPath
import com.aslan.mersal.platform.nwLog
import com.aslan.mersal.platform.sharedKeychainGroup
import com.aslan.mersal.platform.sharedStateDir
import com.aslan.mersal.transfer.OutgoingItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.UIKit.UIDevice
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/** A paired device that is nearby now, as the share sheet lists it. */
data class ShareDevice(val deviceId: String, val name: String, val platform: String)

/**
 * Something to send from the share sheet. From Swift, build them with the companion's [fileItem],
 * [textItem] and [linkItem] (or `ShareItem.File(path:name:mime:)` etc.).
 */
sealed class ShareItem {
    /** The file at [path], streamed from disk; sent as [name] ([mime] null: guessed from [path]'s extension). */
    class File(val path: String, val name: String, val mime: String?) : ShareItem()

    class Text(val text: String) : ShareItem()

    class Link(val url: String) : ShareItem()

    companion object {
        fun fileItem(path: String, name: String, mime: String?): ShareItem = File(path, name, mime)

        fun textItem(text: String): ShareItem = Text(text)

        fun linkItem(url: String): ShareItem = Link(url)
    }
}

/**
 * What [ShareSession.start] found. [NeedsSetup] means the user has to open the Mersal app first (it
 * has not set up or finished moving its storage to where the extension can read it); [Failed] is
 * any other error. (Not named "Error", which would clash with kotlin.Error.)
 */
sealed class ShareState {
    /** Started: devices are being looked for, and [ShareSession.send] works. */
    data object Ready : ShareState()

    class NeedsSetup(val message: String) : ShareState()

    class Failed(val message: String) : ShareState()
}

/** Stops a callback registration; idempotent. */
interface Cancellable {
    fun cancel()
}

/**
 * Where the session finds the app's shared state: the state dir (trust.json, settings.json, the
 * storage-ready flag and the migration marker) and a way to load the existing identity, which must
 * never create one.
 */
internal class ShareStorage(val stateDir: String, val loadIdentity: () -> IosIdentity?) {
    companion object {
        /** The App Group dir and the identity in the shared keychain group; null if either is unavailable. */
        fun shared(): ShareStorage? {
            val dir = sharedStateDir() ?: return null
            val group = sharedKeychainGroup() ?: return null
            return ShareStorage(dir) { KeychainKeyStore(accessGroup = group).loadExisting() }
        }
    }
}

/**
 * The share extension's sending side: a [NodeMode.SendOnly] [MersalNode] on the app's shared
 * identity and pairings, browsing for nearby devices (it never listens, advertises, pairs or writes
 * state). The API is for Swift: no Flow or suspend, every callback runs on the main queue, and an
 * exception thrown by a callback is logged, never propagated.
 *
 * Use: construct it on the main thread, [start], then [observeDevices] and [send]. Always [close]
 * it when the extension finishes: the session holds the Swift callbacks (and whatever they capture,
 * e.g. the view model) until then. After [close], nothing starts and no callback is called any more.
 *
 * [start] reports exactly one [ShareState]. It is [ShareState.NeedsSetup] (message [SETUP_MESSAGE])
 * while the app has not marked the shared storage ready, while a keychain migration is pending (the
 * keychain is not touched then), or when there is no identity in the shared keychain group yet. The
 * identity is only ever loaded, never created, and nothing is migrated here.
 */
@OptIn(ExperimentalAtomicApi::class, ExperimentalCoroutinesApi::class)
class ShareSession internal constructor(
    private val locate: () -> ShareStorage?,
    private val discoveryFor: (IosNodePlatform) -> Discovery,
    private val deviceName: String,
    private val manualPeer: PeerEndpoint?,
) {
    /** For the share extension: the App Group's state and the shared keychain group, Bonjour browsing. */
    constructor() : this({ ShareStorage.shared() }, { it.discovery() }, UIDevice.currentDevice.name, null)

    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e -> nwLog("share session: $e") },
    )
    private val started = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)

    /** The started node, until [close] takes it to stop it. */
    private val node = MutableStateFlow<MersalNode?>(null)

    /** The send in flight, if any. */
    private val sendJob = AtomicReference<Job?>(null)

    /** The [start] work, which [close] lets finish before it stops the node. */
    private val startJob = AtomicReference<Job?>(null)

    /**
     * Opens the shared state and starts browsing; reports the outcome once through [onState]. Only
     * the first call does anything: later calls, and calls after [close], are no-ops.
     */
    fun start(onState: (ShareState) -> Unit) {
        if (closed.load() || !started.compareAndSet(false, true)) return
        startJob.store(scope.launch {
            val state = try {
                open()
            } catch (e: CancellationException) {
                throw e
            } catch (e: KeychainException) {
                ShareState.Failed(ShareLocale.strings().keychainRefusedLoad(e.status.toString()))
            } catch (e: Exception) {
                ShareState.Failed(ShareLocale.strings().couldNotStart(e.message ?: e::class.simpleName.orEmpty()))
            }
            deliver { onState(state) }
        })
    }

    private suspend fun open(): ShareState {
        val storage = locate() ?: return ShareState.Failed(ShareLocale.strings().sharedStorageUnavailable)
        val fm = NSFileManager.defaultManager
        // While the app moves the identity, the keychain must not be touched at all.
        if (fm.fileExistsAtPath(migrationMarkerPath(storage.stateDir))) return ShareState.NeedsSetup(ShareLocale.strings().openAppToFinishSetup)
        if (!isStorageReady(storage.stateDir)) return ShareState.NeedsSetup(ShareLocale.strings().openAppToFinishSetup)
        val identity = storage.loadIdentity() ?: return ShareState.NeedsSetup(ShareLocale.strings().openAppToFinishSetup)
        val platform = IosNodePlatform(
            stateDir = storage.stateDir,
            saveDir = NSTemporaryDirectory(), // Never used: a send-only node receives nothing.
            keyStore = LoadedIdentity(identity),
        )
        val n = MersalNode(platform, "ios", deviceName, discoveryFor(platform), scope, mode = NodeMode.SendOnly)
        manualPeer?.let(n::addManualPeer)
        try {
            n.start()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            stopQuietly(n)
            throw e
        }
        node.value = n
        // close() may have looked for the node before it was set: whoever takes it stops it.
        if (closed.load() && node.compareAndSet(n, null)) stopQuietly(n)
        return ShareState.Ready
    }

    /**
     * Calls [callback] with the devices that are both paired and nearby, now and whenever that list
     * changes (an empty list until [start] has succeeded).
     */
    fun observeDevices(callback: (List<ShareDevice>) -> Unit): Cancellable {
        if (closed.load()) return NotObserving
        val active = AtomicBoolean(true)
        val job = scope.launch {
            node.flatMapLatest { it?.nearby ?: flowOf(emptyList()) }
                .map { list -> list.filter { it.paired }.map { ShareDevice(it.deviceId, it.name, it.platform) } }
                .distinctUntilChanged()
                .collect { devices -> deliver({ active.load() }) { callback(devices) } }
        }
        return object : Cancellable {
            override fun cancel() {
                active.store(false)
                job.cancel()
            }
        }
    }

    /**
     * Sends [items] to the paired device [deviceId]. [onProgress] gets the fraction (0..1) of file
     * bytes sent; [onDone] is called exactly once (unless the session is closed first): null on
     * success, else a message ([CANCELLED] after [cancel]). Files are streamed from disk, never read
     * into memory. One send at a time. After [close], nothing is sent and nothing is called.
     */
    fun send(deviceId: String, items: List<ShareItem>, onProgress: (Double) -> Unit, onDone: (String?) -> Unit) {
        if (closed.load()) return
        val n = node.value ?: return deliver { onDone(ShareLocale.strings().notReady) }
        var outcome: Outcome? = null // Set by the body if it ran to the end; read after completion.
        val job = scope.launch(start = CoroutineStart.LAZY) {
            outcome = try {
                Outcome(run(n, deviceId, items, onProgress))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Outcome(ShareLocale.strings().sendFailed(e.message ?: e::class.simpleName.orEmpty()))
            }
        }
        if (!sendJob.compareAndSet(null, job)) {
            job.cancel()
            return deliver { onDone(ShareLocale.strings().anotherSendInProgress) }
        }
        // Runs however the job ends, even if it is cancelled before its body ever runs.
        job.invokeOnCompletion { cause ->
            try {
                if (sendJob.load() === job) sendJob.store(null) // Only this send clears itself.
                val ended = outcome
                val message = when {
                    ended != null -> ended.message
                    cause is CancellationException -> CANCELLED
                    else -> ShareLocale.strings().sendFailed(cause?.toString() ?: ShareLocale.strings().unknownError) // e.g. a non-Exception Throwable
                }
                deliver { onDone(message) }
            } catch (e: Throwable) {
                nwLog("share session: send completion failed: $e")
            }
        }
        if (closed.load()) job.cancel() // close() ran meanwhile and may have missed this job.
        job.start()
    }

    /** How a send's body ended: [message] null is success. */
    private class Outcome(val message: String?)

    /** Sends; returns null on success, else the message for onDone. */
    private suspend fun run(n: MersalNode, deviceId: String, items: List<ShareItem>, onProgress: (Double) -> Unit): String? {
        if (items.isEmpty()) return ShareLocale.strings().nothingToSend
        val outgoing = items.map { item ->
            when (item) {
                is ShareItem.File -> outgoingFile(item) ?: return ShareLocale.strings().couldntRead(item.name.ifBlank { item.path })
                is ShareItem.Text -> OutgoingItem.Text(item.text)
                is ShareItem.Link -> OutgoingItem.Link(item.url)
            }
        }
        var reported = -1.0
        val outcome = n.sendAndAwait(deviceId, outgoing) { sent, total ->
            val fraction = if (total > 0) sent.toDouble() / total else 0.0
            // At most ~100 updates: each one is a main-queue dispatch.
            if (fraction - reported >= 0.01 || (fraction == 1.0 && reported < 1.0)) {
                reported = fraction
                deliver { onProgress(fraction) }
            }
        }
        return when (outcome) {
            is NodeEvent.Sent -> {
                if (reported < 1.0) deliver { onProgress(1.0) }
                null
            }
            is NodeEvent.Error -> ShareLocale.strings().nodeError(outcome.error)
            else -> "Unexpected result: $outcome"
        }
    }

    /** Cancels the send in flight, if any: its connection is closed, and onDone gets [CANCELLED]. */
    fun cancel() {
        sendJob.load()?.cancel()
    }

    /**
     * Cancels any send and stops the node, without blocking the caller (the stop runs in the
     * background). Idempotent; no callback is called afterwards.
     */
    fun close() {
        if (!closed.compareAndSet(false, true)) return
        cancel()
        CoroutineScope(Dispatchers.IO + CoroutineExceptionHandler { _, e -> nwLog("share session stop: $e") }).launch {
            startJob.load()?.join() // A start in progress finishes first (its state is not delivered).
            node.getAndUpdate { null }?.let { stopQuietly(it) } // Stops browsing; a send was cancelled above.
            scope.cancel()
        }
    }

    private suspend fun stopQuietly(n: MersalNode) {
        try {
            n.stop()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            nwLog("share session: stopping the node failed: $e")
        }
    }

    /** Runs [block] on the main queue unless the session is closed (or [stillWanted] is false) by then. */
    private fun deliver(stillWanted: () -> Boolean = { true }, block: () -> Unit) {
        dispatch_async(dispatch_get_main_queue()) {
            if (closed.load() || !stillWanted()) return@dispatch_async
            try {
                block()
            } catch (e: Throwable) {
                nwLog("share session callback threw: $e")
            }
        }
    }

    companion object {
        /** [start]'s [ShareState.NeedsSetup] message in English (it is worded in the app's language). */
        const val SETUP_MESSAGE = "Open Mersal to finish setup."

        /** [send]'s onDone message after [cancel]. */
        const val CANCELLED = "Cancelled"
    }
}

/** What [ShareSession.observeDevices] returns after close: there is nothing to stop. */
private object NotObserving : Cancellable {
    override fun cancel() = Unit
}

/** A key store that hands out an identity already loaded; it never creates one. */
private class LoadedIdentity(private val identity: IosIdentity) : IosKeyStore {
    override fun loadOrCreate(): IosIdentity = identity
}

/** [item] as a streamed file, under its own name; null if it cannot be read. */
private fun outgoingFile(item: ShareItem.File): OutgoingItem.File? = try {
    val file = iosOutgoingFile(item.path, item.mime)
    if (item.name.isBlank()) file else file.copy(name = item.name)
} catch (e: Exception) {
    null
}
