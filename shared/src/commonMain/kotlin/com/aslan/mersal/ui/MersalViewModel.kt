package com.aslan.mersal.ui

import com.aslan.mersal.node.NodeController
import com.aslan.mersal.node.NodeEvent
import com.aslan.mersal.platform.FileAction
import com.aslan.mersal.platform.FilePicker
import com.aslan.mersal.platform.PlatformActions
import com.aslan.mersal.transfer.OutgoingItem
import com.aslan.mersal.transfer.ReceivedItem
import com.aslan.mersal.node.SendProgress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

const val MAX_RECEIVED = 50

/** The OFFER must fit in one 64 KB frame; text beyond this is refused. */
const val MAX_TEXT_CHARS = 16_000
const val MAX_OPEN_URL = 2048

private val URL_REGEX = Regex("""^https?://[^\s/$.?#][^\s]*$""", RegexOption.IGNORE_CASE)

/**
 * Plain presentation state holder shared by all platforms.
 * Create it outside composition with an app-lifetime scope, before the node starts, so no event is missed.
 */
class MersalViewModel(
    val controller: NodeController,
    private val actions: PlatformActions,
    scope: CoroutineScope,
) {
    private val _received = MutableStateFlow<List<ReceivedItem>>(emptyList())

    /** Newest first, at most [MAX_RECEIVED]. */
    val received: StateFlow<List<ReceivedItem>> = _received.asStateFlow()

    private val _messages = MutableStateFlow<String?>(null)

    /** The latest error, or null. */
    val messages: StateFlow<String?> = _messages.asStateFlow()

    private val _info = MutableStateFlow<String?>(null)

    /** The latest informational message (e.g. "Sent 2 items to X"), or null. Separate from errors. */
    val info: StateFlow<String?> = _info.asStateFlow()

    /** One line per running send, e.g. "Sending to X… 42%"; empty when nothing is being sent. */
    val sendStatus: StateFlow<List<String>> = controller.activeSends
        .map { sends -> sends.map(::sendLine) }
        .stateIn(scope, SharingStarted.Eagerly, controller.activeSends.value.map(::sendLine))

    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            controller.events.collect { event ->
                // No single event's handling may end the collector.
                try {
                    handle(event)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    reportError("Couldn't handle event: ${e.message ?: e::class.simpleName}")
                }
            }
        }
    }

    private fun handle(event: NodeEvent) {
        when (event) {
            is NodeEvent.Received -> {
                val item = event.item
                _received.update { (listOf(item) + it).take(MAX_RECEIVED) }
                if (item is ReceivedItem.Text) {
                    try {
                        actions.copyToClipboard(item.text)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        reportError("Couldn't copy to clipboard: ${e.message ?: e::class.simpleName}")
                    }
                }
            }
            is NodeEvent.Error -> reportError(event.message)
            is NodeEvent.Sent -> {
                val items = if (event.count == 1) "1 item" else "${event.count} items"
                reportInfo("Sent $items to ${event.to}")
            }
            is NodeEvent.Paired -> reportInfo("Paired with ${event.name}")
        }
    }

    fun dismissMessage() {
        _messages.value = null
    }

    fun dismissInfo() {
        _info.value = null
    }

    fun reportInfo(message: String) {
        _info.value = displaySafe(message, 200)
    }

    fun reportError(message: String) {
        _messages.value = displaySafe(message, 200)
    }

    fun sendFiles(deviceId: String, picker: FilePicker) {
        picker.pick { items -> if (items.isNotEmpty()) controller.send(deviceId, items) }
    }

    fun sendText(deviceId: String, text: String) {
        val t = text.trim()
        if (t.isEmpty()) return
        if (t.length > MAX_TEXT_CHARS) {
            _messages.value = "Text is too long (max $MAX_TEXT_CHARS characters)"
            return
        }
        controller.send(deviceId, listOf(if (URL_REGEX.matches(t)) OutgoingItem.Link(t) else OutgoingItem.Text(t)))
    }

    /** Only plain http(s) URLs with a host, free of control/bidi chars and of sane length, may be opened. */
    fun canOpen(url: String): Boolean =
        url.length <= MAX_OPEN_URL && URL_REGEX.matches(url) && displaySafe(url, Int.MAX_VALUE) == url

    fun openLink(url: String) {
        if (!canOpen(url)) {
            reportError("Refusing to open this link")
            return
        }
        try {
            actions.openLink(url)
        } catch (e: Exception) {
            reportError("Couldn't open link: ${e.message ?: e::class.simpleName}")
        }
    }

    /** Label for [revealFile]'s button. */
    val revealFileLabel: String get() = actions.revealFileLabel

    fun fileActions(path: String): List<FileAction> = actions.fileActions(path)

    fun revealFile(path: String) {
        try {
            actions.revealFile(path)
        } catch (e: Exception) {
            reportError("Couldn't show file: ${e.message ?: e::class.simpleName}")
        }
    }
}

/** "Sending to X… n%", or without a percentage when there are no file bytes. */
private fun sendLine(p: SendProgress): String {
    val who = displaySafe(p.peerName, 40)
    if (p.totalBytes <= 0) return "Sending to $who\u2026"
    val percent = (p.sentBytes.coerceIn(0, p.totalBytes) * 100 / p.totalBytes).toInt()
    return "Sending to $who\u2026 $percent%"
}
