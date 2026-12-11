package com.aslan.mersal.node

/**
 * What went wrong, as data, so the UI can word it in the user's language ([com.aslan.mersal.i18n.Strings.nodeError]).
 * Names, reasons and details may come from a peer or an exception: they are raw, not display-safe.
 * [what] in [SaveStateFailed]/[ReadStateFailed] is "settings" or "trust".
 */
sealed interface NodeError {
    data class SaveReceivedFailed(val from: String, val detail: String?) : NodeError

    data class ReceiveFailed(val from: String, val reason: String) : NodeError

    /** The share extension cannot pair; the app must. */
    data object PairInApp : NodeError

    data object NotStarted : NodeError

    /** Anything unexpected; [detail] is the exception's message. */
    data class Unexpected(val detail: String) : NodeError

    data class AdvertiseFailed(val detail: String) : NodeError

    data class SaveStateFailed(val what: String, val detail: String) : NodeError

    data class ReadStateFailed(val what: String, val detail: String) : NodeError

    data object DeviceNotFound : NodeError

    data class ConnectFailed(val name: String) : NodeError

    data object DeviceIdMismatch : NodeError

    data object PairingInProgress : NodeError

    data object NotPaired : NodeError

    data object FingerprintMismatch : NodeError

    /** The receiver refused the offer; [reason] is its REJECT reason (e.g. "declined", "busy", "untrusted"). */
    data class Rejected(val reason: String) : NodeError

    /** [reason] is one of "integrity", "disconnected", "protocol", "version" (or a peer's error code). */
    data class TransferFailed(val reason: String) : NodeError

    data class SavePairingFailed(val name: String, val detail: String) : NodeError

    /** The peer refused pairing as busy: too many attempts. */
    data object PairingThrottled : NodeError

    /** [reason] is one of "peer_rejected", "disconnected", "version", "protocol" (or a peer's error code). */
    data class PairingFailed(val reason: String) : NodeError
}
