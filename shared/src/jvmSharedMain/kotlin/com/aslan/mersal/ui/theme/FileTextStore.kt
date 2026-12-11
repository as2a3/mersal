package com.aslan.mersal.ui.theme

import java.io.File

/** Keeps a line of text in [file] (e.g. `~/.mersal/appearance`). */
class FileTextStore(private val file: File) : TextStore {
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
            // Best effort (see TextStore.save).
        }
    }
}
