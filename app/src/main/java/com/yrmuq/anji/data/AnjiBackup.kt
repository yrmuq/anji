package com.yrmuq.anji.data

import com.yrmuq.anji.core.emoji.EmojiCatalog
import com.yrmuq.anji.core.errors.AnjiErrorCode
import com.yrmuq.anji.core.errors.AnjiException
import com.yrmuq.anji.core.personal.PersonalDictionary
import com.yrmuq.anji.core.plugin.DeepSeekConfig
import com.yrmuq.anji.core.plugin.PromptPreset
import com.yrmuq.anji.core.typing.AdaptiveTouchProfile
import com.yrmuq.anji.core.typing.WordReplacementRule
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.ByteArrayOutputStream
import java.io.InputStream

internal enum class BackupSection(val key: String) {
    REPLACEMENTS("replacements"),
    DICTIONARY("dictionary"),
    HISTORY("wordHistory"),
    PLUGINS("plugins"),
    APP("app"),
    TOUCH("touch"),
    EMOJI("recentEmoji"),
}

internal fun serializePresets(presets: List<PromptPreset>) = JSONArray().apply {
    presets.forEach { put(JSONObject().put("id", it.id).put("name", it.name).put("prompt", it.prompt)) }
}

internal fun serializeWordReplacements(rules: List<WordReplacementRule>) = JSONArray().apply {
    rules.forEach { put(JSONObject().put("id", it.id).put("trigger", it.trigger).put("replacement", it.replacement)) }
}

/** Only selected sections cross the file boundary, including the key only with plugins. */
internal class AnjiBackup(
    val sections: Set<BackupSection>,
    private val settings: KeyboardSettings,
    dictionary: String? = null,
    val touch: String? = null,
    val recent: List<String> = emptyList(),
    private val payload: JSONObject? = dictionary?.let { JSONObject(it) },
    val skipped: Set<BackupSection> = emptySet(),
    val droppedPairs: Int = 0,
) {
    val invalidRuleCount get() = settings.invalidRuleIds.size
    val dictionary: String? get() = payload?.toString()

    fun dictionaryFor(current: PersonalDictionary, selected: Set<BackupSection>): PersonalDictionary {
        val words = BackupSection.DICTIONARY in selected
        val history = BackupSection.HISTORY in selected
        val merged = if (words) wordsOnly() else current.exportObject(includeHistory = false)
        val pairs = if (history) requireNotNull(payload).getJSONObject("bigrams")
            else current.exportObject(includeWords = false).getJSONObject("bigrams")
        return PersonalDictionary().apply { importObject(merged.put("bigrams", pairs)) }
    }

    private fun wordsOnly() = requireNotNull(payload).let {
        JSONObject().put("schemaVersion", it.getInt("schemaVersion"))
            .put("words", it.getJSONArray("words")).put("blocked", it.getJSONObject("blocked"))
            .put("bigrams", JSONObject())
    }

    fun settingsFor(current: KeyboardSettings, selected: Set<BackupSection>): KeyboardSettings {
        require(selected.isNotEmpty() && sections.containsAll(selected))
        return (if (BackupSection.APP in selected) settings else current).copy(
            deepSeek = if (BackupSection.PLUGINS in selected) settings.deepSeek else current.deepSeek,
            wordReplacements = if (BackupSection.REPLACEMENTS in selected) settings.wordReplacements else current.wordReplacements,
        )
    }

    private fun contents() = JSONObject().apply {
        require(sections.isNotEmpty())
        for (section in sections) {
            val value = when (section) {
                BackupSection.REPLACEMENTS -> serializeWordReplacements(settings.wordReplacements).apply {
                    // Inactive legacy entries stay editable and never shadow a working shortcut.
                    for (i in 0 until length()) {
                        val rule = getJSONObject(i)
                        if (rule.getString("id") in settings.invalidRuleIds) rule.put("inactive", true)
                    }
                }
                BackupSection.DICTIONARY -> wordsOnly()
                BackupSection.HISTORY -> requireNotNull(payload).getJSONObject("bigrams")
                BackupSection.PLUGINS -> with(settings.deepSeek) {
                    JSONObject().put("enabled", enabled).put("serverUrl", serverUrl)
                        .put("apiKey", apiKey).put("model", model).put("presets", serializePresets(presets))
                }
                BackupSection.APP -> with(settings) {
                    JSONObject().put("activeLocale", activeLocale)
                        .put("vibrationEnabled", vibrationEnabled).put("vibrationStrength", vibrationStrength)
                        .put("soundEnabled", soundEnabled).put("soundVolume", soundVolume)
                        .put("themeMode", themeMode.name).put("dynamicColorEnabled", dynamicColorEnabled)
                        .put("appLanguage", appLanguage.name)
                }
                BackupSection.TOUCH -> JSONObject(requireNotNull(touch))
                BackupSection.EMOJI -> JSONArray(recent)
            }
            put(section.key, value)
        }
    }

    fun encode(): ByteArray {
        val bytes = JSONObject().put("format", "anji").put("version", 1)
            .put("sections", contents()).toString().toByteArray(Charsets.UTF_8)
        checkSize(bytes.size)
        // Imported state can predate today's validators. Never report an unreadable export as saved.
        read(bytes.inputStream())
        return bytes
    }

    companion object {
        private fun checkSize(size: Int) {
            if (size > 8 * 1024 * 1024) {
                throw AnjiException(AnjiErrorCode.BACKUP_SIZE, "Backup exceeds 8 MiB")
            }
        }

        fun read(input: InputStream) = read(input, allowPartial = false)

        fun readAvailable(input: InputStream) = read(input, allowPartial = true)

        private fun read(input: InputStream, allowPartial: Boolean): AnjiBackup {
            val data = ByteArrayOutputStream()
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                checkSize(data.size() + count)
                data.write(buffer, 0, count)
            }
            try {
                val text = data.toByteArray().decodeToString(throwOnInvalidSequence = true)
                val parser = JSONTokener(text)
                val root = parser.nextValue() as JSONObject
                require(parser.nextClean() == 0.toChar())
                require(root.get("format") == "anji" && root.get("version") == 1)
                val data = root.getJSONObject("sections")
                if (!allowPartial) return decode(data)
                require(data.keys().asSequence().all { name -> BackupSection.entries.any { it.key == name } })
                return try {
                    decode(data, migrate = true)
                } catch (_: Exception) {
                    // A broken section cannot authorize replacing that section with empty defaults.
                    val skipped = linkedSetOf<BackupSection>()
                    val valid = JSONObject()
                    for (section in BackupSection.entries) {
                        if (!data.has(section.key)) continue
                        val single = JSONObject().put(section.key, data.get(section.key))
                        try {
                            decode(single, migrate = true)
                            valid.put(section.key, data.get(section.key))
                        } catch (_: Exception) {
                            skipped.add(section)
                        }
                    }
                    decode(valid, migrate = true, skipped = skipped)
                }
            } catch (e: AnjiException) {
                throw AnjiException(AnjiErrorCode.BACKUP_FORMAT, "Invalid Anji backup", e)
            } catch (e: Exception) {
                throw AnjiException(AnjiErrorCode.BACKUP_FORMAT, "Invalid Anji backup", e)
            } catch (e: StackOverflowError) {
                throw AnjiException(AnjiErrorCode.BACKUP_FORMAT, "Excessive nesting", e)
            }
        }

        private fun decode(
            data: JSONObject,
            migrate: Boolean = false,
            skipped: Set<BackupSection> = emptySet(),
        ): AnjiBackup {
            val sections = BackupSection.entries.filterTo(linkedSetOf()) { data.has(it.key) }
            require(sections.isNotEmpty() && sections.size == data.length())
            // Earlier Anji files bundled learned context with manually saved words.
            data.optJSONObject("dictionary")?.let { dict ->
                val history = dict.getJSONObject("bigrams")
                if (history.length() > 0) {
                    require(sections.add(BackupSection.HISTORY))
                    data.put(BackupSection.HISTORY.key, history)
                    dict.put("bigrams", JSONObject())
                }
            }
            var settings = KeyboardSettings()
            data.optJSONObject(BackupSection.APP.key)?.let { app ->
                settings = KeyboardSettings(
                    activeLocale = app.getString("activeLocale").also { require(it == "ru" || it == "en") },
                    vibrationEnabled = app.getBoolean("vibrationEnabled"),
                    vibrationStrength = app.getInt("vibrationStrength").also { require(it in 0..100) },
                    soundEnabled = app.getBoolean("soundEnabled"),
                    soundVolume = app.getInt("soundVolume").also { require(it in 0..100) },
                    themeMode = AppThemeMode.valueOf(app.getString("themeMode")),
                    dynamicColorEnabled = app.getBoolean("dynamicColorEnabled"),
                    appLanguage = AppLanguageMode.valueOf(app.getString("appLanguage")),
                )
            }
            data.optJSONObject(BackupSection.PLUGINS.key)?.let { plugin ->
                val presets = plugin.getJSONArray("presets")
                settings = settings.copy(deepSeek = DeepSeekConfig(
                    enabled = plugin.getBoolean("enabled"),
                    serverUrl = plugin.getString("serverUrl"),
                    apiKey = plugin.getString("apiKey"),
                    model = plugin.getString("model"),
                    presets = List(presets.length()) { i ->
                        val item = presets.getJSONObject(i)
                        PromptPreset(item.getString("id"), item.getString("name"), item.getString("prompt"))
                            .also { require(it.id.isNotBlank() && it.name.isNotBlank() && it.prompt.isNotBlank()) }
                    },
                ))
            }
            data.optJSONArray(BackupSection.REPLACEMENTS.key)?.let { rules ->
                settings = settings.copy(wordReplacements = List(rules.length()) { i ->
                    val item = rules.getJSONObject(i)
                    WordReplacementRule(item.getString("id"), item.getString("trigger"), item.getString("replacement"))
                        .also { require(it.id.isNotBlank() && it.trigger.isNotBlank() && it.replacement.isNotEmpty()) }
                })
                if (migrate) {
                    for (i in 0 until rules.length()) {
                        val rule = rules.getJSONObject(i)
                        if (!rule.has("inactive") && rule.getString("id") in settings.invalidRuleIds) {
                            rule.put("inactive", true)
                        }
                    }
                }
            }
            require(settings.deepSeek.presets.distinctBy { it.id }.size == settings.deepSeek.presets.size)
            val rules = settings.wordReplacements
            require(rules.distinctBy { it.id }.size == rules.size)
            val dictionary = data.optJSONObject(BackupSection.DICTIONARY.key)?.let { original ->
                val parsed = PersonalDictionary().apply { importObject(original) }
                val normalized = parsed.exportObject()
                val words = original.getJSONArray("words")
                val ordered = normalized.getJSONArray("words")
                // Sorting words for display must not invalidate an otherwise lossless backup.
                if (!sameValues(words, ordered)) {
                    require(words.length() == ordered.length())
                    val remaining = HashMap<Pair<String, String>, JSONObject>()
                    for (i in 0 until words.length()) {
                        val word = words.getJSONObject(i)
                        remaining[word.getString("locale") to word.getString("word")] = word
                    }
                    for (i in 0 until ordered.length()) {
                        val word = ordered.getJSONObject(i)
                        val key = word.getString("locale") to word.getString("word")
                        require(sameValues(remaining.remove(key), word))
                    }
                }
                normalized.put("words", words)
            }
            val history = data.optJSONObject(BackupSection.HISTORY.key)
            val dropped = if (history == null) 0 else PersonalDictionary().droppedPairCount(history)
            val payload = if (history == null) dictionary else
                (dictionary ?: PersonalDictionary().exportObject()).put("bigrams", history)
            val touch = data.optJSONObject(BackupSection.TOUCH.key)?.let {
                AdaptiveTouchProfile().apply { importJson(it.toString()) }.exportJson()
            }
            val recent = data.optJSONArray(BackupSection.EMOJI.key)?.let { array ->
                require(array.length() <= EmojiCatalog.RECENT_LIMIT)
                List(array.length()) { array.getString(it) }.also { list ->
                    require(list.distinct().size == list.size && list.all { it.isNotBlank() && it.none(Char::isWhitespace) })
                }
            }.orEmpty()
            val backup = AnjiBackup(
                sections, settings, touch = touch, recent = recent, payload = payload,
                skipped = skipped, droppedPairs = dropped,
            )
            // Local readers tolerate malformed entries. Reject any lossy conversion before replacing live data.
            require(sameValues(data, backup.contents()))
            return backup
        }

        private fun sameValues(a: Any?, b: Any?): Boolean = when {
            a === b -> true
            a is JSONObject && b is JSONObject -> a.length() == b.length() &&
                a.keys().asSequence().all { b.has(it) && sameValues(a.get(it), b.get(it)) }
            a is JSONArray && b is JSONArray -> a.length() == b.length() &&
                (0 until a.length()).all { sameValues(a.get(it), b.get(it)) }
            a is Long && b is Int -> a == b.toLong()
            a is Int && b is Long -> a.toLong() == b
            else -> a == b
        }
    }
}
