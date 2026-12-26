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
import java.io.File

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
)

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

    private val personalDictFile: File get() = File(appContext.filesDir, "personal_dictionary.json")
    private val touchProfileFile: File get() = File(appContext.filesDir, "adaptive_touch_profile.json")

    companion object {
        // The IME and settings run in the same process. Keep their live objects in sync
        // so a delayed learning-state save cannot overwrite a restore.
        private val storageLock = Any()
        private var liveDictionary: PersonalDictionary? = null
        private var liveTouch: AdaptiveTouchProfile? = null

        private const val PREFS_NAME = "anji_preferences"
        private const val KEY_SCHEMA_VERSION = "schema_version"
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
                trimmedUrl.startsWith("https://api.deepseek.com")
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
        ensureMigrated()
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

    fun loadSettings(): KeyboardSettings {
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

    fun saveSettings(settings: KeyboardSettings) {
        editSettings(settings).apply()
    }

    private fun editSettings(settings: KeyboardSettings) =
        prefs.edit()
            .putInt(KEY_SCHEMA_VERSION, CURRENT_SCHEMA_VERSION)
            .putString(KEY_ACTIVE_LOCALE, settings.activeLocale)
            .putBoolean(KEY_VIBRATION, settings.vibrationEnabled)
            .putInt(KEY_VIBRATION_STRENGTH, settings.vibrationStrength.coerceIn(0, 100))
            .putBoolean(KEY_SOUND, settings.soundEnabled)
            .putInt(KEY_SOUND_VOLUME, settings.soundVolume.coerceIn(0, 100))
            .putString(KEY_THEME_MODE, settings.themeMode.name)
            .putBoolean(KEY_DYNAMIC_COLOR, settings.dynamicColorEnabled)
            .putString(KEY_APP_LANGUAGE, settings.appLanguage.name)
            .putBoolean(KEY_DS_ENABLED, settings.deepSeek.enabled)
            .putString(KEY_DS_URL, settings.deepSeek.serverUrl)
            .putString(KEY_DS_API_KEY, settings.deepSeek.apiKey)
            .putString(KEY_DS_MODEL, settings.deepSeek.model)
            .putString(KEY_DS_PRESETS, serializePresets(settings.deepSeek.presets).toString())
            .putString(KEY_WORD_REPLACEMENTS, serializeWordReplacements(settings.wordReplacements).toString())

    fun setActiveLocale(locale: String) {
        prefs.edit().putString(KEY_ACTIVE_LOCALE, locale.lowercase()).apply()
    }

    fun registerListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }

    fun unregisterListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
    }

    fun loadPersonalDictionary(): PersonalDictionary = synchronized(storageLock) {
        liveDictionary ?: PersonalDictionary().also { dict ->
            try {
                if (personalDictFile.exists()) dict.importJson(personalDictFile.readText(), merge = false)
            } catch (e: Exception) {
                throw AnjiException(AnjiErrorCode.PERSONAL_DICT_STORAGE, "Failed to load personal dictionary", e)
            }
            liveDictionary = dict
        }
    }

    fun loadAdaptiveTouchProfile(): AdaptiveTouchProfile = synchronized(storageLock) {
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
        val tmp = File(file.parentFile, file.name + ".tmp")
        try {
            tmp.writeText(json)
            check(tmp.renameTo(file))
        } catch (e: Exception) {
            tmp.delete()
            throw AnjiException(code, "Could not save keyboard data", e)
        }
    }

    fun savePersonalDictionary(dict: PersonalDictionary) = synchronized(storageLock) {
        writeFile(personalDictFile, dict.exportJson(), AnjiErrorCode.PERSONAL_DICT_SAVE)
    }

    fun saveAdaptiveTouchProfile(profile: AdaptiveTouchProfile) = synchronized(storageLock) {
        val json = profile.exportJson()
        writeFile(touchProfileFile, json, AnjiErrorCode.ADAPTIVE_TOUCH_SAVE)
        if (profile !== liveTouch) liveTouch?.importJson(json)
    }

    internal fun snapshot(selected: Set<BackupSection>): AnjiBackup = synchronized(storageLock) {
        AnjiBackup(
            sections = selected,
            settings = loadSettings(),
            dictionary = if (BackupSection.DICTIONARY in selected) loadPersonalDictionary().exportJson() else null,
            touch = if (BackupSection.TOUCH in selected) loadAdaptiveTouchProfile().exportJson() else null,
            recent = if (BackupSection.EMOJI in selected) EmojiHistory(appContext).load() else emptyList(),
        )
    }

    internal fun restore(backup: AnjiBackup, selected: Set<BackupSection>) = synchronized(storageLock) {
        val before = snapshot(selected)
        val current = loadSettings()
        val updated = backup.settingsFor(current, selected)
        val history = EmojiHistory(appContext)
        val rollback = mutableListOf<() -> Unit>()
        try {
            if (BackupSection.DICTIONARY in selected) {
                writeFile(personalDictFile, requireNotNull(backup.dictionary), AnjiErrorCode.PERSONAL_DICT_SAVE)
                rollback.add { writeFile(personalDictFile, before.dictionary!!, AnjiErrorCode.PERSONAL_DICT_SAVE) }
            }
            if (BackupSection.TOUCH in selected) {
                writeFile(touchProfileFile, requireNotNull(backup.touch), AnjiErrorCode.ADAPTIVE_TOUCH_SAVE)
                rollback.add { writeFile(touchProfileFile, before.touch!!, AnjiErrorCode.ADAPTIVE_TOUCH_SAVE) }
            }
            if (BackupSection.EMOJI in selected) {
                rollback.add { history.edit(before.recent).commit() }
                check(history.edit(backup.recent).commit())
            }
            if (current != updated) {
                rollback.add { editSettings(current).commit() }
                check(editSettings(updated).commit())
            }
        } catch (e: Exception) {
            rollback.asReversed().forEach { undo -> runCatching(undo).onFailure(e::addSuppressed) }
            throw AnjiException(AnjiErrorCode.BACKUP_RESTORE, "Restore failed", e)
        }
        if (BackupSection.DICTIONARY in selected) loadPersonalDictionary().importJson(backup.dictionary!!, merge = false)
        if (BackupSection.TOUCH in selected) loadAdaptiveTouchProfile().importJson(backup.touch!!)
        updated
    }

    private fun parsePresets(raw: String?): List<PromptPreset> {
        if (raw.isNullOrBlank()) return emptyList()
        val arr = try {
            JSONArray(raw)
        } catch (_: Exception) {
            return emptyList()
        }
        val list = ArrayList<PromptPreset>(arr.length())
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.optString("id", "preset-$i")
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
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.optString("id", "rule-$i")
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
