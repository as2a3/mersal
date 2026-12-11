package com.aslan.mersal.storage

import android.net.Uri
import android.provider.DocumentsContract
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.io.writeString
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Runs on a device where a folder was picked in Settings first (the grant can only come from the
 * system picker), so it is skipped otherwise; run it with `adb shell am instrument`, which keeps
 * the app installed with its grant.
 */
class SafTreeSinkTest {
    private val resolver = InstrumentationRegistry.getInstrumentation().targetContext.contentResolver
    private val tree: Uri? = resolver.persistedUriPermissions.firstOrNull { it.isWritePermission }?.uri
    private val saved = mutableListOf<Uri>()

    @After
    fun cleanup() {
        saved.forEach { runCatching { DocumentsContract.deleteDocument(resolver, it) } }
    }

    private fun receive(sink: SafTreeSink, name: String, text: String): Uri {
        sink.openTemp("t").use { it.writeString(text) }
        return Uri.parse(sink.commit("t", name)).also { saved += it }
    }

    private fun nameOf(uri: Uri): String =
        resolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)!!.use {
            it.moveToFirst()
            it.getString(0)
        }

    @Test
    fun savesAndKeepsBothOnSameName() {
        assumeTrue("Pick a folder in Settings first", tree != null)
        val name = "mersal-test-${System.nanoTime()}.txt"
        val first = receive(SafTreeSink(resolver, tree!!), name, "one")
        val second = receive(SafTreeSink(resolver, tree), name, "two")
        assertEquals(name, nameOf(first))
        val stamped = Regex(Regex.escape(name.removeSuffix(".txt")) + """ \d{4}-\d{2}-\d{2} \d{2}-\d{2}-\d{2}\.txt""")
        assertTrue(nameOf(second), stamped.matches(nameOf(second)))
        assertEquals("one", resolver.openInputStream(first)!!.use { it.readBytes().decodeToString() })
    }

    @Test
    fun discardLeavesNothing() {
        assumeTrue("Pick a folder in Settings first", tree != null)
        val sink = SafTreeSink(resolver, tree!!)
        sink.openTemp("t").use { it.writeString("partial") }
        sink.discard("t")
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        val names = resolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null)!!.use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0)) }
        }
        assertFalse(names.any { it.endsWith(".part") })
    }
}
