package com.aslan.mersal.ui

import com.aslan.mersal.i18n.AppLocale
import com.aslan.mersal.i18n.Strings
import com.aslan.mersal.node.NodeController
import com.aslan.mersal.node.NodeEvent
import com.aslan.mersal.platform.FileAction
import com.aslan.mersal.platform.FilePicker
import com.aslan.mersal.platform.PlatformActions
import com.aslan.mersal.transfer.OutgoingItem
import com.aslan.mersal.node.NearbyDevice
import com.aslan.mersal.transfer.ReceivedItem
import com.aslan.mersal.node.SendProgress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlin.time.Clock

/** The most thread entries kept (all devices together); the oldest go first. */
const val MAX_HISTORY = 500

/** The OFFER must fit in one 64 KB frame; text beyond this is refused. */
const val MAX_TEXT_CHARS = 16_000
const val MAX_OPEN_URL = 2048

private val URL_REGEX = Regex("""^https?://[^\s/$.?#][^\s]*$""", RegexOption.IGNORE_CASE)

/** A running send: to [peerName] ([deviceId]), [percent] of its file bytes done (null when it has none). */
data class SendStatus(val peerName: String, val percent: Int?, val deviceId: String = "")

/**
 * Plain presentation state holder shared by all platforms.
 * Create it outside composition with an app-lifetime scope, before the node starts, so no event is missed.
 * Messages are worded by [strings] (the current UI language) when they are reported.
 */
class MersalViewModel(
    val controller: NodeController,
    private val actions: PlatformActions,
    scope: CoroutineScope,
    private val strings: () -> Strings = { AppLocale.strings },
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    private val _entries = MutableStateFlow<List<ThreadEntry>>(emptyList())

    /**
     * Every device's thread together, oldest first, at most [MAX_HISTORY]. Kept for this run of the
     * app only.
     */
    val entries: StateFlow<List<ThreadEntry>> = _entries.asStateFlow()

    private val _selected = MutableStateFlow<String?>(null)

    /** The device whose thread is open, or null. */
    val selected: StateFlow<String?> = _selected.asStateFlow()

    /** Per device, the id of the newest entry its thread was open for. */
    private val readUpTo = MutableStateFlow<Map<String, Long>>(emptyMap())

    /** Every device seen nearby this session, as last seen (name, platform, paired). */
    private val known: StateFlow<Map<String, NearbyDevice>> = controller.nearby
        .runningFold(emptyMap<String, NearbyDevice>()) { seen, now -> seen + now.associateBy { it.deviceId } }
        .stateIn(scope, SharingStarted.Eagerly, controller.nearby.value.associateBy { it.deviceId })

    /** The device list: see [deviceSummaries]. */
    val devices: StateFlow<List<DeviceSummary>> =
        combine(controller.nearby, known, _entries, readUpTo) { nearby, known, entries, read ->
            deviceSummaries(nearby, known, entries, read)
        }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    private val _messages = MutableStateFlow<String?>(null)

    /** The latest error, or null. */
    val messages: StateFlow<String?> = _messages.asStateFlow()

    private val _info = MutableStateFlow<String?>(null)

    /** The latest informational message (e.g. "Sent 2 items to X"), or null. Separate from errors. */
    val info: StateFlow<String?> = _info.asStateFlow()

    /** One entry per running send, oldest first; empty when nothing is being sent. */
    val sendStatus: StateFlow<List<SendStatus>> = controller.activeSends
        .map { sends -> sends.map(::sendStatusOf) }
        .stateIn(scope, SharingStarted.Eagerly, controller.activeSends.value.map(::sendStatusOf))

    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            controller.events.collect { event ->
                // No single event's handling may end the collector.
                try {
                    handle(event)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    reportError(strings().couldntHandleEvent(e.message ?: e::class.simpleName.orEmpty()))
                }
            }
        }
    }

    private fun handle(event: NodeEvent) {
        when (event) {
            is NodeEvent.Received -> {
                val item = event.item
                add(event.deviceId, event.from, Direction.In, item.toContent())
                if (item is ReceivedItem.Text) {
                    try {
                        actions.copyToClipboard(item.text)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        reportError(strings().couldntCopy(e.message ?: e::class.simpleName.orEmpty()))
                    }
                }
            }
            is NodeEvent.Error -> reportError(strings().nodeError(event.error))
            is NodeEvent.Sent -> reportInfo(strings().sentItems(event.count, event.to))
            is NodeEvent.Paired -> reportInfo(strings().pairedWith(event.name))
        }
    }

    /** Opens [deviceId]'s thread (null: none), marking it read. */
    fun select(deviceId: String?) {
        _selected.value = deviceId
        if (deviceId != null) markRead(deviceId)
    }

    private fun markRead(deviceId: String) {
        val newest = _entries.value.lastOrNull { it.deviceId == deviceId }?.id ?: return
        readUpTo.update { it + (deviceId to newest) }
    }

    /** Adds an entry to [deviceId]'s thread and returns its id. */
    private fun add(
        deviceId: String,
        peerName: String,
        direction: Direction,
        content: EntryContent,
        delivery: Delivery? = null,
    ): Long {
        var id = 0L
        _entries.update {
            // The newest entry is never the one dropped, so ids keep growing.
            id = (it.lastOrNull()?.id ?: 0L) + 1
            (it + ThreadEntry(id, deviceId, peerName, direction, content, now(), delivery)).takeLast(MAX_HISTORY)
        }
        if (_selected.value == deviceId) markRead(deviceId)
        return id
    }

    private fun setDelivery(id: Long, delivery: Delivery) {
        _entries.update { list -> list.map { if (it.id == id) it.copy(delivery = delivery) else it } }
    }

    /** Sends [items] to [deviceId], showing them in its thread as [content] until the outcome is known. */
    private fun sendTracked(deviceId: String, items: List<OutgoingItem>, content: EntryContent) {
        val name = devices.value.firstOrNull { it.deviceId == deviceId }?.name
            ?: controller.nearby.value.firstOrNull { it.deviceId == deviceId }?.name
            ?: deviceId
        val id = add(deviceId, name, Direction.Out, content, Delivery.Sending)
        controller.send(deviceId, items) { delivered -> setDelivery(id, if (delivered) Delivery.Delivered else Delivery.Failed) }
    }

    fun dismissMessage() {
        _messages.value = null
    }

    fun dismissInfo() {
        _info.value = null
    }

    /** Shows [message], which should come from [Strings] (its arguments are made display-safe there). */
    fun reportInfo(message: String) {
        _info.value = displayMessage(message, 200)
    }

    /** Shows [message], which should come from [Strings] (its arguments are made display-safe there). */
    fun reportError(message: String) {
        _messages.value = displayMessage(message, 200)
    }

    fun sendFiles(deviceId: String, picker: FilePicker) {
        picker.pick { items -> if (items.isNotEmpty()) sendTracked(deviceId, items, contentOf(items)) }
    }

    fun sendText(deviceId: String, text: String) {
        val t = text.trim()
        if (t.isEmpty()) return
        if (t.length > MAX_TEXT_CHARS) {
            _messages.value = strings().textTooLong(MAX_TEXT_CHARS)
            return
        }
        if (URL_REGEX.matches(t)) {
            sendTracked(deviceId, listOf(OutgoingItem.Link(t)), EntryContent.Link(t))
        } else {
            sendTracked(deviceId, listOf(OutgoingItem.Text(t)), EntryContent.Text(t))
        }
    }

    /** Only plain http(s) URLs with a host, free of control/bidi chars and of sane length, may be opened. */
    fun canOpen(url: String): Boolean =
        url.length <= MAX_OPEN_URL && URL_REGEX.matches(url) && displaySafe(url, Int.MAX_VALUE) == url

    fun openLink(url: String) {
        if (!canOpen(url)) {
            reportError(strings().refuseLink)
            return
        }
        try {
            actions.openLink(url)
        } catch (e: Exception) {
            reportError(strings().couldntOpenLink(e.message ?: e::class.simpleName.orEmpty()))
        }
    }

    /** Label for [revealFile]'s button. */
    val revealFileLabel: String get() = actions.revealFileLabel

    fun fileActions(path: String): List<FileAction> = actions.fileActions(path)

    fun revealFile(path: String) {
        try {
            actions.revealFile(path)
        } catch (e: Exception) {
            reportError(strings().couldntShowFile(e.message ?: e::class.simpleName.orEmpty()))
        }
    }
}

/** How a send of [items] shows in its thread: its files, else its first text or link. */
private fun contentOf(items: List<OutgoingItem>): EntryContent {
    val files = items.filterIsInstance<OutgoingItem.File>()
    if (files.isNotEmpty()) return EntryContent.Files(files.map { FileRef(it.name, it.size) })
    return when (val first = items.first()) {
        is OutgoingItem.Text -> EntryContent.Text(first.text)
        is OutgoingItem.Link -> EntryContent.Link(first.url)
        is OutgoingItem.File -> error("unreachable")
    }
}

/** The percentage is left out when there are no file bytes. */
private fun sendStatusOf(p: SendProgress): SendStatus {
    if (p.totalBytes <= 0) return SendStatus(p.peerName, null, p.deviceId)
    return SendStatus(p.peerName, (p.sentBytes.coerceIn(0, p.totalBytes) * 100 / p.totalBytes).toInt(), p.deviceId)
}
