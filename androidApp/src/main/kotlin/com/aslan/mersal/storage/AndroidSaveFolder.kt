package com.aslan.mersal.storage

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.aslan.mersal.i18n.AppLocale
import com.aslan.mersal.platform.SaveFolder
import com.aslan.mersal.platform.SaveFolderCore
import com.aslan.mersal.platform.SaveFolderState
import com.aslan.mersal.transfer.FileSink
import com.aslan.mersal.ui.theme.TextStore
import kotlinx.coroutines.flow.StateFlow

/**
 * Android's received-files folder: public Downloads › Mersal unless the user picked a folder with
 * the system folder picker, whose tree URI [store] keeps (with a persisted grant). [launcher] opens
 * the picker; the activity sets it while it exists and passes the result to [onPicked].
 */
class AndroidSaveFolder(context: Context, store: TextStore) : SaveFolder {
    private val resolver = context.applicationContext.contentResolver
    private val core = SaveFolderCore(
        store,
        open = { stored -> Uri.parse(stored).takeIf { SafTreeSink.usable(resolver, it) } },
        name = { tree -> SafTreeSink.name(resolver, tree) ?: tree.lastPathSegment.orEmpty() },
    )

    override val state: StateFlow<SaveFolderState> get() = core.state
    override val defaultLabel: String get() = AppLocale.strings.downloadsMersal

    /** Opens the system folder picker; null while no activity is shown. */
    var launcher: (() -> Unit)? = null

    /** Called when the picker cannot be opened. */
    var onError: (String) -> Unit = {}

    /** Called once each time a chosen folder is found unusable while receiving. */
    var onDropped: () -> Unit
        get() = core.onDropped
        set(value) {
            core.onDropped = value
        }

    override fun choose() {
        val launch = launcher ?: return onError(AppLocale.strings.folderPickFailed("no window"))
        try {
            launch()
        } catch (e: Exception) {
            onError(AppLocale.strings.folderPickFailed(e.message ?: e::class.simpleName.orEmpty()))
        }
    }

    /** The picker's result: null when cancelled. */
    fun onPicked(tree: Uri?) {
        if (tree == null) return
        val previous = core.current()
        try {
            resolver.takePersistableUriPermission(tree, RW)
        } catch (e: SecurityException) {
            return onError(AppLocale.strings.folderPickFailed(e.message ?: "SecurityException"))
        }
        if (!SafTreeSink.usable(resolver, tree)) {
            release(tree)
            return onError(AppLocale.strings.folderPickFailed(tree.toString()))
        }
        core.set(tree.toString(), tree)
        if (previous != null && previous != tree) release(previous)
    }

    override fun reset() {
        val previous = core.current()
        core.reset()
        previous?.let(::release)
    }

    /** The sink for one receive session, in the chosen folder if it is still usable. */
    fun sink(): FileSink = core.current()?.let { SafTreeSink(resolver, it) } ?: MediaStoreDownloadsSink(resolver)

    private fun release(tree: Uri) {
        runCatching { resolver.releasePersistableUriPermission(tree, RW) }
    }

    private companion object {
        const val RW = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    }
}
