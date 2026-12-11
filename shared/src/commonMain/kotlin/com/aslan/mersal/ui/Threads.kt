package com.aslan.mersal.ui

import com.aslan.mersal.node.NearbyDevice
import com.aslan.mersal.transfer.ReceivedItem

/** Who an entry came from: the other device ([In]) or this one ([Out]). */
enum class Direction { In, Out }

/** How a send from this device ended up; null on received entries. */
enum class Delivery { Sending, Delivered, Failed }

/** A file in a thread. [path] is where a received file was saved; sent files have none. */
data class FileRef(val name: String, val size: Long, val path: String? = null)

sealed interface EntryContent {
    /** A received file is one entry; one send's files are one entry together. */
    data class Files(val files: List<FileRef>) : EntryContent

    data class Text(val text: String) : EntryContent

    data class Link(val url: String) : EntryContent
}

/** One message in a device's thread. [id]s grow over time; [atMillis] is the wall-clock time. */
data class ThreadEntry(
    val id: Long,
    val deviceId: String,
    val peerName: String,
    val direction: Direction,
    val content: EntryContent,
    val atMillis: Long,
    val delivery: Delivery? = null,
)

/**
 * A row in the device list. [nearby] is whether it can be reached now; [platform] and [paired] are
 * as last seen this session (null platform: never seen nearby, e.g. a stranger that sent once).
 */
data class DeviceSummary(
    val deviceId: String,
    val name: String,
    val platform: String?,
    val paired: Boolean,
    val nearby: Boolean,
    val last: ThreadEntry?,
    val unread: Int,
)

internal fun ReceivedItem.toContent(): EntryContent = when (this) {
    is ReceivedItem.File -> EntryContent.Files(listOf(FileRef(name, size, path)))
    is ReceivedItem.Text -> EntryContent.Text(text)
    is ReceivedItem.Link -> EntryContent.Link(url)
}

/**
 * The device list: every device that is paired or has a thread, most recent activity first (then by
 * name), followed by nearby devices that are neither (to pair with), by name.
 */
internal fun deviceSummaries(
    nearby: List<NearbyDevice>,
    known: Map<String, NearbyDevice>,
    entries: List<ThreadEntry>,
    readUpTo: Map<String, Long>,
): List<DeviceSummary> {
    val nearbyIds = nearby.mapTo(HashSet()) { it.deviceId }
    val byDevice = entries.groupBy { it.deviceId }
    val ids = LinkedHashSet<String>().apply {
        known.values.filter { it.paired }.forEach { add(it.deviceId) }
        addAll(byDevice.keys)
        nearby.forEach { add(it.deviceId) }
    }
    val rows = ids.map { id ->
        val seen = known[id]
        val thread = byDevice[id].orEmpty()
        val read = readUpTo[id] ?: 0L
        DeviceSummary(
            deviceId = id,
            name = seen?.name ?: thread.lastOrNull()?.peerName ?: id,
            platform = seen?.platform,
            paired = seen?.paired ?: false,
            nearby = id in nearbyIds,
            last = thread.lastOrNull(),
            unread = thread.count { it.direction == Direction.In && it.id > read },
        )
    }
    val (mine, others) = rows.partition { it.paired || it.last != null }
    return mine.sortedWith(compareByDescending<DeviceSummary> { it.last?.id ?: 0L }.thenBy { it.name.lowercase() }) +
        others.sortedBy { it.name.lowercase() }
}
