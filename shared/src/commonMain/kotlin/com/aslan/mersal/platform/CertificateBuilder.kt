package com.aslan.mersal.platform

import kotlin.time.Instant

/** Minimal DER encoder: just enough to emit a self-signed X.509 v3 certificate. */
internal object Der {
    const val INTEGER = 0x02
    const val BIT_STRING = 0x03
    const val OID = 0x06
    const val UTF8_STRING = 0x0C
    const val UTC_TIME = 0x17
    const val GENERALIZED_TIME = 0x18
    const val SEQUENCE = 0x30
    const val SET = 0x31
    const val CONTEXT_0_CONSTRUCTED = 0xA0

    fun length(len: Int): ByteArray = when {
        len < 0 || len > 0xFFFFFF -> throw IllegalArgumentException("DER length out of range: $len")
        len < 0x80 -> byteArrayOf(len.toByte())
        len <= 0xFF -> byteArrayOf(0x81.toByte(), len.toByte())
        len <= 0xFFFF -> byteArrayOf(0x82.toByte(), (len shr 8).toByte(), len.toByte())
        else -> byteArrayOf(
            0x83.toByte(), (len shr 16).toByte(), (len shr 8).toByte(), len.toByte(),
        )
    }

    fun tlv(tag: Int, content: ByteArray): ByteArray = byteArrayOf(tag.toByte()) + length(content.size) + content

    fun sequence(vararg parts: ByteArray): ByteArray = tlv(SEQUENCE, concat(parts))

    fun set(vararg parts: ByteArray): ByteArray = tlv(SET, concat(parts))

    private fun concat(parts: Array<out ByteArray>): ByteArray {
        val out = ByteArray(parts.sumOf { it.size })
        var pos = 0
        for (p in parts) {
            p.copyInto(out, pos)
            pos += p.size
        }
        return out
    }

    /** Positive INTEGER from big-endian unsigned magnitude bytes (strips redundant zeros, pads high bit). */
    fun positiveInteger(magnitude: ByteArray): ByteArray {
        var start = 0
        while (start < magnitude.size - 1 && magnitude[start].toInt() == 0) start++
        val trimmed = if (magnitude.isEmpty()) byteArrayOf(0) else magnitude.copyOfRange(start, magnitude.size)
        val body = if (trimmed[0].toInt() and 0x80 != 0) byteArrayOf(0) + trimmed else trimmed
        return tlv(INTEGER, body)
    }

    fun smallInteger(value: Int): ByteArray = positiveInteger(byteArrayOf(value.toByte()))

    fun oid(dotted: String): ByteArray {
        val arcs = dotted.split('.').map { it.toLong() }
        val out = ArrayList<Byte>()
        out.add((arcs[0] * 40 + arcs[1]).toByte())
        for (arc in arcs.drop(2)) {
            val groups = ArrayList<Int>()
            var v = arc
            do {
                groups.add((v and 0x7F).toInt())
                v = v shr 7
            } while (v > 0)
            for (i in groups.indices.reversed()) {
                out.add((groups[i] or if (i != 0) 0x80 else 0).toByte())
            }
        }
        return tlv(OID, out.toByteArray())
    }

    fun utf8String(s: String): ByteArray = tlv(UTF8_STRING, s.encodeToByteArray())

    fun bitString(bytes: ByteArray): ByteArray = tlv(BIT_STRING, byteArrayOf(0) + bytes)

    /** UTCTime for 1950..2049, GeneralizedTime from 2050 (RFC 5280 4.1.2.5). */
    fun time(instant: Instant): ByteArray {
        val c = civil(instant.epochSeconds)
        val year = c[0]
        require(year in 0..9999) { "year out of range for ASN.1 time: $year" }
        val rest = pad(c[1], 2) + pad(c[2], 2) + pad(c[3], 2) + pad(c[4], 2) + pad(c[5], 2) + "Z"
        return if (year in 1950..2049) {
            tlv(UTC_TIME, (pad(year % 100, 2) + rest).encodeToByteArray())
        } else {
            tlv(GENERALIZED_TIME, (pad(year, 4) + rest).encodeToByteArray())
        }
    }

    private fun pad(v: Int, width: Int): String = v.toString().padStart(width, '0')

    /** [year, month, day, hour, minute, second] in UTC (Hinnant civil-from-days). */
    private fun civil(epochSeconds: Long): IntArray {
        val days = epochSeconds.floorDiv(86_400L)
        val secOfDay = (epochSeconds - days * 86_400L).toInt()
        val z = days + 719_468
        val era = z.floorDiv(146_097L)
        val doe = z - era * 146_097
        val yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365
        val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        val mp = (5 * doy + 2) / 153
        val d = (doy - (153 * mp + 2) / 5 + 1).toInt()
        val m = (if (mp < 10) mp + 3 else mp - 9).toInt()
        val y = (yoe + era * 400 + if (m <= 2) 1 else 0).toInt()
        return intArrayOf(y, m, d, secOfDay / 3600, secOfDay % 3600 / 60, secOfDay % 60)
    }
}

object CertificateBuilder {
    private const val OID_ECDSA_SHA256 = "1.2.840.10045.4.3.2"
    private const val OID_EC_PUBLIC_KEY = "1.2.840.10045.2.1"
    private const val OID_P256 = "1.2.840.10045.3.1.7"
    private const val OID_COMMON_NAME = "2.5.4.3"

    /**
     * Builds a DER X.509 v3 self-signed certificate (subject = issuer = CN=[deviceId]).
     * [sign] must return a DER-encoded ECDSA-with-SHA256 signature over its input.
     */
    fun selfSigned(
        deviceId: String,
        publicKeyX963: ByteArray,
        serial: ByteArray,
        notBefore: Instant,
        notAfter: Instant,
        sign: (ByteArray) -> ByteArray,
    ): ByteArray {
        require(publicKeyX963.size == 65 && publicKeyX963[0].toInt() == 0x04) {
            "publicKeyX963 must be 65 bytes starting with 0x04"
        }
        val significant = serial.dropWhile { it.toInt() == 0 }
        require(significant.isNotEmpty()) { "serial must be non-zero" }
        require(significant.size <= 20 && (significant.size < 20 || significant[0].toInt() >= 0)) {
            "serial must be at most 20 octets as a DER INTEGER"
        }
        val sigAlg = Der.sequence(Der.oid(OID_ECDSA_SHA256))
        val name = Der.sequence(
            Der.set(Der.sequence(Der.oid(OID_COMMON_NAME), Der.utf8String(deviceId))),
        )
        val spki = Der.sequence(
            Der.sequence(Der.oid(OID_EC_PUBLIC_KEY), Der.oid(OID_P256)),
            Der.bitString(publicKeyX963),
        )
        val tbs = Der.sequence(
            Der.tlv(Der.CONTEXT_0_CONSTRUCTED, Der.smallInteger(2)),
            Der.positiveInteger(serial),
            sigAlg,
            name,
            Der.sequence(Der.time(notBefore), Der.time(notAfter)),
            name,
            spki,
        )
        return Der.sequence(tbs, sigAlg, Der.bitString(sign(tbs)))
    }
}

/**
 * Returns the first CN (OID 2.5.4.3) value in the certificate's subject, or null if the input is
 * malformed or has none. Never throws.
 */
fun certificateCommonName(der: ByteArray): String? = try {
    parseCommonName(der)
} catch (_: Exception) {
    null
}

private class Tlv(val tag: Int, val start: Int, val end: Int, val next: Int)

private fun readTlv(b: ByteArray, pos: Int, limit: Int): Tlv? {
    if (pos < 0 || pos + 2 > limit || limit > b.size) return null
    val tag = b[pos].toInt() and 0xFF
    val first = b[pos + 1].toInt() and 0xFF
    var p = pos + 2
    val len: Int
    if (first < 0x80) {
        len = first
    } else {
        val n = first and 0x7F
        if (n == 0 || n > 3 || p + n > limit) return null
        var l = 0
        repeat(n) { l = (l shl 8) or (b[p++].toInt() and 0xFF) }
        len = l
    }
    if (len < 0 || len > limit - p) return null
    return Tlv(tag, p, p + len, p + len)
}

private val CN_OID_BYTES = byteArrayOf(0x55, 0x04, 0x03)

private fun parseCommonName(b: ByteArray): String? {
    val cert = readTlv(b, 0, b.size)?.takeIf { it.tag == Der.SEQUENCE } ?: return null
    val tbs = readTlv(b, cert.start, cert.end)?.takeIf { it.tag == Der.SEQUENCE } ?: return null
    var pos = tbs.start
    var t = readTlv(b, pos, tbs.end) ?: return null
    if (t.tag == Der.CONTEXT_0_CONSTRUCTED) { // explicit version
        pos = t.next
        t = readTlv(b, pos, tbs.end) ?: return null
    }
    // serial, signature, issuer, validity, then subject
    repeat(4) {
        pos = t.next
        t = readTlv(b, pos, tbs.end) ?: return null
    }
    val subject = t
    if (subject.tag != Der.SEQUENCE) return null
    var rdnPos = subject.start
    while (rdnPos < subject.end) {
        val rdn = readTlv(b, rdnPos, subject.end) ?: return null
        rdnPos = rdn.next
        if (rdn.tag != Der.SET) continue
        var atvPos = rdn.start
        while (atvPos < rdn.end) {
            val atv = readTlv(b, atvPos, rdn.end) ?: return null
            atvPos = atv.next
            if (atv.tag != Der.SEQUENCE) continue
            val oid = readTlv(b, atv.start, atv.end) ?: continue
            if (oid.tag != Der.OID || oid.end - oid.start != 3) continue
            if (!CN_OID_BYTES.indices.all { b[oid.start + it] == CN_OID_BYTES[it] }) continue
            val value = readTlv(b, oid.next, atv.end) ?: return null
            return b.copyOfRange(value.start, value.end).decodeToString(throwOnInvalidSequence = true)
        }
    }
    return null
}
