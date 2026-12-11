package com.aslan.mersal.platform

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FileStorageTest {
    private val root: File = Files.createTempDirectory("mersal-storage").toFile()

    @AfterTest
    fun cleanup() {
        root.deleteRecursively()
    }

    @Test
    fun textStorageRoundTripsAndLeavesNoTempFiles() {
        val storage = FileTextStorage(File(root, "sub/settings.json"))
        assertNull(storage.read())
        storage.write("one")
        storage.write("two")
        assertEquals("two", storage.read())
        assertEquals(listOf("settings.json"), File(root, "sub").list()!!.toList())
    }

    @Test
    fun sinkCreatesDirAndCommitsUnderFinalName() {
        val dir = File(root, "save")
        val sink = DirectoryFileSink(dir)
        sink.openTemp(".t-0.part").use { it.write("abc".encodeToByteArray()) }
        val path = sink.commit(".t-0.part", "a.txt")
        assertEquals(File(dir, "a.txt").absolutePath, path)
        assertEquals("abc", File(path).readText())
        assertEquals(listOf("a.txt"), dir.list()!!.toList())
    }

    @Test
    fun commitNeverOverwritesANameTakenMeanwhile() {
        val dir = File(root, "save").apply { mkdirs() }
        val sink = DirectoryFileSink(dir)
        sink.openTemp(".t-0.part").use { it.write("new".encodeToByteArray()) }
        File(dir, "a.txt").writeText("old") // Appears after the session picked "a.txt".
        val path = sink.commit(".t-0.part", "a.txt")
        assertTimestamped(dir, path)
        assertEquals("old", File(dir, "a.txt").readText())
        assertEquals("new", File(path).readText())
    }

    @Test
    fun commitSkipsADanglingSymlinkWithTheSameName() {
        val dir = File(root, "save").apply { mkdirs() }
        Files.createSymbolicLink(File(dir, "a.txt").toPath(), File(root, "missing/target").toPath())
        val sink = DirectoryFileSink(dir)
        sink.openTemp(".t-0.part").use { it.write("new".encodeToByteArray()) }
        val path = Executors.newSingleThreadExecutor().let { pool ->
            try {
                pool.submit<String> { sink.commit(".t-0.part", "a.txt") }.get(10, TimeUnit.SECONDS)
            } finally {
                pool.shutdownNow()
            }
        }
        assertTimestamped(dir, path)
        assertEquals("new", File(path).readText())
        assertTrue(Files.isSymbolicLink(File(dir, "a.txt").toPath()))
    }

    @Test
    fun sinksWithTheSameTempNameDoNotCollide() {
        val dir = File(root, "save")
        val first = DirectoryFileSink(dir)
        val second = DirectoryFileSink(dir)
        val a = first.openTemp(".t-0.part")
        val b = second.openTemp(".t-0.part")
        a.write("first".encodeToByteArray())
        b.write("second".encodeToByteArray())
        a.close()
        b.close()
        second.discard(".t-0.part")
        assertEquals("first", File(first.commit(".t-0.part", "x.txt")).readText())
        assertEquals(listOf("x.txt"), dir.list()!!.toList())
    }

    @Test
    fun commitRefusesNamesOutsideTheDir() {
        val dir = File(root, "save")
        val sink = DirectoryFileSink(dir)
        sink.openTemp(".t-0.part").close()
        assertFailsWith<IOException> { sink.commit(".t-0.part", "../escape.txt") }
        assertEquals(emptyList(), dir.list()!!.toList(), "temp file removed")
        assertEquals(setOf("save"), root.list()!!.toSet())
    }

    private fun assertTimestamped(dir: File, path: String) {
        val f = File(path)
        assertEquals(dir.absolutePath, f.parentFile.absolutePath)
        assertTrue(Regex("""a \d{4}-\d{2}-\d{2} \d{2}-\d{2}-\d{2}\.txt""").matches(f.name), f.name)
    }
}
