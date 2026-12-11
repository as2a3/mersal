@file:OptIn(ExperimentalForeignApi::class)

package com.aslan.mersal.platform

import com.aslan.mersal.transfer.FileNames
import com.aslan.mersal.transfer.FileSink
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import kotlinx.io.IOException
import kotlinx.io.Sink
import platform.Foundation.NSError
import platform.Foundation.NSFileCoordinator
import platform.Foundation.NSFileCoordinatorWritingForMerging
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileWriteFileExistsError
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSUUID

/**
 * Saves received files into [folder], a folder the user picked that may live in iCloud Drive or a
 * file provider (Dropbox, Google Drive...), where writes must go through [NSFileCoordinator].
 * A file is written in [staging] (in the app's sandbox) and moved into [folder] on [commit], under
 * the next free "name (n).ext"; it is never overwritten. The caller holds security-scoped access
 * to [folder]. One instance per receive session.
 */
class IosCoordinatedFileSink(
    private val folder: NSURL,
    private val staging: String = NSTemporaryDirectory().trimEnd('/') + "/mersal-incoming/" + NSUUID().UUIDString,
) : FileSink {
    private val local = IosDirectoryFileSink(staging)
    private val fm = NSFileManager.defaultManager

    override fun exists(name: String): Boolean = fm.fileExistsAtPath(folder.path + "/" + name)

    override fun openTemp(name: String): Sink = local.openTemp(name)

    override fun commit(tempName: String, finalName: String): String {
        // Finish the file in staging first, under a name no peer controls.
        val staged = local.commit(tempName, NSUUID().UUIDString)
        try {
            return coordinatedMove(NSURL.fileURLWithPath(staged), finalName)
        } finally {
            fm.removeItemAtPath(staged, null) // No-op once moved.
        }
    }

    override fun discard(tempName: String) = local.discard(tempName)

    private fun coordinatedMove(source: NSURL, finalName: String): String = memScoped {
        val coordinationError = alloc<ObjCObjectVar<NSError?>>()
        var result: String? = null
        var failure: String? = null
        NSFileCoordinator(filePresenter = null).coordinateWritingItemAtURL(
            folder,
            options = NSFileCoordinatorWritingForMerging,
            error = coordinationError.ptr,
        ) { dir ->
            val target = dir ?: folder
            val tried = HashSet<String>()
            var name = finalName
            repeat(MAX_COMMIT_ATTEMPTS) {
                if (name.contains('/') || name == "." || name == "..") {
                    failure = "Unsafe file name: $name"
                    return@coordinateWritingItemAtURL
                }
                val url = target.URLByAppendingPathComponent(name) ?: return@coordinateWritingItemAtURL
                if (!fm.fileExistsAtPath(url.path!!)) {
                    val moveError = alloc<ObjCObjectVar<NSError?>>()
                    if (fm.moveItemAtURL(source, toURL = url, error = moveError.ptr)) {
                        result = url.path
                        return@coordinateWritingItemAtURL
                    }
                    val e = moveError.value
                    if (e?.code != NSFileWriteFileExistsError.toLong()) {
                        failure = e?.localizedDescription ?: "Couldn't save $finalName"
                        return@coordinateWritingItemAtURL
                    }
                }
                tried += name
                name = FileNames.unique(finalName) { it in tried || exists(it) }
            }
            failure = "No free file name for $finalName after $MAX_COMMIT_ATTEMPTS attempts"
        }
        coordinationError.value?.let { throw IOException(it.localizedDescription) }
        result ?: throw IOException(failure ?: "Couldn't save $finalName")
    }

    private companion object {
        const val MAX_COMMIT_ATTEMPTS = 10_000
    }
}
