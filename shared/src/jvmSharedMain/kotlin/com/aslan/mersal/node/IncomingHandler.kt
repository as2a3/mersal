package com.aslan.mersal.node

import com.aslan.mersal.pairing.PairingResult
import com.aslan.mersal.pairing.PairingSession
import com.aslan.mersal.platform.DirectoryFileSink
import com.aslan.mersal.platform.SecureConnection
import com.aslan.mersal.protocol.ErrorMsg
import com.aslan.mersal.protocol.FrameType
import com.aslan.mersal.protocol.Hello
import com.aslan.mersal.protocol.Intent
import com.aslan.mersal.protocol.ProtocolException
import com.aslan.mersal.protocol.capDeviceName
import com.aslan.mersal.protocol.decode
import com.aslan.mersal.protocol.jsonFrame
import com.aslan.mersal.transfer.OfferDecision
import com.aslan.mersal.transfer.TransferResult
import com.aslan.mersal.transfer.TransferSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull

private const val FIRST_FRAME_TIMEOUT_MS = 10_000L

/** Throttling key for a connection whose transport cannot tell the peer's address. */
private const val UNKNOWN_HOST = "unknown"

/**
 * Serves one accepted connection: reads the first frame (a HELLO whose deviceId matches the
 * peer certificate's CN) and routes on its intent to pairing or transfer. The listener closes
 * the connection when [handle] returns.
 */
internal class IncomingHandler(private val node: MersalNode) {
    suspend fun handle(core: NodeCore, conn: SecureConnection) {
        val hello = readHello(conn) ?: return
        when (hello.intent) {
            Intent.pair -> receivePairing(core, conn, hello)
            Intent.transfer -> receiveTransfer(core, conn, hello)
        }
    }

    /**
     * Returns the peer's HELLO, or null after answering ERROR{protocol} (anything else, or a
     * deviceId that is not the certificate's) or when the peer closed or stayed silent too long.
     */
    private suspend fun readHello(conn: SecureConnection): Hello? {
        val frame = try {
            // On timeout, cancelling the pending receive closes the connection.
            withTimeoutOrNull(FIRST_FRAME_TIMEOUT_MS) { conn.receive() } ?: return null
        } catch (e: CancellationException) {
            throw e
        } catch (e: ProtocolException) {
            null
        } catch (e: Exception) {
            return null // Transport failure: nobody to answer.
        }
        val hello = try {
            frame?.takeIf { it.type == FrameType.HELLO }?.decode<Hello>()
        } catch (e: ProtocolException) {
            null
        }
        if (hello == null || hello.deviceId != conn.peerDeviceId) {
            sendError(conn, "protocol", "Expected a HELLO from the certificate's device")
            return null
        }
        return hello.copy(deviceName = capDeviceName(hello.deviceName))
    }

    /**
     * Runs the server side of pairing unless [MersalNode.pairThrottle] refuses the peer's IP
     * (then ERROR{busy}). Every attempt counts as a failure unless it ends in Paired or in the
     * local user actively declining: an attacker who drops after our reveal has learned a code,
     * even if our prompt was cleared before anyone saw it.
     */
    private suspend fun receivePairing(core: NodeCore, conn: SecureConnection, hello: Hello) {
        val host = conn.remoteAddress ?: UNKNOWN_HOST
        val throttle = node.pairThrottle
        if (!throttle.tryAcquire(host)) {
            return sendError(conn, "busy", "Too many failed pairing attempts; try again later")
        }
        var userDeclined = false
        val result = try {
            PairingSession.runServer(
                conn, hello, node.localInfo(core), core.identity.fingerprint, conn.peerFingerprint,
            ) { peerName, code ->
                // Only one pairing prompt at a time: a concurrent request is declined unprompted.
                val replaces = node.replacesPairing(core, hello.deviceId, conn.peerFingerprint)
                val answer = node.prompt(node.pairingSlot) { PairingPrompt(peerName, code, it, replaces) }
                userDeclined = answer == false
                answer ?: false
            }
        } catch (e: Throwable) {
            throttle.release(host, failed = true)
            throw e
        }
        val declinedByUser = result == PairingResult.Failed("rejected") && userDeclined
        throttle.release(host, failed = result !is PairingResult.Paired && !declinedByUser)
        node.onPairingResult(core, result, hello.deviceId)
    }

    private suspend fun receiveTransfer(core: NodeCore, conn: SecureConnection, hello: Hello) {
        // A trusted sender is shown under the name stored at pairing, not the one it claims now.
        val name = node.trustedName(core, hello.deviceId, conn.peerFingerprint) ?: hello.deviceName
        val result = try {
            TransferSession.receive(
                conn, hello, node.localInfo(core), conn.peerFingerprint, core.trust, node.currentPolicy,
                DirectoryFileSink(node.receiveDir),
            ) { from, offer ->
                // Only one incoming prompt at a time: a concurrent untrusted offer is refused as busy.
                when (node.prompt(node.incomingSlot) { IncomingPrompt(from.deviceName, offer.items, trusted = false, respond = it) }) {
                    true -> OfferDecision.ACCEPT
                    false -> OfferDecision.DECLINE
                    null -> OfferDecision.BUSY
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Local file-system failure while saving.
            return node.emit(NodeEvent.Error("could not save files from $name: ${e.message}"))
        }
        when (result) {
            is TransferResult.Received -> result.items.forEach { node.emit(NodeEvent.Received(name, it)) }
            is TransferResult.Failed -> node.emit(NodeEvent.Error("receive from $name failed: ${result.reason}"))
            is TransferResult.Rejected, is TransferResult.Sent -> Unit // Our own decision; nothing to report.
        }
    }

    private suspend fun sendError(conn: SecureConnection, code: String, message: String) {
        try {
            conn.send(jsonFrame(FrameType.ERROR, ErrorMsg(code, message)))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Peer already gone.
        }
    }
}
