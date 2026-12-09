package com.aslan.mersal.protocol

const val MAX_PAYLOAD = 65536

enum class FrameType(val code: Int) {
    HELLO(0x01),
    PAIR_CONFIRM(0x02),
    PAIR_REVEAL(0x03),
    OFFER(0x10),
    ACCEPT(0x11),
    REJECT(0x12),
    CHUNK(0x20),
    ITEM_END(0x21),
    DONE(0x30),
    ERROR(0x7F);

    companion object {
        fun fromCode(code: Int): FrameType? = entries.firstOrNull { it.code == code }
    }
}

class ProtocolException(message: String) : Exception(message)

class Frame(val type: FrameType, val payload: ByteArray) {
    override fun equals(other: Any?): Boolean =
        other is Frame && type == other.type && payload.contentEquals(other.payload)

    override fun hashCode(): Int = 31 * type.hashCode() + payload.contentHashCode()

    override fun toString(): String = "Frame($type, ${payload.size} bytes)"
}
