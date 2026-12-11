package com.aslan.mersal.platform

import com.aslan.mersal.ui.theme.TextStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SaveFolderCoreTest {
    private class FakeStore(var text: String?) : TextStore {
        override fun load(): String? = text
        override fun save(text: String) {
            this.text = text
        }
    }

    private val usable = mutableSetOf<String>()

    private fun core(store: FakeStore) = SaveFolderCore(store, open = { if (it in usable) it else null }, name = { "N:$it" })

    @Test
    fun defaultWhenNothingStored() {
        val c = core(FakeStore(null))
        assertNull(c.current())
        assertEquals(SaveFolderState(null), c.state.value)
    }

    @Test
    fun setPersistsAndShowsName() {
        val store = FakeStore(null)
        val c = core(store)
        usable += "a"
        c.set("a", "a")
        assertEquals("a", store.text)
        assertEquals("a", c.current())
        assertEquals("N:a", c.state.value.customName)
    }

    @Test
    fun resetClears() {
        val store = FakeStore(null)
        val c = core(store)
        usable += "a"
        c.set("a", "a")
        c.reset()
        assertEquals("", store.text)
        assertNull(c.current())
        assertTrue(c.state.value.isDefault)
    }

    @Test
    fun droppedChoiceFallsBackAndNotifiesOnce() {
        val store = FakeStore("a")
        usable += "a"
        val c = core(store)
        assertEquals("N:a", c.state.value.customName)
        var dropped = 0
        c.onDropped = { dropped++ }
        usable -= "a"
        assertNull(c.current())
        assertNull(c.current())
        assertEquals(1, dropped)
        assertEquals("", store.text)
        assertTrue(c.state.value.isDefault)
    }

    @Test
    fun unusableAtStartupIsDroppedSilently() {
        val store = FakeStore("gone")
        var dropped = 0
        val c = core(store)
        c.onDropped = { dropped++ }
        assertTrue(c.state.value.isDefault)
        assertEquals("", store.text)
        assertNull(c.current())
        assertEquals(0, dropped)
    }

}
