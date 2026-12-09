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
import com.aslan.mersal.discovery.NsdDiscovery
import com.aslan.mersal.node.MersalNode
import com.aslan.mersal.platform.PlatformActions
import com.aslan.mersal.ui.MersalViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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
    override val revealFileLabel = "Open"

    override fun revealFile(path: String) {
        val uri = FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", File(path))
        val mime = app.contentResolver.getType(uri) ?: "*/*"
        app.startActivity(
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}

/**
 * Holds the single [MersalNode] and the app-lifetime [MersalViewModel]. Choice for this phase: the node is
 * started once and lives as long as the process; it is not stopped when activities are destroyed.
 */
class MersalApp : Application() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val node: MersalNode by lazy {
        val saveDir = File(getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: filesDir, "Mersal")
        MersalNode(filesDir, saveDir, "android", Build.MODEL, NsdDiscovery(this), appScope)
    }

    val viewModel: MersalViewModel by lazy { MersalViewModel(node, AppActions(this), appScope) }

    override fun onCreate() {
        super.onCreate()
        val vm = viewModel // collecting starts before the node does
        appScope.launch {
            try {
                node.start()
            } catch (e: Exception) {
                vm.reportError("Mersal could not start: ${e.message ?: e::class.simpleName}")
            }
        }
    }
}
