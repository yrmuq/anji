package com.yrmuq.anji.ime

import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.text.InputType
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.ExtractedTextRequest
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.yrmuq.anji.R
import com.yrmuq.anji.core.errors.AnjiException
import com.yrmuq.anji.core.layout.KeyAction
import com.yrmuq.anji.core.layout.KeySpec
import com.yrmuq.anji.core.layout.LanguagePack
import com.yrmuq.anji.core.layout.LanguageRegistry
import com.yrmuq.anji.core.layout.LayoutBuilder
import com.yrmuq.anji.core.layout.LayoutGeometry
import com.yrmuq.anji.core.personal.PersonalDictionary
import com.yrmuq.anji.core.plugin.DeepSeekPlugin
import com.yrmuq.anji.core.plugin.LastPluginReplacement
import com.yrmuq.anji.core.plugin.PluginTriggerAction
import com.yrmuq.anji.core.plugin.PromptPreset
import com.yrmuq.anji.core.typing.AdaptiveTouchProfile
import com.yrmuq.anji.core.typing.AdjacentWordExtractor
import com.yrmuq.anji.core.typing.AutocorrectUndoTracker
import com.yrmuq.anji.core.typing.BackspaceUndoAction
import com.yrmuq.anji.core.typing.LastAutoCorrection
import com.yrmuq.anji.core.typing.NextWordPredictor
import com.yrmuq.anji.core.typing.SpatialBeamDecoder
import com.yrmuq.anji.core.typing.SuggestionCandidate
import com.yrmuq.anji.core.typing.TouchSample
import com.yrmuq.anji.data.AnjiPreferences
import com.yrmuq.anji.data.AppThemeMode
import com.yrmuq.anji.data.DictionaryRepository
import com.yrmuq.anji.data.KeyboardSettings
import com.yrmuq.anji.ui.SettingsActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class AnjiInputMethodService : InputMethodService(), KeyboardCanvasView.Listener {

    private enum class KeyboardLayer {
        LETTERS,
        SYMBOLS,
        SYMBOLS_MORE,
    }

    private lateinit var preferences: AnjiPreferences
    private lateinit var dictionaryRepo: DictionaryRepository
    private val languageRegistry = LanguageRegistry()
    private val decoder = SpatialBeamDecoder()
    private val nextWordPredictor = NextWordPredictor()
    private lateinit var personalDictionary: PersonalDictionary
    private lateinit var touchProfile: AdaptiveTouchProfile
    private lateinit var deepSeekPlugin: DeepSeekPlugin
    private lateinit var soundEngine: KeySoundEngine

    private var settings = KeyboardSettings()
    private var activePack: LanguagePack = languageRegistry.get("ru")
    private var activeLayer = KeyboardLayer.LETTERS
    private var shiftState = ShiftState.OFF
    private var lastShiftTapMs = 0L
    private var lastSpaceTapMs = 0L

    private var isSensitiveField = false
    private val currentTouches = ArrayList<TouchSample>()
    private val composingText = StringBuilder()
    private var previousWord: String? = null
    private var lastAutoCorrection: LastAutoCorrection? = null
    private var lastPluginReplacement: LastPluginReplacement? = null
    private var activeSuggestions: List<SuggestionCandidate> = emptyList()
    private var pendingAutocorrectWord: String? = null
    private var offerSaveWord: String? = null
    private var swipeBaseCursor: Int = -1
    private var isPluginBusy = false
    private var ignoreSelectionResetUntilMs = 0L
    private var activeEnterIcon = EnterKeyIcon.NEWLINE
    private var activeEnterActionId = EditorInfo.IME_ACTION_NONE

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var decodeJob: Job? = null
    private var pluginJob: Job? = null

    private lateinit var rootContainer: LinearLayout
    private lateinit var suggestionStrip: LinearLayout
    private lateinit var settingsShortcutButton: TextView
    private lateinit var suggestionSlotsContainer: LinearLayout
    private lateinit var presetMenuContainer: LinearLayout
    private lateinit var pluginButton: TextView
    private lateinit var keyboardView: KeyboardCanvasView
    private lateinit var bottomGestureSpacer: View
    private var lastBottomInsetPx: Int = 0

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        reloadSettings()
    }

    override fun onCreate() {
        super.onCreate()
        preferences = AnjiPreferences(this)
        dictionaryRepo = DictionaryRepository(this)
        settings = runCatching { preferences.loadSettings() }.getOrDefault(KeyboardSettings())
        personalDictionary = runCatching { preferences.loadPersonalDictionary() }.getOrDefault(PersonalDictionary())
        touchProfile = runCatching { preferences.loadAdaptiveTouchProfile() }.getOrDefault(AdaptiveTouchProfile())
        deepSeekPlugin = DeepSeekPlugin(configProvider = { settings.deepSeek })
        soundEngine = KeySoundEngine(this)
        if (settings.soundEnabled) soundEngine.warmUp()
        activePack = languageRegistry.get(settings.activeLocale)
        preferences.registerListener(prefListener)

        // Preload RU and EN dictionaries off main thread so first keystroke is instant.
        scope.launch(Dispatchers.IO) {
            dictionaryRepo.getDictionary(activePack.code)
            val other = languageRegistry.nextAfter(activePack.code)
            dictionaryRepo.getDictionary(other.code)
        }
    }

    override fun onDestroy() {
        preferences.unregisterListener(prefListener)
        soundEngine.release()
        persistLearningState()
        scope.cancel()
        super.onDestroy()
    }

    override fun onCreateInputView(): View {
        val screenW = resources.displayMetrics.widthPixels.coerceAtLeast(320)
        val outerMarginPx = (screenW * LayoutBuilder.OUTER_MARGIN_X_RATIO).toInt()
        val topBarHeightPx = (screenW * LayoutBuilder.TOP_BAR_HEIGHT_RATIO).toInt()
        val topChipSizePx = (screenW * LayoutBuilder.TOP_CHIP_SIZE_RATIO).toInt()
        val topPadPx = (screenW * (12f / 1080f)).toInt()
        val topBottomPadPx = (screenW * (25f / 1080f)).toInt()

        rootContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }

        // Inline preset menu for DeepSeek (hidden unless >1 preset is opened)
        presetMenuContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
            setPadding(outerMarginPx, topPadPx, outerMarginPx, topPadPx)
        }
        rootContainer.addView(presetMenuContainer)

        // Top suggestion bar matching exact reference proportions (0.1093 * W tall, 0.0750 * W chips)
        suggestionStrip = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                topBarHeightPx,
            )
            setPadding(outerMarginPx, topPadPx, outerMarginPx, topBottomPadPx)
        }

        settingsShortcutButton = TextView(this).apply {
            text = "›"
            gravity = Gravity.CENTER
            typeface = Typeface.DEFAULT_BOLD
            setTextSize(TypedValue.COMPLEX_UNIT_PX, screenW * 0.056f)
            contentDescription = getString(R.string.app_name)
            layoutParams = LinearLayout.LayoutParams(topChipSizePx, topChipSizePx).apply {
                marginEnd = (screenW * 0.0111f).toInt()
            }
            setOnClickListener { openAnjiSettings() }
        }
        suggestionStrip.addView(settingsShortcutButton)

        suggestionSlotsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
        }
        suggestionStrip.addView(suggestionSlotsContainer)

        pluginButton = TextView(this).apply {
            text = deepSeekPlugin.shortBadge
            gravity = Gravity.CENTER
            typeface = Typeface.DEFAULT_BOLD
            setTextSize(TypedValue.COMPLEX_UNIT_PX, screenW * 0.036f)
            minWidth = topChipSizePx
            setPadding((screenW * 0.020f).toInt(), 0, (screenW * 0.020f).toInt(), 0)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                topChipSizePx,
            ).apply {
                marginStart = (screenW * 0.0111f).toInt()
            }
            setOnClickListener { onPluginButtonClicked() }
        }
        suggestionStrip.addView(pluginButton)
        rootContainer.addView(suggestionStrip)

        // KeyboardCanvasView measures its own height directly from screen width (0.5167 * W * heightScale)
        keyboardView = KeyboardCanvasView(this).apply {
            listener = this@AnjiInputMethodService
            heightScale = settings.heightMode.heightScale
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        rootContainer.addView(keyboardView)

        // Dedicated bottom spacer matching reference clearance above Android's gesture nav bar
        bottomGestureSpacer = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                computeBottomSpacerHeightPx(lastBottomInsetPx),
            )
        }
        rootContainer.addView(bottomGestureSpacer)

        ViewCompat.setOnApplyWindowInsetsListener(rootContainer) { _, insets ->
            val navInsets = insets.getInsets(
                WindowInsetsCompat.Type.navigationBars() or
                    WindowInsetsCompat.Type.mandatorySystemGestures() or
                    WindowInsetsCompat.Type.systemGestures()
            )
            if (navInsets.bottom != lastBottomInsetPx) {
                lastBottomInsetPx = navInsets.bottom
                updateBottomSpacerHeight()
            }
            insets
        }

        rootContainer.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                refreshBottomInsetsFromWindow()
                ViewCompat.requestApplyInsets(v)
            }

            override fun onViewDetachedFromWindow(v: View) = Unit
        })

        applyThemeAndLayout()
        renderSuggestionBar()
        return rootContainer
    }

    private fun refreshBottomInsetsFromWindow() {
        val decor = window?.window?.decorView ?: return
        val rootInsets = ViewCompat.getRootWindowInsets(decor) ?: return
        val navBottom = rootInsets.getInsets(
            WindowInsetsCompat.Type.navigationBars() or
                WindowInsetsCompat.Type.mandatorySystemGestures() or
                WindowInsetsCompat.Type.systemGestures()
        ).bottom
        if (navBottom > 0 && navBottom != lastBottomInsetPx) {
            lastBottomInsetPx = navBottom
            updateBottomSpacerHeight()
        }
    }

    private fun computeBottomSpacerHeightPx(systemBottomInsetPx: Int): Int {
        val screenW = resources.displayMetrics.widthPixels.coerceAtLeast(320)
        // Reference screenshot clearance above system nav icons (~0.028 * W) + actual system nav inset
        val liftAboveNavPx = (screenW * 0.028f).toInt()
        return if (systemBottomInsetPx > 0) {
            systemBottomInsetPx + liftAboveNavPx
        } else {
            // Even when IME window sits above the gesture bar, keep comfortable visual clearance
            liftAboveNavPx
        }
    }

    private fun updateBottomSpacerHeight() {
        if (!::bottomGestureSpacer.isInitialized) return
        val desired = computeBottomSpacerHeightPx(lastBottomInsetPx)
        val lp = bottomGestureSpacer.layoutParams
        if (lp.height != desired) {
            lp.height = desired
            bottomGestureSpacer.layoutParams = lp
        }
    }

    private fun openAnjiSettings() {
        val intent = Intent(this, SettingsActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        startActivity(intent)
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        reloadSettings()
        isSensitiveField = isSensitiveEditor(info)
        resetComposingState(clearPreviousWord = true)
        lastAutoCorrection = null
        lastPluginReplacement = null
        hidePresetMenu()

        activeLayer = if (isNumericEditor(info)) KeyboardLayer.SYMBOLS else KeyboardLayer.LETTERS
        shiftState = computeAutoShift(info)
        updateEnterKeyAction(info)
        if (settings.soundEnabled) soundEngine.warmUp()
        applyThemeAndLayout()
        renderSuggestionBar()
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        resetComposingState(clearPreviousWord = false)
        persistLearningState()
    }

    override fun onUpdateSelection(
        oldSelStart: Int,
        oldSelEnd: Int,
        newSelStart: Int,
        newSelEnd: Int,
        candidatesStart: Int,
        candidatesEnd: Int,
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        if (composingText.isEmpty()) return
        // Ignore stale asynchronous selection callbacks triggered by our own batched composing edits.
        if (SystemClock.uptimeMillis() < ignoreSelectionResetUntilMs && newSelStart == newSelEnd) {
            return
        }
        val selectionCreated = newSelStart != newSelEnd
        val composingClearedExternally = candidatesStart == -1 && candidatesEnd == -1
        val cursorLeftComposing = candidatesStart >= 0 && (newSelStart < candidatesStart || newSelStart > candidatesEnd)
        if (selectionCreated || composingClearedExternally || cursorLeftComposing) {
            resetComposingState(clearPreviousWord = false)
            refreshSuggestionsAsync()
        }
    }

    private fun updateEnterKeyAction(info: EditorInfo?) {
        val imeOptions = info?.imeOptions ?: 0
        val noEnterAction = (imeOptions and EditorInfo.IME_FLAG_NO_ENTER_ACTION) != 0
        val actionId = imeOptions and EditorInfo.IME_MASK_ACTION
        val isMultiLine = ((info?.inputType ?: 0) and InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0

        if (noEnterAction) {
            activeEnterActionId = EditorInfo.IME_ACTION_NONE
            activeEnterIcon = EnterKeyIcon.NEWLINE
            return
        }

        val resolved = when (actionId) {
            EditorInfo.IME_ACTION_SEARCH -> EnterKeyIcon.SEARCH
            EditorInfo.IME_ACTION_DONE -> EnterKeyIcon.DONE
            EditorInfo.IME_ACTION_SEND -> EnterKeyIcon.SEND
            EditorInfo.IME_ACTION_GO -> EnterKeyIcon.GO
            EditorInfo.IME_ACTION_NEXT -> EnterKeyIcon.NEXT
            else -> EnterKeyIcon.NEWLINE
        }

        if (isMultiLine && resolved == EnterKeyIcon.NEWLINE) {
            activeEnterActionId = EditorInfo.IME_ACTION_NONE
            activeEnterIcon = EnterKeyIcon.NEWLINE
        } else if (resolved != EnterKeyIcon.NEWLINE) {
            activeEnterActionId = actionId
            activeEnterIcon = resolved
        } else {
            activeEnterActionId = EditorInfo.IME_ACTION_NONE
            activeEnterIcon = EnterKeyIcon.NEWLINE
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::keyboardView.isInitialized) {
            applyThemeAndLayout()
            renderSuggestionBar()
        }
    }

    private fun reloadSettings() {
        settings = runCatching { preferences.loadSettings() }.getOrDefault(settings)
        activePack = languageRegistry.get(settings.activeLocale)
        if (settings.soundEnabled && ::soundEngine.isInitialized) {
            soundEngine.warmUp()
        }
        if (::keyboardView.isInitialized) {
            keyboardView.heightScale = settings.heightMode.heightScale
            applyThemeAndLayout()
            renderSuggestionBar()
        }
    }

    private fun applyThemeAndLayout() {
        if (!::keyboardView.isInitialized) return
        val isNight = isNightModeActive()
        val palette = resolvePalette(isNight)
        val screenW = resources.displayMetrics.widthPixels.coerceAtLeast(320)
        val cornerRadiusPx = screenW * LayoutBuilder.KEY_CORNER_RADIUS_RATIO
        keyboardView.palette = palette
        keyboardView.shiftState = shiftState
        keyboardView.enterKeyIcon = activeEnterIcon
        keyboardView.spaceLanguageLabel = activePack.displayName
        keyboardView.heightScale = settings.heightMode.heightScale
        keyboardView.setRows(
            when (activeLayer) {
                KeyboardLayer.LETTERS -> activePack.letterRows
                KeyboardLayer.SYMBOLS -> activePack.symbolRows
                KeyboardLayer.SYMBOLS_MORE -> activePack.moreSymbolRows
            }
        )
        rootContainer.setBackgroundColor(palette.background)
        suggestionStrip.setBackgroundColor(palette.background)
        presetMenuContainer.setBackgroundColor(palette.keyAction)
        if (::bottomGestureSpacer.isInitialized) {
            bottomGestureSpacer.setBackgroundColor(palette.background)
            refreshBottomInsetsFromWindow()
            updateBottomSpacerHeight()
        }
        if (::settingsShortcutButton.isInitialized) {
            settingsShortcutButton.setTextColor(palette.keyText)
            settingsShortcutButton.background = GradientDrawable().apply {
                setColor(palette.keyAction)
                cornerRadius = cornerRadiusPx
            }
        }
        window?.window?.let { win ->
            @Suppress("DEPRECATION")
            win.navigationBarColor = palette.background
            WindowCompat.getInsetsController(win, win.decorView).isAppearanceLightNavigationBars = !isNight
        }
        updatePluginButtonVisual(palette)
    }

    private fun isNightModeActive(): Boolean {
        return when (settings.themeMode) {
            AppThemeMode.LIGHT -> false
            AppThemeMode.DARK -> true
            AppThemeMode.SYSTEM -> {
                val mask = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
                mask == Configuration.UI_MODE_NIGHT_YES
            }
        }
    }

    private fun resolvePalette(isNight: Boolean = isNightModeActive()): KeyboardPalette {
        return KeyboardPalette.resolve(this, isDark = isNight, dynamicColor = settings.dynamicColorEnabled)
    }

    private fun updatePluginButtonVisual(palette: KeyboardPalette) {
        val visible = deepSeekPlugin.isVisible(isSensitiveField)
        pluginButton.visibility = if (visible) View.VISIBLE else View.GONE
        pluginButton.text = if (isPluginBusy) "…" else deepSeekPlugin.shortBadge
        pluginButton.isEnabled = !isPluginBusy
        pluginButton.setTextColor(if (isPluginBusy) palette.keyText else palette.keyAccentContent)
        val bg = GradientDrawable().apply {
            setColor(if (isPluginBusy) palette.keyPressed else palette.keyAccent)
            cornerRadius = 8f * resources.displayMetrics.density
        }
        pluginButton.background = bg
    }

    // --- KeyboardCanvasView.Listener ---

    override fun onKeyTap(spec: KeySpec, touchX: Float, touchY: Float, geometry: LayoutGeometry) {
        val ic = currentInputConnection ?: return
        hidePresetMenu()

        when (spec.action) {
            KeyAction.SHIFT -> handleShiftTap()
            KeyAction.SYMBOLS -> {
                commitComposingAsIs(ic)
                activeLayer = KeyboardLayer.SYMBOLS
                applyThemeAndLayout()
            }
            KeyAction.SYMBOLS_MORE -> {
                activeLayer = KeyboardLayer.SYMBOLS_MORE
                applyThemeAndLayout()
            }
            KeyAction.LETTERS -> {
                activeLayer = KeyboardLayer.LETTERS
                applyThemeAndLayout()
            }
            KeyAction.LANGUAGE_SWITCH -> {
                commitComposingAsIs(ic)
                activePack = languageRegistry.nextAfter(activePack.code)
                preferences.setActiveLocale(activePack.code)
                activeLayer = KeyboardLayer.LETTERS
                previousWord = null
                lastAutoCorrection = null
                applyThemeAndLayout()
                refreshSuggestionsAsync()
                scope.launch(Dispatchers.IO) { dictionaryRepo.getDictionary(activePack.code) }
            }
            KeyAction.BACKSPACE -> handleBackspaceTap(ic)
            KeyAction.SPACE -> handleSpaceTap(ic)
            KeyAction.ENTER -> handleEnterTap(ic)
            KeyAction.CHARACTER -> handleCharacterTap(ic, spec.output, touchX, touchY)
        }
    }

    override fun onLongPressCharacter(output: String) {
        val ic = currentInputConnection ?: return
        hidePresetMenu()
        if (output.length == 1 && activePack.isWordChar(output[0]) && activeLayer == KeyboardLayer.LETTERS) {
            val bounds = keyboardView.geometry.keyForChar(output[0])
            val cx = bounds?.centerX ?: 0f
            val cy = bounds?.centerY ?: 0f
            handleCharacterTap(ic, output, cx, cy, preserveCase = true)
        } else {
            commitWithAutocorrectIfNeeded(ic, trailingSeparator = output)
        }
    }

    override fun onBackspaceRepeat(deleteWord: Boolean) {
        val ic = currentInputConnection ?: return
        if (composingText.isNotEmpty()) {
            if (deleteWord) {
                resetComposingState(clearPreviousWord = false)
                ic.setComposingText("", 1)
                refreshSuggestionsAsync()
            } else {
                handleBackspaceTap(ic)
            }
            return
        }
        if (deleteWord) {
            val before = ic.getTextBeforeCursor(48, 0)?.toString().orEmpty()
            if (before.isEmpty()) return
            var idx = before.length
            while (idx > 0 && before[idx - 1].isWhitespace()) idx--
            while (idx > 0 && !before[idx - 1].isWhitespace()) idx--
            val toDelete = (before.length - idx).coerceAtLeast(1)
            ic.deleteSurroundingText(toDelete, 0)
        } else {
            ic.deleteSurroundingText(1, 0)
        }
    }

    override fun onBackspaceSwipeAvailableChars(): Int {
        val ic = currentInputConnection ?: return 0
        commitComposingAsIs(ic)
        val extracted = ic.getExtractedText(ExtractedTextRequest(), 0)
        if (extracted != null && extracted.selectionStart >= 0) {
            swipeBaseCursor = extracted.selectionStart
            return extracted.selectionStart
        }
        swipeBaseCursor = -1
        return ic.getTextBeforeCursor(120, 0)?.length ?: 0
    }

    override fun onBackspaceSwipeSelectionChanged(charCount: Int) {
        val ic = currentInputConnection ?: return
        if (swipeBaseCursor >= 0) {
            val start = (swipeBaseCursor - charCount).coerceAtLeast(0)
            ic.setSelection(start, swipeBaseCursor)
        }
        // Show crisp visual counter in suggestion strip during swipe-delete
        renderSwipeDeleteCounter(charCount)
    }

    override fun onBackspaceSwipeCommit(charCount: Int) {
        val ic = currentInputConnection ?: return
        if (charCount > 0) {
            if (swipeBaseCursor >= 0) {
                val start = (swipeBaseCursor - charCount).coerceAtLeast(0)
                ic.setSelection(start, swipeBaseCursor)
                ic.commitText("", 1)
            } else {
                ic.deleteSurroundingText(charCount, 0)
            }
            lastAutoCorrection = null
        } else if (swipeBaseCursor >= 0) {
            ic.setSelection(swipeBaseCursor, swipeBaseCursor)
        }
        swipeBaseCursor = -1
        renderSuggestionBar()
    }

    override fun onKeyFeedback(action: KeyAction, keyXRatio: Float) {
        if (settings.vibrationEnabled && settings.vibrationStrength > 0) {
            val strength = settings.vibrationStrength.coerceIn(1, 100)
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
            } else {
                keyboardView.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            }
        }
        if (settings.soundEnabled && settings.soundVolume > 0) {
            soundEngine.playKeypress(
                profile = settings.soundProfile,
                volumePercent = settings.soundVolume,
                playOverHeadphones = settings.soundPlayOverHeadphones,
                action = action,
                keyXRatio = keyXRatio,
            )
        }
    }

    // --- Core typing handlers ---

    private fun handleShiftTap() {
        val now = System.currentTimeMillis()
        shiftState = when (shiftState) {
            ShiftState.OFF -> ShiftState.ONCE
            ShiftState.ONCE -> if (now - lastShiftTapMs < 350L) ShiftState.CAPS_LOCK else ShiftState.OFF
            ShiftState.CAPS_LOCK -> ShiftState.OFF
        }
        lastShiftTapMs = now
        keyboardView.shiftState = shiftState
    }

    private fun handleCharacterTap(
        ic: android.view.inputmethod.InputConnection,
        rawOutput: String,
        touchX: Float,
        touchY: Float,
        preserveCase: Boolean = false,
    ) {
        lastAutoCorrection = null
        lastPluginReplacement = null
        val text = if (preserveCase || shiftState == ShiftState.OFF) rawOutput else rawOutput.uppercase()

        val isWordCharacter = text.length == 1 && activeLayer == KeyboardLayer.LETTERS && activePack.isWordChar(text[0])
        if (isWordCharacter && !isSensitiveField) {
            markInternalEditWindow()
            ic.beginBatchEdit()
            try {
                // If continuing an existing word (e.g. after partial deletion), absorb all contiguous letters before cursor up to first space.
                if (composingText.isEmpty()) {
                    absorbAdjacentPrefixIntoComposing(ic)
                }
                composingText.append(text)
                currentTouches.add(TouchSample(touchX, touchY, text[0]))
                ic.setComposingText(composingText.toString(), 1)
            } finally {
                ic.endBatchEdit()
            }
            if (shiftState == ShiftState.ONCE) {
                shiftState = ShiftState.OFF
                keyboardView.shiftState = shiftState
            }
            refreshSuggestionsAsync()
        } else {
            if (composingText.isNotEmpty()) {
                commitWithAutocorrectIfNeeded(ic, trailingSeparator = text)
            } else {
                ic.finishComposingText()
                ic.commitText(text, 1)
            }
            if (shiftState == ShiftState.ONCE) {
                shiftState = ShiftState.OFF
                keyboardView.shiftState = shiftState
            }
            if (text == "." || text == "!" || text == "?") {
                previousWord = null
                shiftState = ShiftState.ONCE
                keyboardView.shiftState = shiftState
            }
            refreshSuggestionsAsync()
        }
    }

    private fun handleSpaceTap(ic: android.view.inputmethod.InputConnection) {
        val now = System.currentTimeMillis()
        if (composingText.isEmpty() && settings.doubleSpacePeriod && (now - lastSpaceTapMs) < 380L) {
            val before = ic.getTextBeforeCursor(2, 0)?.toString().orEmpty()
            if (before.length == 2 && before[1] == ' ' && before[0].isLetterOrDigit()) {
                ic.finishComposingText()
                ic.deleteSurroundingText(1, 0)
                ic.commitText(". ", 1)
                lastSpaceTapMs = 0L
                previousWord = null
                shiftState = ShiftState.ONCE
                keyboardView.shiftState = shiftState
                refreshSuggestionsAsync()
                return
            }
        }
        lastSpaceTapMs = now

        if (composingText.isNotEmpty()) {
            commitWithAutocorrectIfNeeded(ic, trailingSeparator = " ")
        } else {
            // Safeguard: finish any stray composing region so Space never replaces an existing word.
            ic.finishComposingText()
            ic.commitText(" ", 1)
        }
        refreshSuggestionsAsync()
    }

    private fun handleEnterTap(ic: android.view.inputmethod.InputConnection) {
        if (composingText.isNotEmpty()) {
            commitWithAutocorrectIfNeeded(ic, trailingSeparator = "")
        } else {
            ic.finishComposingText()
        }
        val handled = if (activeEnterActionId != EditorInfo.IME_ACTION_NONE &&
            activeEnterActionId != EditorInfo.IME_ACTION_UNSPECIFIED
        ) {
            ic.performEditorAction(activeEnterActionId)
        } else {
            false
        }
        if (!handled) {
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER))
            ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER))
        }
        previousWord = null
        refreshSuggestionsAsync()
    }

    private fun handleBackspaceTap(ic: android.view.inputmethod.InputConnection) {
        // Flush-cursor autocorrect revert:
        // 1st tap removes trailing space/separator so cursor sits flush against the corrected word;
        // 2nd tap (while flush) reverts the corrected word back to what the user typed.
        if (composingText.isEmpty() && lastAutoCorrection != null) {
            val undo = lastAutoCorrection!!
            val lookback = (undo.committedWord.length + undo.trailingSeparator.length + 4).coerceAtLeast(16)
            val before = ic.getTextBeforeCursor(lookback, 0)?.toString().orEmpty()
            when (val action = AutocorrectUndoTracker.resolveBackspace(undo, before)) {
                is BackspaceUndoAction.DeleteSeparatorOnly -> {
                    markInternalEditWindow()
                    ic.finishComposingText()
                    ic.deleteSurroundingText(action.separatorLength, 0)
                    lastAutoCorrection = action.updatedState
                    refreshSuggestionsAsync()
                    return
                }
                is BackspaceUndoAction.RevertWord -> {
                    markInternalEditWindow()
                    ic.beginBatchEdit()
                    try {
                        ic.finishComposingText()
                        ic.deleteSurroundingText(action.committedLength, 0)
                        ic.commitText(action.originalTyped, 1)
                    } finally {
                        ic.endBatchEdit()
                    }
                    lastAutoCorrection = null
                    if (!isSensitiveField) {
                        personalDictionary.observeUnknownWord(
                            word = action.originalTyped,
                            locale = action.locale,
                            fromAutocorrectUndo = true,
                        )
                        persistLearningStateAsync()
                    }
                    previousWord = action.originalTyped
                    refreshSuggestionsAsync()
                    return
                }
                BackspaceUndoAction.None -> {
                    lastAutoCorrection = null
                }
            }
        }

        if (composingText.isNotEmpty()) {
            markInternalEditWindow()
            ic.beginBatchEdit()
            try {
                composingText.deleteCharAt(composingText.length - 1)
                if (currentTouches.isNotEmpty()) currentTouches.removeAt(currentTouches.lastIndex)
                if (composingText.isEmpty()) {
                    ic.setComposingText("", 1)
                    ic.finishComposingText()
                } else {
                    ic.setComposingText(composingText.toString(), 1)
                }
            } finally {
                ic.endBatchEdit()
            }
            refreshSuggestionsAsync()
            return
        }

        markInternalEditWindow()
        ic.beginBatchEdit()
        try {
            ic.finishComposingText()
            val selected = ic.getSelectedText(0)
            if (!TextUtils.isEmpty(selected)) {
                ic.commitText("", 1)
            } else {
                ic.deleteSurroundingText(1, 0)
            }
        } finally {
            ic.endBatchEdit()
        }
        refreshSuggestionsAsync()
    }

    private fun markInternalEditWindow() {
        ignoreSelectionResetUntilMs = SystemClock.uptimeMillis() + 300L
    }

    private fun absorbAdjacentPrefixIntoComposing(ic: android.view.inputmethod.InputConnection) {
        val before = ic.getTextBeforeCursor(64, 0)?.toString().orEmpty()
        if (before.isEmpty()) return
        val extracted = AdjacentWordExtractor.extract(before) { ch -> activePack.isWordChar(ch) }
        if (extracted.previousWord != null) {
            previousWord = extracted.previousWord
        }
        val prefix = extracted.currentWordPrefix
        if (prefix.isEmpty()) return

        markInternalEditWindow()
        composingText.setLength(0)
        composingText.append(prefix)
        currentTouches.clear()
        val geom = keyboardView.geometry
        for (ch in prefix) {
            val bounds = geom.keyForChar(ch)
            currentTouches.add(
                TouchSample(
                    x = bounds?.centerX ?: 0f,
                    y = bounds?.centerY ?: 0f,
                    literalChar = ch,
                )
            )
        }

        // Prefer non-destructive setComposingRegion when cursor offset is available so editors never flicker or drop state.
        val extractedText = ic.getExtractedText(ExtractedTextRequest(), 0)
        val cursor = extractedText?.selectionStart ?: -1
        if (cursor >= prefix.length && extractedText != null && extractedText.selectionStart == extractedText.selectionEnd) {
            ic.setComposingRegion(cursor - prefix.length, cursor)
        } else {
            ic.deleteSurroundingText(prefix.length, 0)
            ic.setComposingText(prefix, 1)
        }
    }

    private fun commitWithAutocorrectIfNeeded(
        ic: android.view.inputmethod.InputConnection,
        trailingSeparator: String,
    ) {
        val original = composingText.toString()
        val touchesSnapshot = currentTouches.toList()
        val corrected = if (!isSensitiveField) pendingAutocorrectWord else null
        val committed = corrected ?: original

        ic.commitText(committed + trailingSeparator, 1)

        if (!isSensitiveField && original.isNotEmpty()) {
            val loc = activePack.code
            if (corrected != null && !corrected.equals(original, ignoreCase = true)) {
                lastAutoCorrection = LastAutoCorrection(
                    originalTyped = original,
                    committedWord = corrected,
                    trailingSeparator = trailingSeparator,
                    locale = loc,
                )
            } else {
                lastAutoCorrection = null
                val dict = dictionaryRepo.getDictionary(loc)
                val known = (dict?.lookupFrequency(committed) ?: 0) > 0 || personalDictionary.contains(committed, loc)
                if (known) {
                    personalDictionary.recordKnownWordUse(committed, loc)
                } else {
                    personalDictionary.observeUnknownWord(committed, loc, fromAutocorrectUndo = false)
                }
            }

            if (touchesSnapshot.size == committed.length) {
                touchProfile.learnFromCommittedWord(loc, committed, touchesSnapshot, keyboardView.geometry)
            }
            previousWord?.let { prev ->
                personalDictionary.recordBigram(prev, committed, loc)
            }
            previousWord = committed
            persistLearningStateAsync()
        }

        resetComposingState(clearPreviousWord = false)
    }

    private fun commitComposingAsIs(ic: android.view.inputmethod.InputConnection) {
        if (composingText.isNotEmpty()) {
            ic.finishComposingText()
            resetComposingState(clearPreviousWord = false)
        }
    }

    private fun resetComposingState(clearPreviousWord: Boolean) {
        composingText.setLength(0)
        currentTouches.clear()
        pendingAutocorrectWord = null
        offerSaveWord = null
        if (clearPreviousWord) previousWord = null
    }

    // --- Suggestions & Personal Dictionary ---

    private fun refreshSuggestionsAsync() {
        decodeJob?.cancel()
        if (isSensitiveField) {
            activeSuggestions = emptyList()
            pendingAutocorrectWord = null
            offerSaveWord = null
            renderSuggestionBar()
            return
        }

        val literal = composingText.toString()
        val touches = currentTouches.toList()
        val loc = activePack.code
        val prev = previousWord
        val geom = keyboardView.geometry
        val aggressiveness = settings.aggressiveness

        decodeJob = scope.launch {
            if (literal.isEmpty()) {
                val nextWords = withContext(Dispatchers.Default) {
                    val dict = dictionaryRepo.getDictionary(loc)
                    nextWordPredictor.predict(prev, loc, dict, personalDictionary, limit = 3)
                }
                activeSuggestions = nextWords.map { SuggestionCandidate(it, 1.0) }
                pendingAutocorrectWord = null
                offerSaveWord = null
                renderSuggestionBar()
                return@launch
            }

            val result = withContext(Dispatchers.Default) {
                val dict = dictionaryRepo.getDictionary(loc)
                decoder.decode(
                    touches = touches,
                    literalWord = literal,
                    locale = loc,
                    geometry = geom,
                    adaptiveProfile = touchProfile,
                    dictionary = dict,
                    personalDictionary = personalDictionary,
                    previousWord = prev,
                    aggressiveness = aggressiveness,
                )
            }
            activeSuggestions = result.suggestions
            pendingAutocorrectWord = result.autocorrectWord
            offerSaveWord = result.offerSaveWord
            renderSuggestionBar()
        }
    }

    private fun renderSuggestionBar() {
        if (!::suggestionSlotsContainer.isInitialized) return
        val palette = resolvePalette()
        updatePluginButtonVisual(palette)
        suggestionSlotsContainer.removeAllViews()
        val d = resources.displayMetrics.density

        // 1. If we just replaced text via DeepSeek, show an instant Undo chip on the left
        val undoPlugin = lastPluginReplacement
        if (undoPlugin != null) {
            suggestionSlotsContainer.addView(
                makeActionChip(
                    label = getString(R.string.ime_undo_plugin),
                    bgColor = palette.keyAction,
                    textColor = palette.keyText,
                ) {
                    revertLastPluginReplacement()
                }
            )
        }

        if (isSensitiveField) return

        // 2. One-tap save unknown word chip when typing a word not in dictionary
        val saveWord = offerSaveWord
        if (saveWord != null && composingText.isNotEmpty()) {
            suggestionSlotsContainer.addView(
                makeActionChip(
                    label = "+ $saveWord",
                    bgColor = palette.keyAction,
                    textColor = palette.keyAccent,
                ) {
                    personalDictionary.addExplicit(saveWord, activePack.code)
                    offerSaveWord = null
                    persistLearningStateAsync()
                    Toast.makeText(this, getString(R.string.ime_word_saved, saveWord), Toast.LENGTH_SHORT).show()
                    refreshSuggestionsAsync()
                }
            )
        }

        // 3. Three suggestion slots with primary candidate in the center and subtle vertical dividers
        val ordered = orderPrimaryCenter(activeSuggestions)
        if (ordered.isEmpty() && undoPlugin == null && saveWord == null) {
            // Keep two subtle structural dividers matching the idle suggestion bar look
            for (slot in 0 until 3) {
                suggestionSlotsContainer.addView(
                    View(this).apply {
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
                    }
                )
                if (slot < 2) {
                    suggestionSlotsContainer.addView(makeSuggestionDivider(palette.divider))
                }
            }
        } else {
            ordered.forEachIndexed { idx, cand ->
                val isPrimary = ordered.size == 1 || (ordered.size >= 2 && idx == 1) || (ordered.size == 2 && idx == 0)
                val tv = TextView(this).apply {
                    text = cand.word
                    gravity = Gravity.CENTER
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, if (isPrimary) 15.5f else 14f)
                    typeface = if (isPrimary) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                    setTextColor(if (isPrimary && pendingAutocorrectWord != null) palette.keyAccent else palette.keyText)
                    setPadding((8 * d).toInt(), (4 * d).toInt(), (8 * d).toInt(), (4 * d).toInt())
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
                    setOnClickListener { applySuggestionTap(cand.word) }
                    setOnLongClickListener {
                        personalDictionary.removeOrBlock(cand.word, activePack.code, suppressSystemSuggestion = true)
                        persistLearningStateAsync()
                        Toast.makeText(
                            this@AnjiInputMethodService,
                            getString(R.string.ime_word_removed, cand.word),
                            Toast.LENGTH_SHORT,
                        ).show()
                        refreshSuggestionsAsync()
                        true
                    }
                }
                suggestionSlotsContainer.addView(tv)
                if (idx < ordered.lastIndex) {
                    suggestionSlotsContainer.addView(makeSuggestionDivider(palette.divider))
                }
            }
        }
    }

    private fun makeSuggestionDivider(color: Int): View {
        val d = resources.displayMetrics.density
        return View(this).apply {
            setBackgroundColor(color)
            layoutParams = LinearLayout.LayoutParams((1 * d).toInt().coerceAtLeast(1), (18 * d).toInt())
        }
    }

    private fun renderSwipeDeleteCounter(charCount: Int) {
        if (!::suggestionSlotsContainer.isInitialized) return
        val palette = resolvePalette()
        suggestionSlotsContainer.removeAllViews()
        val tv = TextView(this).apply {
            text = if (charCount > 0) getString(R.string.ime_swipe_delete_count, charCount) else ""
            gravity = Gravity.CENTER
            typeface = Typeface.DEFAULT_BOLD
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(palette.keyAccent)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.MATCH_PARENT,
            )
        }
        suggestionSlotsContainer.addView(tv)
    }

    private fun makeActionChip(label: String, bgColor: Int, textColor: Int, onClick: () -> Unit): TextView {
        val d = resources.displayMetrics.density
        return TextView(this).apply {
            text = label
            gravity = Gravity.CENTER
            maxLines = 1
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(textColor)
            setPadding((10 * d).toInt(), (4 * d).toInt(), (10 * d).toInt(), (4 * d).toInt())
            background = GradientDrawable().apply {
                setColor(bgColor)
                cornerRadius = 8f * d
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                (32 * d).toInt(),
            ).apply {
                marginEnd = (6 * d).toInt()
            }
            setOnClickListener { onClick() }
        }
    }

    private fun orderPrimaryCenter(list: List<SuggestionCandidate>): List<SuggestionCandidate> {
        return when (list.size) {
            0, 1 -> list
            2 -> listOf(list[1], list[0])
            else -> listOf(list[1], list[0], list[2])
        }
    }

    private fun applySuggestionTap(word: String) {
        val ic = currentInputConnection ?: return
        val touchesSnapshot = currentTouches.toList()
        ic.commitText("$word ", 1)
        if (!isSensitiveField) {
            val loc = activePack.code
            if (touchesSnapshot.size == word.length) {
                touchProfile.learnFromCommittedWord(loc, word, touchesSnapshot, keyboardView.geometry)
            }
            previousWord?.let { prev -> personalDictionary.recordBigram(prev, word, loc) }
            personalDictionary.recordKnownWordUse(word, loc)
            previousWord = word
            persistLearningStateAsync()
        }
        resetComposingState(clearPreviousWord = false)
        refreshSuggestionsAsync()
    }

    // --- DeepSeek Plugin ---

    private fun onPluginButtonClicked() {
        if (isPluginBusy) return
        when (val action = deepSeekPlugin.resolveTrigger(isSensitiveField)) {
            PluginTriggerAction.Unavailable -> return
            is PluginTriggerAction.RunImmediately -> {
                hidePresetMenu()
                runDeepSeekPreset(action.preset)
            }
            is PluginTriggerAction.ShowPresetMenu -> {
                if (presetMenuContainer.visibility == View.VISIBLE) {
                    hidePresetMenu()
                } else {
                    showPresetMenu(action.presets)
                }
            }
        }
    }

    private fun showPresetMenu(presets: List<PromptPreset>) {
        val palette = resolvePalette()
        val d = resources.displayMetrics.density
        presetMenuContainer.removeAllViews()

        val scroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        for (preset in presets) {
            row.addView(
                makeActionChip(
                    label = preset.name,
                    bgColor = palette.keyNormal,
                    textColor = palette.keyText,
                ) {
                    hidePresetMenu()
                    runDeepSeekPreset(preset)
                }
            )
        }
        scroll.addView(row)
        presetMenuContainer.addView(scroll)
        presetMenuContainer.visibility = View.VISIBLE
    }

    private fun hidePresetMenu() {
        if (::presetMenuContainer.isInitialized) {
            presetMenuContainer.visibility = View.GONE
        }
    }

    private fun runDeepSeekPreset(preset: PromptPreset) {
        val ic = currentInputConnection ?: return
        commitComposingAsIs(ic)

        val selected = ic.getSelectedText(0)?.toString()
        val fullText = ic.getExtractedText(ExtractedTextRequest(), 0)?.text?.toString()
            ?: buildString {
                append(ic.getTextBeforeCursor(4000, 0) ?: "")
                append(ic.getTextAfterCursor(4000, 0) ?: "")
            }

        val target = deepSeekPlugin.selectTextTarget(selected, fullText)
        if (target == null) {
            Toast.makeText(this, R.string.ime_plugin_no_text, Toast.LENGTH_SHORT).show()
            return
        }

        isPluginBusy = true
        updatePluginButtonVisual(resolvePalette())

        pluginJob?.cancel()
        pluginJob = scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    deepSeekPlugin.execute(
                        inputText = target.textToProcess,
                        preset = preset,
                        isSensitiveField = isSensitiveField,
                    )
                }
                val liveIc = currentInputConnection ?: return@launch
                if (target.isSelectionOnly) {
                    liveIc.commitText(result, 1)
                } else {
                    val extracted = liveIc.getExtractedText(ExtractedTextRequest(), 0)
                    if (extracted != null) {
                        liveIc.setSelection(0, extracted.text.length)
                        liveIc.commitText(result, 1)
                    } else {
                        val beforeLen = liveIc.getTextBeforeCursor(10_000, 0)?.length ?: 0
                        val afterLen = liveIc.getTextAfterCursor(10_000, 0)?.length ?: 0
                        liveIc.deleteSurroundingText(beforeLen, afterLen)
                        liveIc.commitText(result, 1)
                    }
                }
                lastPluginReplacement = LastPluginReplacement(
                    originalText = target.originalFullOrSelectedText,
                    replacedText = result,
                    wasSelectionOnly = target.isSelectionOnly,
                )
            } catch (e: AnjiException) {
                Toast.makeText(
                    this@AnjiInputMethodService,
                    getString(R.string.ime_plugin_error, e.errorCode.code),
                    Toast.LENGTH_LONG,
                ).show()
            } catch (_: Exception) {
                Toast.makeText(this@AnjiInputMethodService, R.string.ime_plugin_generic_error, Toast.LENGTH_SHORT).show()
            } finally {
                isPluginBusy = false
                renderSuggestionBar()
            }
        }
    }

    private fun revertLastPluginReplacement() {
        val undo = lastPluginReplacement ?: return
        val ic = currentInputConnection ?: return
        if (undo.wasSelectionOnly) {
            val before = ic.getTextBeforeCursor(undo.replacedText.length, 0)?.toString().orEmpty()
            if (before == undo.replacedText) {
                ic.deleteSurroundingText(undo.replacedText.length, 0)
                ic.commitText(undo.originalText, 1)
            }
        } else {
            val extracted = ic.getExtractedText(ExtractedTextRequest(), 0)
            if (extracted != null) {
                ic.setSelection(0, extracted.text.length)
                ic.commitText(undo.originalText, 1)
            }
        }
        lastPluginReplacement = null
        renderSuggestionBar()
    }

    // --- Helpers ---

    private fun persistLearningStateAsync() {
        scope.launch(Dispatchers.IO) { persistLearningState() }
    }

    private fun persistLearningState() {
        runCatching { preferences.savePersonalDictionary(personalDictionary) }
        runCatching { preferences.saveAdaptiveTouchProfile(touchProfile) }
    }

    private fun isSensitiveEditor(info: EditorInfo?): Boolean {
        if (info == null) return false
        val inputType = info.inputType
        val cls = inputType and InputType.TYPE_MASK_CLASS
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        if (cls == InputType.TYPE_CLASS_TEXT) {
            if (variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            ) {
                return true
            }
        }
        if (cls == InputType.TYPE_CLASS_NUMBER && variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD) {
            return true
        }
        return false
    }

    private fun isNumericEditor(info: EditorInfo?): Boolean {
        if (info == null) return false
        val cls = info.inputType and InputType.TYPE_MASK_CLASS
        return cls == InputType.TYPE_CLASS_NUMBER || cls == InputType.TYPE_CLASS_PHONE
    }

    private fun computeAutoShift(info: EditorInfo?): ShiftState {
        if (info == null || isSensitiveField) return ShiftState.OFF
        val ic = currentInputConnection ?: return ShiftState.OFF
        val caps = ic.getCursorCapsMode(info.inputType)
        return if (caps != 0) ShiftState.ONCE else ShiftState.OFF
    }
}
