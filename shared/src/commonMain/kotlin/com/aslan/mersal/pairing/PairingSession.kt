package com.aslan.mersal.pairing

import com.aslan.mersal.platform.secureRandomBytes
import com.aslan.mersal.protocol.AwaitingUserDecision
import com.aslan.mersal.protocol.Fingerprint
import com.aslan.mersal.protocol.Frame
import com.aslan.mersal.protocol.FrameChannel
import com.aslan.mersal.protocol.FrameType
import com.aslan.mersal.protocol.Hello
import com.aslan.mersal.protocol.Intent
import com.aslan.mersal.protocol.PairConfirm
import com.aslan.mersal.protocol.PairReveal
import com.aslan.mersal.protocol.SessionAbort
import com.aslan.mersal.protocol.capDeviceName
import com.aslan.mersal.protocol.decodeOrAbort
import com.aslan.mersal.protocol.guarded
import com.aslan.mersal.protocol.jsonFrame
import com.aslan.mersal.protocol.receiveOrAbort
import com.aslan.mersal.protocol.sendOrAbort
import com.aslan.mersal.protocol.sha256
import com.aslan.mersal.protocol.trySend
import com.aslan.mersal.trust.TrustedPeer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.selects.select
import kotlin.io.encoding.Base64

const val PROTOCOL_VERSION = 1
private const val NONCE_SIZE = 32

data class LocalInfo(val deviceId: String, val deviceName: String, val platform: String)

sealed interface PairingResult {
    data class Paired(val peer: TrustedPeer) : PairingResult

    /**
     * reason is one of "rejected", "peer_rejected", "disconnected", "version", "protocol", or
     * "busy" (the server refused the attempt, e.g. after too many failed ones).
     */
    data class Failed(val reason: String) : PairingResult
}

/** 32 random bytes from the platform CSPRNG (ruling R1). */
fun randomNonce(): ByteArray = secureRandomBytes(NONCE_SIZE)

/**
 * Pairing handshake over an established (TLS) [FrameChannel]. C is always the connecting side.
 * The session never closes the channel; the caller owns it.
 *
 * Responder commits (the Bluetooth SSP order): the server commits to nonceS, the client sends
 * nonceC, then the server reveals nonceS. Neither side can choose its nonce after seeing the
 * other's, and anyone who learns a code has made the responder show a prompt (it reveals only
 * after nonceC) or made the user-driven initiator fail.
 */
object PairingSession {
    /**
     * Connecting side (the initiator). Sends HELLO(pair) with neither nonce nor commitment, reads
     * the server HELLO carrying commit = SHA-256(nonceS), sends PAIR_REVEAL(nonceC), then reads
     * the server's PAIR_REVEAL(nonceS) and checks it against the commitment. Only then is the
     * code computed and shown via [confirm]; a mismatch is a "protocol" failure.
     *
     * [confirm] must be cancellable (e.g. built on suspendCancellableCoroutine): it is cancelled when
     * the peer rejects or disconnects before the local user answers. If it throws a
     * CancellationException while the session itself is still active, that counts as a local reject.
     */
    suspend fun runClient(
        ch: FrameChannel,
        local: LocalInfo,
        localFp: Fingerprint,
        peerFp: Fingerprint,
        nonce: ByteArray = randomNonce(),
        confirm: suspend (code: String) -> Boolean,
    ): PairingResult = guarded(ch) {
        ch.sendOrAbort(helloFrame(local))
        val frame = ch.receiveOrAbort(peerCodes = setOf("version", "busy"))
        if (frame.type != FrameType.HELLO) throw protocolAbort()
        val serverHello = frame.decodeOrAbort<Hello>()
        checkPairHello(serverHello)
        if (serverHello.nonce != null) throw protocolAbort()
        val commit = decode32(serverHello.commit)
        ch.sendOrAbort(revealFrame(nonce))
        val serverNonce = readReveal(ch)
        if (!sha256(serverNonce).contentEquals(commit)) throw protocolAbort()
        val code = PairingCode.derive(localFp, peerFp, nonce, serverNonce)
        val peer = TrustedPeer(serverHello.deviceId, capDeviceName(serverHello.deviceName), peerFp.hex)
        confirmPhase(ch, peer) { confirm(code) }
    }

    /**
     * Accepting side (the responder), which commits first. [firstHello] is the client's HELLO,
     * already read by the caller to dispatch on intent; it must carry neither nonce nor
     * commitment. Sends HELLO(pair, commit = SHA-256(nonceS)), waits for the client's
     * PAIR_REVEAL(nonceC), and only then reveals nonceS in its own PAIR_REVEAL and computes the
     * code. [confirm] receives the peer's name and the code.
     *
     * [confirm] must be cancellable (e.g. built on suspendCancellableCoroutine): it is cancelled when
     * the peer rejects or disconnects before the local user answers. If it throws a
     * CancellationException while the session itself is still active, that counts as a local reject.
     */
    suspend fun runServer(
        ch: FrameChannel,
        firstHello: Hello,
        local: LocalInfo,
        localFp: Fingerprint,
        peerFp: Fingerprint,
        nonce: ByteArray = randomNonce(),
        confirm: suspend (peerName: String, code: String) -> Boolean,
    ): PairingResult = guarded(ch) {
        checkPairHello(firstHello)
        if (firstHello.nonce != null || firstHello.commit != null) throw protocolAbort()
        ch.sendOrAbort(helloFrame(local, commit = Base64.Default.encode(sha256(nonce))))
        val clientNonce = readReveal(ch)
        // nonceS leaves only now, after nonceC is fixed.
        ch.sendOrAbort(revealFrame(nonce))
        val code = PairingCode.derive(peerFp, localFp, clientNonce, nonce)
        val peerName = capDeviceName(firstHello.deviceName)
        confirmPhase(ch, TrustedPeer(firstHello.deviceId, peerName, peerFp.hex)) {
            confirm(peerName, code)
        }
    }

    /**
     * Asks the local user while concurrently reading the peer's PAIR_CONFIRM. A peer rejection
     * or disconnect that arrives first cancels the pending local prompt.
     */
    private suspend fun confirmPhase(
        ch: FrameChannel,
        peer: TrustedPeer,
        askUser: suspend () -> Boolean,
    ): PairingResult = coroutineScope {
        // null = peer accepted; otherwise the reason the session failed.
        // Waits on both users' decisions, so the transport allows it the long timeout.
        val peerAnswer = async(AwaitingUserDecision) {
            try {
                if (readPeerConfirm(ch)) null else SessionAbort("peer_rejected")
            } catch (e: SessionAbort) {
                e
            }
        }
        val localAnswer = async {
            try {
                askUser()
            } catch (e: CancellationException) {
                // Rethrows if we were cancelled (e.g. the peer answered first or the caller was
                // cancelled); a callback that cancels itself counts as the local user rejecting.
                currentCoroutineContext().ensureActive()
                false
            }
        }

        val peerFirst = select {
            peerAnswer.onAwait { true }
            localAnswer.onAwait { false }
        }
        if (peerFirst) {
            peerAnswer.await()?.let {
                localAnswer.cancel()
                throw it
            }
        }

        val accepted = localAnswer.await()
        if (!accepted) {
            // Send before cancelling the pending read: cancelling a socket read may close the channel.
            ch.trySend(jsonFrame(FrameType.PAIR_CONFIRM, PairConfirm(false)))
            peerAnswer.cancel()
            return@coroutineScope PairingResult.Failed("rejected")
        }
        try {
            ch.sendOrAbort(jsonFrame(FrameType.PAIR_CONFIRM, PairConfirm(true)))
        } catch (e: SessionAbort) {
            peerAnswer.cancel()
            throw e
        }
        peerAnswer.await()?.let { throw it }
        PairingResult.Paired(peer)
    }

    private suspend fun readPeerConfirm(ch: FrameChannel): Boolean {
        val frame = ch.receiveOrAbort()
        if (frame.type != FrameType.PAIR_CONFIRM) throw protocolAbort()
        return frame.decodeOrAbort<PairConfirm>().accepted
    }

    /** The peer's next frame as a PAIR_REVEAL nonce of 32 bytes, or aborts with "protocol". */
    private suspend fun readReveal(ch: FrameChannel): ByteArray {
        val frame = ch.receiveOrAbort()
        if (frame.type != FrameType.PAIR_REVEAL) throw protocolAbort()
        return decode32(frame.decodeOrAbort<PairReveal>().nonce)
    }

    private fun revealFrame(nonce: ByteArray): Frame =
        jsonFrame(FrameType.PAIR_REVEAL, PairReveal(Base64.Default.encode(nonce)))

    /** Aborts with "version" or "protocol" unless [hello] is a pairing HELLO of our version. */
    private fun checkPairHello(hello: Hello) {
        if (hello.protocolVersion != PROTOCOL_VERSION) throw SessionAbort("version", notifyPeer = true)
        if (hello.intent != Intent.pair) throw protocolAbort()
    }

    /** Decodes base64 of exactly 32 bytes (a nonce or a commitment), or aborts with "protocol". */
    private fun decode32(text: String?): ByteArray {
        if (text == null) throw protocolAbort()
        val bytes = try {
            Base64.Default.decode(text)
        } catch (e: IllegalArgumentException) {
            throw protocolAbort()
        }
        if (bytes.size != NONCE_SIZE) throw protocolAbort()
        return bytes
    }

    private fun protocolAbort() = SessionAbort("protocol", notifyPeer = true)

    private fun helloFrame(local: LocalInfo, commit: String? = null): Frame = jsonFrame(
        FrameType.HELLO,
        Hello(
            protocolVersion = PROTOCOL_VERSION,
            deviceId = local.deviceId,
            deviceName = local.deviceName,
            platform = local.platform,
            intent = Intent.pair,
            commit = commit,
        ),
    )

    private suspend fun guarded(ch: FrameChannel, block: suspend () -> PairingResult): PairingResult =
        ch.guarded(PairingResult::Failed, this::errorMessage, block)

    private fun errorMessage(reason: String): String = when (reason) {
        "version" -> "Unsupported protocol version; expected $PROTOCOL_VERSION"
        else -> "Unexpected or malformed pairing message"
    }
}
