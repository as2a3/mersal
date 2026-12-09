package com.aslan.mersal.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class IosPlatformActionsTest {
    @Test
    fun photoLibraryMediaExtensions() {
        for (n in listOf("a.jpg", "a.JPEG", "b.png", "c.HEIC", "d.heif", "e.gif", "f.mov", "g.Mp4", "h.m4v", "x.y.jpg", "/p/q r.png")) {
            assertTrue(isPhotoLibraryMedia(n), n)
        }
        for (n in listOf("a.pdf", "jpg", "a.jpg.txt", "", "a.", "a.webp", ".hidden", "a.jpg ")) {
            assertFalse(isPhotoLibraryMedia(n), n)
        }
    }

    @Test
    fun videoExtensions() {
        assertTrue(isPhotoLibraryVideo("a.MOV"))
        assertTrue(isPhotoLibraryVideo("a.mp4"))
        assertTrue(isPhotoLibraryVideo("a.m4v"))
        assertEquals(false, isPhotoLibraryVideo("a.jpg"))
    }

    @Test
    fun actionsOnlyForMedia() {
        val a = IosPlatformActions(onError = {}, onInfo = {})
        assertEquals(listOf("Save to Photos"), a.fileActions("/d/a.jpg").map { it.label })
        assertTrue(a.fileActions("/d/a.pdf").isEmpty())
    }
}
