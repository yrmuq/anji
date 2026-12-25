package com.yrmuq.anji.ui

import android.content.ComponentName
import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.MenuItem
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.appcompat.widget.SwitchCompat
import androidx.core.os.LocaleListCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.DynamicColors
import com.yrmuq.anji.R
import com.yrmuq.anji.core.dict.DictionaryCatalog
import com.yrmuq.anji.core.errors.AnjiException
import com.yrmuq.anji.core.layout.KeyAction
import com.yrmuq.anji.core.personal.PersonalDictionary
import com.yrmuq.anji.core.plugin.PromptPreset
import com.yrmuq.anji.core.typing.AdaptiveTouchProfile
import com.yrmuq.anji.core.typing.AutocorrectAggressiveness
import com.yrmuq.anji.data.AnjiPreferences
import com.yrmuq.anji.data.AppLanguageMode
import com.yrmuq.anji.data.AppThemeMode
import com.yrmuq.anji.data.DictionaryRepository
import com.yrmuq.anji.data.KeyboardHeightMode
import com.yrmuq.anji.data.KeyboardSettings
import com.yrmuq.anji.data.SoundProfile
import com.yrmuq.anji.ime.KeySoundEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

private enum class SettingsSection {
    HOME,
    GENERAL,
    APPEARANCE,
    SOUND_HAPTICS,
    DICTIONARIES,
    PLUGINS,
}

class SettingsActivity : AppCompatActivity() {

    companion object {
        private const val STATE_SECTION = "anji_settings_section"
    }

    private lateinit var preferences: AnjiPreferences
    private lateinit var dictRepo: DictionaryRepository
    private lateinit var previewSoundEngine: KeySoundEngine
    private var settings = KeyboardSettings()
    private var personalDict = PersonalDictionary()
    private var pendingImportLocale = "ru"
    private var currentSection = SettingsSection.HOME

    private lateinit var rootScroll: ScrollView
    private lateinit var contentContainer: LinearLayout
    private var setupStatusText: TextView? = null
    private var personalListContainer: LinearLayout? = null
    private var personalSearchInput: EditText? = null
    private var dictListContainer: LinearLayout? = null
    private var presetsListContainer: LinearLayout? = null

    private val exportPersonalLauncher =
        registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri: Uri? ->
            if (uri == null) return@registerForActivityResult
            lifecycleScope.launch(Dispatchers.IO) {
                try {
                    val json = personalDict.exportJson()
                    contentResolver.openOutputStream(uri)?.use { it.write(json.toByteArray(Charsets.UTF_8)) }
                    withContext(Dispatchers.Main) {
                        Toast.makeText(this@SettingsActivity, R.string.toast_backup_exported, Toast.LENGTH_SHORT).show()
                    }
                } catch (_: Exception) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(this@SettingsActivity, R.string.toast_backup_error, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }

    private val importPersonalLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri == null) return@registerForActivityResult
            lifecycleScope.launch(Dispatchers.IO) {
                try {
                    val text = contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }
                        ?: throw IllegalStateException("Empty file")
                    personalDict.importJson(text, merge = true)
                    preferences.savePersonalDictionary(personalDict)
                    withContext(Dispatchers.Main) {
                        refreshPersonalList()
                        Toast.makeText(this@SettingsActivity, R.string.toast_backup_imported, Toast.LENGTH_SHORT).show()
                    }
                } catch (e: AnjiException) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(
                            this@SettingsActivity,
                            getString(R.string.toast_error_code, e.errorCode.code),
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                } catch (_: Exception) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(this@SettingsActivity, R.string.toast_backup_error, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }

    private val importDictFileLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            if (uri == null) return@registerForActivityResult
            lifecycleScope.launch(Dispatchers.IO) {
                try {
                    val name = uri.lastPathSegment?.substringAfterLast('/') ?: "imported.dict"
                    contentResolver.openInputStream(uri)?.use { stream ->
                        dictRepo.importFromStream(stream, name, pendingImportLocale)
                    } ?: throw IllegalStateException("Cannot open stream")
                    withContext(Dispatchers.Main) {
                        refreshInstalledDicts()
                        Toast.makeText(this@SettingsActivity, R.string.toast_dict_installed, Toast.LENGTH_SHORT).show()
                    }
                } catch (e: AnjiException) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(
                            this@SettingsActivity,
                            getString(R.string.toast_error_code, e.errorCode.code),
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                } catch (_: Exception) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(this@SettingsActivity, R.string.toast_dict_error, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        preferences = AnjiPreferences(this)
        dictRepo = DictionaryRepository(this)
        previewSoundEngine = KeySoundEngine(this).apply { warmUp() }
        settings = runCatching { preferences.loadSettings() }.getOrDefault(KeyboardSettings())
        applyThemeMode(settings.themeMode)
        applyAppLanguage(settings.appLanguage)
        if (settings.dynamicColorEnabled) {
            DynamicColors.applyToActivityIfAvailable(this)
        }

        super.onCreate(savedInstanceState)
        personalDict = runCatching { preferences.loadPersonalDictionary() }.getOrDefault(PersonalDictionary())

        savedInstanceState?.getString(STATE_SECTION)?.let { saved ->
            currentSection = runCatching { SettingsSection.valueOf(saved) }.getOrDefault(SettingsSection.HOME)
        }

        rootScroll = ScrollView(this).apply {
            clipToPadding = false
        }
        contentContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(16)
            setPadding(pad, pad, pad, pad)
        }
        rootScroll.addView(contentContainer)

        ViewCompat.setOnApplyWindowInsetsListener(rootScroll) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or
                    WindowInsetsCompat.Type.displayCutout() or
                    WindowInsetsCompat.Type.ime()
            )
            val imeVisible = insets.isVisible(WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            if (imeVisible) {
                rootScroll.post {
                    val focused = currentFocus
                    if (focused != null) {
                        val rect = android.graphics.Rect()
                        focused.getDrawingRect(rect)
                        rootScroll.offsetDescendantRectToMyCoords(focused, rect)
                        val visibleHeight = (rootScroll.height - bars.bottom).coerceAtLeast(dp(120))
                        rootScroll.smoothScrollTo(0, (rect.bottom - visibleHeight + dp(24)).coerceAtLeast(0))
                    } else {
                        rootScroll.fullScroll(View.FOCUS_DOWN)
                    }
                }
            }
            insets
        }

        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    if (currentSection != SettingsSection.HOME) {
                        openSection(SettingsSection.HOME)
                    } else {
                        isEnabled = false
                        onBackPressedDispatcher.onBackPressed()
                    }
                }
            },
        )

        setContentView(rootScroll)
        renderCurrentSection()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_SECTION, currentSection.name)
    }

    override fun onResume() {
        super.onResume()
        refreshSetupStatus()
    }

    override fun onDestroy() {
        previewSoundEngine.release()
        super.onDestroy()
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == android.R.id.home && currentSection != SettingsSection.HOME) {
            openSection(SettingsSection.HOME)
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    private fun openSection(section: SettingsSection) {
        currentSection = section
        renderCurrentSection()
        rootScroll.scrollTo(0, 0)
    }

    private fun renderCurrentSection() {
        contentContainer.removeAllViews()
        setupStatusText = null
        personalListContainer = null
        personalSearchInput = null
        dictListContainer = null
        presetsListContainer = null

        val isSubSection = currentSection != SettingsSection.HOME
        supportActionBar?.setDisplayHomeAsUpEnabled(isSubSection)
        title = when (currentSection) {
            SettingsSection.HOME -> getString(R.string.app_name)
            SettingsSection.GENERAL -> getString(R.string.cat_general)
            SettingsSection.APPEARANCE -> getString(R.string.cat_appearance)
            SettingsSection.SOUND_HAPTICS -> getString(R.string.cat_sound_haptics)
            SettingsSection.DICTIONARIES -> getString(R.string.cat_dictionaries)
            SettingsSection.PLUGINS -> getString(R.string.cat_plugins)
        }

        when (currentSection) {
            SettingsSection.HOME -> renderHomeList()
            SettingsSection.GENERAL -> {
                contentContainer.addView(buildSetupCard())
                contentContainer.addView(buildTypingCard())
            }
            SettingsSection.APPEARANCE -> {
                contentContainer.addView(buildAppearanceCard())
            }
            SettingsSection.SOUND_HAPTICS -> {
                contentContainer.addView(buildSoundHapticsCard())
            }
            SettingsSection.DICTIONARIES -> {
                contentContainer.addView(buildDictionariesCard())
                contentContainer.addView(buildPersonalDictionaryCard())
            }
            SettingsSection.PLUGINS -> {
                contentContainer.addView(buildDeepSeekCard())
            }
        }
    }

    private fun renderHomeList() {
        val items = listOf(
            Triple(SettingsSection.GENERAL, R.string.cat_general, R.string.cat_general_sub),
            Triple(SettingsSection.APPEARANCE, R.string.cat_appearance, R.string.cat_appearance_sub),
            Triple(SettingsSection.SOUND_HAPTICS, R.string.cat_sound_haptics, R.string.cat_sound_haptics_sub),
            Triple(SettingsSection.DICTIONARIES, R.string.cat_dictionaries, R.string.cat_dictionaries_sub),
            Triple(SettingsSection.PLUGINS, R.string.cat_plugins, R.string.cat_plugins_sub),
        )

        for ((section, titleRes, subRes) in items) {
            contentContainer.addView(buildCategoryRow(getString(titleRes), getString(subRes)) {
                openSection(section)
            })
        }

        // Test typing field lives at the very bottom of the main settings list (not inside General).
        contentContainer.addView(buildTestInputCard())
    }

    private fun buildTestInputCard(): View = makeCard(getString(R.string.section_test_keyboard)) { box ->
        box.addView(EditText(this).apply {
            hint = getString(R.string.hint_test_input)
            minLines = 2
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        })
    }

    private fun buildCategoryRow(titleText: String, subtitleText: String, onClick: () -> Unit): View {
        val card = MaterialCardView(this).apply {
            radius = dp(12).toFloat()
            cardElevation = dp(1).toFloat()
            isClickable = true
            isFocusable = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(10) }
            setOnClickListener { onClick() }
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        texts.addView(TextView(this).apply {
            text = titleText
            textSize = 16.5f
            setTypeface(typeface, Typeface.BOLD)
        })
        texts.addView(TextView(this).apply {
            text = subtitleText
            textSize = 13f
            alpha = 0.72f
            setPadding(0, dp(2), 0, 0)
        })
        row.addView(texts)
        row.addView(TextView(this).apply {
            text = "›"
            textSize = 22f
            alpha = 0.65f
            setPadding(dp(12), 0, 0, 0)
        })
        card.addView(row)
        return card
    }

    // --- Section 1: General ---

    private fun buildSetupCard(): View = makeCard(getString(R.string.section_setup)) { box ->
        setupStatusText = TextView(this).apply {
            setPadding(0, 0, 0, dp(10))
        }
        box.addView(setupStatusText)
        refreshSetupStatus()

        box.addView(Button(this).apply {
            text = getString(R.string.btn_enable_ime)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(6) }
            setOnClickListener { startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)) }
        })
        box.addView(Button(this).apply {
            text = getString(R.string.btn_choose_ime)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            setOnClickListener {
                (getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager)?.showInputMethodPicker()
            }
        })
    }

    private fun queryImeStatus(): Pair<Boolean, Boolean> {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
        val enabledViaImm = imm?.enabledInputMethodList?.any {
            it.packageName == packageName || it.id.startsWith("$packageName/")
        } == true
        val enabledViaSecure = runCatching {
            Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_INPUT_METHODS)
        }.getOrNull().orEmpty().split(':').any { entry ->
            val cmp = ComponentName.unflattenFromString(entry)
            cmp?.packageName == packageName || entry.startsWith("$packageName/")
        }
        val isEnabled = enabledViaImm || enabledViaSecure

        // Android 14+ restricts Settings.Secure.DEFAULT_INPUT_METHOD; prefer official InputMethodManager.currentInputMethodInfo.
        val activeViaImm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            runCatching {
                val cur = imm?.currentInputMethodInfo
                cur?.packageName == packageName || cur?.id?.startsWith("$packageName/") == true
            }.getOrDefault(false)
        } else {
            false
        }
        val activeViaSecure = runCatching {
            val raw = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD).orEmpty()
            val cmp = ComponentName.unflattenFromString(raw)
            cmp?.packageName == packageName || raw.startsWith("$packageName/")
        }.getOrDefault(false)

        val isActive = activeViaImm || activeViaSecure
        return (isEnabled || isActive) to isActive
    }

    private fun refreshSetupStatus() {
        val tv = setupStatusText ?: return
        val (isEnabled, isActive) = queryImeStatus()
        tv.text = when {
            isEnabled && isActive -> getString(R.string.status_ime_active)
            isEnabled -> getString(R.string.status_ime_enabled_not_selected)
            else -> getString(R.string.status_ime_not_enabled)
        }
    }

    private fun buildTypingCard(): View = makeCard(getString(R.string.section_typing)) { box ->
        val aggLabels = listOf(
            getString(R.string.aggr_off),
            getString(R.string.aggr_mild),
            getString(R.string.aggr_medium),
            getString(R.string.aggr_maximum),
        )
        val aggValues = listOf(
            AutocorrectAggressiveness.OFF,
            AutocorrectAggressiveness.MILD,
            AutocorrectAggressiveness.MEDIUM,
            AutocorrectAggressiveness.MAXIMUM,
        )
        box.addView(
            makeSpinnerRow(
                getString(R.string.label_aggressiveness),
                aggLabels,
                aggValues.indexOf(settings.aggressiveness),
            ) { idx ->
                updateSettings { it.copy(aggressiveness = aggValues[idx]) }
            }
        )

        box.addView(makeSwitchRow(getString(R.string.label_double_space), settings.doubleSpacePeriod) { checked ->
            updateSettings { it.copy(doubleSpacePeriod = checked) }
        })

        box.addView(Button(this).apply {
            text = getString(R.string.btn_reset_touch_profile)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(8) }
            setOnClickListener {
                val empty = AdaptiveTouchProfile()
                runCatching { preferences.saveAdaptiveTouchProfile(empty) }
                Toast.makeText(this@SettingsActivity, R.string.toast_touch_reset, Toast.LENGTH_SHORT).show()
            }
        })
    }

    // --- Section 2: Appearance ---

    private fun buildAppearanceCard(): View = makeCard(getString(R.string.cat_appearance)) { box ->
        box.addView(makeSwitchRow(getString(R.string.label_material_you), settings.dynamicColorEnabled) { checked ->
            if (checked != settings.dynamicColorEnabled) {
                updateSettings { it.copy(dynamicColorEnabled = checked) }
                recreate()
            }
        })

        val themeLabels = listOf(
            getString(R.string.theme_system),
            getString(R.string.theme_light),
            getString(R.string.theme_dark),
        )
        val themeValues = listOf(AppThemeMode.SYSTEM, AppThemeMode.LIGHT, AppThemeMode.DARK)
        box.addView(makeSpinnerRow(getString(R.string.label_theme), themeLabels, themeValues.indexOf(settings.themeMode)) { idx ->
            val mode = themeValues[idx]
            if (mode != settings.themeMode) {
                updateSettings { it.copy(themeMode = mode) }
                applyThemeMode(mode)
            }
        })

        val heightLabels = listOf(
            getString(R.string.height_compact),
            getString(R.string.height_normal),
            getString(R.string.height_tall),
        )
        val heightValues = listOf(KeyboardHeightMode.COMPACT, KeyboardHeightMode.NORMAL, KeyboardHeightMode.TALL)
        box.addView(makeSpinnerRow(getString(R.string.label_height), heightLabels, heightValues.indexOf(settings.heightMode)) { idx ->
            updateSettings { it.copy(heightMode = heightValues[idx]) }
        })

        val langLabels = listOf(
            getString(R.string.lang_system),
            "English",
            "Русский",
        )
        val langValues = listOf(AppLanguageMode.SYSTEM, AppLanguageMode.EN, AppLanguageMode.RU)
        box.addView(makeSpinnerRow(getString(R.string.label_app_language), langLabels, langValues.indexOf(settings.appLanguage)) { idx ->
            val mode = langValues[idx]
            if (mode != settings.appLanguage) {
                updateSettings { it.copy(appLanguage = mode) }
                applyAppLanguage(mode)
            }
        })
    }

    // --- Section 3: Sound & Vibration ---

    private fun buildSoundHapticsCard(): View = makeCard(getString(R.string.cat_sound_haptics)) { box ->
        box.addView(makeSwitchRow(getString(R.string.label_vibration), settings.vibrationEnabled) { checked ->
            updateSettings { it.copy(vibrationEnabled = checked) }
        })
        box.addView(
            makeSliderRow(
                label = getString(R.string.label_vibration_strength),
                initialPercent = settings.vibrationStrength,
                onChanged = { pct -> updateSettings { it.copy(vibrationStrength = pct) } },
                onReleasePreview = { pct -> triggerPreviewVibration(pct) },
            )
        )

        box.addView(makeSwitchRow(getString(R.string.label_sound), settings.soundEnabled) { checked ->
            updateSettings { it.copy(soundEnabled = checked) }
        })

        val profileLabels = listOf(
            getString(R.string.sound_profile_akko),
            getString(R.string.sound_profile_system),
        )
        val profileValues = listOf(SoundProfile.AKKO_LAVENDERS, SoundProfile.SYSTEM)
        box.addView(
            makeSpinnerRow(
                getString(R.string.label_sound_profile),
                profileLabels,
                profileValues.indexOf(settings.soundProfile),
            ) { idx ->
                val profile = profileValues[idx]
                updateSettings { it.copy(soundProfile = profile) }
                previewSoundEngine.playKeypress(
                    profile = profile,
                    volumePercent = settings.soundVolume.coerceAtLeast(35),
                    playOverHeadphones = true,
                    action = KeyAction.CHARACTER,
                    keyXRatio = 0.5f,
                    ignoreHeadphonesForPreview = true,
                )
            }
        )

        box.addView(
            makeSliderRow(
                label = getString(R.string.label_sound_volume),
                initialPercent = settings.soundVolume,
                onChanged = { pct -> updateSettings { it.copy(soundVolume = pct) } },
                onReleasePreview = { pct ->
                    previewSoundEngine.playKeypress(
                        profile = settings.soundProfile,
                        volumePercent = pct,
                        playOverHeadphones = true,
                        action = KeyAction.CHARACTER,
                        keyXRatio = 0.5f,
                        ignoreHeadphonesForPreview = true,
                    )
                },
            )
        )

        box.addView(
            makeSwitchRow(getString(R.string.label_sound_headphones), settings.soundPlayOverHeadphones) { checked ->
                updateSettings { it.copy(soundPlayOverHeadphones = checked) }
            }
        )

        box.addView(TextView(this).apply {
            text = getString(R.string.hint_akko_sound_info)
            textSize = 12.5f
            alpha = 0.72f
            setPadding(0, dp(8), 0, 0)
        })
    }

    private fun triggerPreviewVibration(strength: Int) {
        if (strength <= 0) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (getSystemService(VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(VIBRATOR_SERVICE) as? Vibrator
            }
            val durationMs = (7L + (strength * 19L) / 100L).coerceIn(7L, 26L)
            val amplitude = (25 + (strength * 230) / 100).coerceIn(1, 255)
            vibrator?.vibrate(VibrationEffect.createOneShot(durationMs, amplitude))
        }
    }

    // --- Section 4: Dictionaries ---

    private fun buildDictionariesCard(): View = makeCard(getString(R.string.section_dictionaries)) { box ->
        dictListContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(dictListContainer)
        refreshInstalledDicts()

        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        row.addView(Button(this).apply {
            text = getString(R.string.btn_import_dict_file)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(6) }
            setOnClickListener { showImportDictLocalePicker() }
        })
        row.addView(Button(this).apply {
            text = getString(R.string.btn_download_dict)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { showDownloadDictDialog() }
        })
        box.addView(row)
    }

    private fun buildPersonalDictionaryCard(): View = makeCard(getString(R.string.section_personal_dict)) { box ->
        box.addView(makeSwitchRow(getString(R.string.label_auto_learn_words), settings.autoLearnWords) { checked ->
            updateSettings { it.copy(autoLearnWords = checked) }
        })

        personalSearchInput = EditText(this).apply {
            hint = getString(R.string.hint_search_personal)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = refreshPersonalList()
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }
        box.addView(personalSearchInput)

        val actionRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actionRow.addView(Button(this).apply {
            text = getString(R.string.btn_add_word)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4) }
            setOnClickListener { showAddPersonalWordDialog() }
        })
        actionRow.addView(Button(this).apply {
            text = getString(R.string.btn_export)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(4) }
            setOnClickListener { exportPersonalLauncher.launch("anji-personal-dictionary.json") }
        })
        actionRow.addView(Button(this).apply {
            text = getString(R.string.btn_import)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            setOnClickListener { importPersonalLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) }
        })
        box.addView(actionRow)

        box.addView(Button(this).apply {
            text = getString(R.string.btn_clear_personal)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(4); bottomMargin = dp(6) }
            setOnClickListener { confirmClearPersonalDictionary() }
        })

        personalListContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(personalListContainer)
        refreshPersonalList()
    }

    private fun confirmClearPersonalDictionary() {
        AlertDialog.Builder(this)
            .setTitle(R.string.btn_clear_personal)
            .setMessage(R.string.dialog_clear_personal_confirm)
            .setPositiveButton(R.string.btn_clear_personal) { _, _ ->
                personalDict.clearAll()
                runCatching { preferences.savePersonalDictionary(personalDict) }
                refreshPersonalList()
                Toast.makeText(this, R.string.toast_personal_cleared, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun refreshPersonalList() {
        val container = personalListContainer ?: return
        container.removeAllViews()
        val query = personalSearchInput?.text?.toString()?.trim().orEmpty().lowercase()
        val words = personalDict.allWords().filter {
            query.isEmpty() || it.word.lowercase().contains(query)
        }
        if (words.isEmpty()) {
            container.addView(TextView(this).apply {
                text = getString(R.string.label_personal_empty)
                setPadding(0, dp(8), 0, dp(4))
            })
            return
        }
        for (entry in words.take(40)) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(4), 0, dp(4))
            }
            row.addView(TextView(this).apply {
                text = "${entry.word}  [${entry.locale.uppercase()}]"
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(Button(this).apply {
                text = getString(R.string.btn_delete)
                setOnClickListener {
                    personalDict.removeOrBlock(entry.word, entry.locale, suppressSystemSuggestion = false)
                    runCatching { preferences.savePersonalDictionary(personalDict) }
                    refreshPersonalList()
                }
            })
            container.addView(row)
        }
    }

    private fun showAddPersonalWordDialog() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = dp(16)
            setPadding(p, p, p, p)
        }
        val wordInput = EditText(this).apply { hint = getString(R.string.hint_new_word) }
        val localeSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@SettingsActivity, android.R.layout.simple_spinner_dropdown_item, listOf("ru", "en"))
        }
        layout.addView(wordInput)
        layout.addView(localeSpinner)

        AlertDialog.Builder(this)
            .setTitle(R.string.btn_add_word)
            .setView(layout)
            .setPositiveButton(R.string.btn_save) { _, _ ->
                val word = wordInput.text?.toString()?.trim().orEmpty()
                val locale = localeSpinner.selectedItem?.toString() ?: "ru"
                if (personalDict.addExplicit(word, locale)) {
                    runCatching { preferences.savePersonalDictionary(personalDict) }
                    refreshPersonalList()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun refreshInstalledDicts() {
        val container = dictListContainer ?: return
        container.removeAllViews()
        val list = dictRepo.listInstalled()
        for (info in list) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(4), 0, dp(4))
            }
            val mb = String.format("%.1f MB", info.sizeBytes / (1024.0 * 1024.0))
            val tag = if (info.isCustomOverride) getString(R.string.dict_tag_custom) else getString(R.string.dict_tag_bundled)
            row.addView(TextView(this).apply {
                text = "${info.locale.uppercase()} — ${info.sourceName} ($mb, $tag)"
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            if (info.isCustomOverride) {
                row.addView(Button(this).apply {
                    text = getString(R.string.btn_reset)
                    setOnClickListener {
                        dictRepo.resetCustomDictionary(info.locale)
                        refreshInstalledDicts()
                    }
                })
            }
            container.addView(row)
        }
    }

    private fun showImportDictLocalePicker() {
        val locales = arrayOf("ru", "en")
        AlertDialog.Builder(this)
            .setTitle(R.string.dialog_pick_locale)
            .setItems(locales) { _, which ->
                pendingImportLocale = locales[which]
                importDictFileLauncher.launch(arrayOf("*/*"))
            }
            .show()
    }

    private fun showDownloadDictDialog() {
        val titles = (DictionaryCatalog.entries.map { it.title } + getString(R.string.option_custom_url)).toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(R.string.btn_download_dict)
            .setItems(titles) { _, which ->
                if (which < DictionaryCatalog.entries.size) {
                    val entry = DictionaryCatalog.entries[which]
                    startDictionaryDownload(entry.url, entry.locale)
                } else {
                    showCustomUrlDownloadDialog()
                }
            }
            .show()
    }

    private fun showCustomUrlDownloadDialog() {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = dp(16)
            setPadding(p, p, p, p)
        }
        val urlInput = EditText(this).apply {
            hint = "https://.../main_ru.dict"
            inputType = InputType.TYPE_TEXT_VARIATION_URI
        }
        val localeInput = EditText(this).apply {
            hint = "ru / en"
            setText("ru")
        }
        layout.addView(urlInput)
        layout.addView(localeInput)
        AlertDialog.Builder(this)
            .setTitle(R.string.option_custom_url)
            .setView(layout)
            .setPositiveButton(R.string.btn_download) { _, _ ->
                startDictionaryDownload(
                    urlInput.text?.toString().orEmpty(),
                    localeInput.text?.toString()?.trim()?.lowercase().orEmpty().ifBlank { "ru" },
                )
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun startDictionaryDownload(url: String, locale: String) {
        Toast.makeText(this, R.string.toast_dict_downloading, Toast.LENGTH_SHORT).show()
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                dictRepo.downloadFromUrl(url, locale)
                withContext(Dispatchers.Main) {
                    refreshInstalledDicts()
                    Toast.makeText(this@SettingsActivity, R.string.toast_dict_installed, Toast.LENGTH_SHORT).show()
                }
            } catch (e: AnjiException) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(
                        this@SettingsActivity,
                        getString(R.string.toast_error_code, e.errorCode.code),
                        Toast.LENGTH_LONG,
                    ).show()
                }
            }
        }
    }

    // --- Section 5: Plugins (DeepSeek) ---

    private fun buildDeepSeekCard(): View = makeCard(getString(R.string.section_deepseek)) { box ->
        box.addView(makeSwitchRow(getString(R.string.label_deepseek_enable), settings.deepSeek.enabled) { checked ->
            updateSettings { it.copy(deepSeek = it.deepSeek.copy(enabled = checked)) }
        })

        val urlInput = EditText(this).apply {
            hint = getString(R.string.hint_server_url)
            setText(settings.deepSeek.serverUrl)
            inputType = InputType.TYPE_TEXT_VARIATION_URI
        }
        val keyInput = EditText(this).apply {
            hint = getString(R.string.hint_api_key)
            setText(settings.deepSeek.apiKey)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val modelInput = EditText(this).apply {
            hint = getString(R.string.hint_model)
            setText(settings.deepSeek.model)
        }
        box.addView(urlInput)
        box.addView(keyInput)
        box.addView(modelInput)

        box.addView(Button(this).apply {
            text = getString(R.string.btn_save_connection)
            setOnClickListener {
                updateSettings {
                    it.copy(
                        deepSeek = it.deepSeek.copy(
                            serverUrl = urlInput.text?.toString()?.trim().orEmpty(),
                            apiKey = keyInput.text?.toString()?.trim().orEmpty(),
                            model = modelInput.text?.toString()?.trim().orEmpty(),
                        )
                    )
                }
                Toast.makeText(this@SettingsActivity, R.string.toast_saved, Toast.LENGTH_SHORT).show()
            }
        })

        box.addView(TextView(this).apply {
            text = getString(R.string.label_presets_hint)
            setPadding(0, dp(10), 0, dp(4))
        })

        presetsListContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(presetsListContainer)
        refreshPresetsList()

        box.addView(Button(this).apply {
            text = getString(R.string.btn_add_preset)
            setOnClickListener { showPresetEditorDialog(existing = null) }
        })
    }

    private fun refreshPresetsList() {
        val container = presetsListContainer ?: return
        container.removeAllViews()
        val presets = settings.deepSeek.presets
        if (presets.isEmpty()) {
            container.addView(TextView(this).apply {
                text = getString(R.string.label_presets_empty)
                setPadding(0, dp(4), 0, dp(6))
            })
            return
        }
        for (preset in presets) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(4), 0, dp(4))
            }
            row.addView(TextView(this).apply {
                text = preset.name
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(Button(this).apply {
                text = getString(R.string.btn_edit)
                setOnClickListener { showPresetEditorDialog(existing = preset) }
            })
            row.addView(Button(this).apply {
                text = getString(R.string.btn_delete)
                setOnClickListener {
                    updateSettings { s ->
                        s.copy(deepSeek = s.deepSeek.copy(presets = s.deepSeek.presets.filterNot { it.id == preset.id }))
                    }
                    refreshPresetsList()
                }
            })
            container.addView(row)
        }
    }

    private fun showPresetEditorDialog(existing: PromptPreset?) {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = dp(16)
            setPadding(p, p, p, p)
        }
        val nameInput = EditText(this).apply {
            hint = getString(R.string.hint_preset_name)
            setText(existing?.name.orEmpty())
        }
        val promptInput = EditText(this).apply {
            hint = getString(R.string.hint_preset_prompt)
            minLines = 3
            setText(existing?.prompt.orEmpty())
        }
        layout.addView(nameInput)
        layout.addView(promptInput)

        AlertDialog.Builder(this)
            .setTitle(if (existing == null) R.string.btn_add_preset else R.string.btn_edit)
            .setView(layout)
            .setPositiveButton(R.string.btn_save) { _, _ ->
                val name = nameInput.text?.toString()?.trim().orEmpty()
                val prompt = promptInput.text?.toString()?.trim().orEmpty()
                if (name.isEmpty() || prompt.isEmpty()) return@setPositiveButton
                val updated = PromptPreset(
                    id = existing?.id ?: UUID.randomUUID().toString(),
                    name = name,
                    prompt = prompt,
                )
                updateSettings { s ->
                    val list = s.deepSeek.presets.toMutableList()
                    val idx = list.indexOfFirst { it.id == updated.id }
                    if (idx >= 0) list[idx] = updated else list.add(updated)
                    s.copy(deepSeek = s.deepSeek.copy(presets = list))
                }
                refreshPresetsList()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // --- Helpers ---

    private fun applyThemeMode(mode: AppThemeMode) {
        val nightMode = when (mode) {
            AppThemeMode.SYSTEM -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            AppThemeMode.LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
            AppThemeMode.DARK -> AppCompatDelegate.MODE_NIGHT_YES
        }
        AppCompatDelegate.setDefaultNightMode(nightMode)
    }

    private fun applyAppLanguage(mode: AppLanguageMode) {
        val locales = when (mode) {
            AppLanguageMode.SYSTEM -> LocaleListCompat.getEmptyLocaleList()
            AppLanguageMode.EN -> LocaleListCompat.forLanguageTags("en")
            AppLanguageMode.RU -> LocaleListCompat.forLanguageTags("ru")
        }
        AppCompatDelegate.setApplicationLocales(locales)
    }

    private fun updateSettings(transform: (KeyboardSettings) -> KeyboardSettings) {
        settings = transform(settings)
        preferences.saveSettings(settings)
    }

    private fun makeCard(titleText: String, populate: (LinearLayout) -> Unit): View {
        val card = MaterialCardView(this).apply {
            radius = dp(12).toFloat()
            cardElevation = dp(2).toFloat()
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(14) }
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = dp(14)
            setPadding(p, p, p, p)
        }
        box.addView(TextView(this).apply {
            text = titleText
            textSize = 17f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 0, 0, dp(8))
        })
        populate(box)
        card.addView(box)
        return card
    }

    private fun makeSwitchRow(label: String, initial: Boolean, onChange: (Boolean) -> Unit): View {
        return SwitchCompat(this).apply {
            text = label
            isChecked = initial
            setPadding(0, dp(6), 0, dp(6))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            setOnCheckedChangeListener { _, isChecked -> onChange(isChecked) }
        }
    }

    private fun makeSliderRow(
        label: String,
        initialPercent: Int,
        onChanged: (Int) -> Unit,
        onReleasePreview: (Int) -> Unit,
    ): View {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(4), 0, dp(8))
        }
        val valueText = TextView(this).apply {
            text = "$label: ${initialPercent.coerceIn(0, 100)}%"
            textSize = 14f
        }
        val seekBar = SeekBar(this).apply {
            max = 100
            progress = initialPercent.coerceIn(0, 100)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    valueText.text = "$label: $progress%"
                    if (fromUser) onChanged(progress)
                }
                override fun onStartTrackingTouch(sb: SeekBar?) = Unit
                override fun onStopTrackingTouch(sb: SeekBar?) {
                    onReleasePreview(sb?.progress ?: progress)
                }
            })
        }
        container.addView(valueText)
        container.addView(seekBar)
        return container
    }

    private fun makeSpinnerRow(
        label: String,
        options: List<String>,
        initialIndex: Int,
        onSelected: (Int) -> Unit,
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(4))
        }
        row.addView(TextView(this).apply {
            text = label
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        var firstCallback = true
        val spinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@SettingsActivity, android.R.layout.simple_spinner_dropdown_item, options)
            setSelection(initialIndex.coerceIn(0, options.lastIndex))
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                    if (firstCallback) {
                        firstCallback = false
                        return
                    }
                    onSelected(position)
                }
                override fun onNothingSelected(parent: AdapterView<*>?) = Unit
            }
        }
        row.addView(spinner)
        return row
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
