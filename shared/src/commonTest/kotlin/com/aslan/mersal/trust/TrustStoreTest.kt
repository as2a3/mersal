package com.aslan.mersal.trust

import com.aslan.mersal.protocol.Fingerprint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class TrustStoreTest {
    private fun fp(b: Int) = Fingerprint(ByteArray(32) { b.toByte() })
    private fun peer(id: String, name: String = "Dev $id", fpByte: Int = 1) =
        TrustedPeer(id, name, fp(fpByte).hex)

    @Test
    fun addPersistsAndReloads() {
        val storage = MemoryTextStorage()
        val store = TrustStore(storage)
        store.add(peer("a", fpByte = 1))
        store.add(peer("b", fpByte = 2))
        assertNotNull(storage.read())

        val reloaded = TrustStore(storage)
        assertEquals(listOf(peer("a", fpByte = 1), peer("b", fpByte = 2)), reloaded.peers.value)
        assertTrue(reloaded.isTrusted("b", fp(2)))
    }

    @Test
    fun addSameDeviceReplaces() {
        val storage = MemoryTextStorage()
        val store = TrustStore(storage)
        store.add(peer("a", name = "Old", fpByte = 1))
        store.add(peer("a", name = "New", fpByte = 3))
        assertEquals(listOf(peer("a", name = "New", fpByte = 3)), store.peers.value)
        assertEquals(store.peers.value, TrustStore(storage).peers.value)
    }

    @Test
    fun isTrustedRequiresMatchingFingerprint() {
        val store = TrustStore(MemoryTextStorage())
        store.add(peer("a", fpByte = 1))
        assertTrue(store.isTrusted("a", fp(1)))
        assertFalse(store.isTrusted("a", fp(2)))
        assertFalse(store.isTrusted("b", fp(1)))
    }

    @Test
    fun remove() {
        val storage = MemoryTextStorage()
        val store = TrustStore(storage)
        store.add(peer("a"))
        store.add(peer("b"))
        store.remove("a")
        assertEquals(listOf(peer("b")), store.peers.value)
        assertFalse(store.isTrusted("a", fp(1)))
        assertEquals(listOf(peer("b")), TrustStore(storage).peers.value)
    }

    @Test
    fun corruptStorageStartsEmpty() {
        val storage = MemoryTextStorage()
        storage.write("{not json[")
        val store = TrustStore(storage)
        assertEquals(emptyList(), store.peers.value)
        store.add(peer("a"))
        assertEquals(listOf(peer("a")), TrustStore(storage).peers.value)
    }

    @Test
    fun concurrentAddsDoNotLoseUpdates() = runTest {
        repeat(20) {
            val storage = MemoryTextStorage()
            val store = TrustStore(storage)
            withContext(Dispatchers.Default) {
                repeat(200) { i -> launch { store.add(peer("d$i")) } }
            }
            assertEquals(200, store.peers.value.size)
            val reloaded = TrustStore(storage).peers.value
            assertEquals(store.peers.value.toSet(), reloaded.toSet(), "persisted list lost updates")
        }
    }
}
