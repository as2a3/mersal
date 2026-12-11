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
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.aslan.mersal.discovery.Discovery
import com.aslan.mersal.discovery.DnsSdDiscovery
import com.aslan.mersal.discovery.JmDnsDiscovery
import com.aslan.mersal.discovery.lanBindAddress
import com.aslan.mersal.i18n.AppLocale
import com.aslan.mersal.i18n.FileLanguageStore
import com.aslan.mersal.ui.theme.AppAppearance
import com.aslan.mersal.ui.theme.FileTextStore
import com.aslan.mersal.ui.AppOnboarding
import com.aslan.mersal.i18n.LocalStrings
import com.aslan.mersal.i18n.Localized
import com.aslan.mersal.i18n.stringsFor
import com.aslan.mersal.node.MersalNode
import com.aslan.mersal.platform.FilePicker
import com.aslan.mersal.platform.PlatformActions
import com.aslan.mersal.platform.outgoingFile
import com.aslan.mersal.ui.MersalViewModel
import com.aslan.mersal.ui.theme.MersalTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.awt.Desktop
import java.awt.FileDialog
import javax.swing.JFileChooser
import com.aslan.mersal.platform.DesktopSaveFolder
import java.awt.Frame
import java.awt.Toolkit
import java.awt.datatransfer.StringSelection
import java.io.File
import java.net.InetAddress
import java.net.URI

private class DesktopActions : PlatformActions {
    override fun copyToClipboard(text: String) {
        Toolkit.getDefaultToolkit().systemClipboard.setContents(StringSelection(text), null)
    }

    override fun openLink(url: String) = Desktop.getDesktop().browse(URI(url))

    /** Received files are never opened (that could execute them); only their folder is shown. */
    override val revealFileLabel get() = AppLocale.strings.showInFolder

    override fun revealFile(path: String) {
        val file = File(path)
        val desktop = Desktop.getDesktop()
        if (desktop.isSupported(Desktop.Action.BROWSE_FILE_DIR)) {
            desktop.browseFileDirectory(file)
        } else {
            desktop.open(file.absoluteFile.parentFile)
        }
    }
}

private val desktopPicker = FilePicker { onPicked ->
    val dialog = FileDialog(null as Frame?, AppLocale.strings.sendFilesTitle, FileDialog.LOAD).apply { isMultipleMode = true }
    dialog.isVisible = true
    onPicked(dialog.files.filter { it.isFile }.map { outgoingFile(it) })
}

/** A modal folder chooser: the native one on macOS, Swing's elsewhere. Null when cancelled. */
private fun pickDirectory(): File? {
    val title = AppLocale.strings.receivedFiles
    if (System.getProperty("os.name").orEmpty().startsWith("Mac")) {
        System.setProperty("apple.awt.fileDialogForDirectories", "true")
        try {
            val dialog = FileDialog(null as Frame?, title, FileDialog.LOAD)
            dialog.isVisible = true
            val dir = dialog.directory ?: return null
            val name = dialog.file ?: return null
            return File(dir, name)
        } finally {
            System.setProperty("apple.awt.fileDialogForDirectories", "false")
        }
    }
    val chooser = JFileChooser().apply {
        dialogTitle = title
        fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
    }
    return if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) chooser.selectedFile else null
}

/**
 * On macOS, discovery goes through the system Bonjour daemon (dns-sd): user-space multicast, which
 * JmDNS needs, can be blocked there (e.g. by a network-filter extension). Elsewhere, or without
 * dns-sd, JmDNS is bound to the LAN explicitly: the default can land on a VPN tunnel (see lanBindAddress).
 */
private fun desktopDiscovery(): Discovery =
    if (System.getProperty("os.name").orEmpty().startsWith("Mac") && DnsSdDiscovery.isAvailable()) {
        DnsSdDiscovery()
    } else {
        JmDnsDiscovery(lanBindAddress())
    }

fun main() {
    val home = System.getProperty("user.home")
    AppLocale.init(FileLanguageStore(File(home, ".mersal/language")))
    AppAppearance.init(FileTextStore(File(home, ".mersal/appearance")))
    AppOnboarding.init(FileTextStore(File(home, ".mersal/onboarding")))
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val hostName = runCatching { InetAddress.getLocalHost().hostName }.getOrNull()?.takeIf { it.isNotBlank() } ?: "Desktop"
    val saveFolder = DesktopSaveFolder(
        FileTextStore(File(home, ".mersal/save_location")),
        defaultDir = File(home, "Downloads/Mersal"),
        home = File(home),
        pickDir = ::pickDirectory,
    )
    val node = MersalNode(
        dataDir = File(home, ".mersal"),
        saveDir = saveFolder.defaultDir,
        fileSinkFactory = saveFolder::sink,
        platform = "desktop",
        defaultName = hostName,
        discovery = desktopDiscovery(),
        scope = scope,
    )
    // Created before start() so no event is missed.
    val vm = MersalViewModel(node, DesktopActions(), scope)
    saveFolder.onDropped = { vm.reportInfo(AppLocale.strings.saveFolderUnavailable(saveFolder.defaultLabel)) }
    val startError = try {
        runBlocking { node.start() }
        null
    } catch (e: Exception) {
        e.message ?: e::class.simpleName ?: AppLocale.strings.unknownError
    }
    val iconImage = appIconImage()
    iconImage?.let(::showInTaskbar)
    val icon = iconImage?.asPainter()
    application {
        // The window title follows a language change made in Settings.
        val language by AppLocale.language.collectAsState()
        val appName = stringsFor(language).appName
        if (startError != null) {
            Window(onCloseRequest = ::exitApplication, title = appName, icon = icon) {
                Localized {
                    MersalTheme {
                        Box(
                            Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(24.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(LocalStrings.current.couldNotStart(startError), color = MaterialTheme.colorScheme.onBackground)
                        }
                    }
                }
            }
        } else {
            Window(
                onCloseRequest = {
                    runBlocking { withTimeoutOrNull(3000) { node.stop() } }
                    exitApplication()
                },
                title = appName,
                icon = icon,
                // Wide enough for the device list and the open thread side by side.
                state = rememberWindowState(size = DpSize(1100.dp, 720.dp)),
            ) {
                App(vm, desktopPicker, saveFolder)
            }
        }
    }
}
