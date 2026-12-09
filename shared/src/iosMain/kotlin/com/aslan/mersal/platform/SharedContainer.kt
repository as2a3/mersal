package com.aslan.mersal.platform

import com.aslan.mersal.protocol.Fingerprint
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSBundle
import platform.Foundation.NSFileManager

/** The App Group shared by the app and its share extension. */
const val APP_GROUP = "group.com.aslan.mersal"

/**
 * Info.plist key holding the shared keychain access group. Its value is the build setting
 * `$(AppIdentifierPrefix)com.aslan.mersal.shared`, expanded by Xcode exactly as in the target's
 * entitlements: the team prefix on device, and nothing in a simulator build without a team. The
 * share extension's Info.plist carries the same key.
 */
const val KEYCHAIN_GROUP_INFO_KEY = "MersalKeychainGroup"

/** The state files that live in the state dir. */
internal val STATE_FILES = listOf("trust.json", "settings.json")

/**
 * The identity could not be moved safely. Nothing must be regenerated. If [identityRestored], the
 * identity is back in the old group, where the old store loads it, and the next run starts over.
 */
class MigrationException(message: String, val identityRestored: Boolean = false) : IllegalStateException(message)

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
    return value?.trim()?.takeIf { it.isNotEmpty() && !it.startsWith(".") && "$(" !in it }
}

/**
 * Moves the identity from [oldStore] to [newStore]'s shared access group, then the state files from
 * [oldStateDir] to [newStateDir]. Idempotent and crash-safe; run it before anything calls
 * [KeychainKeyStore.loadOrCreate] on [newStore], and do not call that if it throws.
 *
 * 1–2. [migrateKeychain]: move every old item into the shared group, then verify the shared store
 *      loads the same deviceId and fingerprint. Each move is a SecItemUpdate of the item's access
 *      group, so it copies and deletes the old item in one atomic step (steps 1 and 4 of the plan for
 *      the keychain).
 * 3–4. [migrateStateFiles]: copy each state file that the new dir lacks, then delete the old copy.
 *
 * Returns [MigrationResult.Migrated] if anything was moved or copied.
 */
fun migrateToShared(
    oldStateDir: String,
    newStateDir: String,
    oldStore: KeychainKeyStore,
    newStore: KeychainKeyStore,
): MigrationResult {
    val movedKeychain = migrateKeychain(oldStore, newStore)
    val copiedFiles = migrateStateFiles(oldStateDir, newStateDir)
    return if (movedKeychain || copiedFiles) MigrationResult.Migrated else MigrationResult.NothingToMigrate
}

/**
 * Moves [oldStore]'s items into [newStore]'s access group and verifies the result; returns whether
 * anything was moved.
 *
 * Old items are told apart by the access group read back from each item: every item of the service
 * that is not in the shared group (with an [oldStore] without access group, that is the app's default
 * group). A run interrupted after some moves finds the rest still outside the shared group and moves
 * them. Where an item still has an old copy, the shared group's items of that kind are deleted before
 * the move, so the old one wins: while old items exist the app has not loaded the shared store, so
 * such a shared item is a stray (and keys with one tag but different key material would not collide).
 *
 * Throws [MigrationException] if old items remain, or if a complete old identity does not load from
 * the shared group (via [verify]) as the same deviceId and fingerprint; in that case the items are
 * first moved back to the old group, so a later launch can neither lose nor regenerate it. An identity
 * that was already incomplete (e.g. a key without its deviceId) is moved as is; loadOrCreate replaces
 * it, as it did before.
 */
internal fun migrateKeychain(
    oldStore: KeychainKeyStore,
    newStore: KeychainKeyStore,
    verify: (KeychainKeyStore) -> IosIdentity? = { it.loadExisting() },
): Boolean {
    val shared = requireNotNull(newStore.accessGroup) { "the new store needs an access group" }
    require(oldStore.service == newStore.service && oldStore.accessGroup != shared) { "not a migration" }
    fun oldGroups(item: KeychainItem) = oldStore.itemGroups(item).filter { it != shared }.toSet()

    val groups = KeychainItem.entries.flatMap(::oldGroups).toSet()
    if (groups.isEmpty()) return false

    // The identity being moved: old parts first, then parts an interrupted run already moved.
    val views = groups.map { KeychainKeyStore(oldStore.service, it) } + newStore
    val deviceId = views.firstNotNullOfOrNull { it.readDeviceId() }
    val certificate = views.firstNotNullOfOrNull { it.readCertificateDer() }
    val hasKey = views.any { it.itemGroups(KeychainItem.Key).isNotEmpty() }
    val complete = deviceId != null && certificate != null && hasKey &&
        runCatching { certificateCommonName(certificate) }.getOrNull() == deviceId

    // Where each item goes back to if verification fails; parts an interrupted run moved join the rest.
    val origin = KeychainItem.entries.associateWith { oldGroups(it).firstOrNull() ?: groups.first() }
    for (item in KeychainItem.entries) {
        val from = oldGroups(item)
        if (from.isEmpty()) continue // already moved by an interrupted run
        // A crash here leaves the old item in place: the next run deletes again (nothing) and moves it.
        newStore.deleteItem(item)
        for (group in from) oldStore.moveItem(item, group, shared)
    }

    val left = KeychainItem.entries.filter { oldGroups(it).isNotEmpty() }
    if (left.isNotEmpty()) throw MigrationException("keychain items still outside $shared: $left")
    if (complete) {
        val loaded = verify(newStore)
        val problem = when {
            loaded == null -> "the identity of $deviceId does not load from $shared"
            loaded.deviceId != deviceId || loaded.fingerprint != Fingerprint.ofDer(certificate) ->
                "the identity in $shared is not the one that was moved"
            else -> null
        }
        if (problem != null) {
            try {
                for (item in KeychainItem.entries) oldStore.moveItem(item, shared, origin.getValue(item))
            } catch (e: Exception) {
                throw MigrationException("$problem; moving it back failed: $e")
            }
            throw MigrationException("$problem; moved it back", identityRestored = true)
        }
    } else {
        nwLog("migration: the old identity was incomplete; moved its parts as they were")
    }
    return true
}

/**
 * Copies each of [STATE_FILES] from [oldDir] to [newDir] if [newDir] lacks it (via a temp file and a
 * rename, so a crash never leaves a partial file), then deletes the old copy. An old copy whose new
 * copy already exists is a leftover of an interrupted run and is deleted too. Returns whether
 * anything was copied.
 */
@OptIn(ExperimentalForeignApi::class)
internal fun migrateStateFiles(oldDir: String, newDir: String): Boolean {
    val fm = NSFileManager.defaultManager
    var copied = false
    for (name in STATE_FILES) {
        val old = "$oldDir/$name"
        val new = "$newDir/$name"
        if (!fm.fileExistsAtPath(old)) continue
        if (!fm.fileExistsAtPath(new)) {
            val temp = "$new.migrating"
            fm.removeItemAtPath(temp, null)
            if (!fm.copyItemAtPath(old, temp, null) || !fm.moveItemAtPath(temp, new, null)) {
                fm.removeItemAtPath(temp, null)
                throw MigrationException("could not copy $old to $new")
            }
            copied = true
        }
        fm.removeItemAtPath(old, null)
    }
    return copied
}
