package com.aslan.mersal.platform

import com.aslan.mersal.protocol.Fingerprint
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.asn1.x500.style.BCStyle
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509CertificateHolder
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.File
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.security.spec.ECGenParameterSpec
import java.util.Date
import java.util.UUID

/**
 * This device's long-lived identity: a random deviceId plus an EC P-256 key pair with a
 * self-signed certificate (CN = deviceId). [keyStore] holds the key entry under [ALIAS],
 * protected by [keyPassword].
 */
class DeviceIdentity(
    val deviceId: String,
    val keyStore: KeyStore,
    val certificate: X509Certificate,
    internal val keyPassword: CharArray,
) {
    val fingerprint: Fingerprint = Fingerprint.ofDer(certificate.encoded)

    companion object {
        const val ALIAS = "mersal"
        private const val KEYSTORE_TYPE = "PKCS12"
        private const val VALIDITY_YEARS = 20L
        private const val MILLIS_PER_DAY = 24L * 60 * 60 * 1000

        /** Loads the PKCS12 identity at [file], creating and persisting a new one if absent. */
        fun loadOrCreate(file: File, password: CharArray): DeviceIdentity =
            if (file.exists()) load(file, password) else create(file, password)

        private fun load(file: File, password: CharArray): DeviceIdentity {
            val keyStore = KeyStore.getInstance(KEYSTORE_TYPE)
            file.inputStream().use { keyStore.load(it, password) }
            val certificate = keyStore.getCertificate(ALIAS) as? X509Certificate
                ?: error("Identity keystore ${file.path} has no '$ALIAS' certificate")
            val cn = JcaX509CertificateHolder(certificate).subject.getRDNs(BCStyle.CN).firstOrNull()
                ?.first?.value?.toString()
                ?: error("Identity certificate has no CN")
            return DeviceIdentity(cn, keyStore, certificate, password.copyOf())
        }

        private fun create(file: File, password: CharArray): DeviceIdentity {
            val deviceId = UUID.randomUUID().toString()
            val keyPair = KeyPairGenerator.getInstance("EC").apply {
                initialize(ECGenParameterSpec("secp256r1"))
            }.generateKeyPair()

            val name = X500Name("CN=$deviceId")
            val notBefore = Date(System.currentTimeMillis() - MILLIS_PER_DAY)
            val notAfter = Date(notBefore.time + VALIDITY_YEARS * 365 * MILLIS_PER_DAY)
            val serial = BigInteger(1, secureRandomBytes(16)).let { if (it.signum() == 0) BigInteger.ONE else it }
            val signer = JcaContentSignerBuilder("SHA256withECDSA").build(keyPair.private)
            val holder = JcaX509v3CertificateBuilder(name, serial, notBefore, notAfter, name, keyPair.public)
                .build(signer)
            val certificate = JcaX509CertificateConverter().getCertificate(holder)

            val keyStore = KeyStore.getInstance(KEYSTORE_TYPE).apply {
                load(null, null)
                setKeyEntry(ALIAS, keyPair.private, password, arrayOf(certificate))
            }
            file.absoluteFile.parentFile?.mkdirs()
            val tmp = File(file.absoluteFile.parentFile, "${file.name}.tmp")
            tmp.outputStream().use { keyStore.store(it, password) }
            if (!tmp.renameTo(file)) {
                tmp.delete()
                error("Could not write identity keystore ${file.path}")
            }
            return DeviceIdentity(deviceId, keyStore, certificate, password.copyOf())
        }
    }
}
