package com.aslan.mersal.platform

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSFileManager
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.stringWithContentsOfFile
import platform.Foundation.writeToFile
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Migration from the app's default keychain group and Application Support to the shared keychain
 * group and App Group dir. The test binary's entitlements (shared/iosTest.entitlements) list
 * [OLD_GROUP] first (the default group, standing in for the app's application-identifier group) and
 * [SHARED_GROUP]; temp dirs stand in for the state dirs.
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
class SharedContainerTest {

    private class Fixture(val old: KeychainKeyStore, val shared: KeychainKeyStore, val oldDir: String, val newDir: String) {
        /** Every item of this service in every group the test binary can see, by kind. */
        fun groups(item: KeychainItem): List<String> = KeychainKeyStore(old.service).itemGroups(item)

        fun assertExactlyOneIdentityInSharedGroup() {
            for (item in KeychainItem.entries) assertEquals(listOf(SHARED_GROUP), groups(item), "$item")
        }
    }

    private fun withFixture(name: String, block: Fixture.() -> Unit) =
        withKeychainStores("SharedContainerTest.$name") { stores ->
            val old = stores.single()
            val shared = KeychainKeyStore(old.service, SHARED_GROUP)
            val root = newTempDir("mersal-migrate")
            try {
                Fixture(old, shared, "$root/old", "$root/new").apply {
                    for (dir in listOf(oldDir, newDir)) {
                        NSFileManager.defaultManager.createDirectoryAtPath(dir, withIntermediateDirectories = true, attributes = null, error = null)
                    }
                    block()
                }
            } finally {
                shared.deleteAll()
                NSFileManager.defaultManager.removeItemAtPath(root, null)
            }
        }

    @Test
    fun storeWithAccessGroupKeepsEveryItemInIt() = withFixture("storeWithAccessGroupKeepsEveryItemInIt") {
        val id = shared.loadOrCreate()
        assertExactlyOneIdentityInSharedGroup()
        assertEquals(id.deviceId, shared.loadOrCreate().deviceId)
    }

    @Test
    fun defaultStoreUsesTheDefaultGroup() = withFixture("defaultStoreUsesTheDefaultGroup") {
        old.loadOrCreate()
        for (item in KeychainItem.entries) assertEquals(listOf(OLD_GROUP), groups(item), "$item")
    }

    @Test
    fun migrationKeepsDeviceIdAndFingerprint() = withFixture("migrationKeepsDeviceIdAndFingerprint") {
        val before = old.loadOrCreate()
        write("$oldDir/trust.json", "trust")
        write("$oldDir/settings.json", "settings")

        assertEquals(MigrationResult.Migrated, migrateToShared(oldDir, newDir, old, shared))

        val after = shared.loadOrCreate()
        assertEquals(before.deviceId, after.deviceId)
        assertEquals(before.fingerprint, after.fingerprint)
        assertEquals("trust", read("$newDir/trust.json"))
        assertEquals("settings", read("$newDir/settings.json"))
        assertFalse(exists("$oldDir/trust.json"), "old copies are deleted after the copy")
        assertFalse(exists("$oldDir/settings.json"))
    }

    @Test
    fun oldItemsAreGoneAndExactlyOneIdentityRemains() = withFixture("oldItemsAreGoneAndExactlyOneIdentityRemains") {
        val before = old.loadOrCreate()
        migrateToShared(oldDir, newDir, old, shared)
        assertExactlyOneIdentityInSharedGroup()
        // Loading through the shared store does not create anything new.
        assertEquals(before.deviceId, shared.loadOrCreate().deviceId)
        assertExactlyOneIdentityInSharedGroup()
    }

    @Test
    fun idempotentWhenRunTwice() = withFixture("idempotentWhenRunTwice") {
        val before = old.loadOrCreate()
        write("$oldDir/trust.json", "trust")
        assertEquals(MigrationResult.Migrated, migrateToShared(oldDir, newDir, old, shared))
        write("$newDir/trust.json", "changed after migration")
        write("$oldDir/trust.json", "stale")

        assertEquals(MigrationResult.NothingToMigrate, migrateToShared(oldDir, newDir, old, shared))

        assertEquals("changed after migration", read("$newDir/trust.json"), "an existing shared file is never overwritten")
        assertExactlyOneIdentityInSharedGroup()
        assertEquals(before.fingerprint, shared.loadOrCreate().fingerprint)
    }

    @Test
    fun interruptedAfterVerifyNextRunCompletesWithSameIdentity() = withFixture("interruptedAfterVerify") {
        val before = old.loadOrCreate()
        write("$oldDir/trust.json", "trust")
        write("$oldDir/settings.json", "settings")
        migrateKeychain(old, shared) // steps 1-2 only, then "crash"
        assertFalse(exists("$newDir/trust.json"))

        migrateToShared(oldDir, newDir, old, shared)

        assertEquals("trust", read("$newDir/trust.json"))
        assertEquals("settings", read("$newDir/settings.json"))
        assertFalse(exists("$oldDir/trust.json"))
        val after = shared.loadOrCreate()
        assertEquals(before.deviceId, after.deviceId)
        assertEquals(before.fingerprint, after.fingerprint)
        assertExactlyOneIdentityInSharedGroup()
    }

    @Test
    fun crashAfterMovingOnlyThePasswordCompletesWithoutRegenerating() = withFixture("partialPassword") {
        val before = old.loadOrCreate()
        old.moveItem(KeychainItem.DeviceId, OLD_GROUP, SHARED_GROUP)
        assertEquals(listOf(SHARED_GROUP), groups(KeychainItem.DeviceId))
        assertEquals(listOf(OLD_GROUP), groups(KeychainItem.Key))

        assertEquals(MigrationResult.Migrated, migrateToShared(oldDir, newDir, old, shared))

        val after = shared.loadOrCreate()
        assertEquals(before.deviceId, after.deviceId)
        assertEquals(before.fingerprint, after.fingerprint)
        assertExactlyOneIdentityInSharedGroup()
    }

    @Test
    fun crashAfterMovingKeyAndCertificateCompletesWithoutRegenerating() = withFixture("partialKeyAndCert") {
        val before = old.loadOrCreate()
        old.moveItem(KeychainItem.Key, OLD_GROUP, SHARED_GROUP)
        old.moveItem(KeychainItem.Certificate, OLD_GROUP, SHARED_GROUP)

        assertEquals(MigrationResult.Migrated, migrateToShared(oldDir, newDir, old, shared))

        val after = shared.loadOrCreate()
        assertEquals(before.deviceId, after.deviceId)
        assertEquals(before.fingerprint, after.fingerprint)
        assertExactlyOneIdentityInSharedGroup()
    }

    @Test
    fun oldIdentityWinsOverAStraySharedOne() = withFixture("oldIdentityWins") {
        val before = old.loadOrCreate()
        val stray = shared.loadOrCreate() // e.g. written by something that ran before the migration
        assertTrue(stray.deviceId != before.deviceId)

        migrateToShared(oldDir, newDir, old, shared)

        val after = shared.loadOrCreate()
        assertEquals(before.deviceId, after.deviceId)
        assertEquals(before.fingerprint, after.fingerprint)
        assertExactlyOneIdentityInSharedGroup()
    }

    @Test
    fun failedVerificationMovesTheIdentityBack() = withFixture("failedVerification") {
        val before = old.loadOrCreate()
        write("$oldDir/trust.json", "trust")
        old.moveItem(KeychainItem.DeviceId, OLD_GROUP, SHARED_GROUP) // an earlier run got this far

        val e = assertFailsWith<MigrationException> { migrateKeychain(old, shared, verify = { null }) }

        assertTrue(e.identityRestored)
        for (item in KeychainItem.entries) assertEquals(listOf(OLD_GROUP), groups(item), "$item")
        val restored = KeychainKeyStore(old.service, OLD_GROUP).loadExisting()
        assertEquals(before.deviceId, restored?.deviceId)
        assertEquals(before.fingerprint, restored?.fingerprint)
        // The next run tries again from the start.
        assertEquals(MigrationResult.Migrated, migrateToShared(oldDir, newDir, old, shared))
        assertEquals(before.fingerprint, shared.loadOrCreate().fingerprint)
        assertExactlyOneIdentityInSharedGroup()
    }

    @Test
    fun nothingToMigrateWithoutAnOldIdentity()= withFixture("nothingToMigrate") {
        assertEquals(MigrationResult.NothingToMigrate, migrateToShared(oldDir, newDir, old, shared))
        for (item in KeychainItem.entries) assertEquals(emptyList(), groups(item), "$item")
        assertNull(shared.loadExisting())
        assertFalse(exists("$newDir/trust.json"))
        assertFalse(exists("$newDir/settings.json"))
    }

    @Test
    fun unentitledAppGroupHasNoSharedDir() {
        assertNull(sharedStateDir("group.com.aslan.mersal.not-entitled.${Random.nextInt()}"))
    }

    private fun write(path: String, text: String) {
        val ok = NSString.create(string = text).writeToFile(path, atomically = true, encoding = NSUTF8StringEncoding, error = null)
        assertTrue(ok, "write $path")
    }

    private fun read(path: String): String? = NSString.stringWithContentsOfFile(path, NSUTF8StringEncoding, null)

    private fun exists(path: String) = NSFileManager.defaultManager.fileExistsAtPath(path)

    private companion object {
        const val OLD_GROUP = "com.aslan.mersal.tests"
        const val SHARED_GROUP = "com.aslan.mersal.tests.shared"
    }
}
