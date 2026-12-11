package com.aslan.mersal.transfer

import com.aslan.mersal.pairing.LocalInfo
import com.aslan.mersal.protocol.ErrorMsg
import com.aslan.mersal.protocol.Fingerprint
import com.aslan.mersal.protocol.Frame
import com.aslan.mersal.protocol.FrameChannel
import com.aslan.mersal.protocol.FrameType
import com.aslan.mersal.protocol.Hello
import com.aslan.mersal.protocol.Intent
import com.aslan.mersal.protocol.ItemEnd
import com.aslan.mersal.protocol.ItemKind
import com.aslan.mersal.protocol.Offer
import com.aslan.mersal.protocol.OfferItem
import com.aslan.mersal.protocol.Reject
import com.aslan.mersal.protocol.decode
import com.aslan.mersal.protocol.inMemoryChannelPair
import com.aslan.mersal.protocol.jsonFrame
import com.aslan.mersal.protocol.sha256
import com.aslan.mersal.protocol.toHex
import com.aslan.mersal.trust.MemoryTextStorage
import com.aslan.mersal.trust.TrustStore
import com.aslan.mersal.trust.TrustedPeer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import kotlinx.io.Buffer
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class TransferSessionTest {
    private fun fp(b: Int) = Fingerprint(ByteArray(32) { b.toByte() })

    private val senderInfo = LocalInfo("sender-id", "Sender Phone", "android")
    private val receiverInfo = LocalInfo("receiver-id", "Receiver Laptop", "desktop")
    private val senderFp = fp(1)
    private val transferId = "t-123"

    private fun bytes(n: Int) = ByteArray(n) { (it * 31 % 251).toByte() }

    private fun fileItem(name: String, data: ByteArray) =
        OutgoingItem.File(name, data.size.toLong(), "application/octet-stream") { Buffer().apply { write(data) } }

    private fun trustStore(fpHex: String? = null) = TrustStore(MemoryTextStorage()).apply {
        if (fpHex != null) add(TrustedPeer(senderInfo.deviceId, senderInfo.deviceName, fpHex))
    }

    private fun CoroutineScope.startReceiver(
        ch: FrameChannel,
        trust: TrustStore,
        sink: FileSink,
        policy: ReceivePolicy = ReceivePolicy.ASK,
        ask: suspend (Hello, Offer) -> Boolean,
    ) = async {
        val hello = ch.receive()!!.decode<Hello>()
        TransferSession.receive(ch, hello, receiverInfo, senderFp, trust, policy, sink) { h, o -> decision(ask(h, o)) }
    }

    private fun decision(accept: Boolean) = if (accept) OfferDecision.ACCEPT else OfferDecision.DECLINE

    private fun senderHello(version: Int = 1, intent: Intent = Intent.transfer) =
        Hello(version, senderInfo.deviceId, senderInfo.deviceName, senderInfo.platform, intent)

    /** Hand-rolled sender: HELLO, OFFER, then expects ACCEPT. */
    private suspend fun FrameChannel.hostileStart(offer: Offer) {
        send(jsonFrame(FrameType.HELLO, senderHello()))
        assertEquals(FrameType.HELLO, receive()!!.type)
        send(jsonFrame(FrameType.OFFER, offer))
        assertEquals(FrameType.ACCEPT, receive()!!.type)
    }

    private suspend fun FrameChannel.readError(): ErrorMsg {
        var f = receive()!!
        while (f.type != FrameType.ERROR) f = receive()!!
        return f.decode()
    }

    private fun fileOffer(size: Long, name: String = "a.bin") =
        Offer(transferId, listOf(OfferItem(name, size, "application/octet-stream", ItemKind.file)))

    @Test
    fun trustedPeerAutoAcceptsFileTextLink() = runTest(timeout = 10.seconds) {
        val (c, s) = inMemoryChannelPair()
        val sink = MemoryFileSink()
        val data = bytes(200_000)
        var asked = false
        val receiver = startReceiver(s, trustStore(senderFp.hex), sink) { _, _ -> asked = true; true }
        val items = listOf(fileItem("photo.jpg", data), OutgoingItem.Text("hi"), OutgoingItem.Link("https://x.y"))
        val sent = TransferSession.send(c, senderInfo, items, transferId)

        assertEquals(TransferResult.Sent(3), sent)
        val received = receiver.await()
        assertTrue(received is TransferResult.Received)
        assertEquals(senderInfo.deviceId, received.from.deviceId)
        assertEquals(3, received.items.size)
        val file = received.items[0] as ReceivedItem.File
        assertEquals("photo.jpg", file.name)
        assertEquals(200_000L, file.size)
        assertContentEquals(data, sink.files.getValue(file.path))
        assertEquals(ReceivedItem.Text("hi"), received.items[1])
        assertEquals(ReceivedItem.Link("https://x.y"), received.items[2])
        assertFalse(asked)
        assertTrue(sink.temps.isEmpty())
    }

    @Test
    fun untrustedAskDeclined() = runTest(timeout = 10.seconds) {
        val (c, s) = inMemoryChannelPair()
        val sink = MemoryFileSink()
        var askedOffer: Offer? = null
        val receiver = startReceiver(s, trustStore(), sink) { _, offer -> askedOffer = offer; false }
        val sent = TransferSession.send(c, senderInfo, listOf(fileItem("a.txt", bytes(10))), transferId)

        assertEquals(TransferResult.Rejected("declined"), sent)
        assertEquals(TransferResult.Rejected("declined"), receiver.await())
        assertEquals("a.txt", askedOffer!!.items.single().name)
        assertTrue(sink.files.isEmpty())
        assertTrue(sink.temps.isEmpty())
    }

    @Test
    fun untrustedAskAcceptedReceives() = runTest(timeout = 10.seconds) {
        val (c, s) = inMemoryChannelPair()
        val sink = MemoryFileSink()
        val receiver = startReceiver(s, trustStore(), sink) { _, _ -> true }
        val sent = TransferSession.send(c, senderInfo, listOf(fileItem("a.txt", bytes(10))), transferId)

        assertEquals(TransferResult.Sent(1), sent)
        val received = receiver.await() as TransferResult.Received
        assertContentEquals(bytes(10), sink.files.getValue((received.items.single() as ReceivedItem.File).path))
    }

    @Test
    fun onlyMyDevicesRejectsUntrustedWithoutAsking() = runTest(timeout = 10.seconds) {
        val (c, s) = inMemoryChannelPair()
        val sink = MemoryFileSink()
        var asked = false
        val receiver = startReceiver(s, trustStore(), sink, ReceivePolicy.ONLY_MY_DEVICES) { _, _ -> asked = true; true }
        val sent = TransferSession.send(c, senderInfo, listOf(OutgoingItem.Text("hi")), transferId)

        assertEquals(TransferResult.Rejected("untrusted"), sent)
        assertEquals(TransferResult.Rejected("untrusted"), receiver.await())
        assertFalse(asked)
    }

    @Test
    fun knownIdWrongFingerprintIsUntrusted() = runTest(timeout = 10.seconds) {
        val (c, s) = inMemoryChannelPair()
        val sink = MemoryFileSink()
        val receiver = startReceiver(s, trustStore(fp(9).hex), sink, ReceivePolicy.ONLY_MY_DEVICES) { _, _ -> true }
        val sent = TransferSession.send(c, senderInfo, listOf(fileItem("a", bytes(5))), transferId)

        assertEquals(TransferResult.Rejected("untrusted"), sent)
        assertEquals(TransferResult.Rejected("untrusted"), receiver.await())
        assertTrue(sink.files.isEmpty())
    }

    @Test
    fun hostileNameLandsSanitized() = runTest(timeout = 10.seconds) {
        val (c, s) = inMemoryChannelPair()
        val sink = MemoryFileSink()
        val receiver = startReceiver(s, trustStore(senderFp.hex), sink) { _, _ -> true }
        TransferSession.send(c, senderInfo, listOf(fileItem("../../evil.sh", bytes(3))), transferId)

        val received = receiver.await() as TransferResult.Received
        val file = received.items.single() as ReceivedItem.File
        assertEquals("evil.sh", file.name)
        assertEquals(setOf("evil.sh"), sink.files.keys)
    }

    @Test
    fun nameCollisionGetsSuffix() = runTest(timeout = 10.seconds) {
        val (c, s) = inMemoryChannelPair()
        val sink = MemoryFileSink()
        sink.put("report.pdf", bytes(1))
        val receiver = startReceiver(s, trustStore(senderFp.hex), sink) { _, _ -> true }
        TransferSession.send(
            c, senderInfo, listOf(fileItem("report.pdf", bytes(4)), fileItem("report.pdf", bytes(6))), transferId,
        )

        val received = receiver.await() as TransferResult.Received
        val names = received.items.map { (it as ReceivedItem.File).name }
        val stamp = Regex("""\d{4}-\d{2}-\d{2} \d{2}-\d{2}-\d{2}""")
        assertTrue(Regex("report $stamp\\.pdf").matches(names[0]), names[0])
        assertTrue(names[1] == names[0].removeSuffix(".pdf") + " (1).pdf" || Regex("report $stamp\\.pdf").matches(names[1]), names[1])
        assertContentEquals(bytes(1), sink.files.getValue("report.pdf"))
        assertContentEquals(bytes(4), sink.files.getValue(names[0]))
        assertContentEquals(bytes(6), sink.files.getValue(names[1]))
    }

    @Test
    fun zeroByteFileIsReceived() = runTest(timeout = 10.seconds) {
        val (c, s) = inMemoryChannelPair()
        val sink = MemoryFileSink()
        val progress = mutableListOf<Pair<Long, Long>>()
        val receiver = startReceiver(s, trustStore(senderFp.hex), sink) { _, _ -> true }
        val sent = TransferSession.send(c, senderInfo, listOf(fileItem("empty", ByteArray(0))), transferId) { a, b ->
            progress += a to b
        }

        assertEquals(TransferResult.Sent(1), sent)
        val received = receiver.await() as TransferResult.Received
        assertEquals(ReceivedItem.File("empty", "empty", 0), received.items.single())
        assertContentEquals(ByteArray(0), sink.files.getValue("empty"))
        assertEquals(listOf(0L to 0L), progress)
    }

    @Test
    fun hashMismatchDiscardsAndReportsIntegrity() = runTest(timeout = 10.seconds) {
        val (c, s) = inMemoryChannelPair()
        val sink = MemoryFileSink()
        val receiver = startReceiver(s, trustStore(senderFp.hex), sink) { _, _ -> true }
        c.hostileStart(fileOffer(4))
        c.send(Frame(FrameType.CHUNK, bytes(4)))
        c.send(jsonFrame(FrameType.ITEM_END, ItemEnd(0, sha256(bytes(5)).toHex())))

        assertEquals(TransferResult.Failed("integrity"), receiver.await())
        assertTrue(sink.files.isEmpty())
        assertTrue(sink.temps.isEmpty())
        assertEquals("integrity", c.readError().code)
    }

    @Test
    fun uppercaseHashIsAccepted() = runTest(timeout = 10.seconds) {
        val (c, s) = inMemoryChannelPair()
        val sink = MemoryFileSink()
        val receiver = startReceiver(s, trustStore(senderFp.hex), sink) { _, _ -> true }
        c.hostileStart(fileOffer(4))
        c.send(Frame(FrameType.CHUNK, bytes(4)))
        c.send(jsonFrame(FrameType.ITEM_END, ItemEnd(0, sha256(bytes(4)).toHex().uppercase())))
        c.send(Frame(FrameType.DONE, ByteArray(0)))

        assertTrue(receiver.await() is TransferResult.Received)
        assertContentEquals(bytes(4), sink.files.getValue("a.bin"))
    }

    @Test
    fun extraBytesBeyondSizeIsIntegrityFailure() = runTest(timeout = 10.seconds) {
        val (c, s) = inMemoryChannelPair()
        val sink = MemoryFileSink()
        val receiver = startReceiver(s, trustStore(senderFp.hex), sink) { _, _ -> true }
        c.hostileStart(fileOffer(4))
        c.send(Frame(FrameType.CHUNK, bytes(3)))
        c.send(Frame(FrameType.CHUNK, bytes(3)))

        assertEquals(TransferResult.Failed("integrity"), withTimeout(1.seconds) { receiver.await() })
        assertTrue(sink.files.isEmpty())
        assertTrue(sink.temps.isEmpty())
        assertEquals("integrity", c.readError().code)
    }

    @Test
    fun shortFileIsIntegrityFailure() = runTest(timeout = 10.seconds) {
        val (c, s) = inMemoryChannelPair()
        val sink = MemoryFileSink()
        val receiver = startReceiver(s, trustStore(senderFp.hex), sink) { _, _ -> true }
        c.hostileStart(fileOffer(4))
        c.send(Frame(FrameType.CHUNK, bytes(3)))
        c.send(jsonFrame(FrameType.ITEM_END, ItemEnd(0, sha256(bytes(3)).toHex())))

        assertEquals(TransferResult.Failed("integrity"), receiver.await())
        assertTrue(sink.files.isEmpty())
        assertTrue(sink.temps.isEmpty())
    }

    @Test
    fun wrongItemEndIndexIsProtocolFailure() = runTest(timeout = 10.seconds) {
        val (c, s) = inMemoryChannelPair()
        val sink = MemoryFileSink()
        val receiver = startReceiver(s, trustStore(senderFp.hex), sink) { _, _ -> true }
        c.hostileStart(fileOffer(4))
        c.send(Frame(FrameType.CHUNK, bytes(4)))
        c.send(jsonFrame(FrameType.ITEM_END, ItemEnd(7, sha256(bytes(4)).toHex())))

        assertEquals(TransferResult.Failed("protocol"), receiver.await())
        assertTrue(sink.temps.isEmpty())
        assertEquals("protocol", c.readError().code)
    }

    @Test
    fun failureKeepsEarlierCommittedItems() = runTest(timeout = 10.seconds) {
        val (c, s) = inMemoryChannelPair()
        val sink = MemoryFileSink()
        val receiver = startReceiver(s, trustStore(senderFp.hex), sink) { _, _ -> true }
        val offer = Offer(
            transferId,
            listOf(
                OfferItem("one", 2, "x", ItemKind.file),
                OfferItem("two", 2, "x", ItemKind.file),
            ),
        )
        c.hostileStart(offer)
        c.send(Frame(FrameType.CHUNK, bytes(2)))
        c.send(jsonFrame(FrameType.ITEM_END, ItemEnd(0, sha256(bytes(2)).toHex())))
        c.send(Frame(FrameType.CHUNK, bytes(2)))
        c.send(jsonFrame(FrameType.ITEM_END, ItemEnd(1, "00")))

        assertEquals(TransferResult.Failed("integrity"), receiver.await())
        assertEquals(setOf("one"), sink.files.keys)
        assertTrue(sink.temps.isEmpty())
    }

    @Test
    fun senderDisconnectsMidFile() = runTest(timeout = 10.seconds) {
        val (c, s) = inMemoryChannelPair()
        val sink = MemoryFileSink()
        val receiver = startReceiver(s, trustStore(senderFp.hex), sink) { _, _ -> true }
        c.hostileStart(fileOffer(100))
        c.send(Frame(FrameType.CHUNK, bytes(10)))
        c.close()

        assertEquals(TransferResult.Failed("disconnected"), withTimeout(1.seconds) { receiver.await() })
        assertTrue(sink.files.isEmpty())
        assertTrue(sink.temps.isEmpty())
    }

    @Test
    fun peerDisconnectWhileAskingCancelsAsk() = runTest(timeout = 10.seconds) {
        val (c, s) = inMemoryChannelPair()
        val sink = MemoryFileSink()
        val askCancelled = CompletableDeferred<Boolean>()
        val receiver = startReceiver(s, trustStore(), sink) { _, _ ->
            try {
                awaitCancellation()
            } finally {
                askCancelled.complete(true)
            }
        }
        c.send(jsonFrame(FrameType.HELLO, senderHello()))
        c.receive()
        c.send(jsonFrame(FrameType.OFFER, fileOffer(1)))
        c.close()

        assertEquals(TransferResult.Failed("disconnected"), withTimeout(1.seconds) { receiver.await() })
        assertTrue(askCancelled.await())
    }

    @Test
    fun busyDecisionRejectsWithBusy() = runTest(timeout = 10.seconds) {
        val (c, s) = inMemoryChannelPair()
        val sink = MemoryFileSink()
        val receiver = async {
            val hello = s.receive()!!.decode<Hello>()
            TransferSession.receive(s, hello, receiverInfo, senderFp, trustStore(), ReceivePolicy.ASK, sink) { _, _ ->
                OfferDecision.BUSY
            }
        }
        val sent = TransferSession.send(c, senderInfo, listOf(OutgoingItem.Text("hi")), transferId)
        assertEquals(TransferResult.Rejected("busy"), sent)
        assertEquals(TransferResult.Rejected("busy"), receiver.await())
        assertTrue(sink.files.isEmpty() && sink.temps.isEmpty())
    }

    @Test
    fun askThrowingCancellationIsDecline() = runTest(timeout = 10.seconds) {
        val (c, s) = inMemoryChannelPair()
        val receiver = startReceiver(s, trustStore(), MemoryFileSink()) { _, _ -> throw CancellationException("dismissed") }
        val sent = TransferSession.send(c, senderInfo, listOf(OutgoingItem.Text("hi")), transferId)

        assertEquals(TransferResult.Rejected("declined"), sent)
        assertEquals(TransferResult.Rejected("declined"), receiver.await())
    }

    @Test
    fun invalidOffersAreProtocolFailures() = runTest(timeout = 10.seconds) {
        val bad = listOf(
            Offer(transferId, emptyList()),
            Offer(transferId, List(1001) { OfferItem("t", 1, "text/plain", ItemKind.text, "a") }),
            Offer(transferId, listOf(OfferItem("f", -1, "x", ItemKind.file))),
            Offer(transferId, listOf(OfferItem("t", 3, "text/plain", ItemKind.text, "hi"))),
            Offer(transferId, listOf(OfferItem("t", 0, "text/plain", ItemKind.text, null))),
            Offer(transferId, listOf(OfferItem("l", 2, "text/uri-list", ItemKind.link, null))),
            Offer("../../etc", listOf(OfferItem("f", 1, "x", ItemKind.file))),
        )
        for (offer in bad) {
            val (c, s) = inMemoryChannelPair()
            val sink = MemoryFileSink()
            var asked = false
            val receiver = startReceiver(s, trustStore(), sink) { _, _ -> asked = true; true }
            c.send(jsonFrame(FrameType.HELLO, senderHello()))
            c.receive()
            c.send(jsonFrame(FrameType.OFFER, offer))

            assertEquals(TransferResult.Failed("protocol"), receiver.await(), "offer $offer")
            assertEquals("protocol", c.readError().code)
            assertFalse(asked)
            assertTrue(sink.files.isEmpty() && sink.temps.isEmpty())
        }
    }

    @Test
    fun receiverRejectsWrongVersion() = runTest(timeout = 10.seconds) {
        val (c, s) = inMemoryChannelPair()
        val result = TransferSession.receive(
            s, senderHello(version = 2), receiverInfo, senderFp, trustStore(), ReceivePolicy.ASK, MemoryFileSink(),
        ) { _, _ -> OfferDecision.ACCEPT }
        assertEquals(TransferResult.Failed("version"), result)
        assertEquals("version", c.readError().code)
    }

    @Test
    fun receiverRejectsPairIntent() = runTest(timeout = 10.seconds) {
        val (c, s) = inMemoryChannelPair()
        val result = TransferSession.receive(
            s, senderHello(intent = Intent.pair), receiverInfo, senderFp, trustStore(), ReceivePolicy.ASK, MemoryFileSink(),
        ) { _, _ -> OfferDecision.ACCEPT }
        assertEquals(TransferResult.Failed("protocol"), result)
        assertEquals("protocol", c.readError().code)
    }

    @Test
    fun senderSeesVersionErrorFromReceiver() = runTest(timeout = 10.seconds) {
        val (c, s) = inMemoryChannelPair()
        val peer = async {
            s.receive()
            s.send(jsonFrame(FrameType.ERROR, ErrorMsg("version", "nope")))
        }
        val sent = TransferSession.send(c, senderInfo, listOf(OutgoingItem.Text("hi")), transferId)
        peer.await()
        assertEquals(TransferResult.Failed("version"), sent)
    }

    @Test
    fun senderGetsRejectReason() = runTest(timeout = 10.seconds) {
        val (c, s) = inMemoryChannelPair()
        val peer = async {
            s.receive()
            s.send(jsonFrame(FrameType.HELLO, Hello(1, "r", "R", "desktop", Intent.transfer)))
            assertEquals(FrameType.OFFER, s.receive()!!.type)
            s.send(jsonFrame(FrameType.REJECT, Reject("busy")))
        }
        val sent = TransferSession.send(c, senderInfo, listOf(OutgoingItem.Text("hi")), transferId)
        peer.await()
        assertEquals(TransferResult.Rejected("busy"), sent)
    }

    @Test
    fun senderOfferDescribesTextAndLink() = runTest(timeout = 10.seconds) {
        val (c, s) = inMemoryChannelPair()
        val offer = CompletableDeferred<Offer>()
        val peer = async {
            s.receive()
            s.send(jsonFrame(FrameType.HELLO, Hello(1, "r", "R", "desktop", Intent.transfer)))
            offer.complete(s.receive()!!.decode())
            s.send(jsonFrame(FrameType.REJECT, Reject("declined")))
        }
        TransferSession.send(c, senderInfo, listOf(OutgoingItem.Text("héllo"), OutgoingItem.Link("https://x.y")), transferId)
        peer.await()
        assertEquals(
            Offer(
                transferId,
                listOf(
                    OfferItem("text", 6, "text/plain", ItemKind.text, "héllo"),
                    OfferItem("link", 11, "text/uri-list", ItemKind.link, "https://x.y"),
                ),
            ),
            offer.await(),
        )
    }

    @Test
    fun progressReachesTotal() = runTest(timeout = 10.seconds) {
        val (c, s) = inMemoryChannelPair()
        val progress = mutableListOf<Pair<Long, Long>>()
        val receiver = startReceiver(s, trustStore(senderFp.hex), MemoryFileSink()) { _, _ -> true }
        val items = listOf(fileItem("a", bytes(200_000)), OutgoingItem.Text("hi"), fileItem("b", bytes(10)))
        TransferSession.send(c, senderInfo, items, transferId) { a, b -> progress += a to b }
        receiver.await()

        val total = 200_010L
        assertTrue(progress.all { it.second == total })
        assertEquals(progress.map { it.first }.sorted(), progress.map { it.first })
        assertEquals(listOf(65_536L, 131_072L, 196_608L, 200_000L, 200_010L), progress.map { it.first })
    }
}
