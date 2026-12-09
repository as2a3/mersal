package com.aslan.mersal.ui

import com.aslan.mersal.platform.FileAction
import com.aslan.mersal.platform.PlatformActions
import platform.Photos.PHAccessLevelAddOnly
import platform.Photos.PHAssetChangeRequest
import platform.Photos.PHAuthorizationStatusAuthorized
import platform.Photos.PHAuthorizationStatusLimited
import platform.Photos.PHPhotoLibrary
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
class IosPlatformActions(
    private val onError: (String) -> Unit,
    private val onInfo: (String) -> Unit,
) : PlatformActions {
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

    override fun fileActions(path: String): List<FileAction> =
        if (isPhotoLibraryMedia(path)) listOf(FileAction("Save to Photos") { saveToPhotos(path) }) else emptyList()

    /**
     * Add-only Photos access, then one asset-creation change. Photos completion handlers run on
     * arbitrary threads and an uncaught Kotlin exception there aborts the app, so everything is
     * caught and the result is reported from the main queue.
     */
    private fun saveToPhotos(path: String) {
        val report = { error: Boolean, message: String -> onMain { if (error) onError(message) else onInfo(message) } }
        try {
            PHPhotoLibrary.requestAuthorizationForAccessLevel(PHAccessLevelAddOnly) { status ->
                try {
                    if (status != PHAuthorizationStatusAuthorized && status != PHAuthorizationStatusLimited) {
                        report(true, "Allow Mersal to add to Photos in Settings")
                        return@requestAuthorizationForAccessLevel
                    }
                    val url = NSURL.fileURLWithPath(path)
                    val video = isPhotoLibraryVideo(path)
                    PHPhotoLibrary.sharedPhotoLibrary().performChanges({
                        try {
                            if (video) PHAssetChangeRequest.creationRequestForAssetFromVideoAtFileURL(url)
                            else PHAssetChangeRequest.creationRequestForAssetFromImageAtFileURL(url)
                        } catch (e: Throwable) {
                            // Cannot propagate out of the block; the completion handler then reports failure.
                        }
                    }) { ok, err ->
                        try {
                            if (ok) report(false, "Saved to Photos")
                            else report(true, "Couldn't save to Photos: ${err?.localizedDescription ?: "unknown error"}")
                        } catch (_: Throwable) {
                        }
                    }
                } catch (e: Throwable) {
                    report(true, "Couldn't save to Photos: ${e.message ?: e::class.simpleName}")
                }
            }
        } catch (e: Throwable) {
            report(true, "Couldn't save to Photos: ${e.message ?: e::class.simpleName}")
        }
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

private val PHOTO_IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "heic", "heif", "gif")
private val PHOTO_VIDEO_EXTENSIONS = setOf("mov", "mp4", "m4v")

private fun extensionOf(name: String): String? {
    val base = name.substringAfterLast('/')
    return if ('.' in base) base.substringAfterLast('.').lowercase() else null
}

/** True for names Photos can import (by extension, case-insensitive). */
internal fun isPhotoLibraryMedia(name: String): Boolean =
    extensionOf(name).let { it != null && (it in PHOTO_IMAGE_EXTENSIONS || it in PHOTO_VIDEO_EXTENSIONS) }

internal fun isPhotoLibraryVideo(name: String): Boolean = extensionOf(name) in PHOTO_VIDEO_EXTENSIONS
