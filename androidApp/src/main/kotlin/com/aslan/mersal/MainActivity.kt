package com.aslan.mersal

import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import com.aslan.mersal.i18n.AppLocale
import com.aslan.mersal.node.IncomingPrompt
import com.aslan.mersal.node.NearbyDevice
import com.aslan.mersal.node.NodeController
import com.aslan.mersal.node.NodeEvent
import com.aslan.mersal.node.PairingPrompt
import com.aslan.mersal.node.SendProgress
import com.aslan.mersal.platform.FilePicker
import com.aslan.mersal.platform.PlatformActions
import com.aslan.mersal.transfer.OutgoingItem
import com.aslan.mersal.transfer.ReceivePolicy
import com.aslan.mersal.ui.MersalViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.io.asSource
import kotlinx.io.buffered

class MainActivity : ComponentActivity() {
    private var onPicked: ((List<OutgoingItem>) -> Unit)? = null
    private lateinit var vm: MersalViewModel

    private val picker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val cb = onPicked
        onPicked = null
        cb?.invoke(uris.mapNotNull { toOutgoing(it) })
    }

    private val treePicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        (application as MersalApp).saveFolder.onPicked(uri)
    }

    private val launchTreePicker: () -> Unit = { treePicker.launch(null) }

    private val filePicker = FilePicker { cb ->
        onPicked = cb
        picker.launch(arrayOf("*/*"))
    }

    private fun toOutgoing(uri: Uri): OutgoingItem.File? {
        var name: String? = null
        var size = -1L
        contentResolver.query(uri, null, null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val n = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val s = c.getColumnIndex(OpenableColumns.SIZE)
                if (n >= 0 && !c.isNull(n)) name = c.getString(n)
                if (s >= 0 && !c.isNull(s)) size = c.getLong(s)
            }
        }
        val label = name ?: uri.lastPathSegment ?: "file"
        if (size < 0) {
            vm.reportError(AppLocale.strings.couldntReadSize(label))
            return null
        }
        return OutgoingItem.File(
            name = label,
            size = size,
            mime = contentResolver.getType(uri) ?: "application/octet-stream",
            open = { contentResolver.openInputStream(uri)!!.asSource().buffered() },
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val app = application as MersalApp
        vm = app.viewModel
        app.saveFolder.launcher = launchTreePicker
        setContent {
            App(vm, filePicker, app.saveFolder) { enabled, onBack -> BackHandler(enabled = enabled, onBack = onBack) }
        }
    }

    override fun onDestroy() {
        val folder = (application as MersalApp).saveFolder
        // Only drop the launcher if it is still this activity's (another may have set its own).
        if (folder.launcher === launchTreePicker) folder.launcher = null
        super.onDestroy()
    }
}

private object PreviewController : NodeController {
    override val localName = MutableStateFlow("Pixel")
    override val nearby: StateFlow<List<NearbyDevice>> = MutableStateFlow(
        listOf(NearbyDevice("1", "Laptop", "desktop", true), NearbyDevice("2", "Tablet", "android", false)),
    )
    override val pairingPrompt: StateFlow<PairingPrompt?> = MutableStateFlow(null)
    override val incomingPrompt: StateFlow<IncomingPrompt?> = MutableStateFlow(null)
    override val events: SharedFlow<NodeEvent> = MutableSharedFlow()
    override val policy: StateFlow<ReceivePolicy> = MutableStateFlow(ReceivePolicy.ASK)
    override val activeSends: StateFlow<List<SendProgress>> = MutableStateFlow(emptyList())

    override fun pair(deviceId: String) = Unit
    override fun send(deviceId: String, items: List<OutgoingItem>, onResult: (Boolean) -> Unit) = Unit
    override fun setPolicy(p: ReceivePolicy) = Unit
    override fun setName(name: String) = Unit
    override fun unpair(deviceId: String) = Unit
}

private object PreviewActions : PlatformActions {
    override fun copyToClipboard(text: String) = Unit
    override fun openLink(url: String) = Unit
    override val revealFileLabel get() = AppLocale.strings.open
    override fun revealFile(path: String) = Unit
}

@Preview
@Composable
fun AppAndroidPreview() {
    App(MersalViewModel(PreviewController, PreviewActions, CoroutineScope(Job())), FilePicker { })
}
