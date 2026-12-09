package com.aslan.mersal.platform

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.time.Instant

class DerTest {
    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    @Test
    fun derEncoderLengthForms() {
        assertContentEquals(bytes(0x7F), Der.length(127))
        assertContentEquals(bytes(0x81, 0x80), Der.length(128))
        assertContentEquals(bytes(0x81, 0xFF), Der.length(255))
        assertContentEquals(bytes(0x82, 0x01, 0x00), Der.length(256))
        assertContentEquals(bytes(0x82, 0xFF, 0xFF), Der.length(65535))
        assertContentEquals(bytes(0x83, 0x01, 0x00, 0x00), Der.length(65536))
        assertFailsWith<IllegalArgumentException> { Der.length(0x1000000) }
        // INTEGER high-bit padding and leading-zero stripping
        assertContentEquals(bytes(0x02, 0x02, 0x00, 0x80), Der.positiveInteger(bytes(0x80)))
        assertContentEquals(bytes(0x02, 0x01, 0x7F), Der.positiveInteger(bytes(0x00, 0x00, 0x7F)))
        assertContentEquals(bytes(0x02, 0x02, 0x00, 0xFF), Der.positiveInteger(bytes(0x00, 0xFF)))
        assertContentEquals(bytes(0x02, 0x01, 0x00), Der.positiveInteger(bytes(0, 0)))
    }

    @Test
    fun oidEncoding() {
        assertContentEquals(bytes(0x06, 0x08, 0x2A, 0x86, 0x48, 0xCE, 0x3D, 0x03, 0x01, 0x07), Der.oid("1.2.840.10045.3.1.7"))
        assertContentEquals(bytes(0x06, 0x03, 0x55, 0x04, 0x03), Der.oid("2.5.4.3"))
    }

    @Test
    fun timeEncodings() {
        // 2024-01-02T03:04:05Z -> UTCTime
        assertEquals("240102030405Z", Der.time(Instant.fromEpochSeconds(1704164645)).drop(2).toByteArray().decodeToString())
        assertEquals(0x17, Der.time(Instant.fromEpochSeconds(1704164645))[0].toInt())
        // 2050-01-01T00:00:00Z = 2524608000 -> GeneralizedTime
        val g = Der.time(Instant.fromEpochSeconds(2524608000))
        assertEquals(0x18, g[0].toInt())
        assertEquals("20500101000000Z", g.drop(2).toByteArray().decodeToString())
        // 2049-12-31T23:59:59Z -> UTCTime
        val u = Der.time(Instant.fromEpochSeconds(2524607999))
        assertEquals(0x17, u[0].toInt())
        assertEquals("491231235959Z", u.drop(2).toByteArray().decodeToString())
        // 1970 epoch
        assertEquals("700101000000Z", Der.time(Instant.fromEpochSeconds(0)).drop(2).toByteArray().decodeToString())
    }

    private fun iso(epoch: Long) = Der.time(Instant.fromEpochSeconds(epoch)).let {
        (if (it[0].toInt() == 0x17) "U" else "G") + it.drop(2).toByteArray().decodeToString()
    }

    @Test
    fun civilDateEdgeCases() {
        assertEquals("U000229120000Z", iso(951_825_600)) // 2000-02-29 12:00
        assertEquals("U000101000000Z", iso(946_684_800)) // 2000-01-01 (after 1999-12-31T23:59:59)
        assertEquals("U991231235959Z", iso(946_684_799))
        assertEquals("G21000228000000Z", iso(4_107_456_000)) // 2100-02-28
        assertEquals("G21000301000000Z", iso(4_107_456_000 + 86_400)) // 2100 not leap: Feb 28 -> Mar 1
        assertEquals("U240229000000Z", iso(1_709_164_800)) // 2024-02-29
        assertEquals("U241231235959Z", iso(1_735_689_599)) // end of year
        assertEquals("U250101000000Z", iso(1_735_689_600))
        assertEquals("U491231235959Z", iso(2_524_607_999))
    }

    @Test
    fun timeRejectsOutOfRangeYear() {
        assertFailsWith<IllegalArgumentException> { Der.time(Instant.fromEpochSeconds(253_402_300_800)) } // year 10000
    }

    // --- certificateCommonName on hand-assembled certs ---
    private fun cn(v: String) = Der.sequence(Der.set(Der.sequence(Der.oid("2.5.4.3"), Der.utf8String(v))))

    private fun cert(issuer: ByteArray, subject: ByteArray, withVersion: Boolean = true): ByteArray {
        val alg = Der.sequence(Der.oid("1.2.840.10045.4.3.2"))
        val validity = Der.sequence(Der.time(Instant.fromEpochSeconds(0)), Der.time(Instant.fromEpochSeconds(1_000_000_000)))
        val spki = Der.sequence(Der.sequence(Der.oid("1.2.840.10045.2.1")), Der.bitString(ByteArray(65)))
        val parts = listOfNotNull(
            if (withVersion) Der.tlv(Der.CONTEXT_0_CONSTRUCTED, Der.smallInteger(2)) else null,
            Der.positiveInteger(bytes(1)), alg, issuer, validity, subject, spki,
        )
        return Der.sequence(Der.sequence(*parts.toTypedArray()), alg, Der.bitString(bytes(1, 2, 3)))
    }

    @Test
    fun commonNameComesFromSubjectNotIssuer() {
        assertEquals("B", certificateCommonName(cert(cn("A"), cn("B"))))
    }

    @Test
    fun firstOfMultipleCommonNamesWins() {
        val subject = Der.sequence(
            Der.set(Der.sequence(Der.oid("2.5.4.10"), Der.utf8String("Org"))),
            Der.set(Der.sequence(Der.oid("2.5.4.3"), Der.utf8String("first"))),
            Der.set(Der.sequence(Der.oid("2.5.4.3"), Der.utf8String("second"))),
        )
        assertEquals("first", certificateCommonName(cert(cn("A"), subject)))
    }

    @Test
    fun commonNameWithoutVersionField() {
        assertEquals("B", certificateCommonName(cert(cn("A"), cn("B"), withVersion = false)))
    }

    @Test
    fun invalidUtf8CommonNameIsNull() {
        val bad = Der.sequence(Der.set(Der.sequence(Der.oid("2.5.4.3"), Der.tlv(Der.UTF8_STRING, bytes(0xC3, 0x28)))))
        assertNull(certificateCommonName(cert(cn("A"), bad)))
    }
}
