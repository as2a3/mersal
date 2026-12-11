package com.aslan.mersal.ui

import com.aslan.mersal.i18n.AppLocale
import com.aslan.mersal.platform.FilePicker
import com.aslan.mersal.platform.iosOutgoingFile
import com.aslan.mersal.transfer.OutgoingItem
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSUUID
import platform.UIKit.UIApplication
import platform.UIKit.UIDocumentPickerDelegateProtocol
import platform.UIKit.UIDocumentPickerViewController
import platform.UIKit.UIViewController
import platform.UIKit.UIWindow
import platform.UIKit.UIWindowScene
import platform.UniformTypeIdentifiers.UTTypeItem
import platform.darwin.NSObject

/**
 * Presents a [UIDocumentPickerViewController] (any file, several at once, as copies in the app's
 * sandbox) over the top view controller and maps the picked files to [OutgoingItem.File]s.
 * Main thread only. A cancelled pick reports nothing; [onError] reports when no picker can be shown.
 *
 * Picked copies are moved into `tmp/mersal-picked/<uuid>/` and stay there until the next launch,
 * when [clearPickedCopies] deletes them all (a send may still read them until then; there is no
 * reliable "send finished" signal for an item that was offered but never opened).
 */
class IosFilePicker(private val onError: (String) -> Unit) : FilePicker {
    /** The picker's delegate is weak; this keeps it alive until the picker finishes. */
    private var activeDelegate: Delegate? = null

    override fun pick(onPicked: (List<OutgoingItem>) -> Unit) {
        val presenter = topViewController() ?: return onError(AppLocale.strings.couldntOpenPicker)
        val picker = UIDocumentPickerViewController(forOpeningContentTypes = listOf(UTTypeItem), asCopy = true)
        picker.allowsMultipleSelection = true
        val delegate = Delegate { urls ->
            activeDelegate = null
            val items = urls.mapNotNull { it.path }.mapNotNull { path ->
                try {
                    iosOutgoingFile(keepCopy(path))
                } catch (e: Exception) {
                    null // Vanished or unreadable: skip it.
                }
            }
            if (items.size < urls.size) onError(AppLocale.strings.someFilesUnreadable)
            if (items.isNotEmpty()) onPicked(items)
        }
        activeDelegate = delegate
        picker.delegate = delegate
        presenter.presentViewController(picker, animated = true, completion = null)
    }

    private class Delegate(private val done: (List<NSURL>) -> Unit) : NSObject(), UIDocumentPickerDelegateProtocol {
        override fun documentPicker(controller: UIDocumentPickerViewController, didPickDocumentsAtURLs: List<*>) =
            done(didPickDocumentsAtURLs.filterIsInstance<NSURL>())

        override fun documentPickerWasCancelled(controller: UIDocumentPickerViewController) = done(emptyList())
    }

    companion object {
        private val pickedDir = NSTemporaryDirectory().trimEnd('/') + "/mersal-picked"

        /** Deletes every copy kept by earlier picks. Call at launch, before anything is picked. */
        @OptIn(ExperimentalForeignApi::class)
        fun clearPickedCopies() {
            NSFileManager.defaultManager.removeItemAtPath(pickedDir, null)
        }

        /** Moves the picker's copy at [path] under [pickedDir] (same name); the original path if that fails. */
        @OptIn(ExperimentalForeignApi::class)
        private fun keepCopy(path: String): String {
            val fm = NSFileManager.defaultManager
            val dir = "$pickedDir/${NSUUID().UUIDString}"
            val target = "$dir/${path.substringAfterLast('/')}"
            val moved = fm.createDirectoryAtPath(dir, withIntermediateDirectories = true, attributes = null, error = null) &&
                fm.moveItemAtPath(path, toPath = target, error = null)
            return if (moved) target else path
        }
    }
}

/** The view controller currently on top of the key window. */
internal fun topViewController(): UIViewController? {
    val window = UIApplication.sharedApplication.connectedScenes
        .filterIsInstance<UIWindowScene>()
        .flatMap { it.windows.filterIsInstance<UIWindow>() }
        .firstOrNull { it.isKeyWindow() }
    var top = window?.rootViewController ?: return null
    while (true) top = top.presentedViewController ?: return top
}
