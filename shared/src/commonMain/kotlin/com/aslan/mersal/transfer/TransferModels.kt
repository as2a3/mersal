package com.aslan.mersal.transfer

import com.aslan.mersal.protocol.Hello
import kotlinx.io.Buffer
import kotlinx.io.Sink
import kotlinx.io.Source
import kotlinx.io.readByteArray

sealed interface OutgoingItem {
    /** [open] is called once, when the item is streamed; the session closes the returned Source. */
    data class File(val name: String, val size: Long, val mime: String, val open: () -> Source) : OutgoingItem

    data class Text(val text: String) : OutgoingItem

    data class Link(val url: String) : OutgoingItem
}

/** Where received files go: written to a temp name, then committed under a final name or discarded. */
interface FileSink {
    fun exists(name: String): Boolean

    fun openTemp(name: String): Sink

    /** Moves the finished temp file to [finalName]; returns the saved path. */
    fun commit(tempName: String, finalName: String): String

    fun discard(tempName: String)
}

/** In-memory [FileSink] for tests. Not thread-safe. Paths are the final names. */
class MemoryFileSink : FileSink {
    private val committed = LinkedHashMap<String, ByteArray>()
    private val open = LinkedHashMap<String, Buffer>()

    /** Committed files by name. */
    val files: Map<String, ByteArray> get() = committed.toMap()

    /** Temp names that were opened and neither committed nor discarded. */
    val temps: Set<String> get() = open.keys.toSet()

    /** Adds an existing file (e.g. to test name collisions). */
    fun put(name: String, bytes: ByteArray) {
        committed[name] = bytes.copyOf()
    }

    override fun exists(name: String): Boolean = name in committed || name in open

    override fun openTemp(name: String): Sink = Buffer().also { open[name] = it }

    override fun commit(tempName: String, finalName: String): String {
        val buffer = open.remove(tempName) ?: error("No open temp file $tempName")
        committed[finalName] = buffer.readByteArray()
        return finalName
    }

    override fun discard(tempName: String) {
        open.remove(tempName)
    }
}

sealed interface ReceivedItem {
    data class File(val path: String, val name: String, val size: Long) : ReceivedItem

    data class Text(val text: String) : ReceivedItem

    data class Link(val url: String) : ReceivedItem
}

enum class ReceivePolicy { ASK, ONLY_MY_DEVICES }

/** The local answer to an offer: accept it, decline it, or refuse it as busy (another offer is pending). */
enum class OfferDecision { ACCEPT, DECLINE, BUSY }

sealed interface TransferResult {
    data class Sent(val count: Int) : TransferResult

    data class Received(val from: Hello, val items: List<ReceivedItem>) : TransferResult

    /** reason is the receiver's REJECT reason: "declined", "untrusted" or "busy". */
    data class Rejected(val reason: String) : TransferResult

    /** reason is one of "integrity", "disconnected", "protocol", "version". */
    data class Failed(val reason: String) : TransferResult
}
