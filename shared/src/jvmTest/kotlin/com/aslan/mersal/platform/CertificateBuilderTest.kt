package com.aslan.mersal.platform

import java.io.ByteArrayInputStream
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.nio.file.Files
import java.util.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class CertificateBuilderTest {
    private fun x963(pub: ECPublicKey): ByteArray {
        fun fix(b: java.math.BigInteger): ByteArray {
            val raw = b.toByteArray().dropWhile { it.toInt() == 0 }.toByteArray()
            return ByteArray(32 - raw.size) + raw
        }
        return byteArrayOf(4) + fix(pub.w.affineX) + fix(pub.w.affineY)
    }

    private fun build(deviceId: String, serial: ByteArray, nb: Instant, na: Instant): Pair<ByteArray, java.security.PublicKey> {
        val kp = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()
        val der = CertificateBuilder.selfSigned(deviceId, x963(kp.public as ECPublicKey), serial, nb, na) { tbs ->
            Signature.getInstance("SHA256withECDSA").run { initSign(kp.private); update(tbs); sign() }
        }
        return der to kp.public
    }

    private fun parse(der: ByteArray) =
        CertificateFactory.getInstance("X.509").generateCertificate(ByteArrayInputStream(der)) as X509Certificate

    private val now = Instant.fromEpochSeconds(1_800_000_000)
    private val plus20 = Instant.fromEpochSeconds(1_800_000_000 + 20L * 365 * 86400)

    @Test
    fun builtCertParsesAndVerifies() {
        val id = "3f2c8a1e-0000-4000-8000-123456789abc"
        val (der, pub) = build(id, byteArrayOf(0x81.toByte(), 1, 2, 3), now, plus20)
        val cert = parse(der)
        cert.verify(pub)
        assertEquals("CN=$id", cert.subjectX500Principal.name)
        assertEquals(cert.subjectX500Principal, cert.issuerX500Principal)
        assertEquals("EC", cert.publicKey.algorithm)
        assertEquals(256, (cert.publicKey as ECPublicKey).params.order.bitLength())
        assertEquals("1.2.840.10045.4.3.2", cert.sigAlgOID)
        assertEquals(3, cert.version)
        assertEquals(now.epochSeconds, cert.notBefore.time / 1000)
        assertEquals(plus20.epochSeconds, cert.notAfter.time / 1000)
        assertEquals(java.math.BigInteger(1, byteArrayOf(0x81.toByte(), 1, 2, 3)), cert.serialNumber)
        assertEquals(id, certificateCommonName(der))
    }

    @Test
    fun utcAndGeneralizedTimeBothParse() {
        // notBefore 2030 (UTCTime), notAfter 2050+ (GeneralizedTime)
        val (der, _) = build("x", byteArrayOf(1), Instant.fromEpochSeconds(1_900_000_000), Instant.fromEpochSeconds(2_600_000_000))
        val cert = parse(der)
        assertEquals(1_900_000_000L, cert.notBefore.time / 1000)
        assertEquals(2_600_000_000L, cert.notAfter.time / 1000)
    }

    @Test
    fun commonNameParserReadsJvmCert() {
        val dir = Files.createTempDirectory("ident").toFile()
        val identity = DeviceIdentity.loadOrCreate(java.io.File(dir, "id.p12"), "pw".toCharArray())
        assertEquals(identity.deviceId, certificateCommonName(identity.certificate.encoded))
    }

    @Test
    fun commonNameParserRejectsGarbage() {
        assertNull(certificateCommonName(ByteArray(0)))
        assertNull(certificateCommonName(byteArrayOf(1, 2, 3)))
        assertNull(certificateCommonName(byteArrayOf(0x30, 0x84.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xFF.toByte())))
    }

    @Test
    fun commonNameParserNeverThrowsOnFuzz() {
        val (der, _) = build("fuzz-device", byteArrayOf(5), now, plus20)
        assertNotNull(certificateCommonName(der))
        val rnd = Random(42)
        repeat(500) {
            certificateCommonName(ByteArray(rnd.nextInt(300)).also { rnd.nextBytes(it) })
        }
        for (n in der.indices) certificateCommonName(der.copyOf(n))
        repeat(500) {
            val m = der.copyOf()
            repeat(1 + rnd.nextInt(4)) { m[rnd.nextInt(m.size)] = rnd.nextInt(256).toByte() }
            certificateCommonName(m)
        }
    }

    @Test
    fun rejectsBadSerials() {
        val kp = ByteArray(65).also { it[0] = 4 }
        for (serial in listOf(ByteArray(0), ByteArray(3), ByteArray(21) { 1 }, ByteArray(20) { 0xFF.toByte() })) {
            val r = runCatching { CertificateBuilder.selfSigned("a", kp, serial, now, plus20) { it } }
            assertTrue(r.exceptionOrNull() is IllegalArgumentException)
        }
        CertificateBuilder.selfSigned("a", kp, ByteArray(20) { 0x7F }, now, plus20) { it }
    }

    @Test
    fun rejectsBadPublicKey() {
        val r = runCatching { CertificateBuilder.selfSigned("a", ByteArray(64), byteArrayOf(1), now, plus20) { it } }
        assertTrue(r.exceptionOrNull() is IllegalArgumentException)
    }
}
