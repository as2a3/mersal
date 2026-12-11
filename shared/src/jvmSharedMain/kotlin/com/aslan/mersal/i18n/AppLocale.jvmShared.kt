package com.aslan.mersal.i18n

import java.io.File
import java.util.Locale

actual fun systemLanguageCode(): String = Locale.getDefault().language.orEmpty()

/** Keeps the language choice as its tag in [file] (e.g. `~/.mersal/language`). */
class FileLanguageStore(private val file: File) : LanguageStore {
    override fun load(): AppLanguage =
        try {
            if (file.isFile) AppLanguage.fromTag(file.readText()) else AppLanguage.System
        } catch (_: Exception) {
            AppLanguage.System
        }

    override fun save(language: AppLanguage) {
        try {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(language.tag)
            if (!tmp.renameTo(file)) {
                file.writeText(language.tag)
                tmp.delete()
            }
        } catch (_: Exception) {
            // Best effort (see LanguageStore.save).
        }
    }
}
