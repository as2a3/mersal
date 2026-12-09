package com.aslan.mersal.ui

import com.aslan.mersal.node.NodeController
import com.aslan.mersal.node.NodeEvent
import com.aslan.mersal.platform.FilePicker
import com.aslan.mersal.platform.PlatformActions
import com.aslan.mersal.transfer.OutgoingItem
import com.aslan.mersal.transfer.ReceivedItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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

    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            controller.events.collect { event ->
                when (event) {
                    is NodeEvent.Received -> {
                        val item = event.item
                        if (item is ReceivedItem.Text) actions.copyToClipboard(item.text)
                        _received.update { (listOf(item) + it).take(MAX_RECEIVED) }
                    }
                    is NodeEvent.Error -> reportError(event.message)
                    is NodeEvent.Sent, is NodeEvent.Paired -> Unit
                }
            }
        }
    }

    fun dismissMessage() {
        _messages.value = null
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

    fun revealFile(path: String) {
        try {
            actions.revealFile(path)
        } catch (e: Exception) {
            reportError("Couldn't show file: ${e.message ?: e::class.simpleName}")
        }
    }
}
