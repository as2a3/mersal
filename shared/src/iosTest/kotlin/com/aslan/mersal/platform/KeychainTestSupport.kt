package com.aslan.mersal.platform

import com.aslan.mersal.protocol.toHex
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.toKString
import platform.Security.errSecMissingEntitlement
import platform.Security.errSecNotAvailable
import platform.posix.getenv
import kotlin.random.Random
import kotlin.test.fail

/** Set to 1 to let Keychain-dependent tests pass as skipped when the Keychain is unavailable. */
internal const val ALLOW_KEYCHAIN_SKIP_ENV = "MERSAL_ALLOW_KEYCHAIN_SKIP"

@OptIn(ExperimentalForeignApi::class)
internal fun keychainSkipAllowed(): Boolean = getenv(ALLOW_KEYCHAIN_SKIP_ENV)?.toKString() == "1"

/**
 * Runs [block] against [count] Keychain stores, each with its own unique service, and deletes their
 * items afterwards. If the Keychain is unavailable (-34018 / -25291) the test FAILS, because the
 * Gradle-built simulator test binary is entitled and signed for it; set [ALLOW_KEYCHAIN_SKIP_ENV]=1
 * (forwarded to the simulator by the Gradle test task) to report a skip instead.
 */
internal fun withKeychainStores(testName: String, count: Int = 1, block: (List<KeychainKeyStore>) -> Unit) {
    val stores = List(count) { KeychainKeyStore(service = "com.aslan.mersal.test.${Random.nextBytes(8).toHex()}") }
    try {
        block(stores)
    } catch (e: KeychainException) {
        if (e.status != errSecMissingEntitlement && e.status != errSecNotAvailable) throw e
        val reason = "Keychain unavailable in this test binary (OSStatus ${e.status}). The simulator test binary " +
            "needs the embedded keychain-access-groups entitlement and an ad-hoc signature."
        if (!keychainSkipAllowed()) fail("$testName: $reason Set $ALLOW_KEYCHAIN_SKIP_ENV=1 to skip instead.", e)
        println("SKIPPED $testName: $reason")
    } finally {
        for (store in stores) {
            try {
                store.deleteAll()
            } catch (_: KeychainException) {
                // Keychain unavailable: nothing was stored.
            }
        }
    }
}

/** Runs [block] with [count] fresh identities from [withKeychainStores]. */
internal fun withIdentities(testName: String, count: Int, block: (List<IosIdentity>) -> Unit) =
    withKeychainStores(testName, count) { stores -> block(stores.map { it.loadOrCreate() }) }
