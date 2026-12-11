package com.aslan.mersal.transfer

import com.aslan.mersal.pairing.LocalInfo
import com.aslan.mersal.pairing.PROTOCOL_VERSION
import com.aslan.mersal.protocol.AwaitingUserDecision
import com.aslan.mersal.protocol.Fingerprint
import com.aslan.mersal.protocol.Frame
import com.aslan.mersal.protocol.FrameChannel
import com.aslan.mersal.protocol.FrameType
import com.aslan.mersal.protocol.Hello
import com.aslan.mersal.protocol.Intent
import com.aslan.mersal.protocol.ItemEnd
import com.aslan.mersal.protocol.ItemKind
import com.aslan.mersal.protocol.MAX_PAYLOAD
import com.aslan.mersal.protocol.Offer
import com.aslan.mersal.protocol.OfferItem
import com.aslan.mersal.protocol.Reject
import com.aslan.mersal.protocol.SessionAbort
import com.aslan.mersal.protocol.decodeOrAbort
import com.aslan.mersal.protocol.guarded
import com.aslan.mersal.protocol.jsonFrame
import com.aslan.mersal.protocol.receiveOrAbort
import com.aslan.mersal.protocol.sendOrAbort
import com.aslan.mersal.protocol.toHex
import com.aslan.mersal.protocol.trySend
import com.aslan.mersal.trust.TrustStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.io.Source
import org.kotlincrypto.hash.sha2.SHA256

/**
 * Offer/accept/stream transfer over an established (TLS) [FrameChannel]. The client (sender)
 * connects; the server receives. The session never closes the channel; the caller owns it.
 */
object TransferSession {
    const val MAX_ITEMS = 1000

    /** The transferId is used in temp file names, so only a safe charset is allowed. */
    private val TRANSFER_ID = Regex("[A-Za-z0-9_-]{1,64}")

    /** Peer ERROR codes surfaced as-is; any other code is reported as "protocol". */
    private val PEER_CODES = setOf("version", "integrity")

    /**
     * Sends HELLO and OFFER, and after ACCEPT streams every file item, then DONE. Returns
     * [TransferResult.Sent] once DONE is written (the protocol has no acknowledgement).
     * [onProgress] gets (bytes sent, total file bytes) after each chunk, or (0, 0) once at the
     * end when there are no file bytes.
     *
     * A file whose Source yields fewer or more bytes than its declared size ends the session with
     * "integrity". Exceptions thrown by a Source propagate to the caller.
     */
    suspend fun send(
        ch: FrameChannel,
        local: LocalInfo,
        items: List<OutgoingItem>,
        transferId: String,
        onProgress: (sentBytes: Long, totalBytes: Long) -> Unit = { _, _ -> },
    ): TransferResult {
        require(items.isNotEmpty() && items.size <= MAX_ITEMS) { "Item count must be 1..$MAX_ITEMS" }
        require(TRANSFER_ID.matches(transferId)) { "transferId must match ${TRANSFER_ID.pattern}" }
        require(items.all { it !is OutgoingItem.File || it.size >= 0 }) { "File sizes must be >= 0" }
        val offer = Offer(transferId, items.map { it.toOfferItem() })

        return ch.guarded<TransferResult>(TransferResult::Failed, this::errorMessage) {
            ch.sendOrAbort(helloFrame(local))
            val reply = ch.receiveOrAbort(PEER_CODES)
            if (reply.type != FrameType.HELLO) throw protocolAbort()
            checkHello(reply.decodeOrAbort())

            ch.sendOrAbort(jsonFrame(FrameType.OFFER, offer))
            // The receiver's user may be deciding, so the transport allows the long timeout.
            val answer = withContext(AwaitingUserDecision) { ch.receiveOrAbort(PEER_CODES) }
            when (answer.type) {
                FrameType.ACCEPT -> Unit
                FrameType.REJECT -> return@guarded TransferResult.Rejected(answer.decodeOrAbort<Reject>().reason)
                else -> throw protocolAbort()
            }

            streamFiles(ch, items, onProgress)
            ch.sendOrAbort(Frame(FrameType.DONE, ByteArray(0)))
            TransferResult.Sent(items.size)
        }
    }

    /**
     * Receiving side. [firstHello] is the sender's HELLO, already read by the caller to dispatch
     * on intent; [peerFp] is the fingerprint observed in TLS. The offer is accepted automatically
     * only if [trust] holds [peerFp] under the sender's deviceId; otherwise it is rejected
     * ("untrusted") under [ReceivePolicy.ONLY_MY_DEVICES], or [ask]ed about: [OfferDecision.DECLINE]
     * rejects it as "declined", [OfferDecision.BUSY] as "busy".
     *
     * [ask] must be cancellable (e.g. built on suspendCancellableCoroutine): it is cancelled when
     * the peer sends anything or disconnects before the local user answers. If it throws a
     * CancellationException while the session itself is still active, that counts as a decline.
     *
     * Files go to [sink] under a temp name and are committed only after their size and SHA-256
     * match. On any failure the open temp file is discarded; files committed earlier are kept.
     * Exceptions thrown by [sink] propagate to the caller (after the temp file is discarded).
     */
    suspend fun receive(
        ch: FrameChannel,
        firstHello: Hello,
        local: LocalInfo,
        peerFp: Fingerprint,
        trust: TrustStore,
        policy: ReceivePolicy,
        sink: FileSink,
        ask: suspend (Hello, Offer) -> OfferDecision,
    ): TransferResult = ch.guarded<TransferResult>(TransferResult::Failed, this::errorMessage) {
        checkHello(firstHello)
        ch.sendOrAbort(helloFrame(local))
        val frame = ch.receiveOrAbort(PEER_CODES)
        if (frame.type != FrameType.OFFER) throw protocolAbort()
        val offer = frame.decodeOrAbort<Offer>()
        validateOffer(offer)

        val firstFrame: Frame = when {
            trust.isTrusted(firstHello.deviceId, peerFp) -> {
                ch.sendOrAbort(Frame(FrameType.ACCEPT, ByteArray(0)))
                ch.receiveOrAbort(PEER_CODES)
            }
            policy == ReceivePolicy.ONLY_MY_DEVICES -> {
                ch.trySend(jsonFrame(FrameType.REJECT, Reject("untrusted")))
                return@guarded TransferResult.Rejected("untrusted")
            }
            else -> when (val outcome = askPhase(ch, firstHello, offer, ask)) {
                is AskOutcome.Accepted -> outcome.firstFrame
                is AskOutcome.Refused -> return@guarded TransferResult.Rejected(outcome.reason)
            }
        }

        val reader = FrameReader(ch, firstFrame)
        val received = offer.items.mapIndexed { index, item ->
            when (item.kind) {
                ItemKind.text -> ReceivedItem.Text(item.text!!)
                ItemKind.link -> ReceivedItem.Link(item.text!!)
                ItemKind.file -> receiveFile(reader, offer.transferId, index, item, sink)
            }
        }
        if (reader.next().type != FrameType.DONE) throw protocolAbort()
        TransferResult.Received(firstHello, received)
    }

    /**
     * Asks the local user while concurrently reading the peer. Anything from the peer before the
     * answer (a frame, an ERROR or a disconnect) cancels the prompt and ends the session.
     * Returns the first frame after ACCEPT, or the REJECT reason sent.
     */
    private suspend fun askPhase(
        ch: FrameChannel,
        hello: Hello,
        offer: Offer,
        ask: suspend (Hello, Offer) -> OfferDecision,
    ): AskOutcome = coroutineScope {
        // Waits on the local user's decision, so the transport allows it the long timeout.
        val peerFrame = async(AwaitingUserDecision) {
            try {
                Result.success(ch.receiveOrAbort(PEER_CODES))
            } catch (e: SessionAbort) {
                Result.failure(e)
            }
        }
        val localAnswer = async {
            try {
                ask(hello, offer)
            } catch (e: CancellationException) {
                // Rethrows if we were cancelled; a callback that cancels itself counts as a decline.
                currentCoroutineContext().ensureActive()
                OfferDecision.DECLINE
            }
        }

        val peerFirst = select {
            peerFrame.onAwait { true }
            localAnswer.onAwait { false }
        }
        if (peerFirst) {
            localAnswer.cancel()
            peerFrame.await().onFailure { throw it }
            // The sender must wait for our answer before sending anything.
            throw protocolAbort()
        }

        val decision = localAnswer.await()
        if (decision != OfferDecision.ACCEPT) {
            val reason = if (decision == OfferDecision.BUSY) "busy" else "declined"
            // Send before cancelling the pending read: cancelling a socket read may close the channel.
            ch.trySend(jsonFrame(FrameType.REJECT, Reject(reason)))
            peerFrame.cancel()
            return@coroutineScope AskOutcome.Refused(reason)
        }
        try {
            ch.sendOrAbort(Frame(FrameType.ACCEPT, ByteArray(0)))
        } catch (e: SessionAbort) {
            peerFrame.cancel()
            throw e
        }
        AskOutcome.Accepted(peerFrame.await().getOrThrow())
    }

    private sealed interface AskOutcome {
        class Accepted(val firstFrame: Frame) : AskOutcome

        class Refused(val reason: String) : AskOutcome
    }

    /** Streams one file into a temp name, verifies size and SHA-256, then commits it. */
    private suspend fun receiveFile(
        reader: FrameReader,
        transferId: String,
        index: Int,
        item: OfferItem,
        sink: FileSink,
    ): ReceivedItem.File {
        val tempName = ".$transferId-$index.part"
        val out = sink.openTemp(tempName)
        var committed = false
        try {
            val hasher = SHA256()
            var count = 0L
            while (true) {
                val frame = reader.next()
                when (frame.type) {
                    FrameType.CHUNK -> {
                        if (frame.payload.isEmpty()) throw protocolAbort()
                        count += frame.payload.size
                        if (count > item.size) throw integrityAbort()
                        out.write(frame.payload)
                        hasher.update(frame.payload)
                    }
                    FrameType.ITEM_END -> {
                        val end = frame.decodeOrAbort<ItemEnd>()
                        if (end.index != index) throw protocolAbort()
                        val digest = hasher.digest().toHex()
                        if (count != item.size || !end.sha256.equals(digest, ignoreCase = true)) {
                            throw integrityAbort()
                        }
                        out.close()
                        val finalName = FileNames.unique(FileNames.sanitize(item.name), exists = sink::exists)
                        val path = sink.commit(tempName, finalName)
                        committed = true
                        return ReceivedItem.File(path, finalName, item.size)
                    }
                    else -> throw protocolAbort()
                }
            }
        } finally {
            if (!committed) {
                try {
                    out.close()
                } catch (e: Exception) {
                    // Discarding anyway.
                }
                sink.discard(tempName)
            }
        }
    }

    private suspend fun streamFiles(
        ch: FrameChannel,
        items: List<OutgoingItem>,
        onProgress: (Long, Long) -> Unit,
    ) {
        val total = items.sumOf { (it as? OutgoingItem.File)?.size ?: 0L }
        var sent = 0L
        val buf = ByteArray(MAX_PAYLOAD)
        items.forEachIndexed { index, item ->
            if (item !is OutgoingItem.File) return@forEachIndexed
            val hasher = SHA256()
            item.open().use { source ->
                var remaining = item.size
                while (remaining > 0) {
                    val n = readFully(source, buf, minOf(remaining, MAX_PAYLOAD.toLong()).toInt())
                    if (n == 0) throw integrityAbort() // Source shorter than declared.
                    val chunk = buf.copyOf(n)
                    hasher.update(chunk)
                    ch.sendOrAbort(Frame(FrameType.CHUNK, chunk))
                    remaining -= n
                    sent += n
                    onProgress(sent, total)
                }
                if (!source.exhausted()) throw integrityAbort() // Source longer than declared.
            }
            ch.sendOrAbort(jsonFrame(FrameType.ITEM_END, ItemEnd(index, hasher.digest().toHex())))
        }
        if (total == 0L) onProgress(0, 0)
    }

    /** Reads up to [len] bytes into [buf], stopping early only at end of input; returns the count. */
    private fun readFully(source: Source, buf: ByteArray, len: Int): Int {
        var n = 0
        while (n < len) {
            val read = source.readAtMostTo(buf, n, len)
            if (read == -1) break
            n += read
        }
        return n
    }

    /** All checks happen before deciding and before any write. */
    private fun validateOffer(offer: Offer) {
        if (!TRANSFER_ID.matches(offer.transferId)) throw protocolAbort()
        if (offer.items.isEmpty() || offer.items.size > MAX_ITEMS) throw protocolAbort()
        for (item in offer.items) {
            if (item.size < 0) throw protocolAbort()
            if (item.kind != ItemKind.file) {
                val text = item.text ?: throw protocolAbort()
                if (text.encodeToByteArray().size.toLong() != item.size) throw protocolAbort()
            }
        }
    }

    private fun checkHello(hello: Hello) {
        if (hello.protocolVersion != PROTOCOL_VERSION) throw SessionAbort("version", notifyPeer = true)
        if (hello.intent != Intent.transfer) throw protocolAbort()
    }

    private fun OutgoingItem.toOfferItem(): OfferItem = when (this) {
        is OutgoingItem.File -> OfferItem(name, size, mime, ItemKind.file)
        is OutgoingItem.Text -> OfferItem("text", utf8Size(text), "text/plain", ItemKind.text, text)
        is OutgoingItem.Link -> OfferItem("link", utf8Size(url), "text/uri-list", ItemKind.link, url)
    }

    private fun utf8Size(s: String): Long = s.encodeToByteArray().size.toLong()

    private fun helloFrame(local: LocalInfo): Frame = jsonFrame(
        FrameType.HELLO,
        Hello(
            protocolVersion = PROTOCOL_VERSION,
            deviceId = local.deviceId,
            deviceName = local.deviceName,
            platform = local.platform,
            intent = Intent.transfer,
        ),
    )

    private fun protocolAbort() = SessionAbort("protocol", notifyPeer = true)

    private fun integrityAbort() = SessionAbort("integrity", notifyPeer = true)

    private fun errorMessage(reason: String): String = when (reason) {
        "version" -> "Unsupported protocol version; expected $PROTOCOL_VERSION"
        "integrity" -> "File size or SHA-256 mismatch"
        else -> "Unexpected or malformed transfer message"
    }

    /** Yields a frame already read (the first one after ACCEPT), then reads from the channel. */
    private class FrameReader(private val ch: FrameChannel, private var pending: Frame?) {
        suspend fun next(): Frame = pending?.also { pending = null } ?: ch.receiveOrAbort(PEER_CODES)
    }
}
