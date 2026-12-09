package com.aslan.mersal

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import com.aslan.mersal.platform.PlatformActions
import com.aslan.mersal.transfer.OutgoingItem
import kotlinx.io.asSource
import kotlinx.io.buffered
import java.io.File

class MainActivity : ComponentActivity() {
    private var onPicked: ((List<OutgoingItem>) -> Unit)? = null

    private val picker = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        val cb = onPicked
        onPicked = null
        cb?.invoke(uris.mapNotNull { toOutgoing(it) })
    }

    private val actions = object : PlatformActions {
        override fun pickFiles(onPicked: (List<OutgoingItem>) -> Unit) {
            this@MainActivity.onPicked = onPicked
            picker.launch(arrayOf("*/*"))
        }

        override fun copyToClipboard(text: String) {
            val cm = getSystemService(CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("Mersal", text))
        }

        override fun openLink(url: String) {
            runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
        }

        override fun openFile(path: String) {
            runCatching {
                val uri = FileProvider.getUriForFile(this@MainActivity, "$packageName.fileprovider", File(path))
                val mime = contentResolver.getType(uri) ?: "*/*"
                startActivity(
                    Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION),
                )
            }
        }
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
        if (size < 0) return null
        return OutgoingItem.File(
            name = name ?: uri.lastPathSegment ?: "file",
            size = size,
            mime = contentResolver.getType(uri) ?: "application/octet-stream",
            open = { contentResolver.openInputStream(uri)!!.asSource().buffered() },
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val node = (application as MersalApp).node
        setContent { App(node, actions) }
    }
}
