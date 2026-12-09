package com.aslan.mersal.pairing

import com.aslan.mersal.protocol.Fingerprint
import com.aslan.mersal.protocol.sha256

object PairingCode {
    /** u32be(SHA-256(fpC || fpS || nonceC || nonceS)[0..4]) mod 10000, zero-padded to 4 digits. */
    fun derive(
        fpClient: Fingerprint,
        fpServer: Fingerprint,
        nonceClient: ByteArray,
        nonceServer: ByteArray,
    ): String {
        val h = sha256(fpClient.bytes + fpServer.bytes + nonceClient + nonceServer)
        val v = ((h[0].toLong() and 0xFF) shl 24) or ((h[1].toLong() and 0xFF) shl 16) or
            ((h[2].toLong() and 0xFF) shl 8) or (h[3].toLong() and 0xFF)
        return (v % 10000).toString().padStart(4, '0')
    }
}
