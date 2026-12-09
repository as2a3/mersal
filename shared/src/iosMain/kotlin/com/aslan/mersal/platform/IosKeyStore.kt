package com.aslan.mersal.platform

import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.value
import platform.CoreFoundation.CFDataRef
import platform.CoreFoundation.CFDictionaryAddValue
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionaryRef
import platform.CoreFoundation.CFErrorRefVar
import platform.CoreFoundation.CFNumberCreate
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringCreateWithCString
import platform.CoreFoundation.CFStringRef
import platform.CoreFoundation.CFTypeRef
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFNumberSInt32Type
import platform.CoreFoundation.kCFStringEncodingUTF8
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Foundation.NSUUID
import platform.Security.SecCertificateCopyData
import platform.Security.SecCertificateCreateWithData
import platform.Security.SecCertificateRefVar
import platform.Security.SecIdentityCopyCertificate
import platform.Security.SecIdentityRef
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemDelete
import platform.Security.SecKeyCreateRandomKey
import platform.Security.SecKeyRef
import platform.Security.errSecItemNotFound
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccessible
import platform.Security.kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrApplicationTag
import platform.Security.kSecAttrIsPermanent
import platform.Security.kSecAttrKeySizeInBits
import platform.Security.kSecAttrKeyType
import platform.Security.kSecAttrKeyTypeECSECPrimeRandom
import platform.Security.kSecAttrLabel
import platform.Security.kSecAttrService
import platform.Security.kSecClass
import platform.Security.kSecClassCertificate
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecClassIdentity
import platform.Security.kSecClassKey
import platform.Security.kSecMatchLimit
import platform.Security.kSecMatchLimitOne
import platform.Security.kSecPrivateKeyAttrs
import platform.Security.kSecReturnData
import platform.Security.kSecReturnRef
import platform.Security.kSecValueData
import platform.Security.kSecValueRef

/** Source of this device's [IosIdentity]. */
interface IosKeyStore {
    /** Loads the persisted identity, creating and persisting a new one if absent or broken. */
    fun loadOrCreate(): IosIdentity
}

/** A Security.framework / Keychain call failed; [status] is the OSStatus (or CFError code). */
class KeychainException(val status: Int, operation: String) :
    IllegalStateException("$operation failed: OSStatus $status")

/**
 * Keychain-backed identity store:
 * - deviceId: generic password, service [service], account "deviceId";
 * - private key: permanent P-256 key, label and application tag "[service].identity";
 * - certificate: label "[service].identity";
 * - the identity is found with `SecItemCopyMatching(kSecClassIdentity)` by that label.
 *
 * All items are kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly. Any Keychain error is thrown as
 * a [KeychainException]; there is no in-memory fallback. If the deviceId exists but the identity
 * is missing or does not match it, every item is deleted and a fresh identity (new deviceId) is made.
 */
@OptIn(ExperimentalForeignApi::class)
class KeychainKeyStore(val service: String = DEFAULT_SERVICE) : IosKeyStore {
    internal val label = "$service.identity"

    override fun loadOrCreate(): IosIdentity = load() ?: create()

    private fun load(): IosIdentity? {
        val deviceId = readDeviceId() ?: return null
        val identity = copyIdentity() ?: return null
        val der = try {
            certificateDer(identity)
        } catch (e: Throwable) {
            CFRelease(identity)
            throw e
        }
        if (certificateCommonName(der) != deviceId) {
            CFRelease(identity)
            return null
        }
        return IosIdentity(deviceId, der, identity)
    }

    private fun create(): IosIdentity {
        deleteAll()
        try {
            val deviceId = NSUUID().UUIDString.lowercase()
            val privateKey = createPermanentKey()
            try {
                addCertificate(createSelfSignedCertificate(deviceId, privateKey))
            } finally {
                CFRelease(privateKey)
            }
            addDeviceId(deviceId) // last: without it, the next load starts over
            return load() ?: throw KeychainException(errSecItemNotFound, "SecItemCopyMatching(new identity)")
        } catch (e: Throwable) {
            try {
                deleteAll()
            } catch (cleanup: Throwable) {
                e.addSuppressed(cleanup)
            }
            throw e
        }
    }

    /** Deletes every item of this store. */
    internal fun deleteAll() {
        deleteIdentityItems()
        cf {
            delete(
                "deviceId",
                dict(kSecClass to kSecClassGenericPassword, kSecAttrService to string(service), kSecAttrAccount to string(ACCOUNT)),
            )
        }
    }

    /** Deletes the key and certificate, keeping the deviceId item. */
    internal fun deleteIdentityItems() = cf {
        delete("key", dict(kSecClass to kSecClassKey, kSecAttrApplicationTag to data(label.encodeToByteArray())))
        delete("certificate", dict(kSecClass to kSecClassCertificate, kSecAttrLabel to string(label)))
    }

    private fun readDeviceId(): String? = cf {
        val query = dict(
            kSecClass to kSecClassGenericPassword,
            kSecAttrService to string(service),
            kSecAttrAccount to string(ACCOUNT),
            kSecReturnData to kCFBooleanTrue,
            kSecMatchLimit to kSecMatchLimitOne,
        )
        val data = copyMatching(query, "SecItemCopyMatching(deviceId)") ?: return@cf null
        val bytes: CFDataRef = data.reinterpret()
        bytes.consumeBytes().decodeToString().takeIf { it.isNotBlank() }
    }

    private fun addDeviceId(deviceId: String) = cf {
        add(
            "SecItemAdd(deviceId)",
            dict(
                kSecClass to kSecClassGenericPassword,
                kSecAttrService to string(service),
                kSecAttrAccount to string(ACCOUNT),
                kSecAttrAccessible to kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
                kSecValueData to data(deviceId.encodeToByteArray()),
            ),
        )
    }

    /** Returns a +1 permanent P-256 private key stored in the Keychain. */
    private fun createPermanentKey(): SecKeyRef = cf {
        val privateAttrs = dict(
            kSecAttrIsPermanent to kCFBooleanTrue,
            kSecAttrApplicationTag to data(label.encodeToByteArray()),
            kSecAttrLabel to string(label),
            kSecAttrAccessible to kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
        )
        val params = dict(
            kSecAttrKeyType to kSecAttrKeyTypeECSECPrimeRandom,
            kSecAttrKeySizeInBits to int(256),
            kSecPrivateKeyAttrs to privateAttrs,
        )
        memScoped {
            val error = alloc<CFErrorRefVar>()
            SecKeyCreateRandomKey(params, error.ptr) ?: throw cfErrorException(error.value, "SecKeyCreateRandomKey")
        }
    }

    private fun addCertificate(der: ByteArray) = cf {
        val certificate = own(SecCertificateCreateWithData(null, data(der)), "SecCertificateCreateWithData")
        add(
            "SecItemAdd(certificate)",
            dict(
                kSecClass to kSecClassCertificate,
                kSecValueRef to certificate,
                kSecAttrLabel to string(label),
                kSecAttrAccessible to kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
            ),
        )
    }

    /** Returns a +1 SecIdentity for this store's label, or null if there is none. */
    private fun copyIdentity(): SecIdentityRef? = cf {
        val query = dict(
            kSecClass to kSecClassIdentity,
            kSecAttrLabel to string(label),
            kSecReturnRef to kCFBooleanTrue,
            kSecMatchLimit to kSecMatchLimitOne,
        )
        copyMatching(query, "SecItemCopyMatching(identity)")?.reinterpret()
    }

    private fun certificateDer(identity: SecIdentityRef): ByteArray = memScoped {
        val out = alloc<SecCertificateRefVar>()
        val status = SecIdentityCopyCertificate(identity, out.ptr)
        if (status != errSecSuccess) throw KeychainException(status, "SecIdentityCopyCertificate")
        val certificate = out.value ?: throw KeychainException(-1, "SecIdentityCopyCertificate")
        try {
            (SecCertificateCopyData(certificate) ?: throw KeychainException(-1, "SecCertificateCopyData")).consumeBytes()
        } finally {
            CFRelease(certificate)
        }
    }

    companion object {
        const val DEFAULT_SERVICE = "com.aslan.mersal"
        private const val ACCOUNT = "deviceId"
    }
}

/** Runs [block] with a [CfScope] whose owned CF objects are released afterwards. */
@OptIn(ExperimentalForeignApi::class)
internal inline fun <R> cf(block: CfScope.() -> R): R {
    val scope = CfScope()
    try {
        return scope.block()
    } finally {
        scope.releaseAll()
    }
}

/** Tracks +1 CoreFoundation objects created for a Keychain call so they are all released. */
@OptIn(ExperimentalForeignApi::class)
internal class CfScope {
    private val owned = ArrayList<CFTypeRef>()

    fun <T : CPointer<*>> own(ref: T?, operation: String): T =
        (ref ?: throw KeychainException(-1, operation)).also { owned += it }

    fun string(s: String): CFStringRef = own(CFStringCreateWithCString(null, s, kCFStringEncodingUTF8), "CFStringCreateWithCString")

    fun data(bytes: ByteArray): CFDataRef = own(bytes.toCFData(), "CFDataCreate")

    fun int(value: Int): CFTypeRef = memScoped {
        val v = alloc<IntVar>().apply { this.value = value }
        own(CFNumberCreate(null, kCFNumberSInt32Type, v.ptr), "CFNumberCreate")
    }

    fun dict(vararg entries: Pair<CFStringRef?, CFTypeRef?>): CFDictionaryRef {
        val d = own(
            CFDictionaryCreateMutable(null, entries.size.convert(), kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr),
            "CFDictionaryCreateMutable",
        )
        for ((key, value) in entries) CFDictionaryAddValue(d, key, value)
        return d
    }

    fun add(operation: String, attributes: CFDictionaryRef) {
        val status = SecItemAdd(attributes, null)
        if (status != errSecSuccess) throw KeychainException(status, operation)
    }

    fun delete(what: String, query: CFDictionaryRef) {
        val status = SecItemDelete(query)
        if (status != errSecSuccess && status != errSecItemNotFound) throw KeychainException(status, "SecItemDelete($what)")
    }

    /** Returns the +1 result (caller owns it), null on errSecItemNotFound, throws on other errors. */
    fun copyMatching(query: CFDictionaryRef, operation: String): CFTypeRef? = memScoped {
        val result = alloc<CFTypeRefVar>()
        when (val status = SecItemCopyMatching(query, result.ptr)) {
            errSecSuccess -> result.value ?: throw KeychainException(-1, operation)
            errSecItemNotFound -> null
            else -> throw KeychainException(status, operation)
        }
    }

    fun releaseAll() {
        for (ref in owned.asReversed()) CFRelease(ref)
        owned.clear()
    }
}
