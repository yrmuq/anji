package com.yrmuq.anji.data

import com.yrmuq.anji.core.errors.AnjiErrorCode
import com.yrmuq.anji.core.errors.AnjiException
import com.yrmuq.anji.core.personal.PersonalDictionary
import com.yrmuq.anji.core.plugin.DeepSeekConfig
import com.yrmuq.anji.core.plugin.PromptPreset
import com.yrmuq.anji.core.typing.AdaptiveTouchProfile
import com.yrmuq.anji.core.typing.WordReplacementRule
import java.io.File
import java.nio.file.Files
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class AnjiBackupTest {
    private val source = KeyboardSettings(
        activeLocale = "en", vibrationEnabled = false, vibrationStrength = 12,
        soundEnabled = true, soundVolume = 19, themeMode = AppThemeMode.LIGHT,
        dynamicColorEnabled = false, appLanguage = AppLanguageMode.RU,
        deepSeek = DeepSeekConfig(true, "https://example.org", "test-only", "example-model",
            listOf(PromptPreset("id", "Правка", "Проверь текст"))),
        wordReplacements = listOf(WordReplacementRule("r", "спс", "Спасибо!\n❤️")),
    )
    private val dict = PersonalDictionary().apply {
        addExplicit("Привет", "ru", 123L)
        removeOrBlock("дом", "ru")
        recordBigram("привет", "мир", "ru")
    }
    private val profile = AdaptiveTouchProfile().apply {
        importJson("""{"schemaVersion":1,"locales":{"ru":{"keys":{"а":{"dx":0.04,"dy":-0.18,"n":10}}}}}""")
    }
    private val recent = listOf("👨‍👩‍👧‍👦", "🚀", "❤️")
    private val all = BackupSection.entries.toSet()

    private fun backup(sections: Set<BackupSection> = all) =
        AnjiBackup(sections, source, dict.exportJson(), profile.exportJson(), recent).encode()

    @Test
    fun fullRoundTripPreservesAllSections() {
        val copy = AnjiBackup.read(backup().inputStream())
        assertEquals(all, copy.sections)
        assertEquals(source, copy.settingsFor(KeyboardSettings(), all))
        val restored = PersonalDictionary().apply { importJson(copy.dictionary!!, merge = false) }
        assertEquals(dict.allWords(), restored.allWords())
        assertTrue(restored.isBlocked("дом", "ru"))
        assertEquals(listOf("мир" to 1), restored.predictNextWords("привет", "ru"))
        assertEquals(profile.exportJson(), copy.touch)
        assertEquals(recent, copy.recent)
    }

    @Test
    fun eachExportContainsOnlyChosenData() {
        for (section in all) {
            val bytes = backup(setOf(section))
            val text = bytes.decodeToString()
            assertEquals(section == BackupSection.PLUGINS, text.contains("test-only"))
            assertEquals(section == BackupSection.PLUGINS, text.contains("Проверь текст"))
            assertEquals(section == BackupSection.REPLACEMENTS, text.contains("спс"))
            assertEquals(section == BackupSection.DICTIONARY, text.contains("Привет"))
            assertEquals(section == BackupSection.EMOJI, text.contains("🚀"))
            assertEquals(section == BackupSection.APP, text.contains("activeLocale"))
            assertEquals(section == BackupSection.TOUCH, text.contains("dx"))
            assertEquals(setOf(section), AnjiBackup.read(bytes.inputStream()).sections)
        }
    }

    @Test
    fun importReplacesOnlySelectedSectionsIncludingEmptyLists() {
        val current = KeyboardSettings(
            deepSeek = DeepSeekConfig(apiKey = "local"),
            wordReplacements = listOf(WordReplacementRule("old", "a", "b")),
        )
        val copy = AnjiBackup.read(backup().inputStream())
        assertEquals(current.copy(wordReplacements = source.wordReplacements),
            copy.settingsFor(current, setOf(BackupSection.REPLACEMENTS)))
        assertEquals(current.copy(deepSeek = source.deepSeek),
            copy.settingsFor(current, setOf(BackupSection.PLUGINS)))
        assertEquals(source.copy(deepSeek = current.deepSeek, wordReplacements = current.wordReplacements),
            copy.settingsFor(current, setOf(BackupSection.APP)))
        val onlyRules = setOf(BackupSection.REPLACEMENTS)
        val empty = AnjiBackup.read(AnjiBackup(onlyRules, KeyboardSettings()).encode().inputStream())
        assertTrue(empty.settingsFor(current, onlyRules).wordReplacements.isEmpty())
        assertThrows(IllegalArgumentException::class.java) { empty.settingsFor(current, all) }
        assertThrows(IllegalArgumentException::class.java) { empty.settingsFor(current, emptySet()) }
    }

    @Test
    fun emptySectionsStaySelectableAndOversizedInputIsRejected() {
        val blank = AnjiBackup(all, KeyboardSettings(), PersonalDictionary().exportJson(), AdaptiveTouchProfile().exportJson())
        val copy = AnjiBackup.read(blank.encode().inputStream())
        assertEquals(all, copy.sections)
        assertTrue(copy.recent.isEmpty())
        assertEquals(KeyboardSettings(), copy.settingsFor(source, all))
        val failure = assertThrows(AnjiException::class.java) {
            AnjiBackup.read(ByteArray(8 * 1024 * 1024 + 1).inputStream())
        }
        assertEquals(AnjiErrorCode.BACKUP_SIZE, failure.errorCode)
    }

    @Test
    fun invalidOrOldFilesCannotSilentlyClearData() {
        val valid = backup().decodeToString()
        val invalid = listOf(
            dict.exportJson(), valid.dropLast(2), valid + "extra", "{}",
            JSONObject(valid).put("version", 2).toString(),
            JSONObject(valid).put("sections", JSONObject()).toString(),
            JSONObject(valid).apply { getJSONObject("sections").getJSONObject("dictionary").remove("words") }.toString(),
            JSONObject(valid).apply { getJSONObject("sections").put("touch", JSONObject().put("schemaVersion", 1)) }.toString(),
            JSONObject(valid).apply { getJSONObject("sections").getJSONObject("app").put("soundVolume", 110) }.toString(),
            JSONObject(valid).apply { getJSONObject("sections").getJSONObject("plugins").remove("apiKey") }.toString(),
        )
        invalid.forEach { text ->
            val failure = assertThrows(AnjiException::class.java) { AnjiBackup.read(text.byteInputStream()) }
            assertEquals(AnjiErrorCode.BACKUP_FORMAT, failure.errorCode)
        }
    }

    @Test
    fun previousCombinedBackupsOfferHistorySeparately() {
        val legacy = JSONObject(backup(setOf(BackupSection.DICTIONARY)).decodeToString())
        legacy.getJSONObject("sections").put("dictionary", JSONObject(dict.exportJson()))
        val copy = AnjiBackup.read(legacy.toString().byteInputStream())
        assertEquals(setOf(BackupSection.DICTIONARY, BackupSection.HISTORY), copy.sections)
        val local = PersonalDictionary().apply {
            addExplicit("local", "en")
            recordBigram("old", "context", "en")
        }
        val words = copy.dictionaryFor(local, setOf(BackupSection.DICTIONARY))
        assertTrue(words.contains("Привет", "ru"))
        assertTrue(words.predictNextWords("привет", "ru").isEmpty())
        assertEquals(listOf("context" to 1), words.predictNextWords("old", "en"))
        val history = copy.dictionaryFor(local, setOf(BackupSection.HISTORY))
        assertTrue(history.contains("local", "en"))
        assertFalse(history.contains("Привет", "ru"))
        assertEquals(listOf("мир" to 1), history.predictNextWords("привет", "ru"))
        assertFalse(backup(setOf(BackupSection.DICTIONARY)).decodeToString().contains("мир"))
    }

    @Test
    fun duplicateIdsAndUnusableTriggersAreRejectedBeforeRestore() {
        for (section in listOf("plugins", "replacements")) {
            val raw = JSONObject(backup().decodeToString())
            val data = raw.getJSONObject("sections")
            val list = if (section == "plugins") data.getJSONObject(section).getJSONArray("presets")
                else data.getJSONArray(section)
            list.put(JSONObject(list.getJSONObject(0).toString()).apply {
                if (section == "replacements") put("trigger", "other")
            })
            assertThrows(AnjiException::class.java) { AnjiBackup.read(raw.toString().byteInputStream()) }
        }
        val invalid = JSONObject(backup().decodeToString())
        invalid.getJSONObject("sections").getJSONArray("replacements").getJSONObject(0).put("trigger", "two words")
        assertThrows(AnjiException::class.java) { AnjiBackup.read(invalid.toString().byteInputStream()) }
    }

    @Test
    fun legacyRulesRemainEditableWithoutBlockingTheDictionary() {
        val raw = JSONObject(backup(setOf(BackupSection.REPLACEMENTS, BackupSection.DICTIONARY)).decodeToString())
        val rules = raw.getJSONObject("sections").getJSONArray("replacements")
        rules.put(JSONObject().put("id", "old").put("trigger", "two words").put("replacement", "keep me"))
        rules.put(JSONObject().put("id", "duplicate").put("trigger", "СПС").put("replacement", "second"))
        val data = AnjiBackup.readAvailable(raw.toString().byteInputStream())
        assertEquals(2, data.invalidRuleCount)
        assertTrue(data.dictionaryFor(PersonalDictionary(), setOf(BackupSection.DICTIONARY)).contains("Привет", "ru"))
        val migrated = data.settingsFor(KeyboardSettings(), data.sections)
        assertEquals(setOf("old", "duplicate"), migrated.invalidRuleIds)
        assertEquals(source.wordReplacements, migrated.activeWordReplacements)
        val exported = AnjiBackup(setOf(BackupSection.REPLACEMENTS), migrated).encode()
        val decoded = AnjiBackup.read(exported.inputStream())
        assertEquals(migrated.wordReplacements, decoded.settingsFor(KeyboardSettings(), decoded.sections).wordReplacements)
        val fixed = migrated.copy(wordReplacements = migrated.wordReplacements.map {
            if (it.id == "old") it.copy(trigger = "fixed") else it
        })
        assertEquals(setOf("duplicate"), fixed.invalidRuleIds)
        assertEquals("keep me", fixed.activeWordReplacements.last().replacement)
    }

    @Test
    fun ambiguousSectionCannotBeSelectedButOtherSectionsAreIntact() {
        val raw = JSONObject(backup().decodeToString())
        val rules = raw.getJSONObject("sections").getJSONArray("replacements")
        rules.put(JSONObject(rules.getJSONObject(0).toString()).put("trigger", "different"))
        val available = AnjiBackup.readAvailable(raw.toString().byteInputStream())
        assertEquals(setOf(BackupSection.REPLACEMENTS), available.skipped)
        assertEquals(all - BackupSection.REPLACEMENTS, available.sections)
        val current = KeyboardSettings(wordReplacements = listOf(WordReplacementRule("mine", "one", "two")))
        assertEquals(current.wordReplacements, available.settingsFor(current, available.sections).wordReplacements)
        assertThrows(IllegalArgumentException::class.java) { available.settingsFor(current, all) }
        val invalidOnly = JSONObject().put("format", "anji").put("version", 1)
            .put("sections", JSONObject().put("replacements", rules))
        assertThrows(AnjiException::class.java) { AnjiBackup.readAvailable(invalidOnly.toString().byteInputStream()) }
    }

    @Test
    fun historyPreviewCountsActualOmissionsOnBothSidesOfTheLimit() {
        val raw = JSONObject(backup(setOf(BackupSection.DICTIONARY)).decodeToString())
        val records = JSONObject()
        val dict = raw.getJSONObject("sections").getJSONObject("dictionary")
        dict.put("bigrams", JSONObject().put("en", records))
        repeat(2048) { i -> records.put("word$i", JSONObject().put("hello", 3)) }
        assertEquals(0, AnjiBackup.readAvailable(raw.toString().byteInputStream()).droppedPairs)
        records.put("word2048", JSONObject().put("hello", 1))
        assertEquals(1, AnjiBackup.readAvailable(raw.toString().byteInputStream()).droppedPairs)
        records.put("a".repeat(49), JSONObject().put("hello", 5))
        records.getJSONObject("word2048").put("b".repeat(49), 1)
        repeat(24) { i -> records.getJSONObject("word2048").put("extra$i", 2) }
        val trimmed = AnjiBackup.readAvailable(raw.toString().byteInputStream())
        assertEquals(4, trimmed.droppedPairs)
        val restored = trimmed.dictionaryFor(PersonalDictionary(), setOf(BackupSection.HISTORY))
        val pairs = JSONObject(restored.exportJson()).getJSONObject("bigrams").getJSONObject("en")
        assertEquals(2048, pairs.length())
        assertEquals(24, pairs.getJSONObject("word2048").length())
        assertFalse(pairs.getJSONObject("word2048").has("hello"))
        assertFalse(pairs.has("word0"))
    }

    @Test
    fun wordOrderDoesNotAuthorizeDroppingDuplicatesOrChangingValues() {
        val raw = JSONObject(backup(setOf(BackupSection.DICTIONARY)).decodeToString())
        val words = raw.getJSONObject("sections").getJSONObject("dictionary").getJSONArray("words")
        val entry = JSONObject().put("word", "moonlight").put("frequency", 0)
            .put("locale", "en").put("addedAtMs", 2L)
        words.put(entry)
        assertTrue(runCatching { AnjiBackup.readAvailable(raw.toString().byteInputStream()) }.isFailure)
        entry.put("frequency", 1)
        assertEquals(2, AnjiBackup.readAvailable(raw.toString().byteInputStream())
            .dictionaryFor(PersonalDictionary(), setOf(BackupSection.DICTIONARY)).allWords().size)
        words.put(entry)
        assertTrue(runCatching { AnjiBackup.readAvailable(raw.toString().byteInputStream()) }.isFailure)
    }

    @Test
    fun oversizedLegacyDictionaryCanMoveWithoutLosingUnindexedWords() {
        val sections = setOf(BackupSection.DICTIONARY)
        val raw = JSONObject(backup(sections).decodeToString())
        val words = raw.getJSONObject("sections").getJSONObject("dictionary").getJSONArray("words")
        val count = PersonalDictionary.MAX_INDEX_CHARS / 40 + 1
        repeat(count) { i ->
            words.put(JSONObject().put("word", "old$i".padEnd(40, 'a')).put("frequency", 1)
                .put("locale", "en").put("addedAtMs", 1L))
        }
        val copy = AnjiBackup.readAvailable(raw.toString().byteInputStream())
        val restored = AnjiBackup.read(copy.encode().inputStream()).dictionaryFor(PersonalDictionary(), sections)
        restored.prepareIndex()
        assertEquals(count + 1, restored.allWords().size)
        assertTrue(restored.contains("old${count - 1}".padEnd(40, 'a'), "en"))
        assertTrue(restored.contains("Привет", "ru"))
    }

    @Test
    fun recoveryAfterRestartRestoresExactBytesAndAbsenceOfFiles() {
        val dir = Files.createTempDirectory("anji-restore").toFile()
        try {
            val words = File(dir, "personal_dictionary.json")
            val profile = File(dir, "adaptive_touch_profile.json")
            val broken = byteArrayOf(123, 34, -1, 0)
            words.writeBytes(broken)
            RestoreFiles(dir).begin(JSONObject().put("settings", JSONObject().put("vibration_strength", 61)), listOf(words, profile))
            words.writeText("interrupted import")
            profile.writeText("partial profile")
            val restart = RestoreFiles(dir)
            val rollback = JSONObject(restart.pending.readText())
            assertEquals(61, rollback.getJSONObject("settings").getInt("vibration_strength"))
            restart.undo(rollback)
            // A second interruption can occur before settings are committed or the journal removed.
            RestoreFiles(dir).undo(rollback)
            restart.finish()
            assertArrayEquals(broken, words.readBytes())
            assertFalse(profile.exists())
            assertFalse(restart.pending.exists())
            assertFalse(File(dir, "personal_dictionary.json.previous").exists())
            restart.begin(JSONObject(), listOf(words))
            words.writeText("complete")
            restart.finish()
            RestoreFiles(dir).cleanup()
            assertEquals("complete", words.readText())
            assertEquals(listOf(words), dir.listFiles()!!.toList())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun recoveryBeforeFirstRenameLeavesUntouchedFilesInPlace() {
        val dir = Files.createTempDirectory("anji-rollback").toFile()
        try {
            val file = File(dir, "personal_dictionary.json").apply { writeText("original") }
            val restart = RestoreFiles(dir)
            val data = JSONObject().put("transaction", 1).put("files", JSONObject().put(file.name, true))
            restart.pending.writeText(data.toString())
            restart.undo(data)
            restart.finish()
            assertEquals("original", file.readText())
        } finally {
            dir.deleteRecursively()
        }
    }
}
