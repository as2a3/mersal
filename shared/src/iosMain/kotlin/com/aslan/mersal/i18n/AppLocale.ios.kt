package com.aslan.mersal.i18n

import com.aslan.mersal.platform.APP_GROUP
import platform.Foundation.NSLocale
import platform.Foundation.NSUserDefaults
import platform.Foundation.preferredLanguages

/** The first of the user's preferred languages (which honors a per-app language set in iOS Settings). */
actual fun systemLanguageCode(): String =
    (NSLocale.preferredLanguages.firstOrNull() as? String).orEmpty().substringBefore('-').lowercase()

/**
 * Keeps the language choice in the App Group's user defaults, so the share extension uses the
 * app's choice; in the app's own defaults if the App Group is unavailable.
 */
class UserDefaultsLanguageStore : LanguageStore {
    private val defaults = NSUserDefaults(suiteName = APP_GROUP)

    override fun load(): AppLanguage = AppLanguage.fromTag(defaults.stringForKey(KEY))

    override fun save(language: AppLanguage) = defaults.setObject(language.tag, KEY)

    private companion object {
        const val KEY = "mersal.language"
    }
}

/**
 * For the share extension (Swift): loads the language the app chose, once, and returns its strings.
 * Swift reads `ShareLocale.shared.strings()` and lays out right to left when `isRtl`.
 */
object ShareLocale {
    private var loaded = false

    fun strings(): Strings {
        if (!loaded) {
            loaded = true
            AppLocale.init(UserDefaultsLanguageStore())
        }
        return AppLocale.strings
    }
}
