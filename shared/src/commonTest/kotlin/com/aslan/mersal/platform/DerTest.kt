package com.aslan.mersal.platform

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.time.Instant

class DerTest {
    private fun bytes(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    @Test
    fun derEncoderLengthForms() {
        assertContentEquals(bytes(0x7F), Der.length(127))
        assertContentEquals(bytes(0x81, 0x80), Der.length(128))
        assertContentEquals(bytes(0x81, 0xFF), Der.length(255))
        assertContentEquals(bytes(0x82, 0x01, 0x00), Der.length(256))
        assertContentEquals(bytes(0x83, 0x01, 0x00, 0x00), Der.length(65536))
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
}
