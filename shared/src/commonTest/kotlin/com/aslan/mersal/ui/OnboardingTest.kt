package com.aslan.mersal.ui

import com.aslan.mersal.ui.theme.TextStore
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class OnboardingTest {
    private class MemoryStore(var text: String? = null) : TextStore {
        override fun load() = text
        override fun save(text: String) {
            this.text = text
        }
    }

    @AfterTest
    fun reset() {
        AppOnboarding.init(MemoryStore("done"))
    }

    @Test
    fun showsOnAFreshInstall() {
        AppOnboarding.init(MemoryStore())
        assertFalse(AppOnboarding.seen.value)
    }

    @Test
    fun finishingIsRememberedForTheNextLaunch() {
        val store = MemoryStore()
        AppOnboarding.init(store)
        AppOnboarding.finish()
        assertTrue(AppOnboarding.seen.value)
        assertEquals("done", store.text)

        AppOnboarding.init(store)
        assertTrue(AppOnboarding.seen.value)
    }

    @Test
    fun aFailedSaveStillHidesItForNow() {
        AppOnboarding.init(object : TextStore {
            override fun load(): String? = null
            override fun save(text: String) = throw IllegalStateException("disk full")
        })
        AppOnboarding.finish()
        assertTrue(AppOnboarding.seen.value)
    }
}
