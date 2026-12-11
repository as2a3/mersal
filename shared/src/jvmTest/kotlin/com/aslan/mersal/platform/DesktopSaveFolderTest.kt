package com.aslan.mersal.platform

import com.aslan.mersal.ui.theme.TextStore
import kotlinx.io.writeString
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DesktopSaveFolderTest {
    private val home: File = Files.createTempDirectory("mersal-home").toFile()
    private val defaultDir = File(home, "Downloads/Mersal")
    private val store = object : TextStore {
        var text: String? = null
        override fun load() = text
        override fun save(text: String) {
            this.text = text
        }
    }

    @AfterTest
    fun cleanup() {
        home.walkBottomUp().forEach { it.setWritable(true); it.delete() }
    }

    private fun receive(folder: DesktopSaveFolder, name: String): File {
        val sink = folder.sink()
        sink.openTemp("t").use { it.writeString("hi") }
        return File(sink.commit("t", name))
    }

    @Test
    fun usesDefaultWhenNothingChosen() {
        val folder = DesktopSaveFolder(store, defaultDir, home) { null }
        assertEquals(defaultDir.canonicalFile, receive(folder, "a.txt").parentFile.canonicalFile)
        assertEquals("~/Downloads/Mersal", folder.defaultLabel)
        assertTrue(folder.state.value.isDefault)
    }

    @Test
    fun usesChosenFolder() {
        val b = File(home, "B").apply { mkdirs() }
        val folder = DesktopSaveFolder(store, defaultDir, home) { b }
        folder.choose()
        assertEquals(b.canonicalFile, receive(folder, "a.txt").parentFile.canonicalFile)
        assertEquals("~/B", folder.state.value.customName)
    }

    @Test
    fun fallsBackWhenChosenFolderDeleted() {
        val parent = File(home, "P").apply { mkdirs() }
        val b = File(parent, "B").apply { mkdirs() }
        val folder = DesktopSaveFolder(store, defaultDir, home) { b }
        folder.choose()
        var dropped = 0
        folder.onDropped = { dropped++ }
        b.delete()
        parent.setWritable(false) // So the folder cannot be created again.
        assertEquals(defaultDir.canonicalFile, receive(folder, "a.txt").parentFile.canonicalFile)
        assertEquals(1, dropped)
        assertTrue(folder.state.value.isDefault)
    }

    @Test
    fun resetReturnsToDefault() {
        val b = File(home, "B").apply { mkdirs() }
        val folder = DesktopSaveFolder(store, defaultDir, home) { b }
        folder.choose()
        folder.reset()
        assertEquals(defaultDir.canonicalFile, receive(folder, "a.txt").parentFile.canonicalFile)
        assertTrue(folder.state.value.isDefault)
    }
}
