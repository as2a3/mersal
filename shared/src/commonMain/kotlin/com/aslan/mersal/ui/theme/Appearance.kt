package com.aslan.mersal.ui.theme

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** Light or dark: following the device ([System]) or fixed. */
enum class ThemeMode(val tag: String) { System("system"), Light("light"), Dark("dark") }

/**
 * How the home screen shows the devices: [Threads] as a list with each one's latest message,
 * [Orbit] around this device on a radar, [Calm] behind one big send button. Every style opens
 * the same thread for a device.
 */
enum class HomeStyle(val tag: String) { Threads("threads"), Orbit("orbit"), Calm("calm") }

/** The color of actions, links and this device's messages. */
enum class AccentPalette(val tag: String) { Teal("teal"), Ocean("ocean"), Violet("violet"), Rose("rose"), Lime("lime") }

/** The user's appearance choices. */
data class Appearance(
    val mode: ThemeMode = ThemeMode.System,
    val style: HomeStyle = HomeStyle.Threads,
    val palette: AccentPalette = AccentPalette.Teal,
) {
    /** As stored: `mode=dark;style=orbit;palette=rose`. */
    fun encode(): String = "mode=${mode.tag};style=${style.tag};palette=${palette.tag}"

    companion object {
        /** Reads [encode]'s form; a missing or unknown part keeps its default, so this never fails. */
        fun decode(text: String?): Appearance {
            val parts = text.orEmpty().split(';').mapNotNull { part ->
                val i = part.indexOf('=')
                if (i <= 0) null else part.substring(0, i).trim() to part.substring(i + 1).trim()
            }.toMap()
            val default = Appearance()
            return Appearance(
                mode = ThemeMode.entries.firstOrNull { it.tag == parts["mode"] } ?: default.mode,
                style = HomeStyle.entries.firstOrNull { it.tag == parts["style"] } ?: default.style,
                palette = AccentPalette.entries.firstOrNull { it.tag == parts["palette"] } ?: default.palette,
            )
        }
    }
}

/** Where the appearance choices are kept between launches. */
interface AppearanceStore {
    /** The stored text ([Appearance.encode]'s form), or null if none. Must not throw. */
    fun load(): String?

    /** Best effort: a failed write is ignored (the choice still applies until the app quits). */
    fun save(text: String)
}

/**
 * The process-wide appearance, like [com.aslan.mersal.i18n.AppLocale] for the language. Call
 * [init] once at startup with the platform's [AppearanceStore]; until then (and in tests) it is
 * the default and nothing is saved.
 */
object AppAppearance {
    private val _current = MutableStateFlow(Appearance())
    private var store: AppearanceStore? = null

    val current: StateFlow<Appearance> = _current.asStateFlow()

    fun init(store: AppearanceStore) {
        this.store = store
        _current.value = Appearance.decode(store.load())
    }

    fun setMode(mode: ThemeMode) = change { it.copy(mode = mode) }

    fun setStyle(style: HomeStyle) = change { it.copy(style = style) }

    fun setPalette(palette: AccentPalette) = change { it.copy(palette = palette) }

    private fun change(f: (Appearance) -> Appearance) {
        _current.update(f)
        try {
            store?.save(_current.value.encode())
        } catch (_: Exception) {
            // Best effort; see AppearanceStore.save.
        }
    }
}
