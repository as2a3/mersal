package com.aslan.mersal.platform

import com.aslan.mersal.protocol.Fingerprint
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
import platform.CoreFoundation.CFErrorGetCode
import platform.CoreFoundation.CFErrorRef
import platform.CoreFoundation.CFErrorRefVar
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFRetain
import platform.Security.SecIdentityRef
import platform.Security.SecKeyCopyExternalRepresentation
import platform.Security.SecKeyCopyPublicKey
import platform.Security.SecKeyCreateSignature
import platform.Security.SecKeyRef
import platform.Security.kSecKeyAlgorithmECDSASignatureMessageX962SHA256
import kotlin.experimental.ExperimentalNativeApi
import kotlin.native.ref.createCleaner
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days

/**
 * This device's long-lived identity on iOS: [deviceId], its self-signed certificate (CN = deviceId)
 * and the Keychain-backed SecIdentity (certificate + private key) used for TLS.
 *
 * Ownership: the constructor takes over one +1 reference to [identity] and releases it when this
 * object becomes unreachable. The reference is never handed out borrowed: [retainedIdentity] gives
 * callers their own +1 reference, taken while this object is provably reachable.
 */
@OptIn(ExperimentalForeignApi::class, ExperimentalNativeApi::class)
class IosIdentity internal constructor(
    val deviceId: String,
    val certificateDer: ByteArray,
    private val identity: SecIdentityRef,
) {
    val fingerprint: Fingerprint = Fingerprint.ofDer(certificateDer)

    @Suppress("unused") // held only for its release side effect
    private val cleaner = createCleaner(identity) { CFRelease(it) }

    /**
     * Returns a new +1 reference to the SecIdentity; the caller must CFRelease it. Safe to use after
     * this object becomes unreachable, unlike a borrowed reference.
     */
    internal fun retainedIdentity(): SecIdentityRef =
        // `this` is a live root of this frame, so the cleaner cannot release the ref mid-call.
        CFRetain(identity)?.reinterpret() ?: throw KeychainException(-1, "CFRetain(SecIdentity)")
}

private const val VALIDITY_YEARS = 20

/**
 * Builds the self-signed P-256 certificate for [deviceId], signed by [privateKey]. Same profile as
 * the JVM/Android identity: CN = deviceId, ecdsa-with-SHA256, notBefore = now - 1 day, 20 years.
 */
@OptIn(ExperimentalForeignApi::class)
internal fun createSelfSignedCertificate(deviceId: String, privateKey: SecKeyRef): ByteArray {
    val publicKey = SecKeyCopyPublicKey(privateKey) ?: throw KeychainException(-1, "SecKeyCopyPublicKey")
    val x963 = try {
        memScoped {
            val error = alloc<CFErrorRefVar>()
            val data = SecKeyCopyExternalRepresentation(publicKey, error.ptr)
                ?: throw cfErrorException(error.value, "SecKeyCopyExternalRepresentation")
            data.consumeBytes()
        }
    } finally {
        CFRelease(publicKey)
    }
    val serial = secureRandomBytes(16).also {
        it[0] = (it[0].toInt() and 0x7F).toByte()
        if (it.all { b -> b.toInt() == 0 }) it[it.size - 1] = 1
    }
    val notBefore = Clock.System.now() - 1.days
    val notAfter = notBefore + (VALIDITY_YEARS * 365).days
    return CertificateBuilder.selfSigned(deviceId, x963, serial, notBefore, notAfter) { tbs ->
        signEcdsaSha256(privateKey, tbs)
    }
}

/** DER ECDSA-with-SHA256 signature over [message]. */
@OptIn(ExperimentalForeignApi::class)
private fun signEcdsaSha256(privateKey: SecKeyRef, message: ByteArray): ByteArray {
    val input = message.toCFData()
    try {
        return memScoped {
            val error = alloc<CFErrorRefVar>()
            val sig = SecKeyCreateSignature(privateKey, kSecKeyAlgorithmECDSASignatureMessageX962SHA256, input, error.ptr)
                ?: throw cfErrorException(error.value, "SecKeyCreateSignature")
            sig.consumeBytes()
        }
    } finally {
        CFRelease(input)
    }
}

/** Builds a [KeychainException] from an out-param CFError, releasing it. */
@OptIn(ExperimentalForeignApi::class)
internal fun cfErrorException(error: CFErrorRef?, operation: String): KeychainException {
    if (error == null) return KeychainException(-1, operation)
    val code = CFErrorGetCode(error).toInt()
    CFRelease(error)
    return KeychainException(code, operation)
}

/** New +1 CFData holding a copy of these bytes; the caller releases it. */
@OptIn(ExperimentalForeignApi::class)
internal fun ByteArray.toCFData(): CFDataRef {
    val data = if (isEmpty()) {
        CFDataCreate(null, null, 0)
    } else {
        usePinned { CFDataCreate(null, it.addressOf(0).reinterpret(), size.convert()) }
    }
    return data ?: throw KeychainException(-1, "CFDataCreate")
}

/** Copies the bytes out of a +1 CFData and releases it. */
@OptIn(ExperimentalForeignApi::class)
internal fun CFDataRef.consumeBytes(): ByteArray = try {
    val length = CFDataGetLength(this).toInt()
    if (length == 0) ByteArray(0) else CFDataGetBytePtr(this)!!.readBytes(length)
} finally {
    CFRelease(this)
}
