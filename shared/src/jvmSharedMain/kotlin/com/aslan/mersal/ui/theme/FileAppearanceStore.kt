package com.aslan.mersal.ui.theme

import java.io.File

/** Keeps the appearance choices as one line of text in [file] (e.g. `~/.mersal/appearance`). */
class FileAppearanceStore(private val file: File) : AppearanceStore {
    override fun load(): String? =
        try {
            if (file.isFile) file.readText() else null
        } catch (_: Exception) {
            null
        }

    override fun save(text: String) {
        try {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeText(text)
            if (!tmp.renameTo(file)) {
                file.writeText(text)
                tmp.delete()
            }
        } catch (_: Exception) {
            // Best effort (see AppearanceStore.save).
        }
    }
}
