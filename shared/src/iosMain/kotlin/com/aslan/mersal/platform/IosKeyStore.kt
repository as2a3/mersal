package com.aslan.mersal.platform

import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.IntVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import platform.CoreFoundation.CFArrayGetCount
import platform.CoreFoundation.CFArrayGetValueAtIndex
import platform.CoreFoundation.CFArrayRef
import platform.CoreFoundation.CFDataRef
import platform.CoreFoundation.CFDictionaryAddValue
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFDictionaryGetValue
import platform.CoreFoundation.CFDictionaryRef
import platform.CoreFoundation.CFErrorRefVar
import platform.CoreFoundation.CFNumberCreate
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFStringCreateWithCString
import platform.CoreFoundation.CFStringGetCString
import platform.CoreFoundation.CFStringGetLength
import platform.CoreFoundation.CFStringGetMaximumSizeForEncoding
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
import platform.Security.SecItemUpdate
import platform.Security.SecKeyCreateRandomKey
import platform.Security.SecKeyRef
import platform.Security.errSecItemNotFound
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccessGroup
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
import platform.Security.kSecMatchLimitAll
import platform.Security.kSecMatchLimitOne
import platform.Security.kSecPrivateKeyAttrs
import platform.Security.kSecReturnAttributes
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

/** The Keychain items that together make up a [KeychainKeyStore]'s identity. */
internal enum class KeychainItem { DeviceId, Key, Certificate }

/**
 * Keychain-backed identity store:
 * - deviceId: generic password, service [service], account "deviceId";
 * - private key: permanent P-256 key, label and application tag "[service].identity";
 * - certificate: label "[service].identity";
 * - the identity is found with `SecItemCopyMatching(kSecClassIdentity)` by that label.
 *
 * With an [accessGroup], every add, query and delete names that keychain access group, so the store
 * sees only its own group's items. Without one, items are added to the app's default group (the first
 * of its keychain-access-groups, else its application identifier) and queries and deletes match the
 * items in EVERY group the app can access.
 *
 * All items are kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly. Any Keychain error is thrown as
 * a [KeychainException]; there is no in-memory fallback. If the deviceId exists but the identity
 * is missing or does not match it, every item is deleted and a fresh identity (new deviceId) is made.
 */
@OptIn(ExperimentalForeignApi::class)
class KeychainKeyStore(val service: String = DEFAULT_SERVICE, val accessGroup: String? = null) : IosKeyStore {
    internal val label = "$service.identity"

    override fun loadOrCreate(): IosIdentity = loadExisting() ?: create()

    /** The persisted identity, or null if it is absent or broken. Never creates or deletes anything. */
    internal fun loadExisting(): IosIdentity? {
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
            return loadExisting() ?: throw KeychainException(errSecItemNotFound, "SecItemCopyMatching(new identity)")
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
        deleteItem(KeychainItem.DeviceId)
    }

    /** Deletes the key and certificate, keeping the deviceId item. */
    internal fun deleteIdentityItems() {
        deleteItem(KeychainItem.Key)
        deleteItem(KeychainItem.Certificate)
    }

    /** Deletes this store's [item] (in [accessGroup], or in every group if that is null). */
    internal fun deleteItem(item: KeychainItem) = cf { delete("$item", match(item, accessGroup)) }

    /**
     * The access group of each stored [item], one entry per item, read back from the Keychain: only
     * [accessGroup]'s items if it is set, else those in every group the app can access.
     */
    internal fun itemGroups(item: KeychainItem): List<String> = cf {
        val query = match(item, accessGroup, kSecReturnAttributes to kCFBooleanTrue, kSecMatchLimit to kSecMatchLimitAll)
        val result = copyMatching(query, "SecItemCopyMatching($item attributes)") ?: return@cf emptyList()
        val array: CFArrayRef = own(result.reinterpret(), "SecItemCopyMatching($item attributes)")
        List(CFArrayGetCount(array).toInt()) { i ->
            val attributes: CFDictionaryRef = CFArrayGetValueAtIndex(array, i.convert())?.reinterpret()
                ?: throw KeychainException(-1, "SecItemCopyMatching($item attributes)")
            val group: CFStringRef = CFDictionaryGetValue(attributes, kSecAttrAccessGroup)?.reinterpret()
                ?: throw KeychainException(-1, "SecItemCopyMatching($item access group)")
            group.toKotlinString()
        }
    }

    /**
     * Moves this store's [item] from access group [from] to [to] with SecItemUpdate: atomic per item,
     * and the private key is never exported. Not finding it in [from] is not an error. Throws a
     * [KeychainException] with errSecDuplicateItem if [to] already holds such an item.
     */
    internal fun moveItem(item: KeychainItem, from: String, to: String) = cf {
        val status = SecItemUpdate(match(item, from), dict(kSecAttrAccessGroup to string(to)))
        if (status != errSecSuccess && status != errSecItemNotFound) throw KeychainException(status, "SecItemUpdate($item)")
    }

    internal fun readDeviceId(): String? = cf {
        val query = match(KeychainItem.DeviceId, accessGroup, kSecReturnData to kCFBooleanTrue, kSecMatchLimit to kSecMatchLimitOne)
        val data = copyMatching(query, "SecItemCopyMatching(deviceId)") ?: return@cf null
        val bytes: CFDataRef = data.reinterpret()
        bytes.consumeBytes().decodeToString().takeIf { it.isNotBlank() }
    }

    /** The stored certificate's DER, or null if there is none. */
    internal fun readCertificateDer(): ByteArray? = cf {
        val query = match(KeychainItem.Certificate, accessGroup, kSecReturnData to kCFBooleanTrue, kSecMatchLimit to kSecMatchLimitOne)
        val data = copyMatching(query, "SecItemCopyMatching(certificate)") ?: return@cf null
        val bytes: CFDataRef = data.reinterpret()
        bytes.consumeBytes()
    }

    private fun addDeviceId(deviceId: String) = cf {
        add(
            "SecItemAdd(deviceId)",
            match(
                KeychainItem.DeviceId,
                accessGroup,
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
            *groupEntry(accessGroup),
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
                *groupEntry(accessGroup),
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
            *groupEntry(accessGroup),
        )
        copyMatching(query, "SecItemCopyMatching(identity)")?.reinterpret()
    }

    /** The attributes that identify [item], in [group] if it is non-null, plus [extra]. */
    private fun CfScope.match(item: KeychainItem, group: String?, vararg extra: Pair<CFStringRef?, CFTypeRef?>): CFDictionaryRef {
        val identifying: Array<Pair<CFStringRef?, CFTypeRef?>> = when (item) {
            KeychainItem.DeviceId -> arrayOf(
                kSecClass to kSecClassGenericPassword,
                kSecAttrService to string(service),
                kSecAttrAccount to string(ACCOUNT),
            )
            KeychainItem.Key -> arrayOf(kSecClass to kSecClassKey, kSecAttrApplicationTag to data(label.encodeToByteArray()))
            KeychainItem.Certificate -> arrayOf(kSecClass to kSecClassCertificate, kSecAttrLabel to string(label))
        }
        return dict(*identifying, *groupEntry(group), *extra)
    }

    private fun CfScope.groupEntry(group: String?): Array<Pair<CFStringRef?, CFTypeRef?>> =
        if (group == null) emptyArray() else arrayOf(kSecAttrAccessGroup to string(group))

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

/** A copy of this CFString's characters. */
@OptIn(ExperimentalForeignApi::class)
internal fun CFStringRef.toKotlinString(): String = memScoped {
    val size = CFStringGetMaximumSizeForEncoding(CFStringGetLength(this@toKotlinString), kCFStringEncodingUTF8) + 1
    val buffer = allocArray<ByteVar>(size)
    if (!CFStringGetCString(this@toKotlinString, buffer, size, kCFStringEncodingUTF8)) throw KeychainException(-1, "CFStringGetCString")
    buffer.toKString()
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
