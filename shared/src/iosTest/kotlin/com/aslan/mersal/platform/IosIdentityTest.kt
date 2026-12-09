package com.aslan.mersal.platform

import com.aslan.mersal.protocol.Fingerprint
import com.aslan.mersal.protocol.toHex
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import platform.CoreFoundation.CFDataCreate
import platform.CoreFoundation.CFDataGetBytePtr
import platform.CoreFoundation.CFDataGetLength
import platform.CoreFoundation.CFDataRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.kCFBooleanTrue
import platform.Security.SecCertificateCopyKey
import platform.Security.SecCertificateCreateWithData
import platform.Security.SecIdentityCopyPrivateKey
import platform.Security.SecKeyCopyExternalRepresentation
import platform.Security.SecKeyCopyPublicKey
import platform.Security.SecKeyCreateSignature
import platform.Security.SecKeyRef
import platform.Security.SecKeyRefVar
import platform.Security.SecKeyVerifySignature
import platform.Security.errSecMissingEntitlement
import platform.Security.errSecNotAvailable
import platform.Security.kSecAttrAccessible
import platform.Security.kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrApplicationTag
import platform.Security.kSecAttrLabel
import platform.Security.kSecAttrService
import platform.Security.kSecClass
import platform.Security.kSecClassCertificate
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecClassKey
import platform.Security.kSecKeyAlgorithmECDSASignatureMessageX962SHA256
import platform.Security.kSecReturnAttributes

@OptIn(ExperimentalForeignApi::class)
class IosIdentityTest {

    /** Runs [block] against a store with a unique service, deleting its items afterwards. */
    private fun withStore(name: String, block: (KeychainKeyStore) -> Unit) {
        val store = KeychainKeyStore(service = "com.aslan.mersal.test.${Random.nextBytes(8).toHex()}")
        try {
            block(store)
        } catch (e: KeychainException) {
            if (e.status == errSecMissingEntitlement || e.status == errSecNotAvailable) {
                println(
                    "SKIPPED IosIdentityTest.$name: Keychain unavailable in this test binary " +
                        "(OSStatus ${e.status}). The simulator test binary needs the embedded " +
                        "keychain-access-groups entitlement and an ad-hoc signature.",
                )
                return
            }
            throw e
        } finally {
            try {
                store.deleteAll()
            } catch (_: KeychainException) {
                // Keychain unavailable: nothing was stored.
            }
        }
    }

    @Test
    fun createsIdentityWithJvmCompatibleCert() = withStore("createsIdentityWithJvmCompatibleCert") { store ->
        val id = store.loadOrCreate()
        assertTrue(Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}").matches(id.deviceId))
        assertEquals(id.deviceId, certificateCommonName(id.certificateDer))
        assertEquals(Fingerprint.ofDer(id.certificateDer), id.fingerprint)
        // Security.framework parses it and the identity's certificate is the same DER.
        val cert = assertNotNull(secCertificate(id.certificateDer))
        CFRelease(cert)
        val parts = parseCertificate(id.certificateDer)
        // ecdsa-with-SHA256 signature algorithm OID 1.2.840.10045.4.3.2
        assertContentEquals(
            byteArrayOf(0x30, 0x0A, 0x06, 0x08, 0x2A, 0x86.toByte(), 0x48, 0xCE.toByte(), 0x3D, 0x04, 0x03, 0x02),
            parts.sigAlg,
        )
    }

    @Test
    fun identityPersistsAcrossLoads() = withStore("identityPersistsAcrossLoads") { store ->
        val first = store.loadOrCreate()
        val second = store.loadOrCreate()
        assertEquals(first.deviceId, second.deviceId)
        assertContentEquals(first.certificateDer, second.certificateDer)
        assertEquals(first.fingerprint, second.fingerprint)
        // A fresh store object on the same service sees the same identity.
        val third = KeychainKeyStore(store.service).loadOrCreate()
        assertEquals(first.fingerprint, third.fingerprint)
    }

    @Test
    fun signatureVerifiesWithPublicKey() = withStore("signatureVerifiesWithPublicKey") { store ->
        val id = store.loadOrCreate()
        val parts = parseCertificate(id.certificateDer)
        val certKey = certificatePublicKey(id.certificateDer)
        try {
            // The certificate's self-signature over its TBS verifies with its own public key.
            assertTrue(verify(certKey, parts.tbs, parts.signature), "cert self-signature must verify")
            // The identity's private key matches the certificate's public key.
            val privateKey = memScoped {
                val out = alloc<SecKeyRefVar>()
                assertEquals(0, SecIdentityCopyPrivateKey(id.identity, out.ptr))
                assertNotNull(out.value)
            }
            try {
                val identityPublic = assertNotNull(SecKeyCopyPublicKey(privateKey))
                assertContentEquals(x963(certKey), x963(identityPublic))
                CFRelease(identityPublic)
                val message = "hello mersal".encodeToByteArray()
                val sig = sign(privateKey, message)
                assertTrue(verify(certKey, message, sig), "identity signature must verify")
            } finally {
                CFRelease(privateKey)
            }
        } finally {
            CFRelease(certKey)
        }
    }

    @Test
    fun regeneratesWhenIdentityItemsAreMissing() = withStore("regeneratesWhenIdentityItemsAreMissing") { store ->
        val first = store.loadOrCreate()
        store.deleteIdentityItems()
        val second = store.loadOrCreate()
        assertNotEquals(first.deviceId, second.deviceId)
        assertNotEquals(first.fingerprint, second.fingerprint)
        assertEquals(second.deviceId, certificateCommonName(second.certificateDer))
        assertEquals(second.fingerprint, store.loadOrCreate().fingerprint)
    }

    @Test
    fun itemsAreThisDeviceOnlyAfterFirstUnlock() = withStore("itemsAreThisDeviceOnlyAfterFirstUnlock") { store ->
        store.loadOrCreate()
        cf {
            val accessible = kSecAttrAccessible to kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
            val returnAttributes = kSecReturnAttributes to kCFBooleanTrue
            val queries = mapOf(
                "deviceId" to dict(
                    kSecClass to kSecClassGenericPassword, kSecAttrService to string(store.service),
                    kSecAttrAccount to string("deviceId"), accessible, returnAttributes,
                ),
                "key" to dict(kSecClass to kSecClassKey, kSecAttrApplicationTag to data(store.label.encodeToByteArray()), accessible, returnAttributes),
                "certificate" to dict(kSecClass to kSecClassCertificate, kSecAttrLabel to string(store.label), accessible, returnAttributes),
            )
            for ((what, query) in queries) {
                val found = copyMatching(query, what)
                assertNotNull(found, "$what must be kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly")
                CFRelease(found)
            }
        }
    }

    // --- helpers ---

    private class CertParts(val tbs: ByteArray, val sigAlg: ByteArray, val signature: ByteArray)

    /** Splits Certificate ::= SEQUENCE { tbs, sigAlg, BIT STRING signature }. */
    private fun parseCertificate(der: ByteArray): CertParts {
        fun header(pos: Int): Pair<Int, Int> { // (content start, content length)
            val first = der[pos + 1].toInt() and 0xFF
            if (first < 0x80) return pos + 2 to first
            val n = first and 0x7F
            var len = 0
            for (i in 0 until n) len = (len shl 8) or (der[pos + 2 + i].toInt() and 0xFF)
            return pos + 2 + n to len
        }
        val (outerStart, _) = header(0)
        val (tbsStart, tbsLen) = header(outerStart)
        val tbsEnd = tbsStart + tbsLen
        val (algStart, algLen) = header(tbsEnd)
        val algEnd = algStart + algLen
        val (bitsStart, bitsLen) = header(algEnd)
        assertEquals(0x03, der[algEnd].toInt())
        assertEquals(0, der[bitsStart].toInt(), "no unused bits")
        return CertParts(
            tbs = der.copyOfRange(outerStart, tbsEnd),
            sigAlg = der.copyOfRange(tbsEnd, algEnd),
            signature = der.copyOfRange(bitsStart + 1, bitsStart + bitsLen),
        )
    }

    private fun cfData(bytes: ByteArray): CFDataRef =
        bytes.usePinned { assertNotNull(CFDataCreate(null, it.addressOf(0).reinterpret(), bytes.size.convert())) }

    private fun bytesOf(data: CFDataRef): ByteArray =
        assertNotNull(CFDataGetBytePtr(data)).readBytes(CFDataGetLength(data).toInt())

    private fun secCertificate(der: ByteArray) = cfData(der).let { d ->
        SecCertificateCreateWithData(null, d).also { CFRelease(d) }
    }

    private fun certificatePublicKey(der: ByteArray): SecKeyRef {
        val cert = assertNotNull(secCertificate(der))
        return try {
            assertNotNull(SecCertificateCopyKey(cert))
        } finally {
            CFRelease(cert)
        }
    }

    private fun x963(key: SecKeyRef): ByteArray {
        val data = assertNotNull(SecKeyCopyExternalRepresentation(key, null))
        return try {
            bytesOf(data)
        } finally {
            CFRelease(data)
        }
    }

    private fun sign(key: SecKeyRef, message: ByteArray): ByteArray {
        val msg = cfData(message)
        try {
            val sig = assertNotNull(SecKeyCreateSignature(key, kSecKeyAlgorithmECDSASignatureMessageX962SHA256, msg, null))
            return try {
                bytesOf(sig)
            } finally {
                CFRelease(sig)
            }
        } finally {
            CFRelease(msg)
        }
    }

    private fun verify(key: SecKeyRef, message: ByteArray, signature: ByteArray): Boolean {
        val msg = cfData(message)
        val sig = cfData(signature)
        return try {
            SecKeyVerifySignature(key, kSecKeyAlgorithmECDSASignatureMessageX962SHA256, msg, sig, null)
        } finally {
            CFRelease(msg)
            CFRelease(sig)
        }
    }
}
