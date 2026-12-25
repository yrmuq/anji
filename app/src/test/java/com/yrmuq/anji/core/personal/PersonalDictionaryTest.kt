package com.yrmuq.anji.core.personal

import com.yrmuq.anji.core.errors.AnjiErrorCode
import com.yrmuq.anji.core.errors.AnjiException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonalDictionaryTest {

    @Test
    fun protectsAgainstOneOffTyposAndPromotesRepeatedOrUndoneWords() {
        val dict = PersonalDictionary()

        // Single accidental typo stays pending and does not enter permanent dictionary
        assertFalse(dict.observeUnknownWord("абвгдопечатка", "ru"))
        assertFalse(dict.contains("абвгдопечатка", "ru"))

        // Second intentional occurrence promotes it automatically
        assertTrue(dict.observeUnknownWord("абвгдопечатка", "ru"))
        assertTrue(dict.contains("абвгдопечатка", "ru"))

        // Autocorrect undo promotes immediately on first occurrence
        assertTrue(dict.observeUnknownWord("дипсик", "ru", fromAutocorrectUndo = true))
        assertTrue(dict.contains("дипсик", "ru"))
    }

    @Test
    fun removesAndBlocksWordInOneGesture() {
        val dict = PersonalDictionary()
        dict.addExplicit("слово", "ru")
        assertTrue(dict.contains("слово", "ru"))

        dict.removeOrBlock("слово", "ru", suppressSystemSuggestion = true)
        assertFalse(dict.contains("слово", "ru"))
        assertTrue(dict.isBlocked("слово", "ru"))
    }

    @Test
    fun exportsImportsBackupAndPreservesOriginalOnCorruptFile() {
        val dict = PersonalDictionary()
        dict.addExplicit("анжи", "ru")
        dict.recordBigram("привет", "анжи", "ru")
        val json = dict.exportJson()

        val restored = PersonalDictionary()
        restored.importJson(json, merge = false)
        assertTrue(restored.contains("анжи", "ru"))
        assertEquals(listOf("анжи"), restored.predictNextWords("привет", "ru", 3).map { it.first })

        // Corrupt import throws ANJI-E005 and leaves existing words intact
        try {
            restored.importJson("{broken json", merge = false)
            throw AssertionError("Expected AnjiException")
        } catch (e: AnjiException) {
            assertEquals(AnjiErrorCode.PERSONAL_DICT_BACKUP, e.errorCode)
        }
        assertTrue(restored.contains("анжи", "ru"))
    }
}
