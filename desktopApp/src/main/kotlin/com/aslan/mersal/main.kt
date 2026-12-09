package com.aslan.mersal

import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import com.aslan.mersal.discovery.JmDnsDiscovery
import com.aslan.mersal.node.MersalNode
import com.aslan.mersal.platform.PlatformActions
import com.aslan.mersal.platform.outgoingFile
import com.aslan.mersal.transfer.OutgoingItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.awt.Desktop
import java.awt.FileDialog
import java.awt.Frame
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.io.File
import java.net.InetAddress
import java.net.URI

private class DesktopActions : PlatformActions {
    override fun pickFiles(onPicked: (List<OutgoingItem>) -> Unit) {
        val dialog = FileDialog(null as Frame?, "Send files", FileDialog.LOAD).apply { isMultipleMode = true }
        dialog.isVisible = true
        onPicked(dialog.files.filter { it.isFile }.map { outgoingFile(it) })
    }

    override fun copyToClipboard(text: String) {
        Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
    }

    override fun openLink(url: String) {
        runCatching { Desktop.getDesktop().browse(URI(url)) }
    }

    override fun openFile(path: String) {
        runCatching { Desktop.getDesktop().open(File(path)) }
    }
}

fun main() {
    val home = System.getProperty("user.home")
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val hostName = runCatching { InetAddress.getLocalHost().hostName }.getOrNull()?.takeIf { it.isNotBlank() } ?: "Desktop"
    val node = MersalNode(
        dataDir = File(home, ".mersal"),
        saveDir = File(home, "Downloads/Mersal"),
        platform = "desktop",
        defaultName = hostName,
        discovery = JmDnsDiscovery(),
        scope = scope,
    )
    runBlocking { node.start() }
    val actions = DesktopActions()
    application {
        Window(
            onCloseRequest = {
                runBlocking { withTimeoutOrNull(3000) { node.stop() } }
                exitApplication()
            },
            title = "Mersal",
        ) {
            App(node, actions)
        }
    }
}
