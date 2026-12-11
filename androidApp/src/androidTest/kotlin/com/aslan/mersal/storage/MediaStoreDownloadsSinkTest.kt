package com.aslan.mersal.storage

import android.content.ContentResolver
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.io.writeString
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

/** Runs on a device: writes into the real Downloads collection under a throwaway folder. */
class MediaStoreDownloadsSinkTest {
    private val resolver = InstrumentationRegistry.getInstrumentation().targetContext.contentResolver
    private val path = "Download/MersalTest-${UUID.randomUUID()}/"
    private val collection = MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

    @After
    fun cleanup() {
        resolver.delete(collection, "${MediaStore.MediaColumns.RELATIVE_PATH} = ?", arrayOf(path))
    }

    private fun receive(sink: MediaStoreDownloadsSink, name: String, text: String): Uri {
        sink.openTemp("t").use { it.writeString(text) }
        return Uri.parse(sink.commit("t", name))
    }

    private fun nameOf(uri: Uri): String =
        resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)!!.use {
            it.moveToFirst()
            it.getString(0)
        }

    @Test
    fun savesUnderTheFolderWithItsName() {
        val sink = MediaStoreDownloadsSink(resolver, path)
        val uri = receive(sink, "hello.txt", "hi")
        assertEquals("hello.txt", nameOf(uri))
        assertEquals("hi", resolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() })
        assertTrue(sink.exists("hello.txt"))
        assertEquals("text/plain", resolver.getType(uri))
    }

    @Test
    fun sameNameTwiceKeepsBoth() {
        val sink = MediaStoreDownloadsSink(resolver, path)
        val first = receive(sink, "a.txt", "one")
        val second = receive(MediaStoreDownloadsSink(resolver, path), "a.txt", "two")
        assertEquals("a.txt", nameOf(first))
        assertTrue(nameOf(second), Regex("""a \d{4}-\d{2}-\d{2} \d{2}-\d{2}-\d{2}\.txt""").matches(nameOf(second)))
        assertEquals("one", resolver.openInputStream(first)!!.use { it.readBytes().decodeToString() })
    }

    @Test
    fun clashWithAFileItCannotSeeGetsATimestamp() {
        // Written by the shell, so this app cannot see it in MediaStore; MediaStore itself would rename
        // ours to "b.txt (1)", which breaks the extension.
        shell("mkdir -p /sdcard/$path")
        shell("touch /sdcard/${path}b.txt")
        val sink = MediaStoreDownloadsSink(resolver, path)
        assertFalse(sink.exists("b.txt"))
        val uri = receive(sink, "b.txt", "new")
        assertTrue(nameOf(uri), Regex("""b \d{4}-\d{2}-\d{2} \d{2}-\d{2}-\d{2}\.txt""").matches(nameOf(uri)))
        assertEquals("text/plain", resolver.getType(uri))
        shell("rm -rf /sdcard/$path")
    }

    private fun shell(cmd: String) {
        InstrumentationRegistry.getInstrumentation().uiAutomation
            .executeShellCommand(cmd).let { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).use { s -> s.readBytes() } }
        Thread.sleep(300)
    }

    @Test
    fun discardLeavesNothing() {
        val sink = MediaStoreDownloadsSink(resolver, path)
        sink.openTemp("t").use { it.writeString("partial") }
        sink.discard("t")
        // Pending rows are hidden from plain queries: include them.
        val args = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.MediaColumns.RELATIVE_PATH} = ?")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(path))
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
        }
        val count = resolver.query(collection, null, args, null)!!.use { it.count }
        assertEquals(0, count)
        assertFalse(sink.exists("t"))
    }
}
