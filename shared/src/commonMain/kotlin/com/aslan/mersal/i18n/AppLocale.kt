package com.aslan.mersal.i18n

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The UI language the user chose. [System] follows the device: Arabic if its language is Arabic, else English. */
enum class AppLanguage(val tag: String) {
    System("system"),
    English("en"),
    Arabic("ar"),
    ;

    companion object {
        /** The language stored as [tag]; anything unknown (or null) is [System]. */
        fun fromTag(tag: String?): AppLanguage = entries.firstOrNull { it.tag == tag?.trim() } ?: System
    }
}

/** Where the language choice is kept between launches. */
interface LanguageStore {
    /** The stored choice; [AppLanguage.System] if none or unreadable. Must not throw. */
    fun load(): AppLanguage

    /** Best effort: a failed write is ignored (the choice still applies until the app quits). */
    fun save(language: AppLanguage)
}

/** The device's preferred language, as an ISO 639 code such as "en" or "ar" (lower case, no region). */
expect fun systemLanguageCode(): String

/** The strings for [language]; [AppLanguage.System] resolves through [systemCode]. */
fun stringsFor(language: AppLanguage, systemCode: String = systemLanguageCode()): Strings = when (language) {
    AppLanguage.English -> EnglishStrings
    AppLanguage.Arabic -> ArabicStrings
    AppLanguage.System -> if (systemCode.lowercase().substringBefore('-').substringBefore('_') == "ar") ArabicStrings else EnglishStrings
}

/**
 * The process-wide UI language, like the platform's default locale. Call [init] once at startup with
 * the platform's [LanguageStore]; until then (and in tests) the choice is [AppLanguage.System] and
 * nothing is saved.
 */
object AppLocale {
    private val _language = MutableStateFlow(AppLanguage.System)
    private var store: LanguageStore? = null

    /** The chosen language (not resolved: may be [AppLanguage.System]). */
    val language: StateFlow<AppLanguage> = _language.asStateFlow()

    /** The strings for the current choice. */
    val strings: Strings get() = stringsFor(_language.value)

    /** Loads the saved choice from [store], which later [set] calls write to. */
    fun init(store: LanguageStore) {
        this.store = store
        _language.value = store.load()
    }

    /** Applies [language] immediately and saves it. */
    fun set(language: AppLanguage) {
        _language.value = language
        try {
            store?.save(language)
        } catch (_: Exception) {
            // Best effort; see LanguageStore.save.
        }
    }
}
