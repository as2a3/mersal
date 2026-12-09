package com.aslan.mersal.discovery

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AdvertTest {
    @Test
    fun txtRoundTrip() {
        val a = Advert("device-1234567890", "Pixel", "android", 4242)
        assertEquals(a, Advert.fromTxt(a.toTxt(), 4242))
    }

    @Test
    fun missingIdIsNull() {
        assertNull(Advert.fromTxt(mapOf("name" to "x", "v" to "1"), 1))
        assertNull(Advert.fromTxt(mapOf("id" to " ", "v" to "1"), 1))
    }

    @Test
    fun wrongVersionIsNull() {
        assertNull(Advert.fromTxt(mapOf("id" to "a", "v" to "2"), 1))
        assertNull(Advert.fromTxt(mapOf("id" to "a"), 1))
    }

    @Test
    fun defaultsAndClamp() {
        val a = Advert.fromTxt(mapOf("id" to "abcdefghijkl", "v" to "1"), 1)!!
        assertEquals("abcdefgh", a.name)
        assertEquals("unknown", a.platform)
        val long = Advert.fromTxt(mapOf("id" to "a", "name" to "n".repeat(100), "v" to "1"), 1)!!
        assertEquals(64, long.name.length)
    }
}
