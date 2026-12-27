package com.yrmuq.anji.data

import android.content.Context
import android.content.SharedPreferences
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
import java.io.File
import java.io.FileOutputStream

enum class AppThemeMode {
    SYSTEM,
    LIGHT,
    DARK,
}

enum class AppLanguageMode {
    SYSTEM,
    EN,
    RU,
}

data class KeyboardSettings(
    val activeLocale: String = "ru",
    val vibrationEnabled: Boolean = true,
    val vibrationStrength: Int = 55,
    val soundEnabled: Boolean = false,
    val soundVolume: Int = 75,
    val themeMode: AppThemeMode = AppThemeMode.SYSTEM,
    val dynamicColorEnabled: Boolean = true,
    val appLanguage: AppLanguageMode = AppLanguageMode.SYSTEM,
    val deepSeek: DeepSeekConfig = DeepSeekConfig(),
    val wordReplacements: List<WordReplacementRule> = emptyList(),
) {
    val invalidRuleIds: Set<String> by lazy {
        val seen = java.util.TreeSet(String.CASE_INSENSITIVE_ORDER)
        wordReplacements.filter {
            it.trigger.isBlank() || it.trigger.any(Char::isWhitespace) || !seen.add(it.trigger)
        }.mapTo(hashSetOf()) { it.id }
    }
    val activeWordReplacements: List<WordReplacementRule> by lazy {
        if (invalidRuleIds.isEmpty()) wordReplacements else wordReplacements.filterNot { it.id in invalidRuleIds }
    }
}

internal class EmojiHistory(context: Context) {
    private val store = context.getSharedPreferences("emoji_history", Context.MODE_PRIVATE)

    fun load() = store.getString("recent", "").orEmpty().split(' ')
        .filter(String::isNotEmpty).distinct().take(EmojiCatalog.RECENT_LIMIT)

    fun edit(symbols: List<String>): SharedPreferences.Editor =
        store.edit().putString("recent", symbols.joinToString(" "))
}

class AnjiPreferences(context: Context) {
    private val appContext = context.applicationContext
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val transaction = RestoreFiles(appContext.filesDir)
    val needsRecovery get() = transaction.pending.exists()
    private val personalDictFile: File get() = File(appContext.filesDir, "personal_dictionary.json")
    private val touchProfileFile: File get() = File(appContext.filesDir, "adaptive_touch_profile.json")

    companion object {
        // The IME and settings run in the same process. Keep their live objects in sync
        // so a delayed learning-state save cannot overwrite a restore.
        const val LEARNING_RELOAD = "learning_reload"
        private val storageLock = Any()
        private var liveDictionary: PersonalDictionary? = null
        private var liveTouch: AdaptiveTouchProfile? = null

        private const val PREFS_NAME = "anji_preferences"
        private const val KEY_SCHEMA_VERSION = "schema_version"
        private const val KEY_MIGRATION_COUNT = "saved_legacy_pair_count"
        private const val CURRENT_SCHEMA_VERSION = 2
        private const val LEGACY_DS_URL_V1 = "https://api.deepseek.com/v1/chat/completions"
        private const val LEGACY_DS_URL_V1_BASE = "https://api.deepseek.com/v1"
        private const val LEGACY_DS_MODEL = "deepseek-chat"

        internal fun migrateLegacyDeepSeekDefaults(
            serverUrl: String?,
            model: String?,
        ): Pair<String?, String?> {
            val trimmedUrl = serverUrl?.trim()?.trimEnd('/')
            val isOfficialDeepSeek = trimmedUrl.isNullOrEmpty() ||
                trimmedUrl == "https://api.deepseek.com" || trimmedUrl.startsWith("https://api.deepseek.com/")
            val newUrl = when (trimmedUrl) {
                LEGACY_DS_URL_V1, LEGACY_DS_URL_V1_BASE -> DeepSeekConfig.DEFAULT_SERVER_URL
                else -> serverUrl
            }
            val newModel = if (isOfficialDeepSeek && model?.trim() == LEGACY_DS_MODEL) {
                DeepSeekConfig.DEFAULT_MODEL
            } else {
                model
            }
            return newUrl to newModel
        }

        private const val KEY_ACTIVE_LOCALE = "active_locale"
        private const val KEY_VIBRATION = "vibration_enabled"
        private const val KEY_VIBRATION_STRENGTH = "vibration_strength"
        private const val KEY_SOUND = "sound_enabled"
        private const val KEY_SOUND_VOLUME = "sound_volume"
        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_DYNAMIC_COLOR = "dynamic_color_enabled"
        private const val KEY_APP_LANGUAGE = "app_language"

        private const val KEY_DS_ENABLED = "deepseek_enabled"
        private const val KEY_DS_URL = "deepseek_server_url"
        private const val KEY_DS_API_KEY = "deepseek_api_key"
        private const val KEY_DS_MODEL = "deepseek_model"
        private const val KEY_DS_PRESETS = "deepseek_presets_json"
        private const val KEY_WORD_REPLACEMENTS = "word_replacements_json"
    }

    init {
        if (!needsRecovery) ensureMigrated()
    }

    // Only call on a disk worker. The IME can offer basic typing while a restore is pending.
    fun prepareStorage() = synchronized(storageLock) {
        try {
            if (needsRecovery) recover()
            transaction.cleanup()
            ensureMigrated()
        } catch (e: Exception) {
            throw AnjiException(AnjiErrorCode.BACKUP_RECOVERY, "Pending restore failed", e)
        }
    }

    private fun ensureMigrated() {
        val current = prefs.getInt(KEY_SCHEMA_VERSION, 0)
        if (current >= CURRENT_SCHEMA_VERSION) return
        val editor = prefs.edit()
        if (current < 2) {
            val rawUrl = prefs.getString(KEY_DS_URL, null)
            val rawModel = prefs.getString(KEY_DS_MODEL, null)
            val (migratedUrl, migratedModel) = migrateLegacyDeepSeekDefaults(rawUrl, rawModel)
            if (migratedUrl != rawUrl && migratedUrl != null) {
                editor.putString(KEY_DS_URL, migratedUrl)
            }
            if (migratedModel != rawModel && migratedModel != null) {
                editor.putString(KEY_DS_MODEL, migratedModel)
            }
        }
        editor.putInt(KEY_SCHEMA_VERSION, CURRENT_SCHEMA_VERSION).apply()
    }

    private fun requireStorage() {
        if (needsRecovery) throw AnjiException(AnjiErrorCode.BACKUP_RECOVERY, "Pending restore failed")
    }

    fun loadSettings(): KeyboardSettings {
        requireStorage()
        return readSettings()
    }

    private fun readSettings(): KeyboardSettings {
        return try {
            KeyboardSettings(
                activeLocale = prefs.getString(KEY_ACTIVE_LOCALE, "ru") ?: "ru",
                vibrationEnabled = prefs.getBoolean(KEY_VIBRATION, true),
                vibrationStrength = prefs.getInt(KEY_VIBRATION_STRENGTH, 55).coerceIn(0, 100),
                soundEnabled = prefs.getBoolean(KEY_SOUND, false),
                soundVolume = prefs.getInt(KEY_SOUND_VOLUME, 75).coerceIn(0, 100),
                themeMode = parseEnum(
                    prefs.getString(KEY_THEME_MODE, AppThemeMode.SYSTEM.name),
                    AppThemeMode.SYSTEM,
                ),
                dynamicColorEnabled = prefs.getBoolean(KEY_DYNAMIC_COLOR, true),
                appLanguage = parseEnum(
                    prefs.getString(KEY_APP_LANGUAGE, AppLanguageMode.SYSTEM.name),
                    AppLanguageMode.SYSTEM,
                ),
                deepSeek = DeepSeekConfig(
                    enabled = prefs.getBoolean(KEY_DS_ENABLED, false),
                    serverUrl = prefs.getString(KEY_DS_URL, DeepSeekConfig.DEFAULT_SERVER_URL)
                        ?: DeepSeekConfig.DEFAULT_SERVER_URL,
                    apiKey = prefs.getString(KEY_DS_API_KEY, "") ?: "",
                    model = prefs.getString(KEY_DS_MODEL, DeepSeekConfig.DEFAULT_MODEL)
                        ?: DeepSeekConfig.DEFAULT_MODEL,
                    presets = parsePresets(prefs.getString(KEY_DS_PRESETS, null)),
                ),
                wordReplacements = parseWordReplacements(prefs.getString(KEY_WORD_REPLACEMENTS, null)),
            )
        } catch (e: Exception) {
            throw AnjiException(AnjiErrorCode.PREFERENCES_STORAGE, "Failed to read settings", e)
        }
    }

    private fun commitChecked(change: SharedPreferences.Editor, rollback: () -> SharedPreferences.Editor) {
        try {
            check(change.commit())
        } catch (e: Exception) {
            // SharedPreferences can update memory even if writing the file failed.
            runCatching { check(rollback().commit()) }.onFailure { e.addSuppressed(it) }
            throw AnjiException(AnjiErrorCode.PREFERENCES_SAVE, "Could not save settings", e)
        }
    }

    fun updateSettings(transform: (KeyboardSettings) -> KeyboardSettings): KeyboardSettings =
        synchronized(storageLock) {
            val current = loadSettings()
            val updated = transform(current)
            if (updated != current) {
                commitChecked(editSettings(updated, current)) { editSettings(current, updated) }
            }
            updated.copy(activeLocale = activeLocale())
        }

    private fun editSettings(settings: KeyboardSettings, old: KeyboardSettings? = null) =
        prefs.edit().apply {
            if (old == null) putInt(KEY_SCHEMA_VERSION, CURRENT_SCHEMA_VERSION)
            if (old == null || old.activeLocale != settings.activeLocale) putString(KEY_ACTIVE_LOCALE, settings.activeLocale)
            if (old?.vibrationEnabled != settings.vibrationEnabled) putBoolean(KEY_VIBRATION, settings.vibrationEnabled)
            if (old?.vibrationStrength != settings.vibrationStrength) putInt(KEY_VIBRATION_STRENGTH, settings.vibrationStrength.coerceIn(0, 100))
            if (old?.soundEnabled != settings.soundEnabled) putBoolean(KEY_SOUND, settings.soundEnabled)
            if (old?.soundVolume != settings.soundVolume) putInt(KEY_SOUND_VOLUME, settings.soundVolume.coerceIn(0, 100))
            if (old?.themeMode != settings.themeMode) putString(KEY_THEME_MODE, settings.themeMode.name)
            if (old?.dynamicColorEnabled != settings.dynamicColorEnabled) putBoolean(KEY_DYNAMIC_COLOR, settings.dynamicColorEnabled)
            if (old?.appLanguage != settings.appLanguage) putString(KEY_APP_LANGUAGE, settings.appLanguage.name)
            if (old?.deepSeek != settings.deepSeek) {
                putBoolean(KEY_DS_ENABLED, settings.deepSeek.enabled)
                putString(KEY_DS_URL, settings.deepSeek.serverUrl)
                putString(KEY_DS_API_KEY, settings.deepSeek.apiKey)
                putString(KEY_DS_MODEL, settings.deepSeek.model)
                putString(KEY_DS_PRESETS, serializePresets(settings.deepSeek.presets).toString())
            }
            if (old?.wordReplacements != settings.wordReplacements) {
                putString(KEY_WORD_REPLACEMENTS, serializeWordReplacements(settings.wordReplacements).toString())
            }
        }

    fun activeLocale(): String = prefs.getString(KEY_ACTIVE_LOCALE, "ru") ?: "ru"

    fun updateFeedback(key: String?, settings: KeyboardSettings, apply: (KeyboardSettings) -> Unit): Boolean {
        val updated = when (key) {
            KEY_SOUND_VOLUME -> settings.copy(soundVolume = prefs.getInt(key, 75).coerceIn(0, 100))
            KEY_VIBRATION_STRENGTH -> settings.copy(vibrationStrength = prefs.getInt(key, 55).coerceIn(0, 100))
            else -> return false
        }
        apply(updated)
        return true
    }

    fun saveFeedback(sound: Boolean, percent: Int) = synchronized(storageLock) {
        requireStorage()
        val key = if (sound) KEY_SOUND_VOLUME else KEY_VIBRATION_STRENGTH
        val old = prefs.getInt(key, if (sound) 75 else 55)
        if (old != percent) commitChecked(prefs.edit().putInt(key, percent)) { prefs.edit().putInt(key, old) }
    }

    fun setActiveLocale(locale: String) {
        if (!needsRecovery) prefs.edit().putString(KEY_ACTIVE_LOCALE, locale.lowercase()).apply()
    }

    fun registerListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }

    fun unregisterListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
    }

    fun consumeMigrationWarning(): Int {
        val count = prefs.getInt(KEY_MIGRATION_COUNT, 0)
        if (count > 0) prefs.edit().putInt(KEY_MIGRATION_COUNT, 0).apply()
        return count
    }

    fun loadPersonalDictionary(): PersonalDictionary = synchronized(storageLock) {
        requireStorage()
        liveDictionary ?: PersonalDictionary().also { dict ->
            try {
                if (personalDictFile.exists()) {
                    dict.importJson(personalDictFile.readText(), merge = false)
                    if (dict.droppedPairs > 0) {
                        preserveOriginal(personalDictFile, "legacy")
                        if (!prefs.contains(KEY_MIGRATION_COUNT)) {
                            check(prefs.edit().putInt(KEY_MIGRATION_COUNT, dict.droppedPairs).commit())
                        }
                    }
                    dict.prepareIndex()
                }
            } catch (e: Exception) {
                throw AnjiException(AnjiErrorCode.PERSONAL_DICT_STORAGE, "Failed to load personal dictionary", e)
            }
            liveDictionary = dict
        }
    }

    fun loadAdaptiveTouchProfile(): AdaptiveTouchProfile = synchronized(storageLock) {
        requireStorage()
        liveTouch ?: AdaptiveTouchProfile().also { profile ->
            try {
                if (touchProfileFile.exists()) profile.importJson(touchProfileFile.readText())
            } catch (e: AnjiException) {
                throw e
            } catch (e: Exception) {
                throw AnjiException(AnjiErrorCode.ADAPTIVE_TOUCH_STORAGE, "Failed to load touch profile", e)
            }
            liveTouch = profile
        }
    }

    private fun writeFile(file: File, json: String, code: AnjiErrorCode) {
        try {
            atomicWrite(file) { it.write(json.toByteArray()) }
        } catch (e: Exception) {
            throw AnjiException(code, "Could not save keyboard data", e)
        }
    }

    fun savePersonalDictionary(dict: PersonalDictionary) = synchronized(storageLock) {
        requireStorage()
        check(dict === liveDictionary)
        writeFile(personalDictFile, dict.exportJson(), AnjiErrorCode.PERSONAL_DICT_SAVE)
    }

    // Explicit edits become visible only after a successful write.
    internal fun editDictionary(edit: (PersonalDictionary) -> Unit) = synchronized(storageLock) {
        requireStorage()
        val live = loadPersonalDictionary()
        val staged = live.copyForEdit()
        edit(staged)
        val legacy = File(appContext.filesDir, personalDictFile.name + ".legacy")
        if (staged.removedData && legacy.exists()) {
            // Explicit deletion must also erase the pre-upgrade copy of those words and pairs.
            try {
                transaction.begin(JSONObject(), listOf(personalDictFile, legacy))
                writeFile(personalDictFile, staged.exportJson(), AnjiErrorCode.PERSONAL_DICT_SAVE)
                transaction.finish()
                prefs.edit().putInt(KEY_MIGRATION_COUNT, 0).apply()
            } catch (e: Exception) {
                if (needsRecovery) runCatching { recover() }.onFailure { e.addSuppressed(it) }
                throw AnjiException(AnjiErrorCode.PERSONAL_DICT_SAVE, "Could not remove legacy data", e)
            }
        } else {
            writeFile(personalDictFile, staged.exportJson(), AnjiErrorCode.PERSONAL_DICT_SAVE)
        }
        edit(live)
        live.prepareIndex()
    }

    fun saveAdaptiveTouchProfile(profile: AdaptiveTouchProfile) = synchronized(storageLock) {
        requireStorage()
        if (liveTouch == null && touchProfileFile.exists()) {
            try {
                loadAdaptiveTouchProfile()
            } catch (_: AnjiException) {
                preserveOriginal(touchProfileFile, "damaged")
            }
        }
        val json = profile.exportJson()
        writeFile(touchProfileFile, json, AnjiErrorCode.ADAPTIVE_TOUCH_SAVE)
        if (profile !== liveTouch) {
            if (liveTouch == null) liveTouch = profile else liveTouch?.importJson(json)
            notifyLearningReload()
        }
    }

    internal fun snapshot(selected: Set<BackupSection>): AnjiBackup = synchronized(storageLock) {
        val words = BackupSection.DICTIONARY in selected
        val history = BackupSection.HISTORY in selected
        AnjiBackup(
            sections = selected,
            settings = loadSettings(),
            payload = if (words || history) loadPersonalDictionary().exportObject(words, history) else null,
            touch = if (BackupSection.TOUCH in selected) loadAdaptiveTouchProfile().exportJson() else null,
            recent = if (BackupSection.EMOJI in selected) EmojiHistory(appContext).load() else emptyList(),
        )
    }

    private fun notifyLearningReload() {
        prefs.edit().putLong(LEARNING_RELOAD, System.nanoTime()).apply()
    }

    private fun preserveOriginal(file: File, reason: String) {
        val retained = File(file.parentFile, "${file.name}.$reason")
        if (file.exists() && !retained.exists()) {
            atomicWrite(retained) { out -> file.inputStream().use { it.copyTo(out) } }
        }
    }

    private fun recover() {
        val rollback = JSONObject(transaction.pending.readText())
        if (rollback.has("transaction")) {
            transaction.undo(rollback)
            rollback.optJSONObject("settings")?.let { values ->
                val editor = prefs.edit()
                values.keys().forEach { key ->
                    when (val value = values.get(key)) {
                        JSONObject.NULL -> editor.remove(key)
                        is Int -> editor.putInt(key, value)
                        is Boolean -> editor.putBoolean(key, value)
                        is String -> editor.putString(key, value)
                        else -> error("Invalid settings journal")
                    }
                }
                check(editor.commit())
            }
            rollback.optJSONArray("emoji")?.let { recent ->
                check(EmojiHistory(appContext).edit(List(recent.length()) { recent.getString(it) }).commit())
            }
        } else {
            // Earlier dev versions wrote a Data backup as the rollback file.
            val old = transaction.pending.inputStream().use { AnjiBackup.readAvailable(it) }
            check(old.skipped.isEmpty())
            if (BackupSection.DICTIONARY in old.sections) {
                writeFile(personalDictFile, old.dictionary!!, AnjiErrorCode.PERSONAL_DICT_SAVE)
            }
            old.touch?.let { writeFile(touchProfileFile, it, AnjiErrorCode.ADAPTIVE_TOUCH_SAVE) }
            if (BackupSection.EMOJI in old.sections) check(EmojiHistory(appContext).edit(old.recent).commit())
            check(editSettings(old.settingsFor(readSettings(), old.sections)).commit())
        }
        transaction.finish()
    }

    private fun rollbackValues(selected: Set<BackupSection>): JSONObject {
        val rollback = JSONObject()
        val keys = buildList {
            if (BackupSection.APP in selected) {
                addAll(listOf(KEY_ACTIVE_LOCALE, KEY_VIBRATION, KEY_VIBRATION_STRENGTH, KEY_SOUND, KEY_SOUND_VOLUME,
                    KEY_THEME_MODE, KEY_DYNAMIC_COLOR, KEY_APP_LANGUAGE))
            }
            if (BackupSection.PLUGINS in selected) {
                addAll(listOf(KEY_DS_ENABLED, KEY_DS_URL, KEY_DS_API_KEY, KEY_DS_MODEL, KEY_DS_PRESETS))
            }
            if (BackupSection.REPLACEMENTS in selected) add(KEY_WORD_REPLACEMENTS)
        }
        if (keys.isNotEmpty()) {
            val values = prefs.all
            rollback.put("settings", JSONObject().apply {
                keys.forEach { key -> put(key, values[key] ?: JSONObject.NULL) }
            })
        }
        if (BackupSection.EMOJI in selected) rollback.put("emoji", JSONArray(EmojiHistory(appContext).load()))
        return rollback
    }

    private fun currentDictionaryForRestore(words: Boolean, history: Boolean): PersonalDictionary {
        try {
            return loadPersonalDictionary()
        } catch (e: AnjiException) {
            if (e.errorCode != AnjiErrorCode.PERSONAL_DICT_STORAGE) throw e
            preserveOriginal(personalDictFile, "damaged")
            val preserved = PersonalDictionary()
            if (!words || !history) {
                val data = runCatching { JSONObject(personalDictFile.readText()) }.getOrNull()
                if (!words) {
                    // A history-only import must never wipe a broken manual word list.
                    if (data == null) throw e
                    data.remove("bigrams")
                    preserved.importObject(data)
                } else {
                    val pairs = data?.optJSONObject("bigrams")
                    if (pairs != null) {
                        runCatching { preserved.importObject(preserved.exportObject().put("bigrams", pairs)) }
                    }
                }
            }
            return preserved
        }
    }

    internal fun restore(backup: AnjiBackup, selected: Set<BackupSection>) = synchronized(storageLock) {
        requireStorage()
        val current = loadSettings()
        val updated = backup.settingsFor(current, selected)
        val words = BackupSection.DICTIONARY in selected
        val history = BackupSection.HISTORY in selected
        val staged = if (words || history) backup.dictionaryFor(currentDictionaryForRestore(words, history), selected) else null
        if (words || liveDictionary == null) staged?.prepareIndex()
        val touch = if (BackupSection.TOUCH in selected) requireNotNull(backup.touch) else null
        if (touch != null && liveTouch == null && touchProfileFile.exists()) {
            try {
                loadAdaptiveTouchProfile()
            } catch (_: AnjiException) {
                preserveOriginal(touchProfileFile, "damaged")
            }
        }
        val files = buildList {
            if (staged != null) add(personalDictFile)
            if (touch != null) add(touchProfileFile)
        }
        try {
            transaction.begin(rollbackValues(selected), files)
            if (staged != null) writeFile(personalDictFile, staged.exportJson(), AnjiErrorCode.PERSONAL_DICT_SAVE)
            if (touch != null) writeFile(touchProfileFile, touch, AnjiErrorCode.ADAPTIVE_TOUCH_SAVE)
            if (BackupSection.EMOJI in selected) check(EmojiHistory(appContext).edit(backup.recent).commit())
            if (current != updated) check(editSettings(updated, current).commit())
            transaction.finish()
        } catch (e: Exception) {
            if (needsRecovery) runCatching { recover() }.onFailure { e.addSuppressed(it) }
            throw AnjiException(AnjiErrorCode.BACKUP_RESTORE, "Restore failed", e)
        }
        if (staged != null) {
            if (liveDictionary == null) liveDictionary = staged else liveDictionary?.install(staged, words, history)
        }
        if (touch != null) {
            val profile = liveTouch ?: AdaptiveTouchProfile()
            profile.importJson(touch)
            liveTouch = profile
        }
        notifyLearningReload()
        updated
    }

    // Previous installations could import repeated IDs. Keep every item independently editable.
    private fun uniqueId(original: String, prefix: String, index: Int, used: MutableSet<String>): String {
        if (original.isNotBlank() && used.add(original)) return original
        var suffix = index
        while (!used.add("$prefix-$suffix")) suffix++
        return "$prefix-$suffix"
    }

    private fun parsePresets(raw: String?): List<PromptPreset> {
        if (raw.isNullOrBlank()) return emptyList()
        val arr = try {
            JSONArray(raw)
        } catch (_: Exception) {
            return emptyList()
        }
        val list = ArrayList<PromptPreset>(arr.length())
        val used = hashSetOf<String>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = uniqueId(obj.optString("id", ""), "preset", i, used)
            val name = obj.optString("name", "")
            val prompt = obj.optString("prompt", "")
            if (name.isNotBlank() || prompt.isNotBlank()) {
                list.add(PromptPreset(id = id, name = name, prompt = prompt))
            }
        }
        return list
    }

    private fun parseWordReplacements(raw: String?): List<WordReplacementRule> {
        if (raw.isNullOrBlank()) return emptyList()
        val arr = try {
            JSONArray(raw)
        } catch (_: Exception) {
            return emptyList()
        }
        val list = ArrayList<WordReplacementRule>(arr.length())
        val used = hashSetOf<String>()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = uniqueId(obj.optString("id", ""), "rule", i, used)
            val trigger = obj.optString("trigger", "").trim()
            val replacement = obj.optString("replacement", "")
            if (trigger.isNotEmpty() && replacement.isNotEmpty()) {
                list.add(WordReplacementRule(id = id, trigger = trigger, replacement = replacement))
            }
        }
        return list
    }

    private inline fun <reified T : Enum<T>> parseEnum(raw: String?, defaultValue: T): T {
        if (raw.isNullOrBlank()) return defaultValue
        return try {
            enumValueOf<T>(raw)
        } catch (_: IllegalArgumentException) {
            defaultValue
        }
    }
}


private fun atomicWrite(file: File, write: (FileOutputStream) -> Unit) {
    val tmp = File(file.parentFile, file.name + ".tmp")
    try {
        FileOutputStream(tmp).use { output ->
            write(output)
            output.fd.sync()
        }
        check(tmp.renameTo(file))
    } finally {
        tmp.delete()
    }
}

// Save file identities before any rename. Repeating rollback never reparses damaged data.
internal class RestoreFiles(private val dir: File) {
    val pending = File(dir, "restore.pending")
    private val allowed = setOf("personal_dictionary.json", "personal_dictionary.json.legacy", "adaptive_touch_profile.json")
    private fun previous(file: File) = File(dir, file.name + ".previous")

    fun begin(rollback: JSONObject, files: List<File>) {
        check(!pending.exists())
        cleanup()
        val originals = JSONObject()
        files.forEach { file ->
            require(file.parentFile == dir && file.name in allowed && !previous(file).exists())
            originals.put(file.name, file.exists())
        }
        rollback.put("transaction", 1).put("files", originals)
        atomicWrite(pending) { it.write(rollback.toString().toByteArray()) }
        for (file in files) {
            if (originals.getBoolean(file.name)) check(file.renameTo(previous(file)))
        }
    }

    fun undo(rollback: JSONObject) {
        check(rollback.getInt("transaction") == 1)
        val originals = rollback.getJSONObject("files")
        originals.keys().forEach { name ->
            require(name in allowed)
            val file = File(dir, name)
            val old = previous(file)
            if (originals.getBoolean(name)) {
                if (old.exists()) check(old.renameTo(file)) else check(file.exists())
            } else if (file.exists()) {
                check(file.delete())
            }
        }
    }

    fun finish() {
        check(pending.delete())
        cleanup()
    }

    fun cleanup() {
        if (!pending.exists()) allowed.forEach { previous(File(dir, it)).delete() }
    }
}
