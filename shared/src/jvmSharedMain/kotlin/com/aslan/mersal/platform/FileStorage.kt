package com.aslan.mersal.platform

import com.aslan.mersal.transfer.FileNames
import com.aslan.mersal.transfer.FileSink
import com.aslan.mersal.transfer.OutgoingItem
import com.aslan.mersal.trust.TextStorage
import kotlinx.io.Sink
import kotlinx.io.asSink
import kotlinx.io.asSource
import kotlinx.io.buffered
import java.io.File
import java.io.IOException
import java.net.URLConnection
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** A text blob in [file]. Writes are atomic: a temp file in the same directory is moved over it. */
class FileTextStorage(private val file: File) : TextStorage {
    private val lock = Any()

    override fun read(): String? = synchronized(lock) {
        if (file.exists()) file.readText() else null
    }

    override fun write(text: String) = synchronized(lock) {
        val dir = file.absoluteFile.parentFile ?: throw IOException("No parent directory for $file")
        dir.mkdirs()
        val tmp = File.createTempFile(".${file.name}-", ".tmp", dir)
        try {
            tmp.writeText(text)
            replace(tmp, file)
        } finally {
            tmp.delete() // No-op once moved.
        }
    }
}

/** Moves [src] over [dst] atomically where the file system allows it, else with a plain replace. */
private fun replace(src: File, dst: File) {
    try {
        Files.move(src.toPath(), dst.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
    } catch (e: AtomicMoveNotSupportedException) {
        Files.move(src.toPath(), dst.toPath(), StandardCopyOption.REPLACE_EXISTING)
    }
}

/**
 * Saves received files into [dir] (created if missing). Use one instance per receive session:
 * the session's temp names (".<transferId>-<index>.part") come from the peer, so each is mapped
 * to a locally unique temp file, and two sessions with the same transferId never share one.
 */
class DirectoryFileSink(dir: File) : FileSink {
    private val dir: File = dir.absoluteFile
    private val temps = ConcurrentHashMap<String, File>()

    /** True for anything at [name], including a dangling symlink (which File.exists() misses). */
    override fun exists(name: String): Boolean = Files.exists(File(dir, name).toPath(), LinkOption.NOFOLLOW_LINKS)

    override fun openTemp(name: String): Sink {
        dir.mkdirs()
        if (!dir.isDirectory) throw IOException("Save folder $dir is not a directory")
        val temp = File(dir, ".mersal-${UUID.randomUUID()}.part")
        if (temps.putIfAbsent(name, temp) != null) throw IOException("Temp file $name is already open")
        return try {
            temp.outputStream().asSink().buffered()
        } catch (e: IOException) {
            temps.remove(name)
            throw e
        }
    }

    /**
     * Moves the temp file to [finalName] in [dir] without ever overwriting: if the name is taken
     * (even by a file created after the caller picked it), the next free "name (n).ext" is used.
     * The name is reserved by creating it exclusively, then the temp file is moved over the
     * reservation. (A bare ATOMIC_MOVE would not do: on POSIX it silently replaces the target.)
     * Returns the absolute path of the saved file.
     */
    override fun commit(tempName: String, finalName: String): String {
        val temp = temps.remove(tempName) ?: throw IOException("No open temp file $tempName")
        try {
            val canonicalDir = dir.canonicalFile
            val tried = HashSet<String>()
            var name = finalName
            fun nextName() {
                tried += name
                name = FileNames.unique(finalName) { it in tried || exists(it) }
            }
            repeat(MAX_COMMIT_ATTEMPTS) {
                val target = File(dir, name)
                // Taken (a symlink, even a dangling one, counts): don't let it steer the checks below.
                if (exists(name)) return@repeat nextName()
                // Defense in depth: names are sanitized, but never write outside the save folder.
                if (target.canonicalFile.parentFile != canonicalDir) throw IOException("Unsafe file name: $name")
                try {
                    Files.createFile(target.toPath())
                } catch (e: FileAlreadyExistsException) {
                    return@repeat nextName() // Created after the check above.
                }
                try {
                    replace(temp, target)
                } catch (e: IOException) {
                    target.delete()
                    throw e
                }
                return target.absolutePath
            }
            throw IOException("No free file name for $finalName after $MAX_COMMIT_ATTEMPTS attempts")
        } finally {
            temp.delete() // No-op once moved.
        }
    }

    override fun discard(tempName: String) {
        temps.remove(tempName)?.delete()
    }

    private companion object {
        const val MAX_COMMIT_ATTEMPTS = 10_000
    }
}

/** An outgoing file item that streams [file]'s current contents; the MIME type is guessed from its name. */
fun outgoingFile(file: File, mime: String? = null): OutgoingItem.File = OutgoingItem.File(
    name = file.name,
    size = file.length(),
    mime = mime ?: URLConnection.guessContentTypeFromName(file.name) ?: "application/octet-stream",
    open = { file.inputStream().asSource().buffered() },
)
