package com.yrmuq.anji.ime

import android.content.ClipboardManager
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.inputmethodservice.InputMethodService
import android.os.Build
import android.os.Handler
import android.os.Looper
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
import com.yrmuq.anji.core.emoji.EmojiDeletion
import com.yrmuq.anji.core.errors.AnjiErrorCode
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
import com.yrmuq.anji.core.typing.AutoCapsResolver
import com.yrmuq.anji.core.typing.AutocorrectMode
import com.yrmuq.anji.core.typing.AutocorrectUndoTracker
import com.yrmuq.anji.core.typing.BackspaceUndoAction
import com.yrmuq.anji.core.typing.LastAutoCorrection
import com.yrmuq.anji.core.typing.SaveWordBanner
import com.yrmuq.anji.core.typing.SaveWordCursor
import com.yrmuq.anji.core.typing.SaveWordTrigger
import com.yrmuq.anji.core.typing.SpatialBeamDecoder
import com.yrmuq.anji.core.typing.TouchSample
import com.yrmuq.anji.core.typing.WordReplacementMatcher
import com.yrmuq.anji.data.AnjiPreferences
import com.yrmuq.anji.data.AppLanguageMode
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
    private lateinit var personalDictionary: PersonalDictionary
    private lateinit var touchProfile: AdaptiveTouchProfile
    private lateinit var deepSeekPlugin: DeepSeekPlugin
    private lateinit var soundEngine: KeySoundEngine

    private var settings = KeyboardSettings()
    private var activePack: LanguagePack = languageRegistry.get("ru")
    private var activeLayer = KeyboardLayer.LETTERS
    private var shiftState = ShiftState.OFF
    private var lastShiftTapMs = 0L

    private var isSensitiveField = false
    private val currentTouches = ArrayList<TouchSample>()
    private val composingText = StringBuilder()
    private var previousWord: String? = null
    private var lastAutoCorrection: LastAutoCorrection? = null
    private var lastPluginReplacement: LastPluginReplacement? = null
    private var offerSaveWord: String? = null
    private val bannerCursor = SaveWordCursor()
    private var bannerTrigger = SaveWordTrigger.CURSOR
    private var bannerActive = false
    private var selectingForSwipe = false
    private var lastRenderedBannerKey: String? = null
    private var learningStateDirty = false
    private var lastPersistMs = 0L
    private var swipeBaseCursor: Int = -1
    private var swipeOffsets = intArrayOf(0)
    private var emojiPanel: EmojiPanel? = null
    private var isPluginBusy = false
    private var isToolbarExpanded = false
    private var ignoreSelectionResetUntilMs = 0L
    private var lastKeyTapMs = 0L
    private var editorHasComposingSpan = false
    private var activeEnterIcon = EnterKeyIcon.NEWLINE
    private var activeEnterActionId = EditorInfo.IME_ACTION_NONE

    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingBannerRunnable: Runnable? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var pluginJob: Job? = null

    private lateinit var rootContainer: LinearLayout
    private lateinit var suggestionStrip: LinearLayout
    private lateinit var toolbarToggleButton: TopBarIconButton
    private lateinit var suggestionSlotsContainer: LinearLayout
    private lateinit var expandedToolsContainer: LinearLayout
    private lateinit var toolSettingsButton: TopBarIconButton
    private lateinit var toolSelectAllButton: TopBarIconButton
    private lateinit var toolCopyButton: TopBarIconButton
    private lateinit var toolDeepSeekButton: TopBarIconButton
    private lateinit var pasteButton: TopBarIconButton
    private lateinit var presetMenuContainer: LinearLayout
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

        // Preload RU and EN dictionaries off main thread so typing is instant.
        scope.launch(Dispatchers.IO) {
            dictionaryRepo.getDictionary(activePack.code)
            val other = languageRegistry.nextAfter(activePack.code)
            dictionaryRepo.getDictionary(other.code)
        }
    }

    override fun onDestroy() {
        cancelPendingBannerTimer()
        preferences.unregisterListener(prefListener)
        soundEngine.release()
        persistLearningState()
        scope.cancel()
        super.onDestroy()
    }

    override fun onCreateInputView(): View {
        closeEmojiPanel()
        val screenW = resources.displayMetrics.widthPixels.coerceAtLeast(320)
        val outerMarginPx = (screenW * LayoutBuilder.OUTER_MARGIN_X_RATIO).toInt()
        val keyGapPx = (screenW * LayoutBuilder.KEY_GAP_X_RATIO).toInt()
        val topBarHeightPx = (screenW * LayoutBuilder.TOP_BAR_HEIGHT_RATIO).toInt()
        val topChipSizePx = (screenW * LayoutBuilder.TOP_CHIP_SIZE_RATIO).toInt()
        val topPadPx = (screenW * (12f / 1080f)).toInt()
        val topBottomPadPx = (screenW * (25f / 1080f)).toInt()

        // Align top-bar buttons to the 11-column Russian letter grid (1 + 2 + 2 + 2 + 2 + 2 = 11 keys).
        val usableWidthPx = (screenW - outerMarginPx * 2).coerceAtLeast(1)
        val ruKeyWidthPx = (usableWidthPx - keyGapPx * 10) / 11f
        val singleRuColWidthPx = ruKeyWidthPx.toInt().coerceAtLeast(1)
        val doubleRuColWidthPx = (ruKeyWidthPx * 2f + keyGapPx).toInt().coerceAtLeast(1)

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

        toolbarToggleButton = TopBarIconButton(this, TopBarIcon.CHEVRON_RIGHT).apply {
            contentDescription = getString(R.string.cd_toggle_tools)
            layoutParams = LinearLayout.LayoutParams(singleRuColWidthPx, topChipSizePx).apply {
                marginEnd = keyGapPx
            }
            setOnClickListener {
                isToolbarExpanded = !isToolbarExpanded
                if (!isToolbarExpanded) hidePresetMenu()
                updateTopBarModeVisual()
            }
        }
        suggestionStrip.addView(toolbarToggleButton)

        suggestionSlotsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
        }
        suggestionStrip.addView(suggestionSlotsContainer)

        expandedToolsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
        }

        toolSettingsButton = TopBarIconButton(this, TopBarIcon.SETTINGS).apply {
            contentDescription = getString(R.string.app_name)
            layoutParams = LinearLayout.LayoutParams(doubleRuColWidthPx, topChipSizePx).apply { marginEnd = keyGapPx }
            setOnClickListener {
                collapseToolbar()
                openAnjiSettings()
            }
        }
        toolDeepSeekButton = TopBarIconButton(this, TopBarIcon.DEEPSEEK).apply {
            contentDescription = getString(R.string.section_deepseek)
            layoutParams = LinearLayout.LayoutParams(doubleRuColWidthPx, topChipSizePx).apply { marginEnd = keyGapPx }
            setOnClickListener { onPluginButtonClicked() }
        }
        toolSelectAllButton = TopBarIconButton(this, TopBarIcon.SELECT_ALL).apply {
            contentDescription = getString(R.string.cd_select_all)
            layoutParams = LinearLayout.LayoutParams(doubleRuColWidthPx, topChipSizePx).apply { marginEnd = keyGapPx }
            setOnClickListener { handleSelectAllAction() }
        }
        toolCopyButton = TopBarIconButton(this, TopBarIcon.COPY).apply {
            contentDescription = getString(R.string.cd_copy)
            layoutParams = LinearLayout.LayoutParams(doubleRuColWidthPx, topChipSizePx)
            setOnClickListener { handleCopyAction() }
        }

        expandedToolsContainer.addView(toolSettingsButton)
        expandedToolsContainer.addView(toolDeepSeekButton)
        expandedToolsContainer.addView(toolSelectAllButton)
        expandedToolsContainer.addView(toolCopyButton)
        suggestionStrip.addView(expandedToolsContainer)

        pasteButton = TopBarIconButton(this, TopBarIcon.PASTE).apply {
            contentDescription = getString(R.string.cd_paste)
            layoutParams = LinearLayout.LayoutParams(doubleRuColWidthPx, topChipSizePx).apply {
                marginStart = keyGapPx
            }
            setOnClickListener { handlePasteAction() }
        }
        suggestionStrip.addView(pasteButton)
        rootContainer.addView(suggestionStrip)

        // KeyboardCanvasView measures its own height directly from screen width (0.5167 * W)
        keyboardView = KeyboardCanvasView(this).apply {
            listener = this@AnjiInputMethodService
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

        lastRenderedBannerKey = null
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
        bannerActive = false
        closeEmojiPanel()
        reloadSettings()
        isSensitiveField = isSensitiveEditor(info)
        bannerActive = info != null && !isSensitiveField && !isNumericEditor(info)
        bannerCursor.reset(if (info == null) -1 else minOf(info.initialSelStart, info.initialSelEnd))
        selectingForSwipe = false
        resetComposingState(clearPreviousWord = true)
        lastAutoCorrection = null
        lastPluginReplacement = null
        isToolbarExpanded = false
        cancelPendingBannerTimer()
        hidePresetMenu()

        activeLayer = if (isNumericEditor(info)) KeyboardLayer.SYMBOLS else KeyboardLayer.LETTERS
        shiftState = computeAutoShift(info)
        updateEnterKeyAction(info)
        if (settings.soundEnabled) soundEngine.warmUp()
        applyThemeAndLayout()
        if (info != null && info.initialSelStart == info.initialSelEnd) {
            refreshSaveBanner(SaveWordTrigger.CURSOR)
        } else {
            hideSaveBanner()
        }
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        bannerActive = false
        closeEmojiPanel()
        super.onFinishInputView(finishingInput)
        cancelPendingBannerTimer()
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
        if (selectingForSwipe) return
        val selectionCreated = newSelStart != newSelEnd
        val moved = oldSelStart != newSelStart || oldSelEnd != newSelEnd
        val keyboardMove = !selectionCreated && moved && bannerCursor.isKeyboardMove(newSelStart)
        val firstComposingUpdate = oldSelStart < 0 && composingText.isNotEmpty() && newSelStart == candidatesEnd
        val cursorMoved = moved && !selectionCreated && !keyboardMove && !firstComposingUpdate
        val cursorLeftComposing = candidatesStart >= 0 && newSelStart !in candidatesStart..candidatesEnd
        val withinInternalWindow = SystemClock.uptimeMillis() < ignoreSelectionResetUntilMs

        val movedInsideWord = cursorMoved && composingText.isNotEmpty() && newSelStart != candidatesEnd
        if (selectionCreated || cursorLeftComposing || movedInsideWord) {
            currentInputConnection?.finishComposingText()
            resetComposingState(clearPreviousWord = false)
            lastAutoCorrection = null
        } else if (composingText.isNotEmpty() && !withinInternalWindow && candidatesStart == -1 && candidatesEnd == -1) {
            val before = currentInputConnection?.getTextBeforeCursor(composingText.length + 2, 0)?.toString().orEmpty()
            if (before.endsWith(composingText.toString())) {
                editorHasComposingSpan = false
            } else {
                currentInputConnection?.finishComposingText()
                resetComposingState(clearPreviousWord = false)
                lastAutoCorrection = null
            }
        }

        when {
            selectionCreated -> {
                bannerCursor.reset(minOf(newSelStart, newSelEnd))
                hideSaveBanner()
            }
            cursorMoved -> refreshSaveBanner(SaveWordTrigger.CURSOR)
        }
        if (selectionCreated || cursorMoved || (!withinInternalWindow && composingText.isEmpty())) {
            syncAutoShift(currentInputConnection)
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
        closeEmojiPanel()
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
        if (::toolbarToggleButton.isInitialized) {
            val stdButtons = listOf(toolbarToggleButton, toolSettingsButton, toolSelectAllButton, toolCopyButton, pasteButton)
            for (btn in stdButtons) {
                btn.backgroundColorValue = palette.keyAction
                btn.iconColorValue = palette.keyText
                btn.cornerRadiusPx = cornerRadiusPx
            }
            toolDeepSeekButton.cornerRadiusPx = cornerRadiusPx
            updateTopBarModeVisual(palette)
        }
        window?.window?.let { win ->
            @Suppress("DEPRECATION")
            win.navigationBarColor = palette.background
            WindowCompat.getInsetsController(win, win.decorView).isAppearanceLightNavigationBars = !isNight
        }
    }

    private fun collapseToolbar() {
        if (isToolbarExpanded) {
            isToolbarExpanded = false
            hidePresetMenu()
            updateTopBarModeVisual()
        }
    }

    private fun updateTopBarModeVisual(palette: KeyboardPalette = resolvePalette()) {
        if (!::toolbarToggleButton.isInitialized) return
        toolbarToggleButton.flipHorizontally = isToolbarExpanded
        suggestionSlotsContainer.visibility = if (isToolbarExpanded) View.GONE else View.VISIBLE
        expandedToolsContainer.visibility = if (isToolbarExpanded) View.VISIBLE else View.GONE
        updatePluginButtonVisual(palette)
    }

    private fun handleSelectAllAction() {
        val ic = currentInputConnection ?: return
        commitComposingAsIs(ic)
        ic.performContextMenuAction(android.R.id.selectAll)
    }

    private fun handleCopyAction() {
        val ic = currentInputConnection ?: return
        commitComposingAsIs(ic)
        ic.performContextMenuAction(android.R.id.copy)
        collapseToolbar()
    }

    private fun handlePasteAction() {
        val ic = currentInputConnection ?: return
        val cm = getSystemService(CLIPBOARD_SERVICE) as? ClipboardManager ?: return
        val clip = cm.primaryClip ?: return
        if (clip.itemCount <= 0) return
        val text = clip.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
        if (text.isEmpty()) return
        commitComposingAsIs(ic)
        markInternalEditWindow()
        ic.commitText(text, 1)
        bannerCursor.expectEdit(text.length)
        lastAutoCorrection = null
        syncAutoShift(ic)
        refreshSaveBanner(SaveWordTrigger.TYPING)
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
        if (!::toolDeepSeekButton.isInitialized) return
        val visible = deepSeekPlugin.isVisible(isSensitiveField)
        toolDeepSeekButton.visibility = if (visible) View.VISIBLE else View.GONE
        toolDeepSeekButton.isEnabled = !isPluginBusy
        toolDeepSeekButton.isBusy = isPluginBusy
        toolDeepSeekButton.backgroundColorValue = if (isPluginBusy) palette.keyPressed else palette.keyAccent
        toolDeepSeekButton.iconColorValue = if (isPluginBusy) palette.keyText else palette.keyAccentContent
    }

    // --- KeyboardCanvasView.Listener ---

    override fun onGlobeHold() {
        val ic = currentInputConnection ?: return
        if (emojiPanel != null) return
        collapseToolbar()
        hidePresetMenu()
        cancelPendingBannerTimer()
        commitComposingAsIs(ic)
        lastAutoCorrection = null
        lastPluginReplacement = null
        val privateField = isSensitiveField ||
            ((currentInputEditorInfo?.imeOptions ?: 0) and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0
        val configuration = Configuration(resources.configuration)
        when (settings.appLanguage) {
            AppLanguageMode.RU -> configuration.setLocale(java.util.Locale.forLanguageTag("ru"))
            AppLanguageMode.EN -> configuration.setLocale(java.util.Locale.ENGLISH)
            AppLanguageMode.SYSTEM -> Unit
        }
        val panel = EmojiPanel(
            createConfigurationContext(configuration), keyboardView.palette, suggestionStrip.height,
            activePack, privateField, this, ::insertEmoji, ::closeEmojiPanel,
        )
        emojiPanel = panel
        rootContainer.addView(panel, rootContainer.indexOfChild(keyboardView),
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, keyboardView.height + suggestionStrip.height))
        suggestionStrip.visibility = View.GONE
        keyboardView.visibility = View.GONE
    }

    private fun insertEmoji(symbol: String): Boolean {
        val ic = currentInputConnection ?: return false
        markInternalEditWindow()
        if (!ic.commitText(symbol, 1)) return false
        bannerCursor.expectEdit(symbol.length)
        lastPluginReplacement = null
        lastAutoCorrection = null
        previousWord = null
        syncAutoShift(ic)
        return true
    }

    private fun closeEmojiPanel() {
        val panel = emojiPanel ?: return
        emojiPanel = null
        rootContainer.removeView(panel)
        suggestionStrip.visibility = View.VISIBLE
        keyboardView.visibility = View.VISIBLE
        refreshSaveBanner(SaveWordTrigger.CURSOR)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && emojiPanel != null) {
            closeEmojiPanel()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyTap(spec: KeySpec, touchX: Float, touchY: Float, geometry: LayoutGeometry) {
        val ic = currentInputConnection ?: return
        collapseToolbar()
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
                hideSaveBanner()
                scope.launch(Dispatchers.IO) {
                    dictionaryRepo.getDictionary(activePack.code)
                }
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
            refreshSaveBanner(SaveWordTrigger.TYPING)
        }
    }

    override fun onBackspaceRepeat(deleteWord: Boolean) {
        val ic = currentInputConnection ?: return
        detachStaleComposingIfCursorMoved(ic)

        if (composingText.isNotEmpty()) {
            if (deleteWord) {
                val len = composingText.length
                val hadSpan = editorHasComposingSpan
                resetComposingState(clearPreviousWord = false)
                bannerCursor.expectEdit(-len)
                if (hadSpan) {
                    ic.setComposingText("", 1)
                    ic.finishComposingText()
                } else {
                    ic.deleteSurroundingText(len, 0)
                }
                syncAutoShift(ic)
                refreshSaveBanner(SaveWordTrigger.DELETION)
            } else {
                handleBackspaceTap(ic)
            }
            return
        }
        if (deleteWord) {
            val before = ic.getTextBeforeCursor(128, 0)?.toString().orEmpty()
            if (before.isEmpty()) return
            val limit = (before.length - 48).coerceAtLeast(0)
            var idx = before.length
            while (idx > limit && before[idx - 1].isWhitespace()) idx--
            while (idx > limit && !before[idx - 1].isWhitespace()) idx--
            val toDelete = EmojiDeletion.offsets(before).first { it >= before.length - idx }
            bannerCursor.expectEdit(-toDelete)
            ic.deleteSurroundingText(toDelete, 0)
        } else {
            handleBackspaceTap(ic)
            return
        }
        syncAutoShift(ic)
        refreshSaveBanner(SaveWordTrigger.DELETION)
    }

    override fun onBackspaceSwipeAvailableChars(): Int {
        val ic = currentInputConnection ?: return 0
        commitComposingAsIs(ic)
        cancelPendingBannerTimer()
        val extracted = ic.getExtractedText(ExtractedTextRequest(), 0)
        swipeBaseCursor = extracted?.takeIf { it.selectionStart >= 0 }?.let { it.startOffset + it.selectionStart } ?: -1
        val before = ic.getTextBeforeCursor(512, 0)?.toString().orEmpty()
        swipeOffsets = EmojiDeletion.offsets(before)
        return swipeOffsets.lastIndex
    }

    override fun onBackspaceSwipeSelectionChanged(charCount: Int) {
        selectingForSwipe = charCount > 0
        val ic = currentInputConnection ?: return
        if (swipeBaseCursor >= 0) {
            val start = (swipeBaseCursor - swipeOffsets[charCount]).coerceAtLeast(0)
            ic.setSelection(start, swipeBaseCursor)
        }
        // Show crisp visual counter in suggestion strip during swipe-delete
        renderSwipeDeleteCounter(charCount)
    }

    override fun onBackspaceSwipeCommit(charCount: Int) {
        selectingForSwipe = false
        val ic = currentInputConnection ?: return
        if (swipeBaseCursor >= 0) bannerCursor.reset(swipeBaseCursor)
        bannerCursor.expectEdit(-swipeOffsets[charCount])
        if (charCount > 0) {
            if (swipeBaseCursor >= 0) {
                val start = (swipeBaseCursor - swipeOffsets[charCount]).coerceAtLeast(0)
                ic.beginBatchEdit()
                try {
                    ic.setSelection(start, swipeBaseCursor)
                    ic.commitText("", 1)
                } finally {
                    ic.endBatchEdit()
                }
            } else {
                ic.deleteSurroundingText(swipeOffsets[charCount], 0)
            }
            lastAutoCorrection = null
        } else if (swipeBaseCursor >= 0) {
            ic.setSelection(swipeBaseCursor, swipeBaseCursor)
        }
        swipeBaseCursor = -1
        syncAutoShift(ic)
        refreshSaveBanner(SaveWordTrigger.DELETION)
    }

    override fun onKeyFeedback(action: KeyAction, keyXRatio: Float) {
        if (settings.vibrationEnabled && settings.vibrationStrength > 0) {
            // Visual slider 1..100% maps to physical 1..30% so haptics stay crisp and subtle.
            val visual = settings.vibrationStrength.coerceIn(1, 100)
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
            } else {
                keyboardView.performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
            }
        }
        if (settings.soundEnabled && settings.soundVolume > 0) {
            soundEngine.playKeypress(
                volumePercent = settings.soundVolume,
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
                detachStaleComposingIfCursorMoved(ic)
                if (composingText.isNotEmpty() && !editorHasComposingSpan) {
                    reattachComposingSpan(ic, composingText.length)
                }
                // Always clear any stray editor composing span before starting a fresh word at the current cursor.
                if (composingText.isEmpty()) {
                    ic.finishComposingText()
                    absorbAdjacentPrefixIntoComposing(ic)
                }
                bannerCursor.expectEdit(text.length)
                composingText.append(text)
                currentTouches.add(TouchSample(touchX, touchY, text[0]))
                ic.setComposingText(composingText.toString(), 1)
                editorHasComposingSpan = true
            } finally {
                ic.endBatchEdit()
            }
            if (shiftState == ShiftState.ONCE) {
                shiftState = ShiftState.OFF
                keyboardView.shiftState = shiftState
            }
            refreshSaveBanner(SaveWordTrigger.TYPING)
        } else {
            detachStaleComposingIfCursorMoved(ic)
            if (composingText.isNotEmpty()) {
                commitWithAutocorrectIfNeeded(ic, trailingSeparator = text)
            } else {
                ic.finishComposingText()
                ic.commitText(text, 1)
                bannerCursor.expectEdit(text.length)
            }
            if (shiftState == ShiftState.ONCE) {
                shiftState = ShiftState.OFF
                keyboardView.shiftState = shiftState
            }
            if (text == "." || text == "!" || text == "?") {
                previousWord = null
            }
            syncAutoShift(ic)
            refreshSaveBanner(SaveWordTrigger.TYPING)
        }
    }

    private fun handleSpaceTap(ic: android.view.inputmethod.InputConnection) {
        detachStaleComposingIfCursorMoved(ic)
        if (!isSensitiveField && settings.wordReplacements.isNotEmpty() && tryApplyWordReplacementOnSpace(ic)) {
            syncAutoShift(ic)
            hideSaveBanner()
            return
        }
        if (composingText.isNotEmpty()) {
            commitWithAutocorrectIfNeeded(ic, trailingSeparator = " ")
        } else {
            // Safeguard: finish any stray composing region so Space never replaces an existing word.
            ic.finishComposingText()
            ic.commitText(" ", 1)
            bannerCursor.expectEdit(1)
        }
        syncAutoShift(ic)
        refreshSaveBanner(SaveWordTrigger.SPACE)
    }

    private fun tryApplyWordReplacementOnSpace(ic: android.view.inputmethod.InputConnection): Boolean {
        val rules = settings.wordReplacements
        if (rules.isEmpty()) return false
        val maxTriggerLen = rules.maxOfOrNull { it.trigger.trim().length } ?: 0
        if (maxTriggerLen <= 0) return false

        val before = ic.getTextBeforeCursor(maxTriggerLen + 4, 0)?.toString().orEmpty()
        val match = WordReplacementMatcher.matchTokenBeforeCursor(before, rules) ?: return false

        markInternalEditWindow()
        ic.beginBatchEdit()
        try {
            if (composingText.isNotEmpty() && composingText.toString() == match.matchedTrigger && editorHasComposingSpan) {
                ic.commitText(match.replacement, 1)
            } else {
                ic.finishComposingText()
                ic.deleteSurroundingText(match.matchedTrigger.length, 0)
                ic.commitText(match.replacement, 1)
            }
        } finally {
            ic.endBatchEdit()
        }
        resetComposingState(clearPreviousWord = false)
        lastAutoCorrection = LastAutoCorrection(
            originalTyped = match.matchedTrigger,
            committedWord = match.replacement,
            trailingSeparator = "",
            locale = activePack.code,
        )
        bannerCursor.expectEdit(match.replacement.length - match.matchedTrigger.length)
        previousWord = match.replacement
        return true
    }

    private fun handleEnterTap(ic: android.view.inputmethod.InputConnection) {
        detachStaleComposingIfCursorMoved(ic)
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
        syncAutoShift(ic)
        hideSaveBanner()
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
                    bannerCursor.expectEdit(-action.separatorLength)
                    lastAutoCorrection = action.updatedState
                    syncAutoShift(ic)
                    refreshSaveBanner(SaveWordTrigger.DELETION)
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
                    bannerCursor.expectEdit(action.originalTyped.length - action.committedLength)
                    previousWord = action.originalTyped
                    syncAutoShift(ic)
                    refreshSaveBanner(SaveWordTrigger.UNDO)
                    return
                }
                BackspaceUndoAction.None -> {
                    lastAutoCorrection = null
                }
            }
        }

        detachStaleComposingIfCursorMoved(ic)

        if (composingText.isNotEmpty()) {
            markInternalEditWindow()
            ic.beginBatchEdit()
            try {
                bannerCursor.expectEdit(-1)
                composingText.deleteCharAt(composingText.length - 1)
                if (currentTouches.isNotEmpty()) currentTouches.removeAt(currentTouches.lastIndex)
                if (editorHasComposingSpan) {
                    if (composingText.isEmpty()) {
                        ic.setComposingText("", 1)
                        ic.finishComposingText()
                        editorHasComposingSpan = false
                    } else {
                        ic.setComposingText(composingText.toString(), 1)
                    }
                } else {
                    ic.deleteSurroundingText(1, 0)
                }
            } finally {
                ic.endBatchEdit()
            }
            if (composingText.isEmpty()) syncAutoShift(ic)
            refreshSaveBanner(SaveWordTrigger.DELETION)
            return
        }

        markInternalEditWindow()
        ic.beginBatchEdit()
        try {
            ic.finishComposingText()
            val selected = ic.getSelectedText(0)
            if (!TextUtils.isEmpty(selected)) {
                bannerCursor.expectEdit(0)
                ic.commitText("", 1)
            } else {
                val before = ic.getTextBeforeCursor(128, 0)?.toString()
                if (before.isNullOrEmpty()) {
                    sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
                } else {
                    val units = EmojiDeletion.units(before)
                    bannerCursor.expectEdit(-units)
                    ic.deleteSurroundingText(units, 0)
                }
            }
        } finally {
            ic.endBatchEdit()
        }
        syncAutoShift(ic)
        refreshSaveBanner(SaveWordTrigger.DELETION)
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
        reattachComposingSpan(ic, prefix.length)
        editorHasComposingSpan = true
    }

    private fun reattachComposingSpan(ic: android.view.inputmethod.InputConnection, length: Int) {
        if (length <= 0) return
        val extractedText = ic.getExtractedText(ExtractedTextRequest(), 0)
        val cursor = extractedText?.selectionStart ?: -1
        if (cursor >= length && extractedText != null && extractedText.selectionStart == extractedText.selectionEnd) {
            ic.setComposingRegion(cursor - length, cursor)
        } else {
            val existing = ic.getTextBeforeCursor(length, 0)?.toString().orEmpty()
            if (existing.length == length) {
                ic.deleteSurroundingText(length, 0)
                ic.setComposingText(existing, 1)
            }
        }
    }

    private fun commitWithAutocorrectIfNeeded(
        ic: android.view.inputmethod.InputConnection,
        trailingSeparator: String,
    ) {
        val original = composingText.toString()
        val touchesSnapshot = currentTouches.toList()
        val loc = activePack.code
        val dict = if (!isSensitiveField) dictionaryRepo.getDictionary(loc) else null

        // Resolve Abyss autocorrect synchronously right on word boundary using warm trie cache.
        val corrected = if (!isSensitiveField && original.length >= 2) {
            val litFreq = dict?.lookupFrequency(original) ?: 0
            val litPersonal = personalDictionary.contains(original, loc)
            val skipDecode = litPersonal || litFreq >= 100
            if (skipDecode) {
                null
            } else {
                decoder.decode(
                    touches = touchesSnapshot,
                    literalWord = original,
                    locale = loc,
                    geometry = keyboardView.geometry,
                    adaptiveProfile = touchProfile,
                    dictionary = dict,
                    personalDictionary = personalDictionary,
                    previousWord = previousWord,
                    mode = AutocorrectMode.ABYSS,
                ).autocorrectWord
            }
        } else {
            null
        }
        val committed = corrected ?: original
        bannerCursor.expectEdit(committed.length - original.length + trailingSeparator.length)

        markInternalEditWindow()
        if (editorHasComposingSpan) {
            ic.commitText(committed + trailingSeparator, 1)
        } else {
            val before = ic.getTextBeforeCursor(original.length, 0)?.toString().orEmpty()
            if (before == original && !committed.equals(original, ignoreCase = false)) {
                ic.beginBatchEdit()
                try {
                    ic.deleteSurroundingText(original.length, 0)
                    ic.commitText(committed + trailingSeparator, 1)
                } finally {
                    ic.endBatchEdit()
                }
            } else if (trailingSeparator.isNotEmpty()) {
                ic.commitText(trailingSeparator, 1)
            }
        }
        editorHasComposingSpan = false

        if (!isSensitiveField && original.isNotEmpty()) {
            if (corrected != null && !corrected.equals(original, ignoreCase = true)) {
                lastAutoCorrection = LastAutoCorrection(
                    originalTyped = original,
                    committedWord = corrected,
                    trailingSeparator = trailingSeparator,
                    locale = loc,
                )
            } else {
                lastAutoCorrection = null
                personalDictionary.recordKnownWordUse(committed, loc)
            }

            if (touchesSnapshot.size == committed.length) {
                touchProfile.learnFromCommittedWord(loc, committed, touchesSnapshot, keyboardView.geometry)
            }
            previousWord?.let { prev ->
                personalDictionary.recordBigram(prev, committed, loc)
            }
            previousWord = committed
            markLearningDirtyAndMaybePersist()
        }

        resetComposingState(clearPreviousWord = false)
    }

    private fun detachStaleComposingIfCursorMoved(ic: android.view.inputmethod.InputConnection) {
        val nowMs = SystemClock.uptimeMillis()
        val pausedSinceLastTap = lastKeyTapMs > 0L && (nowMs - lastKeyTapMs) >= 180L
        lastKeyTapMs = nowMs
        if (composingText.isNotEmpty() && (!editorHasComposingSpan || pausedSinceLastTap)) {
            val before = ic.getTextBeforeCursor(composingText.length, 0)?.toString().orEmpty()
            if (before != composingText.toString()) {
                ic.finishComposingText()
                resetComposingState(clearPreviousWord = false)
            }
        }
    }

    private fun commitComposingAsIs(ic: android.view.inputmethod.InputConnection) {
        if (composingText.isNotEmpty()) {
            if (editorHasComposingSpan) ic.finishComposingText()
            resetComposingState(clearPreviousWord = false)
        }
    }

    private fun resetComposingState(clearPreviousWord: Boolean) {
        composingText.setLength(0)
        currentTouches.clear()
        editorHasComposingSpan = false
        offerSaveWord = null
        if (clearPreviousWord) previousWord = null
    }

    private fun cancelPendingBannerTimer() {
        pendingBannerRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingBannerRunnable = null
    }

    private fun hideSaveBanner() {
        cancelPendingBannerTimer()
        offerSaveWord = null
        renderSuggestionBar()
    }

    private fun wordAtCursor(trigger: SaveWordTrigger): String? {
        val ic = currentInputConnection ?: return null
        val limit = SaveWordBanner.CONTEXT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ic.getSurroundingText(limit, limit, 0)?.let { nearby ->
                val cursor = nearby.selectionStart
                if (cursor != nearby.selectionEnd || cursor !in 0..nearby.text.length) return null
                return SaveWordBanner.wordAtCursor(
                    nearby.text.substring(0, cursor), nearby.text.substring(cursor), activePack, trigger,
                )
            }
        }
        if (!ic.getSelectedText(0).isNullOrEmpty()) return null
        val before = ic.getTextBeforeCursor(limit, 0)?.toString() ?: return null
        val after = ic.getTextAfterCursor(limit, 0)?.toString() ?: return null
        return SaveWordBanner.wordAtCursor(before, after, activePack, trigger)
    }

    private fun unknownWordAtCursor(trigger: SaveWordTrigger): String? {
        if (!bannerActive || isSensitiveField || emojiPanel != null || selectingForSwipe) return null
        val word = wordAtCursor(trigger) ?: return null
        val loc = activePack.code
        if (personalDictionary.contains(word, loc)) return null
        return word.takeUnless { (dictionaryRepo.getDictionary(loc)?.lookupFrequency(it) ?: 0) > 0 }
    }

    private fun refreshSaveBanner(trigger: SaveWordTrigger) {
        cancelPendingBannerTimer()
        bannerTrigger = trigger
        if (!bannerActive || emojiPanel != null) {
            hideSaveBanner()
            return
        }
        val update = Runnable {
            pendingBannerRunnable = null
            offerSaveWord = unknownWordAtCursor(trigger)
            renderSuggestionBar()
        }
        if (trigger.delayMs == 0L) {
            update.run()
        } else {
            offerSaveWord = null
            renderSuggestionBar()
            pendingBannerRunnable = update
            mainHandler.postDelayed(update, trigger.delayMs)
        }
    }

    private fun KeyboardPalette.stripTextColor(): Int = if (isNightModeActive()) keyAccent else keyText

    private fun renderSuggestionBar() {
        if (!::suggestionSlotsContainer.isInitialized) return
        val palette = resolvePalette()
        updatePluginButtonVisual(palette)

        val undoPlugin = lastPluginReplacement
        val saveWord = offerSaveWord.takeIf { bannerActive && !isSensitiveField }
        val stripText = palette.stripTextColor()
        val bannerKey = "${undoPlugin != null}|${saveWord.orEmpty()}|${palette.keyAction}|$stripText|${palette.keyText}"
        if (bannerKey == lastRenderedBannerKey) return
        lastRenderedBannerKey = bannerKey

        suggestionSlotsContainer.removeAllViews()

        // 1. Undo chip right after a DeepSeek replacement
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

        // 2. Centered "+ word" banner only (no word suggestion slots)
        if (saveWord != null) {
            suggestionSlotsContainer.addView(
                makeActionChip(
                    label = "+ $saveWord",
                    bgColor = palette.keyAction,
                    textColor = stripText,
                ) {
                    if (saveWord != unknownWordAtCursor(bannerTrigger)) {
                        hideSaveBanner()
                        return@makeActionChip
                    }
                    personalDictionary.addExplicit(saveWord, activePack.code)
                    offerSaveWord = null
                    learningStateDirty = true
                    persistLearningStateAsync(force = true)
                    Toast.makeText(this, getString(R.string.ime_word_saved, saveWord), Toast.LENGTH_SHORT).show()
                    hideSaveBanner()
                }
            )
        }
    }

    private fun renderSwipeDeleteCounter(charCount: Int) {
        if (!::suggestionSlotsContainer.isInitialized) return
        lastRenderedBannerKey = null
        val palette = resolvePalette()
        suggestionSlotsContainer.removeAllViews()
        val tv = TextView(this).apply {
            text = if (charCount > 0) getString(R.string.ime_swipe_delete_count, charCount) else ""
            gravity = Gravity.CENTER
            typeface = Typeface.DEFAULT_BOLD
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(palette.stripTextColor())
            includeFontPadding = false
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
            ellipsize = TextUtils.TruncateAt.END
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(textColor)
            includeFontPadding = false
            setPadding((14 * d).toInt(), 0, (14 * d).toInt(), 0)
            background = GradientDrawable().apply {
                setColor(bgColor)
                cornerRadius = 8f * d
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                (34 * d).toInt(),
            ).apply {
                marginEnd = (6 * d).toInt()
            }
            setOnClickListener { onClick() }
        }
    }

    // --- DeepSeek Plugin ---

    private fun onPluginButtonClicked() {
        if (isPluginBusy) return
        when (val action = deepSeekPlugin.resolveTrigger(isSensitiveField)) {
            PluginTriggerAction.Unavailable -> return
            is PluginTriggerAction.RunImmediately -> {
                collapseToolbar()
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
                    collapseToolbar()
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
            Toast.makeText(this, getString(R.string.ime_plugin_no_text, AnjiErrorCode.DEEPSEEK_NO_TEXT.code), Toast.LENGTH_SHORT).show()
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
                Toast.makeText(this@AnjiInputMethodService, getString(R.string.ime_plugin_error, AnjiErrorCode.DEEPSEEK_UNEXPECTED.code), Toast.LENGTH_SHORT).show()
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

    private fun markLearningDirtyAndMaybePersist() {
        learningStateDirty = true
        val now = SystemClock.uptimeMillis()
        if (now - lastPersistMs >= 15_000L) {
            persistLearningStateAsync(force = false)
        }
    }

    private fun persistLearningStateAsync(force: Boolean = false) {
        if (!force && !learningStateDirty) return
        lastPersistMs = SystemClock.uptimeMillis()
        learningStateDirty = false
        scope.launch(Dispatchers.IO) { persistLearningState(force = true) }
    }

    private fun persistLearningState(force: Boolean = false) {
        if (!force && !learningStateDirty) return
        learningStateDirty = false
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
        if (!supportsAutoCapitalization(info)) return ShiftState.OFF
        val ic = currentInputConnection ?: return ShiftState.ONCE
        val before = ic.getTextBeforeCursor(32, 0)?.toString().orEmpty()
        return if (AutoCapsResolver.shouldCapitalize(before)) ShiftState.ONCE else ShiftState.OFF
    }

    private fun syncAutoShift(ic: android.view.inputmethod.InputConnection?) {
        if (shiftState == ShiftState.CAPS_LOCK) return
        val info = currentInputEditorInfo
        val nextShift = if (!supportsAutoCapitalization(info) || ic == null) {
            ShiftState.OFF
        } else {
            val before = ic.getTextBeforeCursor(32, 0)?.toString().orEmpty()
            if (AutoCapsResolver.shouldCapitalize(before)) ShiftState.ONCE else ShiftState.OFF
        }
        if (nextShift != shiftState) {
            shiftState = nextShift
            if (::keyboardView.isInitialized) {
                keyboardView.shiftState = shiftState
            }
        }
    }

    private fun supportsAutoCapitalization(info: EditorInfo?): Boolean {
        if (isSensitiveField || info == null) return false
        val inputType = info.inputType
        val cls = inputType and InputType.TYPE_MASK_CLASS
        if (cls != InputType.TYPE_CLASS_TEXT) return false
        val variation = inputType and InputType.TYPE_MASK_VARIATION
        if (variation == InputType.TYPE_TEXT_VARIATION_URI ||
            variation == InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS ||
            variation == InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS
        ) {
            return false
        }
        return true
    }
}
