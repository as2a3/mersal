package com.aslan.mersal.storage

import android.content.ContentResolver
import android.content.ContentValues
import android.net.Uri
import android.provider.MediaStore
import com.aslan.mersal.transfer.FileNames
import com.aslan.mersal.transfer.FileSink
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
     * Names the file (the next free "name (n).ext" among this app's files there; MediaStore itself
     * renames on a clash with a file it cannot show us) and publishes it. Returns its content URI.
     */
    override fun commit(tempName: String, finalName: String): String {
        val uri = temps.remove(tempName) ?: throw IOException("No open temp file $tempName")
        try {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, FileNames.unique(finalName, ::exists))
                put(MediaStore.MediaColumns.IS_PENDING, 0)
            }
            if (resolver.update(uri, values, null, null) != 1) throw IOException("Couldn't save $finalName")
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        return uri.toString()
    }

    override fun discard(tempName: String) {
        temps.remove(tempName)?.let { resolver.delete(it, null, null) }
    }
}
