package com.aslan.mersal.pairing

import com.aslan.mersal.platform.secureRandomBytes
import com.aslan.mersal.protocol.Fingerprint
import com.aslan.mersal.protocol.sha256
import com.aslan.mersal.protocol.toHex
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class PairingCodeTest {
    private fun fp(b: Int) = Fingerprint(ByteArray(32) { b.toByte() })
    private fun nonce(b: Int) = ByteArray(32) { b.toByte() }

    @Test
    fun knownVector() {
        assertEquals("1920", PairingCode.derive(fp(1), fp(2), nonce(3), nonce(4)))
    }

    @Test
    fun orderMatters() {
        assertEquals("8764", PairingCode.derive(fp(2), fp(1), nonce(4), nonce(3)))
    }

    @Test
    fun alwaysFourDigits() {
        val re = Regex("^\\d{4}$")
        repeat(200) {
            val code = PairingCode.derive(
                Fingerprint(secureRandomBytes(32)), Fingerprint(secureRandomBytes(32)),
                secureRandomBytes(32), secureRandomBytes(32),
            )
            assertTrue(re.matches(code), code)
        }
    }

    @Test
    fun sha256Vector() {
        assertEquals(
            "71272390663ee046def6efe8eec53ccc73636a237c733329a7a3cdf3435d6600",
            sha256("hello mersal".encodeToByteArray()).toHex(),
        )
    }

    @Test
    fun fingerprintHexRoundTrip() {
        val f = Fingerprint(ByteArray(32) { it.toByte() })
        assertEquals(f, Fingerprint.ofHex(f.hex))
        assertEquals(f, Fingerprint.ofHex(f.hex.uppercase()))
        assertEquals(f.hex, f.toString())
        assertContentEquals(f.bytes, Fingerprint.ofHex(f.hex).bytes)
        assertEquals(f.hashCode(), Fingerprint.ofHex(f.hex).hashCode())
    }

    @Test
    fun fingerprintRejectsWrongLength() {
        assertFailsWith<IllegalArgumentException> { Fingerprint(ByteArray(31)) }
        assertFailsWith<IllegalArgumentException> { Fingerprint.ofHex("abcd") }
        assertFailsWith<IllegalArgumentException> { Fingerprint.ofHex("zz".repeat(32)) }
    }

    @Test
    fun fingerprintOfDerIsSha256() {
        val der = byteArrayOf(1, 2, 3)
        assertContentEquals(sha256(der), Fingerprint.ofDer(der).bytes)
    }

    @Test
    fun secureRandomBytesHasRequestedSizeAndVaries() {
        val a = secureRandomBytes(32)
        val b = secureRandomBytes(32)
        assertEquals(32, a.size)
        assertNotEquals(a.toList(), b.toList())
    }
}
