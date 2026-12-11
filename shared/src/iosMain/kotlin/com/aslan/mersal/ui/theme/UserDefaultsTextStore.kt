package com.aslan.mersal.ui.theme

import com.aslan.mersal.platform.APP_GROUP
import platform.Foundation.NSUserDefaults

/** Keeps a piece of text under [key] in the App Group's user defaults, beside the language. */
class UserDefaultsTextStore(private val key: String) : TextStore {
    private val defaults = NSUserDefaults(suiteName = APP_GROUP)

    override fun load(): String? = defaults.stringForKey(key)

    override fun save(text: String) = defaults.setObject(text, key)
}
