package com.aslan.mersal.platform

import com.aslan.mersal.transfer.FileSink
import com.aslan.mersal.ui.theme.TextStore
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/**
 * The desktop's received-files folder: [defaultDir] unless the user picked another with [pickDir]
 * (blocking, e.g. a modal dialog; null when cancelled). [store] keeps the chosen absolute path.
 * Paths under [home] are shown as "~/...".
 */
class DesktopSaveFolder(
    store: TextStore,
    val defaultDir: File,
    private val home: File,
    private val pickDir: () -> File?,
) : SaveFolder {
    private val core = SaveFolderCore(store, open = ::usable, name = ::label)

    override val state: StateFlow<SaveFolderState> get() = core.state
    override val defaultLabel: String get() = label(defaultDir)

    /** Called once each time a chosen folder is found unusable while receiving. */
    var onDropped: () -> Unit
        get() = core.onDropped
        set(value) {
            core.onDropped = value
        }

    override fun choose() {
        val dir = pickDir()?.absoluteFile ?: return
        if (usable(dir.path) != null) core.set(dir.path, dir)
    }

    override fun reset() = core.reset()

    /** The sink for one receive session, in the chosen folder if it is still usable. */
    fun sink(): FileSink = DirectoryFileSink(core.current() ?: defaultDir)

    private fun usable(path: String): File? {
        val dir = File(path)
        if (!dir.isDirectory && !dir.mkdirs()) return null
        return dir.takeIf { it.isDirectory && it.canWrite() }
    }

    private fun label(dir: File): String {
        val path = dir.absolutePath
        val h = home.absolutePath
        return if (path == h || path.startsWith(h + File.separator)) "~" + path.removePrefix(h) else path
    }
}
