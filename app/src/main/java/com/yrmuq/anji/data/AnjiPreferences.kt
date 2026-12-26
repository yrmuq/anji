package com.yrmuq.anji.data

import android.content.Context
import android.content.SharedPreferences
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

class AnjiPreferences(context: Context) {
    private val appContext = context.applicationContext
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val personalDictFile: File get() = File(appContext.filesDir, "personal_dictionary.json")
    private val touchProfileFile: File get() = File(appContext.filesDir, "adaptive_touch_profile.json")

    companion object {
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
            .putString(KEY_DS_PRESETS, serializePresets(settings.deepSeek.presets))
            .putString(KEY_WORD_REPLACEMENTS, serializeWordReplacements(settings.wordReplacements))
            .apply()
    }

    fun setActiveLocale(locale: String) {
        prefs.edit().putString(KEY_ACTIVE_LOCALE, locale.lowercase()).apply()
    }

    fun registerListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.registerOnSharedPreferenceChangeListener(listener)
    }

    fun unregisterListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
    }

    fun loadPersonalDictionary(): PersonalDictionary {
        val dict = PersonalDictionary()
        val file = personalDictFile
        if (!file.exists()) return dict
        try {
            dict.importJson(file.readText(Charsets.UTF_8), merge = false)
        } catch (e: Exception) {
            throw AnjiException(AnjiErrorCode.PERSONAL_DICT_STORAGE, "Failed to load personal dictionary", e)
        }
        return dict
    }

    fun savePersonalDictionary(dict: PersonalDictionary) {
        try {
            val tmp = File(appContext.filesDir, "personal_dictionary.json.tmp")
            tmp.writeText(dict.exportJson(), Charsets.UTF_8)
            if (!tmp.renameTo(personalDictFile)) {
                personalDictFile.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8)
                tmp.delete()
            }
        } catch (e: Exception) {
            throw AnjiException(AnjiErrorCode.PERSONAL_DICT_SAVE, "Failed to save personal dictionary", e)
        }
    }

    fun loadAdaptiveTouchProfile(): AdaptiveTouchProfile {
        val profile = AdaptiveTouchProfile()
        val file = touchProfileFile
        if (!file.exists()) return profile
        try {
            profile.importJson(file.readText(Charsets.UTF_8))
        } catch (e: AnjiException) {
            throw e
        } catch (e: Exception) {
            throw AnjiException(AnjiErrorCode.ADAPTIVE_TOUCH_STORAGE, "Failed to load adaptive touch profile", e)
        }
        return profile
    }

    fun saveAdaptiveTouchProfile(profile: AdaptiveTouchProfile) {
        try {
            val tmp = File(appContext.filesDir, "adaptive_touch_profile.json.tmp")
            tmp.writeText(profile.exportJson(), Charsets.UTF_8)
            if (!tmp.renameTo(touchProfileFile)) {
                touchProfileFile.writeText(tmp.readText(Charsets.UTF_8), Charsets.UTF_8)
                tmp.delete()
            }
        } catch (e: Exception) {
            throw AnjiException(AnjiErrorCode.ADAPTIVE_TOUCH_SAVE, "Failed to save adaptive touch profile", e)
        }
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

    private fun serializePresets(presets: List<PromptPreset>): String {
        val arr = JSONArray()
        for (p in presets) {
            arr.put(
                JSONObject()
                    .put("id", p.id)
                    .put("name", p.name)
                    .put("prompt", p.prompt)
            )
        }
        return arr.toString()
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

    private fun serializeWordReplacements(rules: List<WordReplacementRule>): String {
        val arr = JSONArray()
        for (r in rules) {
            arr.put(
                JSONObject()
                    .put("id", r.id)
                    .put("trigger", r.trigger)
                    .put("replacement", r.replacement)
            )
        }
        return arr.toString()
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
