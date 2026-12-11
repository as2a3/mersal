package com.aslan.mersal.ui

import com.aslan.mersal.i18n.AppLocale
import com.aslan.mersal.i18n.Strings
import com.aslan.mersal.platform.FileAction
import com.aslan.mersal.platform.PlatformActions
import platform.Photos.PHAccessLevelAddOnly
import platform.Photos.PHAssetChangeRequest
import platform.Photos.PHAuthorizationStatusAuthorized
import platform.Photos.PHAuthorizationStatusLimited
import platform.Photos.PHAuthorizationStatusRestricted
import platform.Foundation.NSFileManager
import com.aslan.mersal.platform.nwLog
import kotlin.concurrent.AtomicInt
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
    override val revealFileLabel get() = AppLocale.strings.showInFiles

    override fun revealFile(path: String) {
        val folder = path.substringBeforeLast('/', "").ifEmpty { "/" }
        // A file URL's text is the percent-encoded path; swap its scheme for the Files app's.
        val fileUrl = NSURL.fileURLWithPath(folder, isDirectory = true).absoluteString
            ?: throw IllegalArgumentException("Invalid path")
        val url = NSURL.URLWithString("shareddocuments://" + fileUrl.removePrefix("file://"))
        open(url ?: throw IllegalArgumentException("Invalid path"))
    }

    override fun fileActions(path: String): List<FileAction> =
        if (isPhotoLibraryMedia(path)) listOf(FileAction(AppLocale.strings.saveToPhotos) { saveToPhotos(path) }) else emptyList()

    /** Paths being saved; touched only on the main queue. */
    private val saving = InFlight()

    /**
     * Add-only Photos access, then one asset-creation change. Photos completion handlers run on
     * arbitrary threads and an uncaught Kotlin exception there aborts the app, so everything is
     * caught and the result is reported (and the in-flight entry cleared) on the main queue.
     * Invoked from a UI click, so on main; a tap for a path already being saved does nothing.
     */
    private fun saveToPhotos(path: String) {
        if (!saving.tryStart(path)) return
        val finish = { error: Boolean, message: String ->
            onMain {
                saving.finish(path)
                if (error) onError(message) else onInfo(message)
            }
        }
        try {
            if (!NSFileManager.defaultManager.fileExistsAtPath(path)) {
                saving.finish(path)
                return onError(AppLocale.strings.couldntSaveToPhotos(AppLocale.strings.photosFileNotFound))
            }
            PHPhotoLibrary.requestAuthorizationForAccessLevel(PHAccessLevelAddOnly) { status ->
                try {
                    when (status) {
                        PHAuthorizationStatusAuthorized, PHAuthorizationStatusLimited -> Unit
                        PHAuthorizationStatusRestricted -> return@requestAuthorizationForAccessLevel finish(true, AppLocale.strings.photosRestricted)
                        else -> return@requestAuthorizationForAccessLevel finish(true, AppLocale.strings.photosAllowInSettings)
                    }
                    val url = NSURL.fileURLWithPath(path)
                    val video = isPhotoLibraryVideo(path)
                    val created = AtomicInt(0)
                    PHPhotoLibrary.sharedPhotoLibrary().performChanges({
                        try {
                            val request = if (video) PHAssetChangeRequest.creationRequestForAssetFromVideoAtFileURL(url)
                            else PHAssetChangeRequest.creationRequestForAssetFromImageAtFileURL(url)
                            if (request != null) created.value = 1
                        } catch (e: Throwable) {
                            nwLog("Save to Photos: creation request threw: ${e.message ?: e::class.simpleName}")
                        }
                    }) { ok, err ->
                        try {
                            val (isError, message) = photosSaveOutcome(ok, created.value == 1, err?.localizedDescription)
                            finish(isError, message)
                        } catch (e: Throwable) {
                            nwLog("Save to Photos: completion failed: ${e.message ?: e::class.simpleName}")
                            finish(true, AppLocale.strings.couldntSaveToPhotos(e.message ?: e::class.simpleName.orEmpty()))
                        }
                    }
                } catch (e: Throwable) {
                    finish(true, AppLocale.strings.couldntSaveToPhotos(e.message ?: e::class.simpleName.orEmpty()))
                }
            }
        } catch (e: Throwable) {
            saving.finish(path)
            onError(AppLocale.strings.couldntSaveToPhotos(e.message ?: e::class.simpleName.orEmpty()))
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
    val dot = base.lastIndexOf('.')
    return if (dot > 0) base.substring(dot + 1).lowercase() else null
}

/** True for names Photos can import (by extension, case-insensitive). */
internal fun isPhotoLibraryMedia(name: String): Boolean =
    extensionOf(name).let { it != null && (it in PHOTO_IMAGE_EXTENSIONS || it in PHOTO_VIDEO_EXTENSIONS) }

internal fun isPhotoLibraryVideo(name: String): Boolean = extensionOf(name) in PHOTO_VIDEO_EXTENSIONS

/** Paths with a save under way. Not thread-safe: main queue only. */
internal class InFlight {
    private val paths = HashSet<String>()

    /** False if [path] is already in flight. */
    fun tryStart(path: String): Boolean = paths.add(path)

    fun finish(path: String) {
        paths.remove(path)
    }
}

/**
 * What to tell the user after performChanges completed: (isError, message). A null creation request
 * leaves an empty change that "succeeds", so it must not read as saved.
 */
internal fun photosSaveOutcome(
    ok: Boolean,
    requestCreated: Boolean,
    errorText: String?,
    s: Strings = AppLocale.strings,
): Pair<Boolean, String> = when {
    !ok -> true to s.couldntSaveToPhotos(errorText ?: s.unknownError)
    !requestCreated -> true to s.couldntSaveToPhotos(s.photosUnreadable)
    else -> false to s.savedToPhotos
}
