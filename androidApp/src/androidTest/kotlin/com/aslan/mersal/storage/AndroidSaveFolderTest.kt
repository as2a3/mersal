package com.aslan.mersal.storage

import android.net.Uri
import android.provider.DocumentsContract
import androidx.test.platform.app.InstrumentationRegistry
import com.aslan.mersal.ui.theme.TextStore
import kotlinx.io.writeString
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Needs a folder picked in Settings first (see [SafTreeSinkTest]); run with `adb shell am instrument`. */
class AndroidSaveFolderTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver = context.contentResolver
    private val tree: Uri? = resolver.persistedUriPermissions.firstOrNull { it.isWritePermission }?.uri
    private val store = object : TextStore {
        var text: String? = null
        override fun load() = text
        override fun save(text: String) {
            this.text = text
        }
    }
    private val saved = mutableListOf<Uri>()

    @After
    fun cleanup() {
        saved.forEach { runCatching { DocumentsContract.deleteDocument(resolver, it) } }
    }

    @Test
    fun fileInOldFolderStillOpensAfterReset() {
        assumeTrue("Pick a folder in Settings first", tree != null)
        store.text = tree.toString() // Else starting up releases the grant as a leftover.
        val folder = AndroidSaveFolder(context, store)
        val sink = folder.sink()
        sink.openTemp("t").use { it.writeString("kept") }
        val uri = Uri.parse(sink.commit("t", "mersal-reset-${System.nanoTime()}.txt")).also { saved += it }
        folder.reset()
        assertEquals("kept", resolver.openInputStream(uri)!!.use { it.readBytes().decodeToString() })
    }
}
