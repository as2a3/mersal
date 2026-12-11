package com.aslan.mersal.ui.theme

import com.aslan.mersal.platform.APP_GROUP
import platform.Foundation.NSUserDefaults

/** Keeps the appearance choices in the App Group's user defaults, beside the language. */
class UserDefaultsAppearanceStore : AppearanceStore {
    private val defaults = NSUserDefaults(suiteName = APP_GROUP)

    override fun load(): String? = defaults.stringForKey(KEY)

    override fun save(text: String) = defaults.setObject(text, KEY)

    private companion object {
        const val KEY = "mersal.appearance"
    }
}
