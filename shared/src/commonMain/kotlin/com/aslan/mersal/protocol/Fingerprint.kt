package com.aslan.mersal.protocol

import org.kotlincrypto.hash.sha2.SHA256

fun sha256(bytes: ByteArray): ByteArray = SHA256().digest(bytes)

fun ByteArray.toHex(): String {
    val digits = "0123456789abcdef"
    val sb = StringBuilder(size * 2)
    for (b in this) {
        val v = b.toInt() and 0xFF
        sb.append(digits[v ushr 4]).append(digits[v and 0x0F])
    }
    return sb.toString()
}

/** SHA-256 fingerprint (32 bytes) of a certificate's DER encoding. */
class Fingerprint(bytes: ByteArray) {
    init {
        require(bytes.size == 32) { "Fingerprint must be 32 bytes, was ${bytes.size}" }
    }

    private val data: ByteArray = bytes.copyOf()

    val bytes: ByteArray get() = data.copyOf()

    val hex: String get() = data.toHex()

    override fun equals(other: Any?): Boolean = other is Fingerprint && data.contentEquals(other.data)

    override fun hashCode(): Int = data.contentHashCode()

    override fun toString(): String = hex

    companion object {
        fun ofHex(hex: String): Fingerprint {
            require(hex.length == 64) { "Fingerprint hex must be 64 chars" }
            val out = ByteArray(32) { i ->
                val hi = hex[i * 2].digitToIntOrNull(16)
                val lo = hex[i * 2 + 1].digitToIntOrNull(16)
                require(hi != null && lo != null) { "Invalid hex character" }
                ((hi shl 4) or lo).toByte()
            }
            return Fingerprint(out)
        }

        fun ofDer(der: ByteArray): Fingerprint = Fingerprint(sha256(der))
    }
}
