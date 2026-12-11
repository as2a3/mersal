package com.aslan.mersal

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.ComposeUIViewController
import com.aslan.mersal.discovery.Advert
import com.aslan.mersal.discovery.Discovery
import com.aslan.mersal.i18n.AppLocale
import com.aslan.mersal.i18n.LocalStrings
import com.aslan.mersal.i18n.Localized
import com.aslan.mersal.i18n.UserDefaultsLanguageStore
import com.aslan.mersal.ui.theme.AppAppearance
import com.aslan.mersal.ui.theme.UserDefaultsTextStore
import com.aslan.mersal.ui.AppOnboarding
import com.aslan.mersal.node.IosNodePlatform
import com.aslan.mersal.node.MersalNode
import com.aslan.mersal.platform.KeychainException
import com.aslan.mersal.platform.IosSaveFolder
import com.aslan.mersal.platform.KeychainKeyStore
import com.aslan.mersal.platform.MigrationException
import com.aslan.mersal.platform.StateFileMigrationException
import com.aslan.mersal.platform.StoragePlan
import com.aslan.mersal.platform.isStorageReady
import com.aslan.mersal.platform.markStorageReady
import com.aslan.mersal.platform.migrationMarkerPath
import com.aslan.mersal.platform.migrateToShared
import com.aslan.mersal.platform.nwLog
import com.aslan.mersal.platform.sharedKeychainGroup
import com.aslan.mersal.platform.sharedStateDir
import com.aslan.mersal.platform.storagePlanWithoutShared
import com.aslan.mersal.ui.theme.MersalTheme
import com.aslan.mersal.ui.IosFilePicker
import com.aslan.mersal.ui.IosPlatformActions
import com.aslan.mersal.ui.MersalViewModel
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSDocumentDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSSearchPathDirectory
import platform.Foundation.NSUserDefaults
import platform.Foundation.NSUserDomainMask
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import platform.UIKit.UIDevice
import platform.UIKit.UIViewController

/**
 * The single app-lifetime node and view model. Built once, outside composition, because SwiftUI may
 * call [MainViewController] more than once. The node's listener lives as long as the process;
 * discovery runs only while the app is in the foreground.
 */
private class IosApp {
    init {
        AppLocale.init(UserDefaultsLanguageStore()) // First: the storage step below words its errors.
        AppAppearance.init(UserDefaultsTextStore("mersal.appearance"))
        AppOnboarding.init(UserDefaultsTextStore("mersal.onboarding"))
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val storage = appStorage()
    private val saveDir = appDirectory(NSDocumentDirectory)
    val saveFolder = IosSaveFolder(UserDefaultsTextStore("mersal.saveLocation"), saveDir)
    private val platform = IosNodePlatform(
        stateDir = storage.stateDir,
        saveDir = saveDir,
        keyStore = storage.keyStore,
        fileSinkFactory = saveFolder::sink,
    )
    private val discovery: Discovery = NonFatalDiscovery(platform.discovery()) { e ->
        viewModel.reportError(AppLocale.strings.discoveryFailed(true, e.message ?: e::class.simpleName.orEmpty()))
    }
    private val node = MersalNode(platform, "ios", UIDevice.currentDevice.name, discovery, scope)

    /** Created before the node starts so no event is missed. */
    val viewModel: MersalViewModel = MersalViewModel(node, IosPlatformActions(onError = { viewModel.reportError(it) }, onInfo = { viewModel.reportInfo(it) }), scope)
    val picker = IosFilePicker { viewModel.reportError(it) }

    init {
        saveFolder.onError = { viewModel.reportError(it) }
        saveFolder.onDropped = { viewModel.reportInfo(AppLocale.strings.saveFolderUnavailable(saveFolder.defaultLabel)) }
    }

    private val _startError = MutableStateFlow(storage.error)

    /** Why the node could not start (e.g. the Keychain refused), or null. */
    val startError: StateFlow<String?> = _startError.asStateFlow()

    private val foreground = MutableStateFlow(true)

    /** Notification observer tokens; kept for the app's lifetime. */
    private val observers = listOf(
        UIApplicationDidEnterBackgroundNotification to false,
        UIApplicationWillEnterForegroundNotification to true,
    ).map { (name, active) ->
        NSNotificationCenter.defaultCenter.addObserverForName(name, null, NSOperationQueue.mainQueue) { _ ->
            foreground.value = active
        }
    }

    init {
        IosFilePicker.clearPickedCopies() // No send from an earlier run can still need them.
        // One collector applies the changes in order; only the latest state matters.
        scope.launch {
            foreground.collect { active ->
                try {
                    node.setDiscoveryActive(active)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    viewModel.reportError(AppLocale.strings.discoveryFailed(active, e.message ?: e::class.simpleName.orEmpty()))
                }
            }
        }
        // A failed migration must not start the node: loading the shared store could then make a new identity.
        if (storage.error == null) scope.launch {
            try {
                node.start()
            } catch (e: CancellationException) {
                throw e
            } catch (e: KeychainException) {
                _startError.value = AppLocale.strings.keychainRefusedStore(e.status.toString())
            } catch (e: Exception) {
                _startError.value = e.message ?: e::class.simpleName ?: AppLocale.strings.unknownError
            }
        }
    }
}

/**
 * Reports a failed [Discovery.start] through [onError] instead of throwing, so the node (whose
 * listener is already up) still starts and manually added peers work; the next foreground restarts
 * discovery. Without this, MersalNode.start() would fail and the app would show "could not start".
 */
private class NonFatalDiscovery(
    private val delegate: Discovery,
    private val onError: (Exception) -> Unit,
) : Discovery by delegate {
    override suspend fun start(self: Advert) {
        try {
            delegate.start(self)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onError(e)
        }
    }
}

private val app by lazy { IosApp() }

/** Where the identity and state files live. [error] is set if the node must not start. */
private class AppStorage(
    val stateDir: String,
    val keyStore: KeychainKeyStore,
    val error: String? = null,
)

/** NSUserDefaults key set once the app's storage has been fully migrated to the shared storage. */
private const val MIGRATED_KEY = "mersal.migratedToSharedStorage"

/** NSUserDefaults key set before each migration run: the identity may be in the shared group from then on. */
private const val MIGRATION_STARTED_KEY = "mersal.sharedStorageMigrationStarted"

/**
 * The App Group dir and shared keychain group (shared with the share extension) when both are
 * available, after migrating the app's earlier state into them; then the storage-ready flag tells
 * the extension it may use them. Otherwise ([storagePlanWithoutShared]) the app's own Application Support dir and
 * a keychain store without access group, which finds the identity in any of the app's groups; a new
 * identity would land in the app's default group, which is the shared group (first in the
 * entitlements). But if the app may have used the shared storage before (a migration started,
 * finished, or the storage-ready flag exists), the node does not start: that store's create() could
 * delete the shared identity.
 *
 * - The migration failed but moved the identity back: the app's own storage, as before; the next
 *   launch tries again.
 * - Any other identity-step failure: the node does not start (loading the shared store could make
 *   a new identity while the moved one is unverified); the next launch retries.
 * - The state files could not be copied: the node does not start either. Starting on the shared dir
 *   would show no pairings, and the files it then wrote would stop the copy for good; the old files
 *   are left in place and the next launch copies them.
 */
private fun appStorage(): AppStorage {
    val oldDir = appDirectory(NSApplicationSupportDirectory)
    val oldStore = KeychainKeyStore()
    val sharedDir = sharedStateDir()
    val group = sharedKeychainGroup()
    val defaults = NSUserDefaults.standardUserDefaults
    if (sharedDir == null || group == null) {
        val plan = storagePlanWithoutShared(
            migrationStarted = defaults.boolForKey(MIGRATION_STARTED_KEY),
            migrated = defaults.boolForKey(MIGRATED_KEY),
            storageReady = sharedDir != null && isStorageReady(sharedDir),
            markerPending = sharedDir != null && NSFileManager.defaultManager.fileExistsAtPath(migrationMarkerPath(sharedDir)),
        )
        return when (plan) {
            StoragePlan.Own -> {
                nwLog("shared storage unavailable (App Group dir: $sharedDir, keychain group: $group); using the app's own")
                AppStorage(oldDir, oldStore)
            }
            StoragePlan.Refuse -> {
                nwLog("WARNING: shared storage unavailable (App Group dir: $sharedDir, keychain group: $group) after the app used it")
                AppStorage(
                    oldDir, oldStore,
                    AppLocale.strings.sharedStorageUnavailableReinstall,
                )
            }
        }
    }
    val sharedStore = KeychainKeyStore(accessGroup = group)
    // Recorded first: from here on the identity may be in the shared group, even if this run fails.
    defaults.setBool(true, MIGRATION_STARTED_KEY)
    return try {
        nwLog("storage migration to $group: ${migrateToShared(oldDir, sharedDir, oldStore, sharedStore)}")
        defaults.setBool(true, MIGRATED_KEY)
        // Only now may the share extension load the shared identity and pairings.
        if (!isStorageReady(sharedDir) && !markStorageReady(sharedDir)) {
            nwLog("could not write the storage-ready flag; the share extension will ask to open Mersal")
        }
        AppStorage(sharedDir, sharedStore)
    } catch (e: MigrationException) {
        nwLog("storage migration to $group failed: ${e.message}")
        if (e.identityRestored) {
            // The identity is back where it was and the shared group holds none; the next launch tries again.
            if (!defaults.boolForKey(MIGRATED_KEY)) defaults.setBool(false, MIGRATION_STARTED_KEY)
            AppStorage(oldDir, oldStore)
        } else {
            AppStorage(sharedDir, sharedStore, AppLocale.strings.couldNotMoveIdentity(e.message.toString()))
        }
    } catch (e: StateFileMigrationException) {
        nwLog("state file migration failed: ${e.message}")
        AppStorage(sharedDir, sharedStore, AppLocale.strings.couldNotMovePairings(e.message.toString()))
    } catch (e: Exception) {
        nwLog("storage migration to $group failed: $e")
        val reason = (e as? KeychainException)?.let { "OSStatus ${it.status}" } ?: e.message ?: e::class.simpleName
        AppStorage(sharedDir, sharedStore, AppLocale.strings.couldNotMoveIdentity(reason.toString()))
    }
}

fun MainViewController(): UIViewController = ComposeUIViewController {
    val error by app.startError.collectAsState()
    val message = error
    if (message != null) {
        Localized {
            MersalTheme {
                Box(
                    Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(LocalStrings.current.couldNotStart(message), color = MaterialTheme.colorScheme.onBackground)
                }
            }
        }
    } else {
        App(app.viewModel, app.picker, app.saveFolder)
    }
}

/** "<directory>/Mersal" in the app's sandbox, created if missing. */
@OptIn(ExperimentalForeignApi::class)
private fun appDirectory(directory: NSSearchPathDirectory): String {
    val fm = NSFileManager.defaultManager
    val base = fm.URLForDirectory(directory, NSUserDomainMask, appropriateForURL = null, create = true, error = null)
        ?.path ?: error("No directory $directory in the app's sandbox")
    val dir = "$base/Mersal"
    fm.createDirectoryAtPath(dir, withIntermediateDirectories = true, attributes = null, error = null)
    return dir
}
