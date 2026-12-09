package com.aslan.mersal.platform

import com.aslan.mersal.protocol.Fingerprint
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSBundle
import platform.Foundation.NSFileManager
import platform.Foundation.NSString
import platform.Foundation.NSUTF8StringEncoding
import platform.Foundation.create
import platform.Foundation.stringWithContentsOfFile
import platform.Foundation.writeToFile

/** The App Group shared by the app and its share extension. */
const val APP_GROUP = "group.com.aslan.mersal"

/**
 * Info.plist key holding the shared keychain access group. Its value is the build setting
 * `$(AppIdentifierPrefix)com.aslan.mersal.shared`, expanded by Xcode exactly as in the target's
 * entitlements: the team prefix on device, `FAKETEAMID.` in a simulator build without a team. The
 * share extension's Info.plist carries the same key.
 */
const val KEYCHAIN_GROUP_INFO_KEY = "MersalKeychainGroup"

/** The state files that live in the state dir. */
internal val STATE_FILES = listOf("trust.json", "settings.json")

/**
 * The identity could not be moved safely. Nothing must load or create an identity in the shared
 * group. If [identityRestored], the identity is back in its old group, where the app's default store
 * loads it, and the next run starts over; otherwise the next run must retry the migration.
 */
class MigrationException(message: String, val identityRestored: Boolean = false) : IllegalStateException(message)

/** The identity is in the shared group and verified, but the state files could not all be copied. */
class StateFileMigrationException(message: String) : IllegalStateException(message)

enum class MigrationResult { Migrated, NothingToMigrate }

/**
 * "Mersal" in the [appGroup] container, created if missing; null if the app has no such App Group
 * (no entitlement) or the dir cannot be created.
 */
@OptIn(ExperimentalForeignApi::class)
fun sharedStateDir(appGroup: String = APP_GROUP): String? {
    val fm = NSFileManager.defaultManager
    val container = fm.containerURLForSecurityApplicationGroupIdentifier(appGroup)?.path ?: return null
    val dir = "$container/Mersal"
    return dir.takeIf { fm.createDirectoryAtPath(it, withIntermediateDirectories = true, attributes = null, error = null) }
}

/** The shared keychain access group from this bundle's Info.plist ([KEYCHAIN_GROUP_INFO_KEY]), or null. */
fun sharedKeychainGroup(): String? {
    val value = NSBundle.mainBundle.objectForInfoDictionaryKey(KEYCHAIN_GROUP_INFO_KEY) as? String
    // "$(" would mean the build did not expand the setting: not a group the app is entitled to.
    return value?.trim()?.takeIf { it.isNotEmpty() && "$(" !in it }
}

/**
 * Moves the identity from [oldStore] to [newStore]'s shared access group, then the state files from
 * [oldStateDir] to [newStateDir]. Idempotent and crash-safe; run it before anything loads [newStore],
 * and do not load it if this throws.
 *
 * 1–2. [migrateKeychain]: move every old item into the shared group, then verify the shared store
 *      loads the same deviceId and fingerprint. Each move is a SecItemUpdate of the item's access
 *      group, so it copies and deletes the old item in one atomic step (steps 1 and 4 for the
 *      keychain). A marker in [newStateDir] keeps the migration pending until it is verified.
 * 3–4. [migrateStateFiles]: copy each state file that the new dir lacks, then delete those old copies.
 *
 * Returns [MigrationResult.Migrated] if anything was moved, verified or copied. Throws
 * [MigrationException] for the identity step and [StateFileMigrationException] for the files.
 */
fun migrateToShared(
    oldStateDir: String,
    newStateDir: String,
    oldStore: KeychainKeyStore,
    newStore: KeychainKeyStore,
): MigrationResult {
    val movedKeychain = migrateKeychain(oldStore, newStore, migrationMarkerPath(newStateDir))
    val copiedFiles = migrateStateFiles(oldStateDir, newStateDir)
    return if (movedKeychain || copiedFiles) MigrationResult.Migrated else MigrationResult.NothingToMigrate
}

/**
 * The flag file in the shared state dir that says the app has finished moving its storage there
 * (or found nothing to move) and uses it. The share extension needs it: without it, the identity and
 * pairings may still be in the app's own storage, which the extension cannot see.
 */
internal fun storageReadyFlagPath(stateDir: String) = "$stateDir/.storage-ready"

/** Whether the app has marked [stateDir] ready ([markStorageReady]). */
@OptIn(ExperimentalForeignApi::class)
fun isStorageReady(stateDir: String): Boolean = NSFileManager.defaultManager.fileExistsAtPath(storageReadyFlagPath(stateDir))

/** Atomically writes the storage-ready flag into [stateDir]; returns whether it was written. App only. */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal fun markStorageReady(stateDir: String): Boolean =
    NSString.create(string = "1\n").writeToFile(storageReadyFlagPath(stateDir), atomically = true, encoding = NSUTF8StringEncoding, error = null)

/** What the app does when its shared storage is unavailable; see [storagePlanWithoutShared]. */
internal enum class StoragePlan {
    /** The app's own Application Support dir and a keychain store without access group. */
    Own,

    /** Neither: the node must not start. */
    Refuse,
}

/**
 * The plan when the App Group dir or the shared keychain group is unavailable: the app's own
 * storage, unless the app may have put its identity in the shared group before. That is so once a
 * migration has started ([migrationStarted]: even a half-finished one may have moved the identity),
 * after a completed one ([migrated]), when the App Group dir carries the storage-ready flag
 * ([storageReady]), or when it carries the durable migration marker ([markerPending]). A store without access group might then not see that identity (the group is not
 * entitled now); its loadOrCreate would create a new one, and create() deletes the service's items
 * in every group it can reach, so the identity would be lost. The app shows an error instead.
 */
internal fun storagePlanWithoutShared(
    migrationStarted: Boolean,
    migrated: Boolean,
    storageReady: Boolean,
    markerPending: Boolean,
): StoragePlan =
    if (migrationStarted || migrated || storageReady || markerPending) StoragePlan.Refuse else StoragePlan.Own

/** Where [migrateKeychain] records a migration that is not verified yet. */
internal fun migrationMarkerPath(stateDir: String) = "$stateDir/.keychain-migration-pending"

/**
 * Moves [oldStore]'s items into [newStore]'s access group and verifies the result; returns whether
 * there was anything to move or verify.
 *
 * - Old items are told apart by the access group read back from each item: every item of the
 *   service that is not in the shared group (with an [oldStore] without access group, those in the
 *   app's other groups, i.e. its application-identifier group).
 * - Before the first move, a marker at [markerPath] durably records each item's origin group. While
 *   it exists the migration is pending: every run completes the moves and verifies, even if nothing
 *   is left to move, and never reports "nothing to migrate".
 * - Where an item still has an old copy, the shared group's items of that kind are deleted before
 *   the move, so the old one wins. Such a shared item coexisting with old items (after a downgrade
 *   to a build without the shared group, then an upgrade) is the ORIGINAL identity, and it is
 *   deliberately replaced by the downgrade's identity (accepted ruling); while old items exist the
 *   app has not loaded the shared store. (Keys with one tag but different key material would not
 *   collide.) An item in several old groups is moved from its origin and the other copies deleted.
 * - Verification: if the identity is complete (deviceId, certificate whose CN is that deviceId, key),
 *   [verify] must load it from the shared group with the same deviceId and fingerprint. If it does
 *   not, or throws, every item is moved back to its origin and the marker removed
 *   ([MigrationException.identityRestored]); if moving back fails the marker stays, so the next run
 *   retries. An identity that was already incomplete is moved as is; loadOrCreate replaces it, as it
 *   did before.
 * - The marker is removed only after a successful verification or a successful move back.
 */
internal fun migrateKeychain(
    oldStore: KeychainKeyStore,
    newStore: KeychainKeyStore,
    markerPath: String,
    verify: (KeychainKeyStore) -> IosIdentity? = { it.loadExisting() },
): Boolean {
    val shared = requireNotNull(newStore.accessGroup) { "the new store needs an access group" }
    require(oldStore.service == newStore.service && oldStore.accessGroup != shared) { "not a migration" }
    fun oldGroups(item: KeychainItem) = oldStore.itemGroups(item).filter { it != shared }.distinct()

    val pending = readMigrationMarker(markerPath)
    val found = KeychainItem.entries.associateWith(::oldGroups)
    val groups = found.values.flatten().distinct()
    if (groups.isEmpty() && pending == null) return false

    val origin = pending ?: KeychainItem.entries.associateWith { found.getValue(it).firstOrNull() ?: groups.first() }
    if (pending == null) writeMigrationMarker(markerPath, origin)

    for (item in KeychainItem.entries) {
        val from = oldGroups(item)
        if (from.isEmpty()) continue // already moved by an interrupted run
        val source = origin.getValue(item).takeIf { it in from } ?: from.first()
        // A crash here leaves the old item in place: the next run deletes again (nothing) and moves it.
        newStore.deleteItem(item)
        oldStore.moveItem(item, source, shared)
        for (other in from - source) KeychainKeyStore(oldStore.service, other).deleteItem(item)
    }
    val left = KeychainItem.entries.filter { oldGroups(it).isNotEmpty() }
    if (left.isNotEmpty()) throw MigrationException("keychain items still outside $shared: $left")

    val problem = verificationProblem(newStore, verify)
    if (problem != null) {
        try {
            for (item in KeychainItem.entries) oldStore.moveItem(item, shared, origin.getValue(item))
        } catch (e: Exception) {
            throw MigrationException("$problem; moving it back failed (retried next launch): $e")
        }
        removeMigrationMarker(markerPath)
        throw MigrationException("$problem; moved it back", identityRestored = true)
    }
    removeMigrationMarker(markerPath)
    return true
}

/** Why the complete identity in [store] does not load through [verify], or null if it does (or is incomplete). */
private fun verificationProblem(store: KeychainKeyStore, verify: (KeychainKeyStore) -> IosIdentity?): String? = try {
    val deviceId = store.readDeviceId()
    val certificate = store.readCertificateDer()
    val complete = deviceId != null && certificate != null && store.itemGroups(KeychainItem.Key).isNotEmpty() &&
        runCatching { certificateCommonName(certificate) }.getOrNull() == deviceId
    if (!complete) {
        nwLog("migration: the identity was incomplete; moved its parts as they were")
        null
    } else {
        val loaded = verify(store)
        when {
            loaded == null -> "the identity of $deviceId does not load from ${store.accessGroup}"
            loaded.deviceId != deviceId || loaded.fingerprint != Fingerprint.ofDer(certificate) ->
                "the identity in ${store.accessGroup} is not the one that was moved"
            else -> null
        }
    }
} catch (e: Exception) {
    "verifying the identity failed: $e"
}

/** Atomically writes the pending-migration marker: one "item<TAB>origin group" line per item. */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal fun writeMigrationMarker(path: String, origin: Map<KeychainItem, String>) {
    val text = origin.entries.joinToString("") { (item, group) -> "${item.name}\t$group\n" }
    if (!NSString.create(string = text).writeToFile(path, atomically = true, encoding = NSUTF8StringEncoding, error = null)) {
        throw MigrationException("could not write $path")
    }
}

/** The origin groups recorded at [path], or null if no migration is pending. */
@OptIn(ExperimentalForeignApi::class)
private fun readMigrationMarker(path: String): Map<KeychainItem, String>? {
    if (!NSFileManager.defaultManager.fileExistsAtPath(path)) return null
    val text = NSString.stringWithContentsOfFile(path, NSUTF8StringEncoding, null)
        ?: throw MigrationException("could not read $path")
    val origin = text.lines().filter { it.isNotBlank() }.associate { line ->
        val (item, group) = line.split('\t').takeIf { it.size == 2 } ?: throw MigrationException("bad line in $path: $line")
        (KeychainItem.entries.firstOrNull { it.name == item } ?: throw MigrationException("bad item in $path: $item")) to group
    }
    if (origin.keys != KeychainItem.entries.toSet()) throw MigrationException("incomplete $path")
    return origin
}

@OptIn(ExperimentalForeignApi::class)
private fun removeMigrationMarker(path: String) {
    val fm = NSFileManager.defaultManager
    if (fm.fileExistsAtPath(path) && !fm.removeItemAtPath(path, null)) throw MigrationException("could not remove $path")
}

/**
 * Copies each of [STATE_FILES] from [oldDir] to [newDir] if [newDir] lacks it (via a temp file and a
 * rename, so a crash never leaves a partial file). Only when every copy succeeded are the old copies
 * made in this run deleted; an old file whose new copy already existed is left alone (it may have
 * been written while the App Group was unavailable). Returns whether anything was copied.
 */
@OptIn(ExperimentalForeignApi::class)
internal fun migrateStateFiles(oldDir: String, newDir: String): Boolean {
    val fm = NSFileManager.defaultManager
    val copied = mutableListOf<String>()
    for (name in STATE_FILES) {
        val old = "$oldDir/$name"
        val new = "$newDir/$name"
        if (!fm.fileExistsAtPath(old) || fm.fileExistsAtPath(new)) continue
        val temp = "$new.migrating"
        fm.removeItemAtPath(temp, null)
        if (!fm.copyItemAtPath(old, temp, null) || !fm.moveItemAtPath(temp, new, null)) {
            fm.removeItemAtPath(temp, null)
            throw StateFileMigrationException("could not copy $old to $new")
        }
        copied += old
    }
    for (old in copied) fm.removeItemAtPath(old, null)
    return copied.isNotEmpty()
}
