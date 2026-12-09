package com.aslan.mersal.ui

import com.aslan.mersal.node.NodeController
import com.aslan.mersal.node.NodeEvent
import com.aslan.mersal.platform.PlatformActions
import com.aslan.mersal.transfer.OutgoingItem
import com.aslan.mersal.transfer.ReceivedItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

const val MAX_RECEIVED = 50

/** The OFFER must fit in one 64 KB frame; text beyond this is refused. */
const val MAX_TEXT_CHARS = 16_000

private val URL_REGEX = Regex("""^https?://[^\s/$.?#][^\s]*$""", RegexOption.IGNORE_CASE)

/** Plain presentation state holder shared by all platforms. */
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
        scope.launch {
            controller.events.collect { event ->
                when (event) {
                    is NodeEvent.Received -> {
                        val item = event.item
                        if (item is ReceivedItem.Text) actions.copyToClipboard(item.text)
                        _received.update { (listOf(item) + it).take(MAX_RECEIVED) }
                    }
                    is NodeEvent.Error -> _messages.value = displaySafe(event.message, 200)
                    is NodeEvent.Sent, is NodeEvent.Paired -> Unit
                }
            }
        }
    }

    fun dismissMessage() {
        _messages.value = null
    }

    fun sendFiles(deviceId: String) {
        actions.pickFiles { items -> if (items.isNotEmpty()) controller.send(deviceId, items) }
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

    fun openLink(url: String) = actions.openLink(url)

    fun openFile(path: String) = actions.openFile(path)
}
