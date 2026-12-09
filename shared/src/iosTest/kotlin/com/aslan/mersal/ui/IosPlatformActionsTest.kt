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
        for (n in listOf("a.pdf", "jpg", "a.jpg.txt", "", "a.", "a.webp", ".hidden", ".jpg", "a.jpg ")) {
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

    @Test
    fun outcomeNeverReportsSavedWithoutAnAsset() {
        assertEquals(false to "Saved to Photos", photosSaveOutcome(true, true, null))
        assertEquals(true to "Couldn't save to Photos: unreadable file", photosSaveOutcome(true, false, null))
        assertEquals(true to "Couldn't save to Photos: boom", photosSaveOutcome(false, true, "boom"))
        assertEquals(true to "Couldn't save to Photos: unknown error", photosSaveOutcome(false, false, null))
    }

    @Test
    fun inFlightRejectsRepeatsUntilFinished() {
        val f = InFlight()
        assertTrue(f.tryStart("/a.jpg"))
        assertFalse(f.tryStart("/a.jpg"))
        assertTrue(f.tryStart("/b.jpg"))
        f.finish("/a.jpg")
        assertTrue(f.tryStart("/a.jpg"))
    }
}
