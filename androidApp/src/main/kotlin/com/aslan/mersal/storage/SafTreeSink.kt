package com.aslan.mersal.storage

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.webkit.MimeTypeMap
import com.aslan.mersal.transfer.FileNames
import com.aslan.mersal.transfer.FileSink
import kotlinx.io.Sink
import kotlinx.io.asSink
import kotlinx.io.buffered
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Saves received files into a folder the user picked with the system folder picker ([tree], a
 * Storage Access Framework tree URI with a persisted read/write grant). A file is written as a
 * hidden ".mersal-<uuid>.part" document and renamed on [commit]; if the provider cannot rename, it
 * is copied into a new document instead. The saved path is the document's URI. One instance per
 * receive session.
 */
class SafTreeSink(private val resolver: ContentResolver, private val tree: Uri) : FileSink {
    private val folderId = DocumentsContract.getTreeDocumentId(tree)
    private val folder = DocumentsContract.buildDocumentUriUsingTree(tree, folderId)
    private val temps = ConcurrentHashMap<String, Uri>()

    override fun exists(name: String): Boolean = name in childNames()

    override fun openTemp(name: String): Sink {
        val uri = create(".mersal-${UUID.randomUUID()}.part", "application/octet-stream")
        if (temps.putIfAbsent(name, uri) != null) {
            delete(uri)
            throw IOException("Temp file $name is already open")
        }
        return try {
            (resolver.openOutputStream(uri, "w") ?: throw IOException("Couldn't open $uri")).asSink().buffered()
        } catch (e: Exception) {
            temps.remove(name)
            delete(uri)
            throw e
        }
    }

    /** Names the file the next free "name (n).ext" in the folder (a provider may still adjust it). */
    override fun commit(tempName: String, finalName: String): String {
        val temp = temps.remove(tempName) ?: throw IOException("No open temp file $tempName")
        var renamed = false
        try {
            val name = FileNames.unique(finalName, exists = childNames()::contains)
            val uri = try {
                DocumentsContract.renameDocument(resolver, temp, name)
            } catch (e: UnsupportedOperationException) {
                null
            } catch (e: IllegalStateException) {
                null
            }
            if (uri != null) {
                renamed = true
                return uri.toString()
            }
            return copyToNew(temp, name).toString() // The provider cannot rename.
        } finally {
            // Copied, or the commit failed: never leave the hidden temp in the user's folder.
            if (!renamed) delete(temp)
        }
    }

    private fun copyToNew(temp: Uri, name: String): Uri {
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
            ?: "application/octet-stream"
        val target = create(name, mime)
        try {
            resolver.openInputStream(temp)!!.use { input ->
                resolver.openOutputStream(target, "w")!!.use { input.copyTo(it) }
            }
        } catch (e: Exception) {
            delete(target)
            throw e
        }
        return target
    }

    override fun discard(tempName: String) {
        temps.remove(tempName)?.let(::delete)
    }

    private fun create(name: String, mime: String): Uri =
        DocumentsContract.createDocument(resolver, folder, mime, name)
            ?: throw IOException("Couldn't create $name in the chosen folder")

    private fun delete(uri: Uri) {
        runCatching { DocumentsContract.deleteDocument(resolver, uri) }
    }

    private fun childNames(): Set<String> {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, folderId)
        val names = HashSet<String>()
        resolver.query(children, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
            while (c.moveToNext()) c.getString(0)?.let(names::add)
        } ?: throw IOException("Couldn't list the chosen folder")
        return names
    }

    companion object {
        /** True if [tree] still has a persisted read/write grant and is a folder files can be created in. */
        fun usable(resolver: ContentResolver, tree: Uri): Boolean {
            val granted = resolver.persistedUriPermissions.any { it.uri == tree && it.isReadPermission && it.isWritePermission }
            if (!granted) return false
            return try {
                val doc = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
                resolver.query(doc, arrayOf(Document.COLUMN_MIME_TYPE, Document.COLUMN_FLAGS), null, null, null)?.use { c ->
                    c.moveToFirst() && c.getString(0) == Document.MIME_TYPE_DIR &&
                        (c.getInt(1) and Document.FLAG_DIR_SUPPORTS_CREATE) != 0
                } ?: false
            } catch (e: Exception) {
                false
            }
        }

        /** The folder's name as the provider shows it, or null. */
        fun name(resolver: ContentResolver, tree: Uri): String? = try {
            val doc = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            resolver.query(doc, arrayOf(Document.COLUMN_DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } catch (e: Exception) {
            null
        }
    }
}
