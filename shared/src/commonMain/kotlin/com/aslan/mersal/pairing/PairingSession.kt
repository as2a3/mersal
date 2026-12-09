package com.aslan.mersal.pairing

import com.aslan.mersal.platform.secureRandomBytes
import com.aslan.mersal.protocol.Fingerprint
import com.aslan.mersal.protocol.Frame
import com.aslan.mersal.protocol.FrameChannel
import com.aslan.mersal.protocol.FrameType
import com.aslan.mersal.protocol.Hello
import com.aslan.mersal.protocol.Intent
import com.aslan.mersal.protocol.PairConfirm
import com.aslan.mersal.protocol.SessionAbort
import com.aslan.mersal.protocol.decodeOrAbort
import com.aslan.mersal.protocol.guarded
import com.aslan.mersal.protocol.jsonFrame
import com.aslan.mersal.protocol.receiveOrAbort
import com.aslan.mersal.protocol.sendOrAbort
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

    /** reason is one of "rejected", "peer_rejected", "disconnected", "version", "protocol". */
    data class Failed(val reason: String) : PairingResult
}

/** 32 random bytes from the platform CSPRNG (ruling R1). */
fun randomNonce(): ByteArray = secureRandomBytes(NONCE_SIZE)

/**
 * Pairing handshake over an established (TLS) [FrameChannel]. C is always the connecting side.
 * The session never closes the channel; the caller owns it.
 */
object PairingSession {
    /**
     * Connecting side: sends HELLO(pair), reads the server HELLO, then shows the code via [confirm].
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
        ch.sendOrAbort(helloFrame(local, nonce))
        val frame = ch.receiveOrAbort()
        if (frame.type != FrameType.HELLO) throw SessionAbort("protocol", notifyPeer = true)
        val serverHello = frame.decodeOrAbort<Hello>()
        val serverNonce = validatePairHello(serverHello)
        val code = PairingCode.derive(localFp, peerFp, nonce, serverNonce)
        confirmPhase(ch, TrustedPeer(serverHello.deviceId, serverHello.deviceName, peerFp.hex)) {
            confirm(code)
        }
    }

    /**
     * Accepting side. [firstHello] is the client's HELLO, already read by the caller to dispatch
     * on intent. [confirm] receives the peer's name and the code.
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
        val clientNonce = validatePairHello(firstHello)
        ch.sendOrAbort(helloFrame(local, nonce))
        val code = PairingCode.derive(peerFp, localFp, clientNonce, nonce)
        confirmPhase(ch, TrustedPeer(firstHello.deviceId, firstHello.deviceName, peerFp.hex)) {
            confirm(firstHello.deviceName, code)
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
        val peerAnswer = async {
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
        if (frame.type != FrameType.PAIR_CONFIRM) throw SessionAbort("protocol", notifyPeer = true)
        return frame.decodeOrAbort<PairConfirm>().accepted
    }

    /** Returns the decoded 32-byte nonce, or aborts with "version"/"protocol". */
    private fun validatePairHello(hello: Hello): ByteArray {
        if (hello.protocolVersion != PROTOCOL_VERSION) throw SessionAbort("version", notifyPeer = true)
        if (hello.intent != Intent.pair) throw SessionAbort("protocol", notifyPeer = true)
        val text = hello.nonce ?: throw SessionAbort("protocol", notifyPeer = true)
        val bytes = try {
            Base64.Default.decode(text)
        } catch (e: IllegalArgumentException) {
            throw SessionAbort("protocol", notifyPeer = true)
        }
        if (bytes.size != NONCE_SIZE) throw SessionAbort("protocol", notifyPeer = true)
        return bytes
    }

    private fun helloFrame(local: LocalInfo, nonce: ByteArray): Frame = jsonFrame(
        FrameType.HELLO,
        Hello(
            protocolVersion = PROTOCOL_VERSION,
            deviceId = local.deviceId,
            deviceName = local.deviceName,
            platform = local.platform,
            intent = Intent.pair,
            nonce = Base64.Default.encode(nonce),
        ),
    )

    private suspend fun guarded(ch: FrameChannel, block: suspend () -> PairingResult): PairingResult =
        ch.guarded(PairingResult::Failed, this::errorMessage, block)

    private fun errorMessage(reason: String): String = when (reason) {
        "version" -> "Unsupported protocol version; expected $PROTOCOL_VERSION"
        else -> "Unexpected or malformed pairing message"
    }
}
