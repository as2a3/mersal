package com.aslan.mersal.ui

import com.aslan.mersal.platform.PlatformActions
import platform.Foundation.NSURL
import platform.UIKit.UIApplication
import platform.UIKit.UIPasteboard
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

/**
 * iOS host actions. Callable from any thread: the view model copies received text from its event
 * coroutine (a background thread), so every UIKit call is dispatched to the main queue. Invalid input
 * throws at once; the UIKit call itself runs asynchronously.
 */
class IosPlatformActions : PlatformActions {
    override fun copyToClipboard(text: String) = onMain {
        UIPasteboard.generalPasteboard.string = text
    }

    override fun openLink(url: String) = open(NSURL.URLWithString(url) ?: throw IllegalArgumentException("Invalid link"))

    /** Received files are never opened (that could run them); the Files app shows their folder. */
    override val revealFileLabel = "Show in Files"

    override fun revealFile(path: String) {
        val folder = path.substringBeforeLast('/', "").ifEmpty { "/" }
        // A file URL's text is the percent-encoded path; swap its scheme for the Files app's.
        val fileUrl = NSURL.fileURLWithPath(folder, isDirectory = true).absoluteString
            ?: throw IllegalArgumentException("Invalid path")
        val url = NSURL.URLWithString("shareddocuments://" + fileUrl.removePrefix("file://"))
        open(url ?: throw IllegalArgumentException("Invalid path"))
    }

    /**
     * No canOpenURL pre-check: it returns false for schemes not listed in LSApplicationQueriesSchemes
     * (such as shareddocuments), and the view model already only offers links it can open (http/https).
     */
    private fun open(url: NSURL) = onMain {
        UIApplication.sharedApplication.openURL(url, options = emptyMap<Any?, Any?>(), completionHandler = null)
    }

    private fun onMain(block: () -> Unit) = dispatch_async(dispatch_get_main_queue(), block)
}
