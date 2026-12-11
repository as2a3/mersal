package com.aslan.mersal.platform

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readString
import kotlinx.io.writeString
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSURL
import platform.Foundation.NSUUID
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalForeignApi::class)
class IosCoordinatedFileSinkTest {
    private val root = NSTemporaryDirectory().trimEnd('/') + "/mersal-coord-" + NSUUID().UUIDString
    private val folder = "$root/target"
    private val staging = "$root/staging"

    init {
        NSFileManager.defaultManager.createDirectoryAtPath(folder, true, null, null)
    }

    @AfterTest
    fun cleanup() {
        NSFileManager.defaultManager.removeItemAtPath(root, null)
    }

    private fun list(dir: String): List<String> =
        (NSFileManager.defaultManager.contentsOfDirectoryAtPath(dir, null) ?: emptyList<Any>()).map { it as String }.sorted()

    private fun read(path: String) = SystemFileSystem.source(Path(path)).buffered().use { it.readString() }

    @Test
    fun commitMovesIntoFolderWithUniqueName() {
        SystemFileSystem.sink(Path("$folder/a.txt")).buffered().use { it.writeString("old") }
        val sink = IosCoordinatedFileSink(NSURL.fileURLWithPath(folder), staging)
        sink.openTemp(".t-0.part").use { it.writeString("new") }
        val path = sink.commit(".t-0.part", "a.txt")
        assertStamped(folder, path)
        assertEquals("new", read(path))
        assertEquals("old", read("$folder/a.txt"))
        assertEquals(listOf(path.substringAfterLast('/'), "a.txt"), list(folder))
        assertTrue(list(staging).isEmpty(), "staging left: ${list(staging)}")
    }

    @Test
    fun discardRemovesTemp() {
        val sink = IosCoordinatedFileSink(NSURL.fileURLWithPath(folder), staging)
        sink.openTemp(".t-0.part").use { it.writeString("partial") }
        sink.discard(".t-0.part")
        assertTrue(list(staging).isEmpty())
        assertTrue(list(folder).isEmpty())
    }
}

private val stampedA = Regex("""a \d{4}-\d{2}-\d{2} \d{2}-\d{2}-\d{2}\.txt""")

/** [path] is "[dir]/a <date time>.txt", the name a clash with "a.txt" gets. */
private fun assertStamped(dir: String, path: String) {
    kotlin.test.assertTrue(path.startsWith("$dir/") && stampedA.matches(path.removePrefix("$dir/")), path)
}
