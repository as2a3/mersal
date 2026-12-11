package com.aslan.mersal.storage

import android.content.ContentResolver
import android.content.ContentValues
import android.net.Uri
import android.provider.MediaStore
import com.aslan.mersal.transfer.FileNames
import com.aslan.mersal.transfer.FileSink
import com.aslan.mersal.transfer.fileTimestamp
import kotlinx.io.Sink
import kotlinx.io.asSink
import kotlinx.io.buffered
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Saves received files to the public Downloads collection under [relativePath], with no permission
 * (an app may always add to, and see its own rows in, MediaStore Downloads). A file is written as a
 * pending row, hidden from other apps until [commit] names it and publishes it; [discard] deletes it.
 * The saved path is the item's content URI. One instance per receive session.
 */
class MediaStoreDownloadsSink(
    private val resolver: ContentResolver,
    private val relativePath: String = "Download/Mersal/",
) : FileSink {
    private val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    private val temps = ConcurrentHashMap<String, Uri>()

    private companion object {
        const val MAX_RENAMES = 5
    }

    /** True if this app already saved a file with [name] there (rows of other apps are not visible). */
    override fun exists(name: String): Boolean =
        resolver.query(
            collection,
            arrayOf(MediaStore.MediaColumns._ID),
            "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND ${MediaStore.MediaColumns.RELATIVE_PATH} = ?",
            arrayOf(name, relativePath),
            null,
        )?.use { it.moveToFirst() } ?: false

    override fun openTemp(name: String): Sink {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, ".mersal-${UUID.randomUUID()}.part")
            put(MediaStore.MediaColumns.RELATIVE_PATH, relativePath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: throw IOException("Couldn't create a file in $relativePath")
        if (temps.putIfAbsent(name, uri) != null) {
            resolver.delete(uri, null, null)
            throw IOException("Temp file $name is already open")
        }
        return try {
            (resolver.openOutputStream(uri, "w") ?: throw IOException("Couldn't open $uri")).asSink().buffered()
        } catch (e: Exception) {
            temps.remove(name)
            resolver.delete(uri, null, null)
            throw e
        }
    }

    /**
     * Names the file (its own name, or with the time it arrived added on a clash) and publishes it.
     * MediaStore renames on a clash with a file it cannot show us (one from another app, or from
     * before a reinstall) to "name.ext (1)", which breaks the extension: the name it chose is read
     * back, and if it differs the file is renamed again, the clashing name counted as taken.
     * Returns its content URI.
     */
    override fun commit(tempName: String, finalName: String): String {
        val uri = temps.remove(tempName) ?: throw IOException("No open temp file $tempName")
        try {
            val stamp = fileTimestamp()
            val taken = mutableSetOf<String>()
            var wanted = FileNames.unique(finalName, stamp) { it in taken || exists(it) }
            rename(uri, wanted, publish = true)
            repeat(MAX_RENAMES) {
                if (displayName(uri) == wanted) return uri.toString()
                taken += wanted
                wanted = FileNames.unique(finalName, stamp) { it in taken || exists(it) }
                rename(uri, wanted, publish = false)
            }
            return uri.toString() // Keeps whatever name MediaStore settled on.
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    private fun rename(uri: Uri, name: String, publish: Boolean) {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            if (publish) put(MediaStore.MediaColumns.IS_PENDING, 0)
        }
        if (resolver.update(uri, values, null, null) != 1) throw IOException("Couldn't save $name")
    }

    private fun displayName(uri: Uri): String? =
        resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }

    override fun discard(tempName: String) {
        temps.remove(tempName)?.let { resolver.delete(it, null, null) }
    }
}
