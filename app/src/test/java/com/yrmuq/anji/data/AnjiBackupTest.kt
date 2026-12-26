package com.yrmuq.anji.data

import com.yrmuq.anji.core.errors.AnjiErrorCode
import com.yrmuq.anji.core.errors.AnjiException
import com.yrmuq.anji.core.personal.PersonalDictionary
import com.yrmuq.anji.core.plugin.DeepSeekConfig
import com.yrmuq.anji.core.plugin.PromptPreset
import com.yrmuq.anji.core.typing.AdaptiveTouchProfile
import com.yrmuq.anji.core.typing.WordReplacementRule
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
    fun fullRoundTripPreservesAllSixSections() {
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
}
