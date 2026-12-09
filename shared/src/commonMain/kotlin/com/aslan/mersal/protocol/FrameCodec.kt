package com.aslan.mersal.protocol

import kotlinx.io.EOFException
import kotlinx.io.Sink
import kotlinx.io.Source
import kotlinx.io.readByteArray

object FrameCodec {
    fun write(sink: Sink, frame: Frame) {
        val len = frame.payload.size
        if (len > MAX_PAYLOAD) throw ProtocolException("Payload too large: $len")
        sink.writeByte(frame.type.code.toByte())
        sink.writeInt(len)
        sink.write(frame.payload)
        sink.flush()
    }

    /** Returns null on clean EOF before any header byte. */
    fun read(source: Source): Frame? {
        if (source.exhausted()) return null
        try {
            val code = source.readByte().toInt() and 0xFF
            val len = source.readInt()
            if (len < 0 || len > MAX_PAYLOAD) throw ProtocolException("Invalid payload length: $len")
            val type = FrameType.fromCode(code)
                ?: throw ProtocolException("Unknown frame type: 0x${code.toString(16)}")
            return Frame(type, source.readByteArray(len))
        } catch (e: EOFException) {
            throw ProtocolException("Truncated frame")
        }
    }
}
