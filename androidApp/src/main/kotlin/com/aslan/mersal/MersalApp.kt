package com.aslan.mersal

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import androidx.core.content.FileProvider
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.aslan.mersal.discovery.NsdDiscovery
import com.aslan.mersal.i18n.AppLocale
import com.aslan.mersal.i18n.FileLanguageStore
import com.aslan.mersal.ui.theme.AppAppearance
import com.aslan.mersal.ui.theme.FileTextStore
import com.aslan.mersal.ui.AppOnboarding
import com.aslan.mersal.node.MersalNode
import com.aslan.mersal.platform.PlatformActions
import com.aslan.mersal.storage.AndroidSaveFolder
import com.aslan.mersal.ui.MersalViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import java.io.File

private class AppActions(private val app: Application) : PlatformActions {
    override fun copyToClipboard(text: String) {
        val cm = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Mersal", text))
    }

    override fun openLink(url: String) {
        app.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    /** Android viewers are sandboxed apps, so received files are opened via ACTION_VIEW. */
    override val revealFileLabel get() = AppLocale.strings.open

    override fun revealFile(path: String) {
        // Files saved since the folder setting are content URIs; older ones are plain paths.
        val uri = if (path.startsWith("content://")) Uri.parse(path)
        else FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", File(path))
        val mime = app.contentResolver.getType(uri) ?: "*/*"
        app.startActivity(
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}

/**
 * Holds the single [MersalNode] and the app-lifetime [MersalViewModel]. The node is started once and its
 * listener lives as long as the process; discovery (NSD and the multicast lock) runs only while the app
 * is in the foreground (ProcessLifecycleOwner ON_START/ON_STOP).
 */
class MersalApp : Application() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val saveFolder: AndroidSaveFolder by lazy { AndroidSaveFolder(this, FileTextStore(File(filesDir, "save_location"))) }

    val node: MersalNode by lazy {
        // Where files went before the folder setting; still the FileProvider root for opening them.
        val legacyDir = File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: filesDir, "Mersal")
        MersalNode(filesDir, legacyDir, "android", Build.MODEL, NsdDiscovery(this), appScope, fileSinkFactory = saveFolder::sink)
    }

    val viewModel: MersalViewModel by lazy { MersalViewModel(node, AppActions(this), appScope) }

    override fun onCreate() {
        super.onCreate()
        AppLocale.init(FileLanguageStore(File(filesDir, "language")))
        AppAppearance.init(FileTextStore(File(filesDir, "appearance")))
        AppOnboarding.init(FileTextStore(File(filesDir, "onboarding")))
        val vm = viewModel // collecting starts before the node does
        saveFolder.onDropped = { vm.reportInfo(AppLocale.strings.saveFolderUnavailable(saveFolder.defaultLabel)) }
        saveFolder.onError = vm::reportError
        // Not yet started at this point; ON_START follows when an activity becomes visible.
        val foreground = MutableStateFlow(false)
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                foreground.value = true
            }

            override fun onStop(owner: LifecycleOwner) {
                foreground.value = false
            }
        })
        // One collector applies the changes in order; only the latest state matters.
        appScope.launch {
            foreground.collect { active ->
                try {
                    node.setDiscoveryActive(active)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    vm.reportError(AppLocale.strings.discoveryFailed(active, e.message ?: e::class.simpleName.orEmpty()))
                }
            }
        }
        appScope.launch {
            try {
                node.start()
            } catch (e: Exception) {
                vm.reportError(AppLocale.strings.couldNotStart(e.message ?: e::class.simpleName.orEmpty()))
            }
        }
    }
}
