package com.aslan.mersal.node

import com.aslan.mersal.i18n.EnglishStrings
import com.aslan.mersal.protocol.OfferItem
import com.aslan.mersal.transfer.OutgoingItem
import com.aslan.mersal.transfer.ReceivePolicy
import com.aslan.mersal.transfer.ReceivedItem
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow

data class NearbyDevice(val deviceId: String, val name: String, val platform: String, val paired: Boolean)

/**
 * A pairing code to compare with the other device. [respond] is idempotent: the first call wins.
 * [replacesExisting] is true when this deviceId is already trusted under a different certificate,
 * so accepting would replace that pairing.
 */
data class PairingPrompt(
    val peerName: String,
    val code: String,
    val respond: (Boolean) -> Unit,
    val replacesExisting: Boolean = false,
)

/**
 * An offer awaiting the user (ASK policy). [peerName] is the name the sender claims; [trusted] says
 * whether its certificate is a paired one (always false today: trusted offers are not asked about).
 * [respond] is idempotent: the first call wins.
 */
data class IncomingPrompt(
    val peerName: String,
    val items: List<OfferItem>,
    val trusted: Boolean,
    val respond: (Boolean) -> Unit,
)

/**
 * An outgoing transfer in progress. [sentBytes] of [totalBytes] file bytes are sent; [totalBytes] is
 * 0 when only text or links are sent.
 */
data class SendProgress(
    val transferId: String,
    val deviceId: String,
    val peerName: String,
    val sentBytes: Long,
    val totalBytes: Long,
)

sealed interface NodeEvent {
    /** [item] arrived from [from] (its display name), the device [deviceId]. */
    data class Received(val from: String, val item: ReceivedItem, val deviceId: String) : NodeEvent

    data class Sent(val to: String, val count: Int) : NodeEvent

    data class Paired(val name: String) : NodeEvent

    /** [message] is the error in English, for logs and tests; the UI words [error] in the user's language. */
    data class Error(val error: NodeError) : NodeEvent {
        val message: String get() = EnglishStrings.nodeError(error)
    }
}

/** What the UI sees of the local node. Actions run asynchronously and report through [events]. */
interface NodeController {
    val localName: StateFlow<String>
    val nearby: StateFlow<List<NearbyDevice>>

    /** At most one at a time; null when no pairing is awaiting the user. */
    val pairingPrompt: StateFlow<PairingPrompt?>

    /** At most one at a time; null when no incoming offer is awaiting the user. */
    val incomingPrompt: StateFlow<IncomingPrompt?>
    val events: SharedFlow<NodeEvent>
    val policy: StateFlow<ReceivePolicy>

    /** Outgoing transfers currently running, oldest first. */
    val activeSends: StateFlow<List<SendProgress>>

    fun pair(deviceId: String)

    /**
     * Sends [items] to [deviceId]. The outcome is reported through [events]; [onResult] is also
     * called once with whether the items were delivered, unless the node shuts down first.
     */
    fun send(deviceId: String, items: List<OutgoingItem>, onResult: (delivered: Boolean) -> Unit = {})

    fun setPolicy(p: ReceivePolicy)

    fun setName(name: String)

    fun unpair(deviceId: String)
}
