package com.yrmuq.anji.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

class SettingsActivity : AppCompatActivity() {

    private lateinit var preferences: AnjiPreferences
    private lateinit var dictRepo: DictionaryRepository
    private var settings = KeyboardSettings()
    private var personalDict = PersonalDictionary()
    private var pendingImportLocale = "ru"

    private lateinit var setupStatusText: TextView
    private lateinit var personalListContainer: LinearLayout
    private lateinit var personalSearchInput: EditText
    private lateinit var dictListContainer: LinearLayout
    private lateinit var presetsListContainer: LinearLayout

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
        settings = runCatching { preferences.loadSettings() }.getOrDefault(KeyboardSettings())
        applyThemeMode(settings.themeMode)
        applyAppLanguage(settings.appLanguage)
        if (settings.dynamicColorEnabled) {
            DynamicColors.applyToActivityIfAvailable(this)
        }

        super.onCreate(savedInstanceState)
        title = getString(R.string.app_name)
        personalDict = runCatching { preferences.loadPersonalDictionary() }.getOrDefault(PersonalDictionary())

        val root = ScrollView(this).apply {
            clipToPadding = false
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(16)
            setPadding(pad, pad, pad, pad)
        }
        root.addView(content)

        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or
                    WindowInsetsCompat.Type.displayCutout() or
                    WindowInsetsCompat.Type.ime()
            )
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        content.addView(buildSetupCard())
        content.addView(buildTypingCard())
        content.addView(buildPersonalDictionaryCard())
        content.addView(buildDictionariesCard())
        content.addView(buildDeepSeekCard())
        content.addView(buildAppearanceCard())

        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        refreshSetupStatus()
    }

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

        box.addView(EditText(this).apply {
            hint = getString(R.string.hint_test_input)
            minLines = 2
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10) }
        })
    }

    private fun refreshSetupStatus() {
        if (!::setupStatusText.isInitialized) return
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
        val isEnabled = imm?.enabledInputMethodList?.any { it.packageName == packageName } == true
        val currentDefault = runCatching {
            Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        }.getOrNull().orEmpty()
        val isActive = currentDefault.startsWith("$packageName/")

        setupStatusText.text = when {
            isEnabled && isActive -> getString(R.string.status_ime_active)
            isEnabled -> getString(R.string.status_ime_enabled_not_selected)
            else -> getString(R.string.status_ime_not_enabled)
        }
    }

    private fun buildTypingCard(): View = makeCard(getString(R.string.section_typing)) { box ->
        // Aggressiveness spinner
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
        box.addView(makeSpinnerRow(getString(R.string.label_aggressiveness), aggLabels, aggValues.indexOf(settings.aggressiveness)) { idx ->
            updateSettings { it.copy(aggressiveness = aggValues[idx]) }
        })

        // Keyboard height spinner
        val heightLabels = listOf(
            getString(R.string.height_compact),
            getString(R.string.height_normal),
            getString(R.string.height_tall),
        )
        val heightValues = listOf(KeyboardHeightMode.COMPACT, KeyboardHeightMode.NORMAL, KeyboardHeightMode.TALL)
        box.addView(makeSpinnerRow(getString(R.string.label_height), heightLabels, heightValues.indexOf(settings.heightMode)) { idx ->
            updateSettings { it.copy(heightMode = heightValues[idx]) }
        })

        box.addView(makeSwitchRow(getString(R.string.label_double_space), settings.doubleSpacePeriod) { checked ->
            updateSettings { it.copy(doubleSpacePeriod = checked) }
        })
        box.addView(makeSwitchRow(getString(R.string.label_vibration), settings.vibrationEnabled) { checked ->
            updateSettings { it.copy(vibrationEnabled = checked) }
        })
        box.addView(makeSwitchRow(getString(R.string.label_sound), settings.soundEnabled) { checked ->
            updateSettings { it.copy(soundEnabled = checked) }
        })
        box.addView(makeSwitchRow(getString(R.string.label_key_popup), settings.keyPopupEnabled) { checked ->
            updateSettings { it.copy(keyPopupEnabled = checked) }
        })

        box.addView(Button(this).apply {
            text = getString(R.string.btn_reset_touch_profile)
            setOnClickListener {
                val empty = AdaptiveTouchProfile()
                runCatching { preferences.saveAdaptiveTouchProfile(empty) }
                Toast.makeText(this@SettingsActivity, R.string.toast_touch_reset, Toast.LENGTH_SHORT).show()
            }
        })
    }

    private fun buildPersonalDictionaryCard(): View = makeCard(getString(R.string.section_personal_dict)) { box ->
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

        personalListContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(personalListContainer)
        refreshPersonalList()
    }

    private fun refreshPersonalList() {
        personalListContainer.removeAllViews()
        val query = personalSearchInput.text?.toString()?.trim().orEmpty().lowercase()
        val words = personalDict.allWords().filter {
            query.isEmpty() || it.word.lowercase().contains(query)
        }
        if (words.isEmpty()) {
            personalListContainer.addView(TextView(this).apply {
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
            personalListContainer.addView(row)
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

    private fun refreshInstalledDicts() {
        dictListContainer.removeAllViews()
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
            dictListContainer.addView(row)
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
        presetsListContainer.removeAllViews()
        val presets = settings.deepSeek.presets
        if (presets.isEmpty()) {
            presetsListContainer.addView(TextView(this).apply {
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
            presetsListContainer.addView(row)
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

    private fun buildAppearanceCard(): View = makeCard(getString(R.string.section_appearance)) { box ->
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

    // --- UI Builders ---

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
            setTypeface(typeface, android.graphics.Typeface.BOLD)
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
