package com.yrmuq.anji.ui

import android.content.ComponentName
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextPaint
import android.text.TextWatcher
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.animation.PathInterpolator
import android.view.inputmethod.InputMethodManager
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import com.yrmuq.anji.R
import com.yrmuq.anji.core.errors.AnjiErrorCode
import com.yrmuq.anji.core.errors.AnjiException
import com.yrmuq.anji.core.layout.KeyAction
import com.yrmuq.anji.core.personal.PersonalDictionary
import com.yrmuq.anji.core.plugin.PromptPreset
import com.yrmuq.anji.core.typing.AdaptiveTouchProfile
import com.yrmuq.anji.core.typing.WordReplacementRule
import com.yrmuq.anji.data.AnjiBackup
import com.yrmuq.anji.data.AnjiPreferences
import com.yrmuq.anji.data.BackupSection
import com.yrmuq.anji.data.AppLanguageMode
import com.yrmuq.anji.data.AppThemeMode
import com.yrmuq.anji.data.DictionaryRepository
import com.yrmuq.anji.data.KeyboardSettings
import com.yrmuq.anji.data.UpdateCheckResult
import com.yrmuq.anji.data.UpdateChecker
import com.yrmuq.anji.ime.KeySoundEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

private enum class SettingsScreen {
    MAIN,
    PERSONAL_DICTIONARY,
    PROMPT_PRESETS,
    WORD_REPLACEMENTS,
}

class SettingsActivity : AppCompatActivity() {

    companion object {
        private const val STATE_EXPORT = "anji_export_sections"
        private const val STATE_SCREEN = "anji_settings_screen"
        private const val STATE_DS_EDITING = "anji_ds_editing"
        private const val REPOSITORY_URL = "https://github.com/yrmuq/anji"
    }

    private lateinit var preferences: AnjiPreferences
    private lateinit var dictRepo: DictionaryRepository
    private lateinit var previewSoundEngine: KeySoundEngine
    private var settings = KeyboardSettings()
    private var personalDict = PersonalDictionary()
    private var currentScreen = SettingsScreen.MAIN
    private var palette: AnjiUiPalette = AnjiUiPalette.DARK_FIXED

    private var lastKnownEnabled: Boolean? = null
    private var updateCheckResult: UpdateCheckResult = UpdateCheckResult.UpToDate
    private var versionBadgeView: AnjiVersionBadgeView? = null
    private var versionStatusRow: LinearLayout? = null

    private lateinit var screenHost: FrameLayout
    private lateinit var mainScroll: ScrollView
    private lateinit var mainContainer: LinearLayout
    private var subScreenOverlayScroll: ScrollView? = null
    private var lastInsets = androidx.core.graphics.Insets.NONE

    private var deepSeekConnectionContainer: LinearLayout? = null
    private var deepSeekEditingConnection = false
    private var personalListContainer: LinearLayout? = null
    private var personalSearchInput: EditText? = null
    private var dictListContainer: LinearLayout? = null
    private var presetsListContainer: LinearLayout? = null
    private var wordReplacementsListContainer: LinearLayout? = null

    private val slideInterpolator = PathInterpolator(0.22f, 1f, 0.36f, 1f)

    // Enabled strictly while inside a nested sub-screen so system swipe-back returns to Main Settings
    // instead of minimizing the app, while Main Settings still lets Android handle normal back-to-home.
    private val subScreenBackCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackProgressed(backEvent: BackEventCompat) {
            val overlay = subScreenOverlayScroll ?: return
            val w = screenHost.width.takeIf { it > 0 }?.toFloat() ?: resources.displayMetrics.widthPixels.toFloat()
            val progress = backEvent.progress.coerceIn(0f, 1f)
            overlay.translationX = w * progress * 0.42f
            mainScroll.translationX = -w * 0.22f * (1f - progress * 0.6f)
            mainScroll.alpha = 0.6f + 0.4f * (progress * 0.6f)
        }

        override fun handleOnBackCancelled() {
            val overlay = subScreenOverlayScroll ?: return
            val w = screenHost.width.takeIf { it > 0 }?.toFloat() ?: resources.displayMetrics.widthPixels.toFloat()
            overlay.animate()
                .translationX(0f)
                .setDuration(180L)
                .setInterpolator(slideInterpolator)
                .start()
            mainScroll.animate()
                .translationX(-w * 0.22f)
                .alpha(0.6f)
                .setDuration(180L)
                .setInterpolator(slideInterpolator)
                .start()
        }

        override fun handleOnBackPressed() {
            if (currentScreen != SettingsScreen.MAIN) {
                closeSubScreen(animated = true)
            } else {
                isEnabled = false
            }
        }
    }

    private var pendingExport = emptySet<BackupSection>()

    private val exportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        val selected = pendingExport
        pendingExport = emptySet()
        if (uri != null && selected.isNotEmpty()) {
            backupTask(AnjiErrorCode.BACKUP_EXPORT, {
                val data = preferences.snapshot(selected).encode()
                checkNotNull(contentResolver.openOutputStream(uri, "wt")).use { it.write(data) }
            }) {
                Toast.makeText(this, R.string.toast_backup_exported, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private val importLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            backupTask(AnjiErrorCode.BACKUP_IMPORT, {
                checkNotNull(contentResolver.openInputStream(uri)).use { AnjiBackup.read(it) }
            }) { showBackupDialog(it) }
        }
    }

    private fun <T> backupTask(error: AnjiErrorCode, task: () -> T, done: (T) -> Unit) {
        lifecycleScope.launch {
            val result = try {
                withContext(Dispatchers.IO) { task() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val code = (e as? AnjiException)?.errorCode ?: error
                val message = when (code) {
                    AnjiErrorCode.BACKUP_FORMAT -> R.string.backup_invalid
                    AnjiErrorCode.BACKUP_SIZE -> R.string.backup_too_large
                    AnjiErrorCode.BACKUP_EXPORT -> R.string.backup_write_failed
                    AnjiErrorCode.BACKUP_IMPORT -> R.string.backup_read_failed
                    else -> R.string.backup_restore_failed
                }
                Toast.makeText(this@SettingsActivity, getString(message, code.code), Toast.LENGTH_LONG).show()
                return@launch
            }
            done(result)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        preferences = AnjiPreferences(this)
        dictRepo = DictionaryRepository(this)
        previewSoundEngine = KeySoundEngine(this).apply { warmUp() }
        settings = runCatching { preferences.loadSettings() }.getOrDefault(KeyboardSettings())
        applyThemeMode(settings.themeMode)
        applyAppLanguage(settings.appLanguage)

        super.onCreate(savedInstanceState)
        supportActionBar?.hide()

        palette = resolveUiPalette()
        applyWindowChrome()

        personalDict = runCatching { preferences.loadPersonalDictionary() }.getOrDefault(PersonalDictionary())
        savedInstanceState?.getStringArray(STATE_EXPORT)?.let { keys ->
            pendingExport = BackupSection.entries.filterTo(mutableSetOf()) { it.key in keys }
        }
        savedInstanceState?.getString(STATE_SCREEN)?.let { saved ->
            currentScreen = runCatching { SettingsScreen.valueOf(saved) }.getOrDefault(SettingsScreen.MAIN)
        }
        deepSeekEditingConnection = savedInstanceState?.getBoolean(
            STATE_DS_EDITING,
            !settings.deepSeek.hasConnectionDetails,
        ) ?: !settings.deepSeek.hasConnectionDetails

        screenHost = FrameLayout(this).apply {
            setBackgroundColor(palette.bg)
        }
        mainScroll = ScrollView(this).apply {
            clipToPadding = false
            setBackgroundColor(palette.bg)
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
        }
        mainContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(16)
            setPadding(pad, pad, pad, dp(24))
        }
        mainScroll.addView(mainContainer)
        screenHost.addView(mainScroll)

        ViewCompat.setOnApplyWindowInsetsListener(screenHost) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or
                    WindowInsetsCompat.Type.displayCutout() or
                    WindowInsetsCompat.Type.ime()
            )
            lastInsets = bars
            mainScroll.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            subScreenOverlayScroll?.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        onBackPressedDispatcher.addCallback(this, subScreenBackCallback)

        setContentView(screenHost)
        renderMainPage()
        if (currentScreen != SettingsScreen.MAIN) {
            openSubScreen(currentScreen, animated = false)
        }
        checkForAppUpdateAsync()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putStringArray(STATE_EXPORT, pendingExport.map { it.key }.toTypedArray())
        outState.putString(STATE_SCREEN, currentScreen.name)
        outState.putBoolean(STATE_DS_EDITING, deepSeekEditingConnection)
    }

    override fun onResume() {
        super.onResume()
        personalDict = runCatching { preferences.loadPersonalDictionary() }.getOrDefault(personalDict)
        subScreenBackCallback.isEnabled = currentScreen != SettingsScreen.MAIN
        val enabledNow = isKeyboardEnabled()
        if (lastKnownEnabled != null && lastKnownEnabled != enabledNow) {
            renderMainPage()
        }
        refreshPersonalList()
        refreshPresetsList()
        refreshWordReplacementsList()
    }

    override fun onDestroy() {
        previewSoundEngine.release()
        super.onDestroy()
    }

    private fun resolveUiPalette(): AnjiUiPalette {
        val isDark = when (settings.themeMode) {
            AppThemeMode.LIGHT -> false
            AppThemeMode.DARK -> true
            AppThemeMode.SYSTEM -> {
                val mask = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
                mask == Configuration.UI_MODE_NIGHT_YES
            }
        }
        return AnjiUiPalette.resolve(this, isDark = isDark, dynamicColor = settings.dynamicColorEnabled)
    }

    private fun applyWindowChrome() {
        window?.let { win ->
            win.setBackgroundDrawable(ColorDrawable(palette.bg))
            @Suppress("DEPRECATION")
            win.statusBarColor = palette.bg
            @Suppress("DEPRECATION")
            win.navigationBarColor = palette.bg
            val controller = WindowCompat.getInsetsController(win, win.decorView)
            controller.isAppearanceLightStatusBars = !palette.isDark
            controller.isAppearanceLightNavigationBars = !palette.isDark
        }
    }

    // --- Slide Navigation (Right-to-Left open, Left-to-Right return) ---

    private fun openSubScreen(screen: SettingsScreen, animated: Boolean) {
        if (screen == SettingsScreen.MAIN) return
        subScreenOverlayScroll?.let { screenHost.removeView(it) }
        personalListContainer = null
        personalSearchInput = null
        presetsListContainer = null
        wordReplacementsListContainer = null
        currentScreen = screen
        subScreenBackCallback.isEnabled = true

        val overlayScroll = ScrollView(this).apply {
            clipToPadding = false
            setBackgroundColor(palette.bg)
            setPadding(lastInsets.left, lastInsets.top, lastInsets.right, lastInsets.bottom)
            isClickable = true
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
        }
        val overlayContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = dp(16)
            setPadding(pad, pad, pad, dp(24))
        }
        when (screen) {
            SettingsScreen.PERSONAL_DICTIONARY -> populatePersonalDictionaryContent(overlayContent)
            SettingsScreen.PROMPT_PRESETS -> populatePromptPresetsContent(overlayContent)
            SettingsScreen.WORD_REPLACEMENTS -> populateWordReplacementsContent(overlayContent)
            SettingsScreen.MAIN -> Unit
        }
        overlayScroll.addView(overlayContent)
        subScreenOverlayScroll = overlayScroll
        screenHost.addView(overlayScroll)

        if (!animated) {
            mainScroll.translationX = -resources.displayMetrics.widthPixels * 0.22f
            mainScroll.alpha = 0.6f
            overlayScroll.translationX = 0f
            return
        }

        val w = screenHost.width.takeIf { it > 0 }?.toFloat() ?: resources.displayMetrics.widthPixels.toFloat()
        overlayScroll.translationX = w
        overlayScroll.animate()
            .translationX(0f)
            .setDuration(260L)
            .setInterpolator(slideInterpolator)
            .start()
        mainScroll.animate()
            .translationX(-w * 0.22f)
            .alpha(0.6f)
            .setDuration(260L)
            .setInterpolator(slideInterpolator)
            .start()
    }

    private fun closeSubScreen(animated: Boolean) {
        val overlay = subScreenOverlayScroll
        currentScreen = SettingsScreen.MAIN
        subScreenBackCallback.isEnabled = false
        personalListContainer = null
        personalSearchInput = null
        presetsListContainer = null
        wordReplacementsListContainer = null
        if (overlay == null) {
            mainScroll.translationX = 0f
            mainScroll.alpha = 1f
            return
        }
        if (!animated) {
            screenHost.removeView(overlay)
            subScreenOverlayScroll = null
            mainScroll.translationX = 0f
            mainScroll.alpha = 1f
            return
        }
        val w = screenHost.width.takeIf { it > 0 }?.toFloat() ?: resources.displayMetrics.widthPixels.toFloat()
        mainScroll.animate()
            .translationX(0f)
            .alpha(1f)
            .setDuration(240L)
            .setInterpolator(slideInterpolator)
            .start()
        overlay.animate()
            .translationX(w)
            .setDuration(240L)
            .setInterpolator(slideInterpolator)
            .withEndAction {
                screenHost.removeView(overlay)
                if (subScreenOverlayScroll === overlay) {
                    subScreenOverlayScroll = null
                }
            }
            .start()
    }

    // --- Main Single-Page Settings ---

    private fun renderMainPage() {
        mainContainer.removeAllViews()
        deepSeekConnectionContainer = null
        dictListContainer = null
        versionBadgeView = null
        versionStatusRow = null

        val enabled = isKeyboardEnabled()
        lastKnownEnabled = enabled

        if (!enabled) {
            mainContainer.addView(buildEnableCard())
        }

        mainContainer.addView(buildAppearanceCard())
        mainContainer.addView(buildSoundHapticsCard())
        mainContainer.addView(buildTypingCard())
        mainContainer.addView(buildDictionariesCard())
        mainContainer.addView(buildPluginsCard())
        mainContainer.addView(buildDataCard())
        mainContainer.addView(buildAboutCard())
    }

    // --- Top Block: Connection (shown only while Anji is not yet enabled) ---

    private fun buildEnableCard(): View = AnjiUiComponents.makeCard(this, palette, getString(R.string.section_setup)) { box ->
        box.addView(
            AnjiUiComponents.makePillButton(
                context = this,
                palette = palette,
                label = getString(R.string.btn_enable_ime),
                variant = PillButtonVariant.PRIMARY,
            ) {
                startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                )
            }
        )
    }

    private fun bindVersionCardClick() {
        val row = versionStatusRow ?: return
        val badge = versionBadgeView ?: return
        when (val res = updateCheckResult) {
            is UpdateCheckResult.UpdateAvailable -> {
                badge.badgeState = VersionBadgeState.UPDATE_AVAILABLE
                badge.contentDescription = getString(R.string.cd_update_available)
                val openReleases = View.OnClickListener {
                    runCatching {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(res.releasesUrl)))
                    }
                }
                row.isClickable = true
                row.setOnClickListener(openReleases)
                badge.setOnClickListener(openReleases)
            }
            UpdateCheckResult.UpToDate -> {
                badge.badgeState = VersionBadgeState.UP_TO_DATE
                badge.contentDescription = getString(R.string.cd_up_to_date)
                row.isClickable = false
                row.setOnClickListener(null)
                badge.setOnClickListener(null)
            }
        }
    }

    private fun checkForAppUpdateAsync() {
        val currentVersion = currentAppVersionName()
        lifecycleScope.launch(Dispatchers.IO) {
            val result = UpdateChecker.checkLatestRelease(currentVersion)
            withContext(Dispatchers.Main) {
                updateCheckResult = result
                bindVersionCardClick()
            }
        }
    }

    private fun currentAppVersionName(): String {
        val raw = runCatching {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(packageName, 0).versionName
        }.getOrNull().orEmpty().ifBlank { "0.0.0" }
        return UpdateChecker.normalizeVersion(raw)
    }

    private fun isKeyboardEnabled(): Boolean {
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
        val activeViaImm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            runCatching {
                val cur = imm?.currentInputMethodInfo
                cur?.packageName == packageName || cur?.id?.startsWith("$packageName/") == true
            }.getOrDefault(false)
        } else {
            false
        }
        return enabledViaImm || enabledViaSecure || activeViaImm
    }

    // --- Section: Appearance (Order: Language -> Theme -> Material You) ---

    private fun buildAppearanceCard(): View = AnjiUiComponents.makeCard(this, palette, getString(R.string.cat_appearance)) { box ->
        val langLabels = listOf(
            getString(R.string.lang_system),
            "English",
            "Русский",
        )
        val langValues = listOf(AppLanguageMode.SYSTEM, AppLanguageMode.EN, AppLanguageMode.RU)
        box.addView(
            makeDropdownRow(
                label = getString(R.string.label_app_language),
                options = langLabels,
                initialIndex = langValues.indexOf(settings.appLanguage),
            ) { idx ->
                val mode = langValues[idx]
                if (mode != settings.appLanguage) {
                    updateSettings { it.copy(appLanguage = mode) }
                    applyAppLanguage(mode)
                }
            }
        )

        val themeLabels = listOf(
            getString(R.string.theme_system),
            getString(R.string.theme_light),
            getString(R.string.theme_dark),
        )
        val themeValues = listOf(AppThemeMode.SYSTEM, AppThemeMode.LIGHT, AppThemeMode.DARK)
        box.addView(
            makeDropdownRow(
                label = getString(R.string.label_theme),
                options = themeLabels,
                initialIndex = themeValues.indexOf(settings.themeMode),
            ) { idx ->
                val mode = themeValues[idx]
                if (mode != settings.themeMode) {
                    updateSettings { it.copy(themeMode = mode) }
                    applyThemeMode(mode)
                    recreate()
                }
            }
        )

        box.addView(makeSwitchRow(getString(R.string.label_material_you), settings.dynamicColorEnabled) { checked ->
            if (checked != settings.dynamicColorEnabled) {
                updateSettings { it.copy(dynamicColorEnabled = checked) }
                recreate()
            }
        })
    }

    // --- Section: Sound & Vibration ---

    private fun buildSoundHapticsCard(): View = AnjiUiComponents.makeCard(this, palette, getString(R.string.cat_sound_haptics)) { box ->
        box.addView(makeSwitchRow(getString(R.string.label_vibration), settings.vibrationEnabled) { checked ->
            updateSettings { it.copy(vibrationEnabled = checked) }
        })
        box.addView(
            AnjiCapsuleSlider(
                context = this,
                palette = palette,
                label = getString(R.string.label_vibration_strength),
                initialPercent = settings.vibrationStrength.coerceIn(1, 100),
                minPercent = 1,
                onChanged = { pct -> updateSettings { it.copy(vibrationStrength = pct.coerceIn(1, 100)) } },
                onReleasePreview = { pct -> triggerPreviewVibration(pct) },
            )
        )

        box.addView(makeSwitchRow(getString(R.string.label_sound), settings.soundEnabled) { checked ->
            updateSettings { it.copy(soundEnabled = checked) }
        })
        box.addView(
            AnjiCapsuleSlider(
                context = this,
                palette = palette,
                label = getString(R.string.label_sound_volume),
                initialPercent = settings.soundVolume,
                minPercent = 0,
                onChanged = { pct -> updateSettings { it.copy(soundVolume = pct) } },
                onReleasePreview = { pct ->
                    previewSoundEngine.playKeypress(
                        volumePercent = pct,
                        action = KeyAction.CHARACTER,
                        keyXRatio = 0.5f,
                    )
                },
            )
        )
    }

    private fun triggerPreviewVibration(visualPercent: Int) {
        val visual = visualPercent.coerceIn(1, 100)
        // Visual 1..100% maps smoothly to physical 1..30%
        val physical = 1 + ((visual - 1) * 29) / 99
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (getSystemService(VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(VIBRATOR_SERVICE) as? Vibrator
            }
            val durationMs = (6L + (physical * 24L) / 100L).coerceIn(6L, 14L)
            val amplitude = (15 + (physical * 215) / 100).coerceIn(1, 80)
            vibrator?.vibrate(VibrationEffect.createOneShot(durationMs, amplitude))
        }
    }

    // --- Section: Typing ---

    private fun buildTypingCard(): View = AnjiUiComponents.makeCard(this, palette, getString(R.string.section_typing)) { box ->
        box.addView(
            AnjiUiComponents.makePillButton(
                context = this,
                palette = palette,
                label = getString(R.string.section_word_replacements),
                variant = PillButtonVariant.SECONDARY,
            ) {
                openSubScreen(SettingsScreen.WORD_REPLACEMENTS, animated = true)
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp(8) }
            }
        )
        box.addView(
            AnjiUiComponents.makePillButton(
                context = this,
                palette = palette,
                label = getString(R.string.btn_reset_touch_profile),
                variant = PillButtonVariant.SECONDARY,
            ) {
                confirmResetTouchProfile()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                )
            }
        )
    }

    private fun confirmResetTouchProfile() {
        showStyledDialog(
            titleText = getString(R.string.btn_reset_touch_profile),
            positiveLabel = getString(R.string.btn_confirm_reset),
            positiveVariant = PillButtonVariant.DANGER,
            populateBody = { body ->
                body.addView(TextView(this).apply {
                    text = getString(R.string.dialog_reset_touch_confirm)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    setTextColor(palette.muted)
                })
            },
            onConfirm = {
                val empty = AdaptiveTouchProfile()
                try {
                    preferences.saveAdaptiveTouchProfile(empty)
                    Toast.makeText(this@SettingsActivity, R.string.toast_touch_reset, Toast.LENGTH_SHORT).show()
                } catch (e: AnjiException) {
                    Toast.makeText(this@SettingsActivity, getString(R.string.toast_error_code, e.errorCode.code), Toast.LENGTH_LONG).show()
                }
            },
        )
    }

    // --- Section: Dictionaries (Russian, English + My Dictionary button) ---

    private fun buildDictionariesCard(): View = AnjiUiComponents.makeCard(this, palette, getString(R.string.cat_dictionaries)) { box ->
        dictListContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(dictListContainer)
        refreshInstalledDicts()

        box.addView(
            AnjiUiComponents.makePillButton(
                context = this,
                palette = palette,
                label = getString(R.string.section_personal_dict),
                variant = PillButtonVariant.SECONDARY,
            ) {
                openSubScreen(SettingsScreen.PERSONAL_DICTIONARY, animated = true)
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(10) }
            }
        )
    }

    private fun refreshInstalledDicts() {
        val container = dictListContainer ?: return
        container.removeAllViews()
        val list = dictRepo.listInstalled()
        val formatter = SimpleDateFormat("dd.MM.yyyy", Locale.getDefault())
        for (info in list) {
            val dateLabel = if (info.updatedAtEpochSeconds > 0L) {
                getString(R.string.dict_updated_on, formatter.format(Date(info.updatedAtEpochSeconds * 1000L)))
            } else {
                getString(R.string.dict_updated_unknown)
            }
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(5), 0, dp(5))
            }
            row.addView(TextView(this).apply {
                text = info.displayTitle
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setTextColor(palette.text)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.addView(TextView(this).apply {
                text = dateLabel
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTextColor(palette.muted)
            })
            container.addView(row)
        }
    }

    // --- Section: Plugins (DeepSeek + Prompt Presets sub-screen) ---

    private fun buildPluginsCard(): View = AnjiUiComponents.makeCard(this, palette, getString(R.string.cat_plugins)) { box ->
        // Connection wrapper stays hidden while DeepSeek is disabled.
        val connSection = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (settings.deepSeek.enabled) View.VISIBLE else View.GONE
            setPadding(0, dp(6), 0, dp(8))
        }
        val fieldsBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val urlInput = AnjiUiComponents.makePillInput(
            context = this,
            palette = palette,
            hintText = getString(R.string.hint_server_url),
            initialText = settings.deepSeek.serverUrl,
            inputTypeFlags = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI,
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(8) }
        }
        val keyInput = AnjiUiComponents.makePillInput(
            context = this,
            palette = palette,
            hintText = getString(R.string.hint_api_key),
            initialText = settings.deepSeek.apiKey,
            inputTypeFlags = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD,
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(8) }
        }
        val modelInput = AnjiUiComponents.makePillInput(
            context = this,
            palette = palette,
            hintText = getString(R.string.hint_model),
            initialText = settings.deepSeek.model,
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(10) }
        }

        lateinit var editBtn: View
        fun syncConnectionMode() {
            fieldsBox.visibility = if (deepSeekEditingConnection) View.VISIBLE else View.GONE
            editBtn.visibility = if (deepSeekEditingConnection) View.GONE else View.VISIBLE
        }

        fieldsBox.addView(urlInput)
        fieldsBox.addView(keyInput)
        fieldsBox.addView(modelInput)
        fieldsBox.addView(
            AnjiUiComponents.makePillButton(
                context = this,
                palette = palette,
                label = getString(R.string.btn_save_connection),
                variant = PillButtonVariant.PRIMARY,
            ) {
                updateSettings {
                    it.copy(
                        deepSeek = it.deepSeek.copy(
                            serverUrl = urlInput.text?.toString()?.trim().orEmpty(),
                            apiKey = keyInput.text?.toString()?.trim().orEmpty(),
                            model = modelInput.text?.toString()?.trim().orEmpty(),
                        )
                    )
                }
                currentFocus?.let { focused ->
                    val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
                    imm?.hideSoftInputFromWindow(focused.windowToken, 0)
                    focused.clearFocus()
                }
                deepSeekEditingConnection = false
                syncConnectionMode()
                Toast.makeText(this@SettingsActivity, R.string.toast_saved, Toast.LENGTH_SHORT).show()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                )
            }
        )

        editBtn = AnjiUiComponents.makePillButton(
            context = this,
            palette = palette,
            label = getString(R.string.btn_edit_connection),
            variant = PillButtonVariant.SECONDARY,
        ) {
            urlInput.setText(settings.deepSeek.serverUrl)
            keyInput.setText(settings.deepSeek.apiKey)
            modelInput.setText(settings.deepSeek.model)
            deepSeekEditingConnection = true
            syncConnectionMode()
        }.apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }

        syncConnectionMode()
        connSection.addView(fieldsBox)
        connSection.addView(editBtn)
        deepSeekConnectionContainer = connSection

        box.addView(makeSwitchRow(getString(R.string.label_deepseek_enable), settings.deepSeek.enabled) { checked ->
            updateSettings { it.copy(deepSeek = it.deepSeek.copy(enabled = checked)) }
            if (checked && !settings.deepSeek.hasConnectionDetails) {
                deepSeekEditingConnection = true
                syncConnectionMode()
            }
            deepSeekConnectionContainer?.visibility = if (checked) View.VISIBLE else View.GONE
        })
        box.addView(connSection)

        // Prompt presets button opens dedicated sub-screen (available even while DeepSeek is off).
        box.addView(
            AnjiUiComponents.makePillButton(
                context = this,
                palette = palette,
                label = getString(R.string.section_prompt_presets),
                variant = PillButtonVariant.SECONDARY,
            ) {
                openSubScreen(SettingsScreen.PROMPT_PRESETS, animated = true)
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { topMargin = dp(6) }
            }
        )
    }

    private fun buildDataCard(): View = AnjiUiComponents.makeCard(this, palette, getString(R.string.cat_data)) { box ->
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fun button(label: Int, action: () -> Unit) {
            val view = AnjiUiComponents.makePillButton(this, palette, getString(label), PillButtonVariant.SECONDARY, action)
            row.addView(view, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (row.childCount > 0) marginStart = dp(10)
            })
        }
        button(R.string.btn_import) { importLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }
        button(R.string.btn_export) { showBackupDialog() }
        box.addView(row)
    }

    private fun showBackupDialog(backup: AnjiBackup? = null) {
        val available = backup?.sections ?: BackupSection.entries.toSet()
        val selected = available.toMutableSet()
        val boxes = mutableMapOf<BackupSection, CheckBox>()
        val warning = TextView(this).apply {
            setTextColor(palette.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(0, 0, 0, dp(8))
            setText(if (backup == null) R.string.backup_key_warning else R.string.backup_replace_warning)
        }
        fun choice(label: Int) = CheckBox(this).apply {
            setText(label)
            setTextColor(palette.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            minHeight = dp(48)
            buttonTintList = ColorStateList.valueOf(palette.accent)
            isChecked = true
        }
        val all = choice(R.string.backup_all)
        lateinit var confirm: TextView
        fun refresh() {
            confirm.isEnabled = selected.isNotEmpty()
            confirm.alpha = if (confirm.isEnabled) 1f else 0.45f
            all.isChecked = selected.size == available.size
            warning.visibility = if (backup != null || BackupSection.PLUGINS in selected) View.VISIBLE else View.GONE
        }
        confirm = showStyledDialog(
            titleText = getString(if (backup == null) R.string.backup_export_title else R.string.backup_import_title),
            positiveLabel = getString(if (backup == null) R.string.btn_export else R.string.btn_import),
            positiveVariant = if (backup == null) PillButtonVariant.PRIMARY else PillButtonVariant.DANGER,
            scrollBody = true,
            populateBody = { body ->
                body.addView(warning)
                if (available.size > 1) body.addView(all)
                for (section in available) {
                    val label = when (section) {
                        BackupSection.REPLACEMENTS -> R.string.backup_replacements
                        BackupSection.DICTIONARY -> R.string.backup_dictionary
                        BackupSection.PLUGINS -> R.string.backup_plugins
                        BackupSection.APP -> R.string.backup_app
                        BackupSection.TOUCH -> R.string.backup_touch
                        BackupSection.EMOJI -> R.string.backup_emoji
                    }
                    val box = choice(label)
                    box.setOnClickListener {
                        if (box.isChecked) selected.add(section) else selected.remove(section)
                        refresh()
                    }
                    boxes[section] = box
                    body.addView(box)
                }
                all.setOnClickListener {
                    selected.clear()
                    if (all.isChecked) selected.addAll(available)
                    boxes.values.forEach { it.isChecked = all.isChecked }
                    refresh()
                }
            },
            onConfirm = {
                if (backup == null) {
                    pendingExport = selected.toSet()
                    exportLauncher.launch("anji-backup.json")
                } else {
                    restoreBackup(backup, selected.toSet())
                }
            },
        )
        refresh()
    }

    private fun restoreBackup(backup: AnjiBackup, selected: Set<BackupSection>) {
        backupTask(AnjiErrorCode.BACKUP_RESTORE, { preferences.restore(backup, selected) }) { restored ->
            val previous = settings
            settings = restored
            if (BackupSection.PLUGINS in selected) deepSeekEditingConnection = !settings.deepSeek.hasConnectionDetails
            Toast.makeText(this, R.string.toast_backup_imported, Toast.LENGTH_SHORT).show()
            if (previous.appLanguage != settings.appLanguage) applyAppLanguage(settings.appLanguage)
            if (previous.themeMode != settings.themeMode) applyThemeMode(settings.themeMode)
            if (previous.dynamicColorEnabled != settings.dynamicColorEnabled || previous.themeMode != settings.themeMode) {
                recreate()
            } else {
                renderMainPage()
            }
        }
    }

    // --- Section: About (1/3 logo left, 2/3 text right) ---

    private fun buildAboutCard(): View = AnjiUiComponents.makeCard(this, palette, getString(R.string.section_about)) { box ->
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }

        // Strict 1/3 left column (logo centered at 75% width inside its third) + 2/3 right text column
        val logoSlot = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(12)
            }
        }
        logoSlot.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 0, 0.125f) })
        logoSlot.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_anji_about_logo)
            contentDescription = getString(R.string.app_name)
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 0.75f)
        })
        logoSlot.addView(View(this).apply { layoutParams = LinearLayout.LayoutParams(0, 0, 0.125f) })
        row.addView(logoSlot)

        val textCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 2f)
        }

        val namePrefix = getString(R.string.label_about_name_prefix).trimEnd()
        val appName = getString(R.string.app_name)
        val nameSpan = SpannableStringBuilder("$namePrefix ").apply {
            val start = length
            append(appName)
            setSpan(
                ForegroundColorSpan(palette.text),
                start,
                length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
            setSpan(
                android.text.style.StyleSpan(Typeface.BOLD),
                start,
                length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        textCol.addView(TextView(this).apply {
            text = nameSpan
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            setTextColor(palette.muted)
            setPadding(0, dp(2), 0, dp(6))
        })

        val repoPrefix = getString(R.string.label_about_repository).trimEnd()
        val githubWord = getString(R.string.label_about_github)
        val repoSpan = SpannableStringBuilder("$repoPrefix ").apply {
            val start = length
            append(githubWord)
            setSpan(
                object : ClickableSpan() {
                    override fun onClick(widget: View) {
                        runCatching {
                            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(REPOSITORY_URL)))
                        }
                    }

                    override fun updateDrawState(ds: TextPaint) {
                        ds.color = palette.accent
                        ds.isUnderlineText = true
                        ds.isFakeBoldText = true
                    }
                },
                start,
                length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        textCol.addView(TextView(this).apply {
            text = repoSpan
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            setTextColor(palette.muted)
            highlightColor = Color.TRANSPARENT
            movementMethod = LinkMovementMethod.getInstance()
            setPadding(0, dp(2), 0, dp(6))
        })

        val licensePrefix = getString(R.string.label_about_license_prefix).trimEnd()
        val licenseValue = getString(R.string.label_about_license_value)
        val licenseSpan = SpannableStringBuilder("$licensePrefix ").apply {
            val start = length
            append(licenseValue)
            setSpan(
                ForegroundColorSpan(palette.text),
                start,
                length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        textCol.addView(TextView(this).apply {
            text = licenseSpan
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            setTextColor(palette.muted)
            setPadding(0, dp(2), 0, dp(6))
        })

        val versionPrefix = getString(R.string.label_about_version_prefix).trimEnd()
        val versionStr = currentAppVersionName()
        val versionSpan = SpannableStringBuilder("$versionPrefix ").apply {
            val start = length
            append(versionStr)
            setSpan(
                ForegroundColorSpan(palette.text),
                start,
                length,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
            )
        }
        val versionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(2), 0, dp(2))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        versionRow.addView(TextView(this).apply {
            text = versionSpan
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            setTextColor(palette.muted)
            // Let the version wrap while reserving the badge's full width.
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
                1f,
            ).apply { marginEnd = dp(8) }
        })
        val badge = AnjiVersionBadgeView(
            context = this,
            palette = palette,
            initialState = if (updateCheckResult is UpdateCheckResult.UpdateAvailable) {
                VersionBadgeState.UPDATE_AVAILABLE
            } else {
                VersionBadgeState.UP_TO_DATE
            },
        ).apply {
            contentDescription = if (updateCheckResult is UpdateCheckResult.UpdateAvailable) {
                getString(R.string.cd_update_available)
            } else {
                getString(R.string.cd_up_to_date)
            }
        }
        versionBadgeView = badge
        versionStatusRow = versionRow
        versionRow.addView(badge)
        bindVersionCardClick()
        textCol.addView(versionRow)

        row.addView(textCol)
        box.addView(row)
    }

    // --- Dedicated Screen: Word Replacements (Add button on top, list below) ---

    private fun populateWordReplacementsContent(container: LinearLayout) {
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(14) }
        }
        header.addView(
            AnjiBackButton(this, palette) {
                closeSubScreen(animated = true)
            }.apply {
                contentDescription = getString(R.string.cd_back)
                layoutParams = LinearLayout.LayoutParams(dp(44), dp(40)).apply { marginEnd = dp(12) }
            }
        )
        header.addView(TextView(this).apply {
            text = getString(R.string.section_word_replacements)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.text)
        })
        container.addView(header)

        container.addView(
            AnjiUiComponents.makeCard(this, palette, heading = null) { box ->
                box.addView(
                    AnjiUiComponents.makePillButton(
                        context = this,
                        palette = palette,
                        label = getString(R.string.btn_add_replacement),
                        variant = PillButtonVariant.PRIMARY,
                    ) {
                        showWordReplacementEditorDialog(existing = null)
                    }.apply {
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        ).apply { bottomMargin = dp(12) }
                    }
                )
                wordReplacementsListContainer = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                }
                box.addView(wordReplacementsListContainer)
                refreshWordReplacementsList()
            }
        )
    }

    private fun refreshWordReplacementsList() {
        val container = wordReplacementsListContainer ?: return
        container.removeAllViews()
        val rules = settings.wordReplacements
        if (rules.isEmpty()) {
            container.addView(TextView(this).apply {
                text = getString(R.string.label_replacements_empty)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(palette.muted)
                setPadding(0, dp(2), 0, dp(6))
            })
            return
        }
        for (rule in rules) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(5), 0, dp(5))
            }
            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(8)
                }
            }
            textCol.addView(TextView(this).apply {
                text = rule.trigger
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(palette.text)
            })
            textCol.addView(TextView(this).apply {
                text = rule.replacement
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setTextColor(palette.muted)
                maxLines = 2
            })
            row.addView(textCol)
            row.addView(
                AnjiUiComponents.makePillButton(
                    context = this,
                    palette = palette,
                    label = getString(R.string.btn_edit),
                    variant = PillButtonVariant.SECONDARY,
                ) {
                    showWordReplacementEditorDialog(existing = rule)
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { marginEnd = dp(6) }
                }
            )
            row.addView(
                AnjiUiComponents.makePillButton(
                    context = this,
                    palette = palette,
                    label = getString(R.string.btn_delete),
                    variant = PillButtonVariant.DANGER,
                ) {
                    confirmDeleteWordReplacement(rule)
                }
            )
            container.addView(row)
        }
    }

    private fun confirmDeleteWordReplacement(rule: WordReplacementRule) {
        showStyledDialog(
            titleText = getString(R.string.btn_delete),
            positiveLabel = getString(R.string.btn_delete),
            positiveVariant = PillButtonVariant.DANGER,
            populateBody = { body ->
                body.addView(TextView(this).apply {
                    text = getString(R.string.dialog_delete_replacement_confirm, rule.trigger)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    setTextColor(palette.muted)
                })
            },
            onConfirm = {
                updateSettings { s ->
                    s.copy(wordReplacements = s.wordReplacements.filterNot { it.id == rule.id })
                }
                refreshWordReplacementsList()
            },
        )
    }

    private fun showWordReplacementEditorDialog(existing: WordReplacementRule?) {
        val triggerInput = AnjiUiComponents.makePillInput(
            context = this,
            palette = palette,
            hintText = getString(R.string.hint_replacement_trigger),
            initialText = existing?.trigger.orEmpty(),
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(10) }
        }
        val targetInput = AnjiUiComponents.makePillInput(
            context = this,
            palette = palette,
            hintText = getString(R.string.hint_replacement_target),
            initialText = existing?.replacement.orEmpty(),
            multiline = true,
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }

        showStyledDialog(
            titleText = getString(if (existing == null) R.string.btn_add_replacement else R.string.btn_edit),
            positiveLabel = getString(R.string.btn_save),
            positiveVariant = PillButtonVariant.PRIMARY,
            populateBody = { body ->
                body.addView(triggerInput)
                body.addView(targetInput)
            },
            onConfirm = {
                val trigger = triggerInput.text?.toString()?.trim().orEmpty()
                val replacement = targetInput.text?.toString()?.trim().orEmpty()
                if (trigger.isEmpty() || replacement.isEmpty()) return@showStyledDialog
                val updated = WordReplacementRule(
                    id = existing?.id ?: UUID.randomUUID().toString(),
                    trigger = trigger,
                    replacement = replacement,
                )
                updateSettings { s ->
                    val list = s.wordReplacements.toMutableList()
                    val idx = list.indexOfFirst { it.id == updated.id }
                    if (idx >= 0) list[idx] = updated else list.add(updated)
                    s.copy(wordReplacements = list)
                }
                refreshWordReplacementsList()
            },
        )
    }

    // --- Dedicated Screen: Prompt Presets (Add button on top, list below) ---

    private fun populatePromptPresetsContent(container: LinearLayout) {
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(14) }
        }
        header.addView(
            AnjiBackButton(this, palette) {
                closeSubScreen(animated = true)
            }.apply {
                contentDescription = getString(R.string.cd_back)
                layoutParams = LinearLayout.LayoutParams(dp(44), dp(40)).apply { marginEnd = dp(12) }
            }
        )
        header.addView(TextView(this).apply {
            text = getString(R.string.section_prompt_presets)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.text)
        })
        container.addView(header)

        container.addView(
            AnjiUiComponents.makeCard(this, palette, heading = null) { box ->
                box.addView(
                    AnjiUiComponents.makePillButton(
                        context = this,
                        palette = palette,
                        label = getString(R.string.btn_add_preset),
                        variant = PillButtonVariant.PRIMARY,
                    ) {
                        showPresetEditorDialog(existing = null)
                    }.apply {
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                        ).apply { bottomMargin = dp(12) }
                    }
                )
                presetsListContainer = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                }
                box.addView(presetsListContainer)
                refreshPresetsList()
            }
        )
    }

    private fun refreshPresetsList() {
        val container = presetsListContainer ?: return
        container.removeAllViews()
        val presets = settings.deepSeek.presets
        if (presets.isEmpty()) {
            container.addView(TextView(this).apply {
                text = getString(R.string.label_presets_empty)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(palette.muted)
                setPadding(0, dp(2), 0, dp(6))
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
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(palette.text)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(8)
                }
            })
            row.addView(
                AnjiUiComponents.makePillButton(
                    context = this,
                    palette = palette,
                    label = getString(R.string.btn_edit),
                    variant = PillButtonVariant.SECONDARY,
                ) {
                    showPresetEditorDialog(existing = preset)
                }.apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { marginEnd = dp(6) }
                }
            )
            row.addView(
                AnjiUiComponents.makePillButton(
                    context = this,
                    palette = palette,
                    label = getString(R.string.btn_delete),
                    variant = PillButtonVariant.DANGER,
                ) {
                    confirmDeletePreset(preset)
                }
            )
            container.addView(row)
        }
    }

    private fun confirmDeletePreset(preset: PromptPreset) {
        showStyledDialog(
            titleText = getString(R.string.btn_delete),
            positiveLabel = getString(R.string.btn_delete),
            positiveVariant = PillButtonVariant.DANGER,
            populateBody = { body ->
                body.addView(TextView(this).apply {
                    text = getString(R.string.dialog_delete_preset_confirm, preset.name)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    setTextColor(palette.muted)
                })
            },
            onConfirm = {
                updateSettings { s ->
                    s.copy(deepSeek = s.deepSeek.copy(presets = s.deepSeek.presets.filterNot { it.id == preset.id }))
                }
                refreshPresetsList()
            },
        )
    }

    private fun showPresetEditorDialog(existing: PromptPreset?) {
        val nameInput = AnjiUiComponents.makePillInput(
            context = this,
            palette = palette,
            hintText = getString(R.string.hint_preset_name),
            initialText = existing?.name.orEmpty(),
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(10) }
        }
        val promptInput = AnjiUiComponents.makePillInput(
            context = this,
            palette = palette,
            hintText = getString(R.string.hint_preset_prompt),
            initialText = existing?.prompt.orEmpty(),
            multiline = true,
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }

        showStyledDialog(
            titleText = getString(if (existing == null) R.string.btn_add_preset else R.string.btn_edit),
            positiveLabel = getString(R.string.btn_save),
            positiveVariant = PillButtonVariant.PRIMARY,
            populateBody = { body ->
                body.addView(nameInput)
                body.addView(promptInput)
            },
            onConfirm = {
                val name = nameInput.text?.toString()?.trim().orEmpty()
                val prompt = promptInput.text?.toString()?.trim().orEmpty()
                if (name.isEmpty() || prompt.isEmpty()) return@showStyledDialog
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
            },
        )
    }

    // --- Dedicated Screen: My Dictionary (Manual one-by-one deletion with confirmation) ---

    private fun populatePersonalDictionaryContent(container: LinearLayout) {
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(14) }
        }
        header.addView(
            AnjiBackButton(this, palette) {
                closeSubScreen(animated = true)
            }.apply {
                contentDescription = getString(R.string.cd_back)
                layoutParams = LinearLayout.LayoutParams(dp(44), dp(40)).apply { marginEnd = dp(12) }
            }
        )
        header.addView(TextView(this).apply {
            text = getString(R.string.section_personal_dict)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.text)
        })
        container.addView(header)

        container.addView(
            AnjiUiComponents.makeCard(this, palette, heading = null) { box ->
                personalSearchInput = AnjiUiComponents.makePillInput(
                    context = this,
                    palette = palette,
                    hintText = getString(R.string.hint_search_personal),
                ).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                    ).apply { bottomMargin = dp(10) }
                    addTextChangedListener(object : TextWatcher {
                        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = refreshPersonalList()
                        override fun afterTextChanged(s: Editable?) = Unit
                    })
                }
                box.addView(personalSearchInput)

                box.addView(
                    AnjiUiComponents.makePillButton(
                        this, palette, getString(R.string.btn_add_word), PillButtonVariant.PRIMARY,
                    ) { showAddPersonalWordDialog() }.apply {
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
                        ).apply { bottomMargin = dp(10) }
                    }
                )

                personalListContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                box.addView(personalListContainer)
                refreshPersonalList()
            }
        )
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
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                setTextColor(palette.muted)
                setPadding(0, dp(8), 0, dp(4))
            })
            return
        }
        for (entry in words.take(60)) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(5), 0, dp(5))
            }
            row.addView(TextView(this).apply {
                text = "${entry.word}  [${entry.locale.uppercase()}]"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(palette.text)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = dp(8)
                }
            })
            row.addView(
                AnjiUiComponents.makePillButton(
                    context = this,
                    palette = palette,
                    label = getString(R.string.btn_delete),
                    variant = PillButtonVariant.DANGER,
                ) {
                    confirmDeletePersonalWord(entry.word, entry.locale)
                }
            )
            container.addView(row)
        }
    }

    private fun confirmDeletePersonalWord(word: String, locale: String) {
        showStyledDialog(
            titleText = getString(R.string.btn_delete),
            positiveLabel = getString(R.string.btn_delete),
            positiveVariant = PillButtonVariant.DANGER,
            populateBody = { body ->
                body.addView(TextView(this).apply {
                    text = getString(R.string.dialog_delete_word_confirm, word)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    setTextColor(palette.muted)
                })
            },
            onConfirm = {
                personalDict.removeOrBlock(word, locale, suppressSystemSuggestion = false)
                runCatching { preferences.savePersonalDictionary(personalDict) }
                refreshPersonalList()
            },
        )
    }

    private fun showAddPersonalWordDialog() {
        val wordInput = AnjiUiComponents.makePillInput(
            context = this,
            palette = palette,
            hintText = getString(R.string.hint_new_word),
        ).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(10) }
        }
        val locales = listOf("ru", "en")
        val localeLabels = listOf("Русский (RU)", "English (EN)")
        var chosenIdx = 0
        val dropdown = AnjiPillDropdown(
            context = this,
            palette = palette,
            options = localeLabels,
            initialIndex = 0,
            onSelected = { idx -> chosenIdx = idx },
        )

        showStyledDialog(
            titleText = getString(R.string.btn_add_word),
            positiveLabel = getString(R.string.btn_save),
            positiveVariant = PillButtonVariant.PRIMARY,
            populateBody = { body ->
                body.addView(wordInput)
                body.addView(dropdown)
            },
            onConfirm = {
                val word = wordInput.text?.toString()?.trim().orEmpty()
                val locale = locales.getOrElse(chosenIdx) { "ru" }
                if (personalDict.addExplicit(word, locale)) {
                    runCatching { preferences.savePersonalDictionary(personalDict) }
                    refreshPersonalList()
                }
            },
        )
    }

    // --- Styled Rows & Dialogs ---

    private fun makeSwitchRow(label: String, initial: Boolean, onChange: (Boolean) -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, dp(6))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        // Only the pill switch itself is clickable so brushing row text while scrolling never toggles settings.
        val sw = AnjiPillSwitch(this, palette, initial, onChange)
        row.addView(TextView(this).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            setTextColor(palette.text)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(12)
            }
        })
        row.addView(sw)
        return row
    }

    private fun makeDropdownRow(
        label: String,
        options: List<String>,
        initialIndex: Int,
        onSelected: (Int) -> Unit,
    ): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6), 0, dp(6))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        row.addView(TextView(this).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
            setTextColor(palette.text)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(12)
            }
        })
        row.addView(AnjiPillDropdown(this, palette, options, initialIndex, onSelected))
        return row
    }

    private fun showStyledDialog(
        titleText: String,
        positiveLabel: String,
        positiveVariant: PillButtonVariant,
        populateBody: (LinearLayout) -> Unit,
        onConfirm: () -> Unit,
        scrollBody: Boolean = false,
    ): TextView {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = dp(18)
            setPadding(p, p, p, p)
            background = GradientDrawable().apply {
                setColor(palette.surface)
                cornerRadius = dp(24).toFloat()
                setStroke(dp(1).coerceAtLeast(1), palette.border)
            }
        }
        root.addView(TextView(this).apply {
            text = titleText
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.text)
            setPadding(0, 0, 0, dp(12))
        })
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = dp(16) }
        }
        populateBody(body)
        if (scrollBody) {
            root.addView(ScrollView(this).apply { addView(body) }, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT, 1f,
            ))
        } else {
            root.addView(body)
        }

        val dialog = AlertDialog.Builder(this)
            .setView(root)
            .create()
        dialog.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))

        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
        }
        buttons.addView(
            AnjiUiComponents.makePillButton(
                context = this,
                palette = palette,
                label = getString(android.R.string.cancel),
                variant = PillButtonVariant.SECONDARY,
            ) {
                dialog.dismiss()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { marginEnd = dp(8) }
            }
        )
        val confirm = AnjiUiComponents.makePillButton(this, palette, positiveLabel, positiveVariant) {
            onConfirm()
            dialog.dismiss()
        }
        buttons.addView(confirm)
        root.addView(buttons)
        dialog.show()
        return confirm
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

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
