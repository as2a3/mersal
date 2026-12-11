package com.aslan.mersal.platform

import com.aslan.mersal.protocol.toHex
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.io.IOException
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readByteArray
import kotlinx.io.readString
import kotlinx.io.writeString
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.posix.symlink
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalForeignApi::class)
class IosFileStorageTest {
    private val root: String = newTempDir("mersal-storage")

    @AfterTest
    fun cleanup() {
        NSFileManager.defaultManager.removeItemAtPath(root, null)
    }

    @Test
    fun textStorageRoundTripsAndLeavesNoTempFiles() {
        val storage = IosTextStorage("$root/sub/settings.json")
        assertNull(storage.read())
        storage.write("one")
        storage.write("two")
        assertEquals("two", storage.read())
        assertEquals(listOf("settings.json"), list("$root/sub"))
    }

    @Test
    fun sinkCreatesDirAndCommitsUnderFinalName() {
        val dir = "$root/save"
        val sink = IosDirectoryFileSink(dir)
        sink.openTemp(".t-0.part").use { it.writeString("abc") }
        val path = sink.commit(".t-0.part", "a.txt")
        assertEquals("$dir/a.txt", path)
        assertEquals("abc", readText(path))
        assertEquals(listOf("a.txt"), list(dir))
    }

    @Test
    fun tempFilesAreOwnerOnlyAndLocallyNamed() {
        val dir = "$root/save"
        val sink = IosDirectoryFileSink(dir)
        sink.openTemp(".t-0.part").close()
        val temp = list(dir).single()
        assertTrue(temp.startsWith(".mersal-") && temp.endsWith(".part"), temp)
        val perms = NSFileManager.defaultManager.attributesOfItemAtPath("$dir/$temp", null)!!["NSFilePosixPermissions"]
        assertEquals(0b110_000_000L, (perms as Number).toLong())
        sink.discard(".t-0.part")
        assertEquals(emptyList(), list(dir))
    }

    @Test
    fun commitNeverOverwritesANameTakenMeanwhile() {
        val dir = "$root/save".also(::mkdirs)
        val sink = IosDirectoryFileSink(dir)
        sink.openTemp(".t-0.part").use { it.writeString("new") }
        writeText("$dir/a.txt", "old") // Appears after the session picked "a.txt".
        val path = sink.commit(".t-0.part", "a.txt")
        assertStamped(dir, path)
        assertEquals("old", readText("$dir/a.txt"))
        assertEquals("new", readText(path))
    }

    @Test
    fun commitNeverOverwritesANameTakenAfterTheExistsCheck() {
        val dir = "$root/save"
        val sink = IosDirectoryFileSink(dir)
        sink.openTemp(".t-0.part").use { it.writeString("new") }
        val targets = mutableListOf<String>()
        sink.beforeRename = { target ->
            targets += target
            if (targets.size == 1) writeText(target, "old") // Wins the race: RENAME_EXCL must refuse it.
        }
        val path = sink.commit(".t-0.part", "a.txt")
        assertEquals("$dir/a.txt", targets[0])
        assertEquals(2, targets.size)
        assertStamped(dir, targets[1])
        assertStamped(dir, path)
        assertEquals("old", readText("$dir/a.txt"))
        assertEquals("new", readText(path))
        assertEquals(listOf(path.substringAfterLast('/'), "a.txt"), list(dir))
    }

    @Test
    fun commitNeverReplacesASymlinkCreatedAfterTheExistsCheck() {
        val dir = "$root/save"
        val sink = IosDirectoryFileSink(dir)
        sink.openTemp(".t-0.part").use { it.writeString("new") }
        writeText("$root/outside.txt", "outside")
        var first = true
        sink.beforeRename = { target ->
            if (first) assertEquals(0, symlink("$root/outside.txt", target))
            first = false
        }
        val path = sink.commit(".t-0.part", "a.txt")
        assertStamped(dir, path)
        assertEquals("outside", readText("$root/outside.txt"), "the symlink's target is untouched")
        assertEquals("$root/outside.txt", NSFileManager.defaultManager.destinationOfSymbolicLinkAtPath("$dir/a.txt", null))
    }

    @Test
    fun commitSkipsADanglingSymlinkWithTheSameName() {
        val dir = "$root/save".also(::mkdirs)
        assertEquals(0, symlink("$root/missing/target", "$dir/a.txt"))
        val sink = IosDirectoryFileSink(dir)
        sink.openTemp(".t-0.part").use { it.writeString("new") }
        val path = sink.commit(".t-0.part", "a.txt")
        assertStamped(dir, path)
        assertEquals("new", readText(path))
        assertTrue(SystemFileSystem.metadataOrNull(Path("$root/missing/target")) == null, "symlink target not created")
        assertEquals(
            "$root/missing/target",
            NSFileManager.defaultManager.destinationOfSymbolicLinkAtPath("$dir/a.txt", null),
        )
    }

    @Test
    fun sinksWithTheSameTempNameDoNotCollide() {
        val dir = "$root/save"
        val first = IosDirectoryFileSink(dir)
        val second = IosDirectoryFileSink(dir)
        val a = first.openTemp(".t-0.part")
        val b = second.openTemp(".t-0.part")
        a.writeString("first")
        b.writeString("second")
        a.close()
        b.close()
        second.discard(".t-0.part")
        assertEquals("first", readText(first.commit(".t-0.part", "x.txt")))
        assertEquals(listOf("x.txt"), list(dir))
    }

    @Test
    fun commitRefusesNamesOutsideTheDir() {
        val dir = "$root/save"
        val sink = IosDirectoryFileSink(dir)
        for (name in listOf("../escape.txt", "$root/abs.txt", "/abs.txt", "sub/x.txt", ".", "..", "", "a\u0000b.txt")) {
            sink.openTemp(".t-0.part").close()
            assertFailsWith<IOException>(name) { sink.commit(".t-0.part", name) }
            assertEquals(emptyList(), list(dir), "temp file removed for '$name'")
        }
        assertEquals(listOf("save"), list(root))
    }

    @Test
    fun outgoingFileStreamsTheFile() {
        val bytes = Random.nextBytes(70_000)
        val path = "$root/photo.jpg"
        SystemFileSystem.sink(Path(path)).buffered().use { it.write(bytes) }
        val item = iosOutgoingFile(path)
        assertEquals("photo.jpg", item.name)
        assertEquals(70_000L, item.size)
        assertEquals("image/jpeg", item.mime)
        assertContentEquals(bytes, item.open().use { it.readByteArray() })
    }
}

internal fun newTempDir(prefix: String): String =
    "${NSTemporaryDirectory().trimEnd('/')}/$prefix-${Random.nextBytes(8).toHex()}".also(::mkdirs)

private fun mkdirs(path: String) = SystemFileSystem.createDirectories(Path(path))

private fun list(dir: String): List<String> = SystemFileSystem.list(Path(dir)).map { it.name }.sorted()

private fun readText(path: String): String = SystemFileSystem.source(Path(path)).buffered().use { it.readString() }

private fun writeText(path: String, text: String) = SystemFileSystem.sink(Path(path)).buffered().use { it.writeString(text) }

private val stampedA = Regex("""a \d{4}-\d{2}-\d{2} \d{2}-\d{2}-\d{2}\.txt""")

/** [path] is "[dir]/a <date time>.txt", the name a clash with "a.txt" gets. */
private fun assertStamped(dir: String, path: String) {
    kotlin.test.assertTrue(path.startsWith("$dir/") && stampedA.matches(path.removePrefix("$dir/")), path)
}
