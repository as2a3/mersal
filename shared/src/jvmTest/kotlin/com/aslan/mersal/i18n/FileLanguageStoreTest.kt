package com.aslan.mersal.i18n

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

class FileLanguageStoreTest {
    @Test
    fun savesAndLoadsTheChoice() {
        val dir = Files.createTempDirectory("lang").toFile()
        try {
            val file = File(dir, "nested/language")
            val store = FileLanguageStore(file)
            assertEquals(AppLanguage.System, store.load()) // Nothing saved yet.
            store.save(AppLanguage.Arabic)
            assertEquals(AppLanguage.Arabic, FileLanguageStore(file).load())
            store.save(AppLanguage.English)
            assertEquals(AppLanguage.English, FileLanguageStore(file).load())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun unreadableIsSystem() {
        val dir = Files.createTempDirectory("lang").toFile()
        try {
            File(dir, "language").mkdirs() // A directory where the file should be.
            assertEquals(AppLanguage.System, FileLanguageStore(File(dir, "language")).load())
        } finally {
            dir.deleteRecursively()
        }
    }
}
