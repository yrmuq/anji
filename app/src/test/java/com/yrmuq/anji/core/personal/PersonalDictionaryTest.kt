package com.yrmuq.anji.core.personal

import com.yrmuq.anji.core.errors.AnjiErrorCode
import com.yrmuq.anji.core.errors.AnjiException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.json.JSONObject
import org.junit.Test

class PersonalDictionaryTest {

    @Test
    fun addsWordsExplicitlyAndClearsAllCleanly() {
        val dict = PersonalDictionary()
        assertTrue(dict.addExplicit("анжиклава", "ru"))
        assertTrue(dict.addExplicit("дипсик", "ru"))
        assertTrue(dict.contains("анжиклава", "ru"))
        assertTrue(dict.contains("дипсик", "ru"))

        dict.clearAll()
        assertFalse(dict.contains("анжиклава", "ru"))
        assertTrue(dict.allWords().isEmpty())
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

    @Test
    fun deleteRemovesBothDirectionsAndHistoryIsBoundedSeparately() {
        val dict = PersonalDictionary()
        dict.addExplicit("Анжи", "ru")
        dict.recordBigram("моя", "Анжи", "ru")
        dict.recordBigram("Анжи", "клавиатура", "ru")
        dict.removeOrBlock("анжи", "ru")
        assertTrue(dict.predictNextWords("моя", "ru").isEmpty())
        assertTrue(dict.predictNextWords("анжи", "ru").isEmpty())
        repeat(PersonalDictionary.MAX_CONTEXTS + 2) { dict.recordBigram("word$it", "next", "en") }
        val copy = PersonalDictionary().apply { importJson(dict.exportJson(), false) }
        assertTrue(copy.predictNextWords("word0", "en").isEmpty())
        assertEquals(listOf("next" to 1), copy.predictNextWords("word2", "en"))
        copy.clearHistory()
        assertTrue(copy.predictNextWords("word2", "en").isEmpty())
        assertTrue(copy.isBlocked("анжи", "ru"))
    }

    @Test
    fun invalidSavedFileCannotClearCurrentWords() {
        val dict = PersonalDictionary()
        dict.addExplicit("kept", "en")
        for (json in listOf("""{"schemaVersion":1}""", """{"schemaVersion":1,"words":[{}]}""")) {
            assertTrue(runCatching { dict.importJson(json, false) }.isFailure)
            assertTrue(dict.contains("kept", "en"))
        }
    }

    @Test
    fun addingToWarmDictionaryKeepsIndexAndFindsNewWord() {
        val dict = PersonalDictionary()
        dict.addExplicit("foo", "en")
        val index = dict.correctionTrie("en")!!
        dict.addExplicit("foobar", "en")
        assertTrue(index === dict.correctionTrie("en"))
        assertTrue(index.lookupFrequency("foobar") > 0)
        dict.removeOrBlock("foobar", "en")
        assertEquals(0, dict.correctionTrie("en")!!.lookupFrequency("foobar"))
    }

    @Test
    fun oversizedLegacyEntriesStayReadableWithoutAnIndexPath() {
        val dict = PersonalDictionary()
        val huge = "z".repeat(100_000)
        assertFalse(dict.addExplicit(huge, "en"))
        assertTrue(dict.addExplicit("a".repeat(48), "en"))
        assertFalse(dict.addExplicit("b".repeat(49), "en"))
        val data = dict.exportObject()
        data.getJSONArray("words").put(JSONObject().put("word", huge).put("locale", "en"))
        dict.importObject(data)
        dict.prepareIndex()
        assertTrue(dict.contains(huge, "en"))
        assertEquals(0, dict.correctionTrie("en")!!.lookupFrequency(huge))
        val restored = PersonalDictionary().apply { importJson(dict.exportJson(), false) }
        assertTrue(restored.contains(huge, "en"))
        assertEquals(2, restored.allWords().size)
    }

    @Test
    fun indexBudgetIsCheckedBeforeAddingAnotherBranch() {
        val dict = PersonalDictionary()
        val size = PersonalDictionary.MAX_INDEX_CHARS / 40
        repeat(size) { i -> dict.addExplicit("word$i".padEnd(40, 'x'), "en") }
        val error = assertThrows(AnjiException::class.java) { dict.addExplicit("extra", "en") }
        assertEquals(AnjiErrorCode.PERSONAL_DICT_LIMIT, error.errorCode)
        assertFalse(dict.contains("extra", "en"))
        dict.removeOrBlock("word0".padEnd(40, 'x'), "en", false)
        assertTrue(dict.addExplicit("extra", "en"))
    }

    @Test
    fun removingAnIndexedPrefixKeepsLongerWordsAndEditsAreIsolated() {
        val live = PersonalDictionary()
        listOf("foo", "food", "fool").forEach { live.addExplicit(it, "en") }
        live.recordBigram("food", "fool", "en")
        val trie = live.correctionTrie("en")!!
        val staged = live.copyForEdit()
        staged.removeOrBlock("food", "en")
        assertTrue(live.contains("food", "en"))
        assertEquals(listOf("fool" to 1), live.predictNextWords("food", "en"))
        live.removeOrBlock("foo", "en")
        live.removeOrBlock("food", "en")
        assertTrue(trie === live.correctionTrie("en"))
        assertEquals(0, trie.lookupFrequency("foo"))
        assertTrue(trie.lookupFrequency("fool") > 0)
        live.removeOrBlock("fool", "en")
        assertTrue(trie.readChildren(0).isEmpty())
        live.addExplicit("new", "en")
        assertTrue(trie.lookupFrequency("new") > 0)
    }

    @Test
    fun broadBranchesKeepPrefixFrequenciesAndEveryChild() {
        val dict = PersonalDictionary()
        for (c in 'a'..'z') dict.addExplicit("root" + c + "tail", "en")
        for (c in 'z' downTo 'a') dict.addExplicit("root" + c, "en")
        val trie = dict.correctionTrie("en")!!
        var group = trie.rootRef
        for (c in "root") group = trie.readChildren(group).single { it.text.single() == c }.childRef
        val letters = trie.readChildren(group)
        assertEquals(('a'..'z').toList(), letters.map { it.text.single() })
        assertTrue(letters.all { it.frequency > 0 && trie.readChildren(it.childRef).single().text == "t" })
    }
}
