package com.aslan.mersal.ui

import com.aslan.mersal.platform.FilePicker
import com.aslan.mersal.platform.iosOutgoingFile
import com.aslan.mersal.transfer.OutgoingItem
import platform.Foundation.NSURL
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
 * Main thread only. A cancelled pick reports nothing.
 */
class IosFilePicker : FilePicker {
    /** The picker's delegate is weak; this keeps it alive until the picker finishes. */
    private var activeDelegate: Delegate? = null

    override fun pick(onPicked: (List<OutgoingItem>) -> Unit) {
        val presenter = topViewController() ?: return
        val picker = UIDocumentPickerViewController(forOpeningContentTypes = listOf(UTTypeItem), asCopy = true)
        picker.allowsMultipleSelection = true
        val delegate = Delegate { urls ->
            activeDelegate = null
            val items = urls.mapNotNull { it.path }.mapNotNull { path ->
                try {
                    iosOutgoingFile(path)
                } catch (e: Exception) {
                    null // Vanished or unreadable: skip it.
                }
            }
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
}

/** The view controller currently on top of the key window. */
private fun topViewController(): UIViewController? {
    val window = UIApplication.sharedApplication.connectedScenes
        .filterIsInstance<UIWindowScene>()
        .flatMap { it.windows.filterIsInstance<UIWindow>() }
        .firstOrNull { it.isKeyWindow() }
    var top = window?.rootViewController ?: return null
    while (true) top = top.presentedViewController ?: return top
}
