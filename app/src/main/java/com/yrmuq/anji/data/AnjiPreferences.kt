package com.yrmuq.anji.data

import android.content.Context
import android.content.SharedPreferences
import com.yrmuq.anji.core.errors.AnjiErrorCode
import com.yrmuq.anji.core.errors.AnjiException
import com.yrmuq.anji.core.personal.PersonalDictionary
import com.yrmuq.anji.core.plugin.DeepSeekConfig
import com.yrmuq.anji.core.plugin.PromptPreset
import com.yrmuq.anji.core.typing.AdaptiveTouchProfile
import com.yrmuq.anji.core.typing.AutocorrectAggressiveness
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

enum class KeyboardHeightMode(val heightScale: Float) {
    COMPACT(0.90f),
    NORMAL(1.00f),
    TALL(1.10f),
}

enum class SoundProfile {
    AKKO_LAVENDERS,
    SYSTEM,
}

data class KeyboardSettings(
    val activeLocale: String = "ru",
    val aggressiveness: AutocorrectAggressiveness = AutocorrectAggressiveness.MEDIUM,
    val autoLearnWords: Boolean = false,
    val doubleSpacePeriod: Boolean = true,
    val vibrationEnabled: Boolean = true,
    val vibrationStrength: Int = 55,
    val soundEnabled: Boolean = false,
    val soundVolume: Int = 75,
    val soundProfile: SoundProfile = SoundProfile.AKKO_LAVENDERS,
    val soundPlayOverHeadphones: Boolean = false,
    val heightMode: KeyboardHeightMode = KeyboardHeightMode.NORMAL,
    val themeMode: AppThemeMode = AppThemeMode.SYSTEM,
    val dynamicColorEnabled: Boolean = true,
    val appLanguage: AppLanguageMode = AppLanguageMode.SYSTEM,
    val deepSeek: DeepSeekConfig = DeepSeekConfig(),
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
        private const val CURRENT_SCHEMA_VERSION = 1

        private const val KEY_ACTIVE_LOCALE = "active_locale"
        private const val KEY_AGGRESSIVENESS = "aggressiveness"
        private const val KEY_AUTO_LEARN_WORDS = "auto_learn_words"
        private const val KEY_DOUBLE_SPACE_PERIOD = "double_space_period"
        private const val KEY_VIBRATION = "vibration_enabled"
        private const val KEY_VIBRATION_STRENGTH = "vibration_strength"
        private const val KEY_SOUND = "sound_enabled"
        private const val KEY_SOUND_VOLUME = "sound_volume"
        private const val KEY_SOUND_PROFILE = "sound_profile"
        private const val KEY_SOUND_HEADPHONES = "sound_play_over_headphones"
        private const val KEY_HEIGHT_MODE = "height_mode"
        private const val KEY_THEME_MODE = "theme_mode"
        private const val KEY_DYNAMIC_COLOR = "dynamic_color_enabled"
        private const val KEY_APP_LANGUAGE = "app_language"

        private const val KEY_DS_ENABLED = "deepseek_enabled"
        private const val KEY_DS_URL = "deepseek_server_url"
        private const val KEY_DS_API_KEY = "deepseek_api_key"
        private const val KEY_DS_MODEL = "deepseek_model"
        private const val KEY_DS_PRESETS = "deepseek_presets_json"
    }

    init {
        ensureMigrated()
    }

    private fun ensureMigrated() {
        val current = prefs.getInt(KEY_SCHEMA_VERSION, 0)
        if (current == 0) {
            prefs.edit().putInt(KEY_SCHEMA_VERSION, CURRENT_SCHEMA_VERSION).apply()
        }
    }

    fun loadSettings(): KeyboardSettings {
        return try {
            KeyboardSettings(
                activeLocale = prefs.getString(KEY_ACTIVE_LOCALE, "ru") ?: "ru",
                aggressiveness = parseEnum(
                    prefs.getString(KEY_AGGRESSIVENESS, AutocorrectAggressiveness.MEDIUM.name),
                    AutocorrectAggressiveness.MEDIUM,
                ),
                autoLearnWords = prefs.getBoolean(KEY_AUTO_LEARN_WORDS, false),
                doubleSpacePeriod = prefs.getBoolean(KEY_DOUBLE_SPACE_PERIOD, true),
                vibrationEnabled = prefs.getBoolean(KEY_VIBRATION, true),
                vibrationStrength = prefs.getInt(KEY_VIBRATION_STRENGTH, 55).coerceIn(0, 100),
                soundEnabled = prefs.getBoolean(KEY_SOUND, false),
                soundVolume = prefs.getInt(KEY_SOUND_VOLUME, 75).coerceIn(0, 100),
                soundProfile = parseEnum(
                    prefs.getString(KEY_SOUND_PROFILE, SoundProfile.AKKO_LAVENDERS.name),
                    SoundProfile.AKKO_LAVENDERS,
                ),
                soundPlayOverHeadphones = prefs.getBoolean(KEY_SOUND_HEADPHONES, false),
                heightMode = parseEnum(
                    prefs.getString(KEY_HEIGHT_MODE, KeyboardHeightMode.NORMAL.name),
                    KeyboardHeightMode.NORMAL,
                ),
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
            )
        } catch (e: Exception) {
            throw AnjiException(AnjiErrorCode.PREFERENCES_STORAGE, "Failed to read settings", e)
        }
    }

    fun saveSettings(settings: KeyboardSettings) {
        prefs.edit()
            .putInt(KEY_SCHEMA_VERSION, CURRENT_SCHEMA_VERSION)
            .putString(KEY_ACTIVE_LOCALE, settings.activeLocale)
            .putString(KEY_AGGRESSIVENESS, settings.aggressiveness.name)
            .putBoolean(KEY_AUTO_LEARN_WORDS, settings.autoLearnWords)
            .putBoolean(KEY_DOUBLE_SPACE_PERIOD, settings.doubleSpacePeriod)
            .putBoolean(KEY_VIBRATION, settings.vibrationEnabled)
            .putInt(KEY_VIBRATION_STRENGTH, settings.vibrationStrength.coerceIn(0, 100))
            .putBoolean(KEY_SOUND, settings.soundEnabled)
            .putInt(KEY_SOUND_VOLUME, settings.soundVolume.coerceIn(0, 100))
            .putString(KEY_SOUND_PROFILE, settings.soundProfile.name)
            .putBoolean(KEY_SOUND_HEADPHONES, settings.soundPlayOverHeadphones)
            .putString(KEY_HEIGHT_MODE, settings.heightMode.name)
            .putString(KEY_THEME_MODE, settings.themeMode.name)
            .putBoolean(KEY_DYNAMIC_COLOR, settings.dynamicColorEnabled)
            .putString(KEY_APP_LANGUAGE, settings.appLanguage.name)
            .putBoolean(KEY_DS_ENABLED, settings.deepSeek.enabled)
            .putString(KEY_DS_URL, settings.deepSeek.serverUrl)
            .putString(KEY_DS_API_KEY, settings.deepSeek.apiKey)
            .putString(KEY_DS_MODEL, settings.deepSeek.model)
            .putString(KEY_DS_PRESETS, serializePresets(settings.deepSeek.presets))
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
            // Preserve original file untouched on failure.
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
            throw AnjiException(AnjiErrorCode.PERSONAL_DICT_STORAGE, "Failed to save personal dictionary", e)
        }
    }

    fun loadAdaptiveTouchProfile(): AdaptiveTouchProfile {
        val profile = AdaptiveTouchProfile()
        val file = touchProfileFile
        if (!file.exists()) return profile
        try {
            profile.importJson(file.readText(Charsets.UTF_8))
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
            throw AnjiException(AnjiErrorCode.ADAPTIVE_TOUCH_STORAGE, "Failed to save adaptive touch profile", e)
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

    private inline fun <reified T : Enum<T>> parseEnum(raw: String?, defaultValue: T): T {
        if (raw.isNullOrBlank()) return defaultValue
        return try {
            enumValueOf<T>(raw)
        } catch (_: IllegalArgumentException) {
            defaultValue
        }
    }
}
