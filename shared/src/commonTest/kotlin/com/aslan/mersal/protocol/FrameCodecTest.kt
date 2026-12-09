package com.aslan.mersal.protocol

import kotlinx.coroutines.test.runTest
import kotlinx.io.Buffer
import kotlinx.io.readByteArray
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FrameCodecTest {
    private fun bufferOf(vararg b: Int) = Buffer().also { buf -> b.forEach { buf.writeByte(it.toByte()) } }

    @Test
    fun roundTripsEveryType() {
        for (type in FrameType.entries) {
            val frame = Frame(type, byteArrayOf(1, 2, 3, type.code.toByte()))
            val buf = Buffer()
            FrameCodec.write(buf, frame)
            assertEquals(frame, FrameCodec.read(buf))
            assertTrue(buf.exhausted())
        }
        val buf = Buffer()
        FrameCodec.write(buf, Frame(FrameType.DONE, ByteArray(0)))
        assertEquals(Frame(FrameType.DONE, ByteArray(0)), FrameCodec.read(buf))
    }

    @Test
    fun headerIsTypeThenBigEndianLength() {
        val buf = Buffer()
        FrameCodec.write(buf, Frame(FrameType.ACCEPT, byteArrayOf(9, 8)))
        assertContentEquals(byteArrayOf(0x11, 0, 0, 0, 2, 9, 8), buf.readByteArray())
    }

    @Test
    fun rejectsOversizedLengthWithoutAllocating() {
        assertFailsWith<ProtocolException> { FrameCodec.read(bufferOf(0x20, 0xFF, 0xFF, 0xFF, 0xFF)) }
        assertFailsWith<ProtocolException> { FrameCodec.read(bufferOf(0x20, 0, 1, 0, 1)) }
    }

    @Test
    fun rejectsUnknownType() {
        assertFailsWith<ProtocolException> { FrameCodec.read(bufferOf(0x55, 0, 0, 0, 0)) }
    }

    @Test
    fun truncatedPayloadThrows() {
        assertFailsWith<ProtocolException> { FrameCodec.read(bufferOf(0x01, 0, 0, 0, 5, 1, 2)) }
    }

    @Test
    fun partialHeaderThrows() {
        assertFailsWith<ProtocolException> { FrameCodec.read(bufferOf(0x01, 0, 0)) }
    }

    @Test
    fun cleanEofReturnsNull() {
        assertNull(FrameCodec.read(Buffer()))
    }

    @Test
    fun writeRejectsOversizedPayload() {
        assertFailsWith<ProtocolException> {
            FrameCodec.write(Buffer(), Frame(FrameType.CHUNK, ByteArray(MAX_PAYLOAD + 1)))
        }
    }

    @Test
    fun helloJsonUsesLowercaseIntent() {
        val frame = jsonFrame(FrameType.HELLO, Hello(deviceId = "d", deviceName = "n", platform = "jvm", intent = Intent.pair, nonce = "abc"))
        val text = frame.payload.decodeToString()
        assertTrue(text.contains("\"intent\":\"pair\""), text)
        assertTrue(text.contains("\"protocolVersion\":1"), text)
        assertEquals(Intent.pair, frame.decode<Hello>().intent)
    }

    @Test
    fun offerRoundTripsAndMalformedPayloadIsProtocolException() {
        val offer = Offer("t1", listOf(OfferItem("a.txt", 3, "text/plain", ItemKind.file), OfferItem("l", 5, "text/plain", ItemKind.link, "x.com")))
        assertEquals(offer, jsonFrame(FrameType.OFFER, offer).decode<Offer>())
        assertFailsWith<ProtocolException> { Frame(FrameType.OFFER, "nope".encodeToByteArray()).decode<Offer>() }
    }

    @Test
    fun inMemoryPairDeliversAndClosePropagates() = runTest {
        val (a, b) = inMemoryChannelPair()
        val f = Frame(FrameType.CHUNK, byteArrayOf(1))
        a.send(f)
        assertEquals(f, b.receive())
        b.send(Frame(FrameType.DONE, ByteArray(0)))
        assertEquals(FrameType.DONE, a.receive()?.type)
        a.close()
        assertNull(b.receive())
    }
}
