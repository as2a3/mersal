package com.aslan.mersal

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
import com.aslan.mersal.node.IosNodePlatform
import com.aslan.mersal.node.MersalNode
import com.aslan.mersal.platform.KeychainException
import com.aslan.mersal.platform.KeychainKeyStore
import com.aslan.mersal.platform.MigrationException
import com.aslan.mersal.platform.migrateToShared
import com.aslan.mersal.platform.nwLog
import com.aslan.mersal.platform.sharedKeychainGroup
import com.aslan.mersal.platform.sharedStateDir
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
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val storage = appStorage()
    private val platform = IosNodePlatform(
        stateDir = storage.stateDir,
        saveDir = appDirectory(NSDocumentDirectory),
        keyStore = storage.keyStore,
    )
    private val discovery: Discovery = NonFatalDiscovery(platform.discovery()) { e ->
        viewModel.reportError("Discovery could not start: ${e.message ?: e::class.simpleName}")
    }
    private val node = MersalNode(platform, "ios", UIDevice.currentDevice.name, discovery, scope)

    /** Created before the node starts so no event is missed. */
    val viewModel: MersalViewModel = MersalViewModel(node, IosPlatformActions(), scope)
    val picker = IosFilePicker { viewModel.reportError(it) }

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
                    viewModel.reportError("Discovery could not ${if (active) "start" else "stop"}: ${e.message ?: e::class.simpleName}")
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
                _startError.value = "The Keychain refused to store this device's identity (OSStatus ${e.status})."
            } catch (e: Exception) {
                _startError.value = e.message ?: e::class.simpleName ?: "unknown error"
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

/** Where the identity and state files live; [error] is set if the node must not start. */
private class AppStorage(val stateDir: String, val keyStore: KeychainKeyStore, val error: String? = null)

/**
 * The App Group dir and shared keychain group (shared with the share extension) when both are
 * available, after migrating the app's earlier state into them; otherwise the app's own
 * Application Support dir and default keychain group, unchanged (also when a failed migration moved
 * the identity back there).
 */
private fun appStorage(): AppStorage {
    val oldDir = appDirectory(NSApplicationSupportDirectory)
    val oldStore = KeychainKeyStore()
    val sharedDir = sharedStateDir()
    val group = sharedKeychainGroup()
    if (sharedDir == null || group == null) {
        nwLog("shared storage unavailable (App Group dir: $sharedDir, keychain group: $group); using the app's own")
        return AppStorage(oldDir, oldStore)
    }
    val sharedStore = KeychainKeyStore(accessGroup = group)
    return try {
        nwLog("storage migration to $group: ${migrateToShared(oldDir, sharedDir, oldStore, sharedStore)}")
        AppStorage(sharedDir, sharedStore)
    } catch (e: MigrationException) {
        nwLog("storage migration to $group failed: ${e.message}")
        if (!e.identityRestored) {
            AppStorage(sharedDir, sharedStore, "Could not move this device's identity to shared storage (${e.message}).")
        } else {
            AppStorage(oldDir, oldStore) // the identity is back where it was; the next launch tries again
        }
    } catch (e: Exception) {
        nwLog("storage migration to $group failed: $e")
        val reason = (e as? KeychainException)?.let { "OSStatus ${it.status}" } ?: e.message ?: e::class.simpleName
        AppStorage(sharedDir, sharedStore, "Could not move this device's identity to shared storage ($reason).")
    }
}

fun MainViewController(): UIViewController = ComposeUIViewController {
    val error by app.startError.collectAsState()
    val message = error
    if (message != null) {
        MaterialTheme {
            Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Text("Mersal could not start. $message")
            }
        }
    } else {
        App(app.viewModel, app.picker)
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
