@file:OptIn(ExperimentalForeignApi::class)

package com.aslan.mersal.platform

import com.aslan.mersal.i18n.AppLocale
import com.aslan.mersal.transfer.FileSink
import com.aslan.mersal.ui.topViewController
import com.aslan.mersal.ui.theme.TextStore
import kotlinx.cinterop.BooleanVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import kotlinx.coroutines.flow.StateFlow
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.NSLock
import platform.Foundation.NSURL
import platform.Foundation.base64EncodedStringWithOptions
import platform.Foundation.create
import platform.UIKit.UIDocumentPickerDelegateProtocol
import platform.UIKit.UIDocumentPickerViewController
import platform.UniformTypeIdentifiers.UTTypeFolder
import platform.darwin.NSObject

/**
 * iOS's received-files folder: the app's own folder ([defaultDir], shown in Files as "On My iPhone ›
 * Mersal") unless the user picked another, which may be in iCloud Drive or a file provider. [store]
 * keeps the pick as a security-scoped bookmark (base64). Access to every folder resolved during the
 * run is kept until the app quits, so files received there stay showable from their thread.
 */
class IosSaveFolder(private val store: TextStore, private val defaultDir: String) : SaveFolder {
    private val lock = NSLock()
    private val accessed = HashSet<String>()

    private val core = SaveFolderCore(store, open = ::resolve, name = { it.lastPathComponent.orEmpty() })

    override val state: StateFlow<SaveFolderState> get() = core.state
    override val defaultLabel: String get() = AppLocale.strings.onMyIphoneMersal

    /** Called when the picker cannot be shown or the picked folder cannot be used. */
    var onError: (String) -> Unit = {}

    /** Called once each time a chosen folder is found unusable while receiving. */
    var onDropped: () -> Unit
        get() = core.onDropped
        set(value) {
            core.onDropped = value
        }

    /** The picker's delegate is weak; this keeps it alive until the picker finishes. */
    private var activeDelegate: Delegate? = null

    /** Main thread only. */
    override fun choose() {
        val presenter = topViewController() ?: return onError(AppLocale.strings.folderPickFailed("no window"))
        val picker = UIDocumentPickerViewController(forOpeningContentTypes = listOf(UTTypeFolder))
        val delegate = Delegate { url ->
            activeDelegate = null
            url?.let(::picked)
        }
        activeDelegate = delegate
        picker.delegate = delegate
        presenter.presentViewController(picker, animated = true, completion = null)
    }

    override fun reset() = core.reset()

    /** The sink for one receive session, in the chosen folder if it is still usable. */
    fun sink(): FileSink = core.current()?.let { IosCoordinatedFileSink(it) } ?: IosDirectoryFileSink(defaultDir)

    private fun picked(url: NSURL) {
        if (!startAccess(url)) return onError(AppLocale.strings.folderPickFailed(url.lastPathComponent.orEmpty()))
        val bookmark = url.bookmarkDataWithOptions(0u, includingResourceValuesForKeys = null, relativeToURL = null, error = null)
            ?: return onError(AppLocale.strings.folderPickFailed(url.lastPathComponent.orEmpty()))
        core.set(bookmark.base64EncodedStringWithOptions(0u), url)
    }

    /** The bookmarked folder with access started, or null if it is gone or no longer a writable folder. */
    private fun resolve(stored: String): NSURL? = memScoped {
        val data = NSData.create(base64EncodedString = stored, options = 0u) ?: return null
        val stale = alloc<BooleanVar>()
        val url = NSURL.URLByResolvingBookmarkData(data, options = 0u, relativeToURL = null, bookmarkDataIsStale = stale.ptr, error = null)
            ?: return null
        if (!startAccess(url)) return null
        if (stale.value) {
            // Still resolves now; save a fresh one so it keeps resolving.
            url.bookmarkDataWithOptions(0u, includingResourceValuesForKeys = null, relativeToURL = null, error = null)
                ?.let { store.save(it.base64EncodedStringWithOptions(0u)) }
        }
        url
    }

    /** Starts security-scoped access once per folder for the run; true if it is a writable folder. */
    private fun startAccess(url: NSURL): Boolean {
        val path = url.path ?: return false
        lock.lock()
        try {
            if (path !in accessed && url.startAccessingSecurityScopedResource()) accessed += path
        } finally {
            lock.unlock()
        }
        return memScoped {
            val isDir = alloc<BooleanVar>()
            NSFileManager.defaultManager.fileExistsAtPath(path, isDirectory = isDir.ptr) && isDir.value &&
                NSFileManager.defaultManager.isWritableFileAtPath(path)
        }
    }

    private class Delegate(private val done: (NSURL?) -> Unit) : NSObject(), UIDocumentPickerDelegateProtocol {
        override fun documentPicker(controller: UIDocumentPickerViewController, didPickDocumentsAtURLs: List<*>) =
            done(didPickDocumentsAtURLs.filterIsInstance<NSURL>().firstOrNull())

        override fun documentPickerWasCancelled(controller: UIDocumentPickerViewController) = done(null)
    }
}
