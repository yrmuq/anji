package com.yrmuq.anji.core.personal

import com.yrmuq.anji.core.errors.AnjiErrorCode
import com.yrmuq.anji.core.errors.AnjiException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonalDictionaryTest {

    @Test
    fun protectsAgainstTyposFragmentsAndRequiresFourConfirmedUses() {
        val dict = PersonalDictionary()

        // Short fragments (<3 chars) and 1-edit typos of common words are never auto-learned
        repeat(6) {
            assertFalse(dict.observeUnknownWord("пр", "ru"))
            assertFalse(dict.observeUnknownWord("привт", "ru", isCloseToCommonWord = true))
        }
        assertFalse(dict.contains("пр", "ru"))
        assertFalse(dict.contains("привт", "ru"))

        // Valid new word stays pending for first 3 uses and promotes on 4th
        assertFalse(dict.observeUnknownWord("анжиклава", "ru"))
        assertFalse(dict.observeUnknownWord("анжиклава", "ru"))
        assertFalse(dict.observeUnknownWord("анжиклава", "ru"))
        assertFalse(dict.contains("анжиклава", "ru"))
        assertTrue(dict.observeUnknownWord("анжиклава", "ru"))
        assertTrue(dict.contains("анжиклава", "ru"))

        // Explicit one-tap save still adds immediately
        assertTrue(dict.addExplicit("дипсик", "ru"))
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
