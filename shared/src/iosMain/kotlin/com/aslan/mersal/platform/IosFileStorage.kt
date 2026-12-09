@file:OptIn(ExperimentalForeignApi::class)

package com.aslan.mersal.platform

import com.aslan.mersal.transfer.FileNames
import com.aslan.mersal.transfer.FileSink
import com.aslan.mersal.transfer.OutgoingItem
import com.aslan.mersal.trust.TextStorage
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.convert
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.io.Buffer
import kotlinx.io.IOException
import kotlinx.io.RawSink
import kotlinx.io.Sink
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readByteArray
import kotlinx.io.readString
import kotlinx.io.writeString
import platform.Foundation.NSLock
import platform.Foundation.NSUUID
import platform.UniformTypeIdentifiers.UTType
import platform.posix.EEXIST
import platform.posix.EINTR
import platform.posix.O_CLOEXEC
import platform.posix.O_CREAT
import platform.posix.O_EXCL
import platform.posix.O_NOFOLLOW
import platform.posix.O_WRONLY
import platform.posix.RENAME_EXCL
import platform.posix.S_IFDIR
import platform.posix.S_IFMT
import platform.posix.close
import platform.posix.errno
import platform.posix.lstat
import platform.posix.open
import platform.posix.rename
import platform.posix.renamex_np
import platform.posix.stat
import platform.posix.strerror
import platform.posix.unlink
import platform.posix.write

/** A text blob at [path]. Writes are atomic: a temp file in the same directory is renamed over it. */
class IosTextStorage(private val path: String) : TextStorage {
    private val lock = NSLock()

    override fun read(): String? = lock.locked {
        if (!SystemFileSystem.exists(Path(path))) return@locked null
        SystemFileSystem.source(Path(path)).buffered().use { it.readString() }
    }

    override fun write(text: String) = lock.locked {
        val dir = parentOf(path)
        SystemFileSystem.createDirectories(Path(dir))
        val tmp = "$dir/.${path.substringAfterLast('/')}-${NSUUID().UUIDString}.tmp"
        try {
            openExclusive(tmp).use { it.writeString(text) }
            posixCheck(rename(tmp, path), "rename $tmp")
        } finally {
            unlinkQuietly(tmp) // No-op once renamed.
        }
    }
}

/**
 * Saves received files into [dir] (created if missing). Use one instance per receive session:
 * the session's temp names (".<transferId>-<index>.part") come from the peer, so each is mapped
 * to a locally unique, owner-only temp file (".mersal-<uuid>.part", created exclusively and never
 * through a symlink), and two sessions with the same transferId never share one.
 */
class IosDirectoryFileSink(dir: String) : FileSink {
    private val dir = dir.trimEnd('/')
    private val lock = NSLock()
    private val temps = HashMap<String, String>()

    /** Test seam: runs with the target path between the exists() check and the rename in [commit]. */
    internal var beforeRename: ((String) -> Unit)? = null

    /** True for anything at [name], including a dangling symlink (lstat does not follow it). */
    override fun exists(name: String): Boolean = pathExists("$dir/$name")

    override fun openTemp(name: String): Sink {
        SystemFileSystem.createDirectories(Path(dir))
        if (!isDirectory(dir)) throw IOException("Save folder $dir is not a directory")
        val temp = "$dir/.mersal-${NSUUID().UUIDString.lowercase()}.part"
        lock.locked {
            if (name in temps) throw IOException("Temp file $name is already open")
            temps[name] = temp
        }
        return try {
            openExclusive(temp)
        } catch (e: Exception) {
            lock.locked { temps.remove(name) }
            throw e
        }
    }

    /**
     * Moves the temp file to [finalName] in [dir] without ever overwriting: if the name is taken
     * (even by a file or dangling symlink created after the caller picked it), the next free
     * "name (n).ext" is used. The move is a single `renamex_np(RENAME_EXCL)`, which fails with
     * EEXIST instead of replacing anything at the target (and never follows a symlink there).
     * Returns the absolute path of the saved file.
     */
    override fun commit(tempName: String, finalName: String): String {
        val temp = lock.locked { temps.remove(tempName) } ?: throw IOException("No open temp file $tempName")
        try {
            val tried = HashSet<String>()
            var name = finalName
            fun nextName() {
                tried += name
                name = FileNames.unique(finalName) { it in tried || exists(it) }
            }
            repeat(MAX_COMMIT_ATTEMPTS) {
                // Defense in depth: names are sanitized, but never write outside the save folder.
                if (!isPlainName(name)) throw IOException("Unsafe file name: $name")
                if (exists(name)) return@repeat nextName()
                val target = "$dir/$name"
                beforeRename?.invoke(target)
                if (renamex_np(temp, target, RENAME_EXCL.convert()) == 0) return target
                if (errno == EEXIST) return@repeat nextName() // Created after the check above.
                throw posixError("rename to $target")
            }
            throw IOException("No free file name for $finalName after $MAX_COMMIT_ATTEMPTS attempts")
        } finally {
            unlinkQuietly(temp) // No-op once moved.
        }
    }

    override fun discard(tempName: String) {
        lock.locked { temps.remove(tempName) }?.let(::unlinkQuietly)
    }

    private companion object {
        const val MAX_COMMIT_ATTEMPTS = 10_000
    }
}

/** An outgoing file item that streams [path]'s current contents; the MIME type is guessed from its extension. */
fun iosOutgoingFile(path: String, mime: String? = null): OutgoingItem.File {
    val name = path.trimEnd('/').substringAfterLast('/')
    val size = SystemFileSystem.metadataOrNull(Path(path))?.size ?: throw IOException("Cannot read $path")
    val ext = name.substringAfterLast('.', "")
    return OutgoingItem.File(
        name = name,
        size = size,
        mime = mime ?: ext.takeIf { it.isNotEmpty() }?.let { UTType.typeWithFilenameExtension(it)?.preferredMIMEType }
            ?: "application/octet-stream",
        open = { SystemFileSystem.source(Path(path)).buffered() },
    )
}

/** A name that stays directly inside its folder: no separators, not "." or "..", no NUL. */
private fun isPlainName(name: String) =
    name.isNotEmpty() && name != "." && name != ".." && '/' !in name && '\u0000' !in name

private fun parentOf(path: String): String = path.substringBeforeLast('/', ".").ifEmpty { "/" }

private fun pathExists(path: String): Boolean = memScoped { lstat(path, alloc<stat>().ptr) == 0 }

private fun isDirectory(path: String): Boolean = memScoped {
    val st = alloc<stat>()
    lstat(path, st.ptr) == 0 && (st.st_mode.toInt() and S_IFMT) == S_IFDIR
}

private fun unlinkQuietly(path: String) {
    unlink(path)
}

/** Creates [path] exclusively (owner-only, never through a symlink) and returns a buffered sink over it. */
private fun openExclusive(path: String): Sink {
    val fd = open(path, O_WRONLY or O_CREAT or O_EXCL or O_NOFOLLOW or O_CLOEXEC, OWNER_ONLY)
    if (fd < 0) throw posixError("create $path")
    return FdRawSink(fd, path).buffered()
}

private const val OWNER_ONLY = 0b110_000_000 // 0600

/** Writes to an owned file descriptor; closing it closes the descriptor. */
private class FdRawSink(private var fd: Int, private val path: String) : RawSink {
    override fun write(source: Buffer, byteCount: Long) {
        check(fd >= 0) { "closed" }
        var left = byteCount
        while (left > 0) {
            val chunk = source.readByteArray(minOf(left, CHUNK).toInt())
            var off = 0
            chunk.usePinned { pinned ->
                while (off < chunk.size) {
                    val n = write(fd, pinned.addressOf(off), (chunk.size - off).convert())
                    if (n < 0) {
                        if (errno == EINTR) continue
                        throw posixError("write $path")
                    }
                    off += n.toInt()
                }
            }
            left -= chunk.size
        }
    }

    override fun flush() = Unit

    override fun close() {
        if (fd < 0) return
        val result = close(fd)
        fd = -1
        if (result != 0) throw posixError("close $path")
    }

    private companion object {
        const val CHUNK = 64L * 1024
    }
}

private fun posixCheck(result: Int, what: String) {
    if (result != 0) throw posixError(what)
}

private fun posixError(what: String): IOException {
    val code = errno
    return IOException("Could not $what: ${strerror(code)?.toKString() ?: "errno $code"}")
}

private inline fun <T> NSLock.locked(block: () -> T): T {
    lock()
    try {
        return block()
    } finally {
        unlock()
    }
}
