package com.aslan.mersal.platform

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSFileManager
import platform.Foundation.NSFilePosixPermissions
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
        val marker = migrationMarkerPath(newDir)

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
        assertEquals("stale", read("$oldDir/trust.json"), "an old file that was not copied in this run is left alone")
        assertExactlyOneIdentityInSharedGroup()
        assertEquals(before.fingerprint, shared.loadOrCreate().fingerprint)
    }

    @Test
    fun interruptedAfterVerifyNextRunCompletesWithSameIdentity() = withFixture("interruptedAfterVerify") {
        val before = old.loadOrCreate()
        write("$oldDir/trust.json", "trust")
        write("$oldDir/settings.json", "settings")
        migrateKeychain(old, shared, marker) // steps 1-2 only, then "crash"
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

        val e = assertFailsWith<MigrationException> { migrateKeychain(old, shared, marker, verify = { null }) }

        assertTrue(e.identityRestored)
        for (item in KeychainItem.entries) assertEquals(listOf(OLD_GROUP), groups(item), "$item")
        val restored = KeychainKeyStore(old.service, OLD_GROUP).loadExisting()
        assertEquals(before.deviceId, restored?.deviceId)
        assertEquals(before.fingerprint, restored?.fingerprint)
        assertFalse(exists(marker), "a successful move-back removes the marker")
        // The next run tries again from the start.
        assertEquals(MigrationResult.Migrated, migrateToShared(oldDir, newDir, old, shared))
        assertEquals(before.fingerprint, shared.loadOrCreate().fingerprint)
        assertExactlyOneIdentityInSharedGroup()
    }

    /** Every item moved and the marker written, as if the process died before verification finished. */
    private fun Fixture.movedAllThenDied(origin: String = OLD_GROUP): IosIdentity {
        val before = old.loadOrCreate()
        writeMigrationMarker(marker, KeychainItem.entries.associateWith { origin })
        for (item in KeychainItem.entries) old.moveItem(item, OLD_GROUP, SHARED_GROUP)
        return before
    }

    @Test
    fun pendingMarkerIsVerifiedEvenWithNothingLeftToMove() = withFixture("pendingMarkerVerified") {
        val before = movedAllThenDied()

        assertEquals(MigrationResult.Migrated, migrateToShared(oldDir, newDir, old, shared))

        assertFalse(exists(marker))
        assertEquals(before.fingerprint, shared.loadOrCreate().fingerprint)
        assertExactlyOneIdentityInSharedGroup()
    }

    @Test
    fun pendingMarkerWithFailingVerifyMovesBack() = withFixture("pendingMarkerFailingVerify") {
        val before = movedAllThenDied()

        val e = assertFailsWith<MigrationException> { migrateKeychain(old, shared, marker, verify = { null }) }

        assertTrue(e.identityRestored)
        for (item in KeychainItem.entries) assertEquals(listOf(OLD_GROUP), groups(item), "$item")
        assertFalse(exists(marker))
        assertEquals(before.fingerprint, KeychainKeyStore(old.service, OLD_GROUP).loadExisting()?.fingerprint)
    }

    @Test
    fun verifyThatThrowsMovesBack() = withFixture("verifyThrows") {
        val before = movedAllThenDied()

        val e = assertFailsWith<MigrationException> {
            migrateKeychain(old, shared, marker, verify = { throw KeychainException(-1, "verify") })
        }

        assertTrue(e.identityRestored)
        for (item in KeychainItem.entries) assertEquals(listOf(OLD_GROUP), groups(item), "$item")
        assertFalse(exists(marker))
        assertEquals(before.fingerprint, KeychainKeyStore(old.service, OLD_GROUP).loadExisting()?.fingerprint)
    }

    @Test
    fun failedMoveBackKeepsTheMarkerAndTheNextRunRetries() = withFixture("failedMoveBack") {
        // The recorded origin is a group this binary is not entitled to, so moving back fails.
        val before = movedAllThenDied(origin = "com.aslan.mersal.not-entitled")

        val e = assertFailsWith<MigrationException> { migrateKeychain(old, shared, marker, verify = { null }) }

        assertFalse(e.identityRestored)
        assertTrue(exists(marker), "the marker stays until the identity is verified or moved back")
        assertExactlyOneIdentityInSharedGroup()
        // The next run does not report NothingToMigrate: it verifies (now successfully) and finishes.
        assertEquals(MigrationResult.Migrated, migrateToShared(oldDir, newDir, old, shared))
        assertFalse(exists(marker))
        assertEquals(before.fingerprint, shared.loadOrCreate().fingerprint)
    }

    @Test
    fun stateFileFailureIsReportedSeparatelyAndKeepsOldFiles() = withFixture("stateFileFailure") {
        val before = old.loadOrCreate()
        write("$oldDir/trust.json", "trust")
        write("$oldDir/settings.json", "settings")
        chmod("$oldDir/settings.json", 0) // unreadable: its copy fails

        try {
            assertFailsWith<StateFileMigrationException> { migrateToShared(oldDir, newDir, old, shared) }
        } finally {
            chmod("$oldDir/settings.json", 420) // 0644
        }

        assertEquals("trust", read("$oldDir/trust.json"), "no old file is deleted unless every copy succeeded")
        assertEquals("settings", read("$oldDir/settings.json"))
        assertFalse(exists("$newDir/settings.json"))
        assertEquals(before.fingerprint, shared.loadExisting()?.fingerprint, "the identity step finished and verified")
        assertFalse(exists(marker))
        // The next run copies what is missing.
        migrateToShared(oldDir, newDir, old, shared)
        assertEquals("settings", read("$newDir/settings.json"))
        assertEquals("trust", read("$newDir/trust.json"))
    }

    @Test
    fun nothingToMigrateWithoutAnOldIdentity() = withFixture("nothingToMigrate") {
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

    @Test
    fun storageReadyFlagIsWrittenAtomicallyAndRead() {
        val dir = newTempDir("mersal-ready")
        try {
            assertFalse(isStorageReady(dir))
            assertTrue(markStorageReady(dir))
            assertTrue(isStorageReady(dir))
            assertEquals(listOf(".storage-ready"), NSFileManager.defaultManager.contentsOfDirectoryAtPath(dir, null))
        } finally {
            NSFileManager.defaultManager.removeItemAtPath(dir, null)
        }
    }

    @Test
    fun appRefusesItsOwnStorageOnceItMayHaveUsedTheSharedOne() {
        for (started in listOf(false, true)) for (migrated in listOf(false, true)) for (ready in listOf(false, true)) for (marker in listOf(false, true)) {
            val expected = if (started || migrated || ready || marker) StoragePlan.Refuse else StoragePlan.Own
            assertEquals(
                expected, storagePlanWithoutShared(started, migrated, ready, marker),
                "started=$started migrated=$migrated ready=$ready marker=$marker",
            )
        }
        // A half-finished migration (state files or verification failed) already counts.
        assertEquals(StoragePlan.Refuse, storagePlanWithoutShared(migrationStarted = true, migrated = false, storageReady = false, markerPending = false))
        assertEquals(StoragePlan.Refuse, storagePlanWithoutShared(migrationStarted = false, migrated = false, storageReady = false, markerPending = true))
        assertEquals(StoragePlan.Own, storagePlanWithoutShared(migrationStarted = false, migrated = false, storageReady = false, markerPending = false))
    }

    private fun write(path: String, text: String) {
        val ok = NSString.create(string = text).writeToFile(path, atomically = true, encoding = NSUTF8StringEncoding, error = null)
        assertTrue(ok, "write $path")
    }

    private fun read(path: String): String? = NSString.stringWithContentsOfFile(path, NSUTF8StringEncoding, null)

    private fun chmod(path: String, mode: Int) {
        assertTrue(NSFileManager.defaultManager.setAttributes(mapOf(NSFilePosixPermissions to mode), ofItemAtPath = path, error = null))
    }

    private fun exists(path: String) = NSFileManager.defaultManager.fileExistsAtPath(path)

    private companion object {
        const val OLD_GROUP = "com.aslan.mersal.tests"
        const val SHARED_GROUP = "com.aslan.mersal.tests.shared"
    }
}
