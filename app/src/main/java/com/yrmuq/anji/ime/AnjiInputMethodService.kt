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
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.view.inputmethod.InputMethodSubtype
import com.yrmuq.anji.core.typing.TokenGuard
import kotlinx.coroutines.NonCancellable
import com.yrmuq.anji.core.plugin.PluginDocument
import kotlinx.coroutines.CancellationException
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
import com.yrmuq.anji.core.layout.KeyBounds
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
import com.yrmuq.anji.core.typing.EditedWord
import com.yrmuq.anji.core.typing.EditorSelection
import com.yrmuq.anji.core.typing.EditorWindow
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
import com.yrmuq.anji.ui.LocalNetworkAccess
import com.yrmuq.anji.core.plugin.ServerNetwork
import kotlinx.coroutines.ensureActive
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
    private var personalDictionary = PersonalDictionary()
    private var touchProfile = AdaptiveTouchProfile()
    private var dictionaryReady = false
    private var touchReady = false
    private var loading: Job? = null
    private var storageReady = false
    private var subtypeChecked = false
    private var privateEditor = true
    private var literalField = false
    private var protectedToken = false
    private var startedBetweenWords = false
    private var followsNumber = false
    private var saving = false
    private var swipeCounter: TextView? = null
    private lateinit var deepSeekPlugin: DeepSeekPlugin
    private lateinit var soundEngine: KeySoundEngine

    private var settings = KeyboardSettings()
    private var activePack: LanguagePack = languageRegistry.get("ru")
    private var activeLayer = KeyboardLayer.LETTERS
    private var shiftState = ShiftState.OFF
    private var lastShiftTapMs = 0L

    private var isSensitiveField = false
    private val currentTouches = ArrayList<TouchSample>()
    private var composingGeometry: LayoutGeometry? = null
    private val composingText = StringBuilder()
    private var composingSuffix = ""
    private var editedWord: EditedWord? = null
    private var previousWord: String? = null
    private var lastTypedWord: String? = null
    private var lastAutoCorrection: LastAutoCorrection? = null
    private var lastPluginReplacement: LastPluginReplacement? = null
    private var offerSaveWord: String? = null
    private val bannerCursor = SaveWordCursor()
    private var editorSelection = EditorSelection()
    private var bannerTrigger = SaveWordTrigger.CURSOR
    private var bannerActive = false
    private var selectingForSwipe = false
    private var lastRenderedBannerKey: String? = null
    private var learningStateDirty = false
    private var lastPersistMs = 0L
    private var swipeOrigin: EditorWindow? = null
    private var swipeConnection: InputConnection? = null
    private var swipeUnits = 0
    private var swipeOffsets = intArrayOf(0)
    private var emojiPanel: EmojiPanel? = null
    private var inputSession = 0L
    private var pendingResult: String? = null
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

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == AnjiPreferences.LEARNING_RELOAD) {
            reloadSettings()
            loadLearningState()
            return@OnSharedPreferenceChangeListener
        }
        if (key == "active_locale" && preferences.activeLocale() == activePack.code) return@OnSharedPreferenceChangeListener
        if (!preferences.updateFeedback(key, settings) { settings = it }) reloadSettings()
    }

    private fun loadDictionary(locale: String) {
        if (dictionaryRepo.cached(locale) != null) return
        scope.launch {
            val loaded = withContext(Dispatchers.IO) { dictionaryRepo.getDictionary(locale) }
            if (loaded == null) storageError(AnjiErrorCode.DICTIONARY_LOAD)
            else if (bannerActive && activePack.code == locale && pendingBannerRunnable == null) {
                refreshSaveBanner(bannerTrigger)
            }
        }
    }

    private fun storageError(code: AnjiErrorCode) {
        val message = when (code) {
            AnjiErrorCode.DICTIONARY_LOAD -> R.string.language_unavailable
            AnjiErrorCode.PERSONAL_DICT_SAVE, AnjiErrorCode.ADAPTIVE_TOUCH_SAVE -> R.string.save_failed
            else -> R.string.storage_unavailable
        }
        Toast.makeText(applicationContext, getString(message, code.code), Toast.LENGTH_LONG).show()
    }

    private fun loadLearningState() {
        loading?.cancel()
        loading = scope.launch {
            try {
                withContext(Dispatchers.IO) { preferences.prepareStorage() }
                if (!storageReady) {
                    storageReady = true
                    reloadSettings()
                    if (isInputViewShown) checkInitialSubtype()
                    loadDictionary(activePack.code)
                }
            } catch (e: AnjiException) {
                storageError(e.errorCode)
                return@launch
            }
            try {
                personalDictionary = withContext(Dispatchers.IO) { preferences.loadPersonalDictionary() }
                dictionaryReady = true
                if (bannerActive && pendingBannerRunnable == null) refreshSaveBanner(bannerTrigger)
            } catch (e: AnjiException) {
                dictionaryReady = false
                storageError(e.errorCode)
            }
            try {
                touchProfile = withContext(Dispatchers.IO) { preferences.loadAdaptiveTouchProfile() }
                touchReady = true
            } catch (e: AnjiException) {
                touchReady = false
                storageError(e.errorCode)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        preferences = AnjiPreferences(this)
        dictionaryRepo = DictionaryRepository(this)
        storageReady = !preferences.needsRecovery
        if (storageReady) settings = runCatching { preferences.loadSettings() }.getOrDefault(KeyboardSettings())
        deepSeekPlugin = DeepSeekPlugin(configProvider = { settings.deepSeek })
        soundEngine = KeySoundEngine(this)
        if (settings.soundEnabled) soundEngine.warmUp()
        activePack = languageRegistry.get(settings.activeLocale)
        preferences.registerListener(prefListener)

        loadLearningState()
        loadDictionary(activePack.code)
    }

    override fun onDestroy() {
        cancelTyping()
        preferences.unregisterListener(prefListener)
        soundEngine.release()
        persistLearningStateAsync()
        scope.cancel()
        super.onDestroy()
    }

    override fun onCreateInputView(): View {
        cancelTyping()
        lastRenderedBannerKey = null
        closeEmojiPanel()
        val screenW = resources.displayMetrics.widthPixels.coerceAtLeast(320)
        val outerMarginPx = (screenW * LayoutBuilder.OUTER_MARGIN_X_RATIO).toInt()
        val keyGapPx = (screenW * LayoutBuilder.KEY_GAP_X_RATIO).toInt()
        swipeCounter = null
        val topWidth = minOf(screenW, (resources.configuration.screenHeightDp * resources.displayMetrics.density * 1.15f).toInt())
        val topBarHeightPx = (topWidth * LayoutBuilder.TOP_BAR_HEIGHT_RATIO).toInt()
        val topChipSizePx = (topWidth * LayoutBuilder.TOP_CHIP_SIZE_RATIO).toInt()
        val topPadPx = (topWidth * (12f / 1080f)).toInt()
        val topBottomPadPx = (topWidth * (25f / 1080f)).toInt()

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
        val liftAboveNavPx = (minOf(screenW, resources.displayMetrics.heightPixels) * 0.028f).toInt()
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

    private fun forgetTypingContext() {
        previousWord = null
        lastTypedWord = null
    }

    private fun cancelTyping() {
        editorSelection = EditorSelection()
        if (::keyboardView.isInitialized) keyboardView.cancelActiveTouch()
        selectingForSwipe = false
        swipeOrigin = null
        swipeConnection = null
        swipeUnits = 0
        swipeOffsets = intArrayOf(0)
        bannerActive = false
        cancelPendingBannerTimer()
        lastAutoCorrection = null
        lastKeyTapMs = 0L
        ignoreSelectionResetUntilMs = 0L
        resetComposingState(clearPreviousWord = true)
    }

    private fun endPluginSession() {
        inputSession++
        pluginJob?.cancel()
        if (isPluginBusy && ::deepSeekPlugin.isInitialized) deepSeekPlugin.cancelRequests()
        pluginJob = null
        isPluginBusy = false
        pendingResult = null
        lastPluginReplacement = null
    }

    override fun onStartInput(info: EditorInfo?, restarting: Boolean) {
        cancelTyping()
        endPluginSession()
        super.onStartInput(info, restarting)
    }

    override fun onFinishInput() {
        cancelTyping()
        endPluginSession()
        super.onFinishInput()
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        cancelTyping()
        endPluginSession()
        closeEmojiPanel()
        reloadSettings()
        checkInitialSubtype()
        isSensitiveField = isSensitiveEditor(info)
        privateEditor = info == null || isSensitiveField ||
            (info.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING) != 0
        literalField = info == null || preferLiteralInput(info.inputType, info.imeOptions)
        loadDictionary(activePack.code)
        bannerActive = info != null && !isSensitiveField && !literalField && !isNumericEditor(info)
        bannerCursor.reset(if (info == null) -1 else minOf(info.initialSelStart, info.initialSelEnd))
        if (info != null) editorSelection = EditorSelection(info.initialSelStart, info.initialSelEnd)
        isToolbarExpanded = false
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
        cancelTyping()
        endPluginSession()
        closeEmojiPanel()
        super.onFinishInputView(finishingInput)
        persistLearningStateAsync()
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
        editorSelection = EditorSelection(newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        if (selectingForSwipe) return
        val selectionCreated = newSelStart != newSelEnd
        val moved = oldSelStart != newSelStart || oldSelEnd != newSelEnd
        val priorCursor = bannerCursor.position
        val keyboardMove = !selectionCreated && moved && bannerCursor.isKeyboardMove(newSelStart)
        val firstComposingUpdate = oldSelStart < 0 && composingText.isNotEmpty() && newSelStart == candidatesEnd
        val cursorMoved = moved && !selectionCreated && !keyboardMove && !firstComposingUpdate
        if (cursorMoved || selectionCreated) {
            lastAutoCorrection = null
            forgetTypingContext()
        }
        val cursorLeftComposing = candidatesStart >= 0 && newSelStart !in candidatesStart..candidatesEnd
        val withinInternalWindow = SystemClock.uptimeMillis() < ignoreSelectionResetUntilMs

        val movedInsideWord = cursorMoved && composingText.isNotEmpty() && newSelStart != candidatesEnd
        if (selectionCreated || cursorLeftComposing || movedInsideWord) {
            if (selectionCreated) {
                editedWord = null
            } else if (cursorMoved && !protectedToken && currentTouches.any { !it.synthetic }) {
                editedWord = EditedWord.capture(composingText.toString(), composingSuffix, priorCursor, activePack)
            }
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

    @Suppress("DEPRECATION")
    private fun InputMethodSubtype.language() = languageTag.ifEmpty { locale }.take(2)

    private fun checkInitialSubtype() {
        if (subtypeChecked || !storageReady) return
        val manager = getSystemService(InputMethodManager::class.java) ?: return
        val subtype = manager.currentInputMethodSubtype ?: return
        val ime = manager.enabledInputMethodList.firstOrNull { it.packageName == packageName } ?: return
        if ((0 until ime.subtypeCount).none { ime.getSubtypeAt(it) == subtype }) return
        subtypeChecked = true
        useLanguage(subtype.language())
    }

    @Suppress("DEPRECATION")
    private fun syncSystemLanguage(language: String) {
        val manager = getSystemService(InputMethodManager::class.java) ?: return
        val ime = manager.enabledInputMethodList.firstOrNull { it.packageName == packageName } ?: return
        val subtype = (0 until ime.subtypeCount).map { ime.getSubtypeAt(it) }
            .firstOrNull { it.language() == language } ?: return
        // Some keyboards are allowed to switch only between explicitly enabled subtypes.
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                switchInputMethod(ime.id, subtype)
            } else {
                val token = window?.window?.attributes?.token ?: return
                manager.setInputMethodAndSubtype(token, ime.id, subtype)
            }
        }
    }

    override fun onCurrentInputMethodSubtypeChanged(newSubtype: InputMethodSubtype?) {
        super.onCurrentInputMethodSubtypeChanged(newSubtype)
        if (!::preferences.isInitialized || newSubtype == null || !storageReady) return
        subtypeChecked = true
        useLanguage(newSubtype.language())
    }

    private fun useLanguage(language: String) {
        if (language !in listOf("ru", "en") || language == activePack.code) return
        currentInputConnection?.let(::commitComposingAsIs)
        activePack = languageRegistry.get(language)
        if (storageReady) preferences.setActiveLocale(language)
        activeLayer = KeyboardLayer.LETTERS
        forgetTypingContext()
        lastAutoCorrection = null
        loadDictionary(language)
        if (::keyboardView.isInitialized) {
            closeEmojiPanel()
            applyThemeAndLayout()
            hideSaveBanner()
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
        if (!storageReady) return
        settings = runCatching { preferences.loadSettings() }.getOrDefault(settings)
        if (activePack.code != settings.activeLocale) {
            currentInputConnection?.let(::commitComposingAsIs)
            forgetTypingContext()
            lastAutoCorrection = null
            loadDictionary(settings.activeLocale)
        }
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
        lastPluginReplacement = null
        val clip = cm.primaryClip ?: return
        if (clip.itemCount <= 0) return
        val text = clip.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
        if (text.isEmpty()) return
        commitComposingAsIs(ic)
        forgetTypingContext()
        markInternalEditWindow()
        if (!ic.commitText(text, 1)) return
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
        val privateField = privateEditor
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
        forgetTypingContext()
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
        handleKeyTap(spec, touchX, touchY, synthetic = false)
    }

    override fun onVirtualKeyTap(key: KeyBounds, geometry: LayoutGeometry) {
        handleKeyTap(key.spec, key.centerX, key.centerY, synthetic = true)
    }

    private fun handleKeyTap(spec: KeySpec, touchX: Float, touchY: Float, synthetic: Boolean) {
        val ic = currentInputConnection ?: return
        collapseToolbar()
        hidePresetMenu()

        when (spec.action) {
            KeyAction.SHIFT -> handleShiftTap()
            KeyAction.SYMBOLS -> {
                // A layer switch does not finish a word. The next key may be a bracket or part of an address.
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
                subtypeChecked = true
                useLanguage(languageRegistry.nextAfter(activePack.code).code)
                syncSystemLanguage(activePack.code)
            }
            KeyAction.BACKSPACE -> handleBackspaceTap(ic)
            KeyAction.SPACE -> handleSpaceTap(ic)
            KeyAction.ENTER -> handleEnterTap(ic)
            KeyAction.CHARACTER -> handleCharacterTap(ic, spec.output, touchX, touchY, synthetic = synthetic)
        }
    }

    override fun onLongPressCharacter(output: String) {
        val ic = currentInputConnection ?: return
        hidePresetMenu()
        if (output.length == 1 && activePack.isWordChar(output[0]) && activeLayer == KeyboardLayer.LETTERS) {
            val bounds = keyboardView.geometry.keyForChar(output[0])
            val cx = bounds?.centerX ?: 0f
            val cy = bounds?.centerY ?: 0f
            handleCharacterTap(ic, output, cx, cy, preserveCase = true, synthetic = true)
        } else {
            handleCharacterTap(ic, output, 0f, 0f, preserveCase = true, synthetic = true)
        }
    }

    override fun onBackspaceRepeat(deleteWord: Boolean) {
        val ic = currentInputConnection ?: return
        if (deleteWord) editedWord = null
        detachStaleComposingIfCursorMoved(ic)

        if (composingText.isNotEmpty()) {
            if (deleteWord) {
                val len = composingText.length
                val hadSpan = editorHasComposingSpan
                resetComposingState(clearPreviousWord = false)
                val deleted = if (hadSpan) {
                    val removed = ic.setComposingText("", 1)
                    ic.finishComposingText()
                    removed
                } else {
                    ic.deleteSurroundingText(len, 0)
                }
                if (deleted) bannerCursor.expectEdit(-len)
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
            if (ic.deleteSurroundingText(toDelete, 0)) bannerCursor.expectEdit(-toDelete)
        } else {
            handleBackspaceTap(ic)
            return
        }
        syncAutoShift(ic)
        refreshSaveBanner(SaveWordTrigger.DELETION)
    }

    private fun readWindow(ic: InputConnection, left: Int, right: Int = 1, forWord: Boolean = false): EditorWindow? {
        val cursor = bannerCursor.position
        val reported = forWord && editorSelection.confirmsCursor(cursor)
        var relative: EditorWindow? = null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ic.getSurroundingText(left, right, 0)?.let { nearby ->
                if (nearby.offset >= 0) return EditorWindow.read(
                    nearby.text, nearby.offset, nearby.selectionStart, nearby.selectionEnd, left, right,
                )
                if (reported && nearby.offset == -1) {
                    relative = editorSelection.relativeWindow(
                        cursor, nearby.text, nearby.selectionStart, nearby.selectionEnd, left, right,
                    ) ?: return null
                }
            }
        }
        val state = ic.getExtractedText(ExtractedTextRequest().apply { hintMaxChars = left + right + 1 }, 0)
        if (state != null && state.partialStartOffset < 0) {
            return EditorWindow.read(state.text, state.startOffset, state.selectionStart, state.selectionEnd, left, right)
        }
        if (!reported) return null
        return relative ?: editorSelection.windowAtCursor(
            cursor, ic.getTextBeforeCursor(left, 0), ic.getSelectedText(0), ic.getTextAfterCursor(right, 0),
        )
    }

    override fun onBackspaceSwipeAvailableChars(): Int {
        val ic = currentInputConnection ?: return 0
        val origin = readWindow(ic, 512) ?: return 0
        if (origin.selection.isNotEmpty() || origin.before.isEmpty()) return 0
        collapseToolbar()
        hidePresetMenu()
        cancelPendingBannerTimer()
        selectingForSwipe = true
        swipeConnection = ic
        swipeOrigin = origin
        swipeUnits = 0
        swipeOffsets = EmojiDeletion.offsets(origin.before)
        if (editorHasComposingSpan) {
            ic.finishComposingText()
            editorHasComposingSpan = false
        }
        return swipeOffsets.lastIndex
    }

    override fun onBackspaceSwipeSelectionChanged(charCount: Int) {
        val origin = swipeOrigin ?: return
        val ic = swipeConnection?.takeIf { it === currentInputConnection } ?: return
        val units = swipeOffsets.getOrNull(charCount) ?: return
        if (ic.setSelection(origin.start - units, origin.start)) {
            swipeUnits = units
            renderSwipeDeleteCounter(charCount)
        }
    }

    override fun onBackspaceSwipeCommit(charCount: Int) {
        val origin = swipeOrigin ?: return
        val ic = swipeConnection
        swipeOrigin = null
        swipeConnection = null
        try {
            if (ic == null || ic !== currentInputConnection) return
            ic.beginBatchEdit()
            try {
                val current = readWindow(ic, 512)
                if (current?.matchesSwipe(origin, swipeUnits) != true) {
                    resetComposingState(clearPreviousWord = true)
                    lastAutoCorrection = null
                    return
                }
                markInternalEditWindow()
                if (charCount > 0 && swipeOffsets.getOrNull(charCount) == swipeUnits && swipeUnits > 0 &&
                    ic.commitText("", 1)) {
                    resetComposingState(clearPreviousWord = true)
                    bannerCursor.reset(origin.start)
                    bannerCursor.expectEdit(-swipeUnits)
                    lastPluginReplacement = null
                    lastAutoCorrection = null
                    rememberDeletion(ic, origin.before.takeLast(swipeUnits), origin.before.dropLast(swipeUnits))
                } else {
                    if (swipeUnits > 0 && !ic.setSelection(origin.start, origin.start)) {
                        resetComposingState(clearPreviousWord = true)
                        return
                    }
                    bannerCursor.reset(origin.start)
                    bannerCursor.expectEdit(0)
                    if (composingText.isNotEmpty()) {
                        editorHasComposingSpan = reattachComposingSpan(ic, composingText.toString())
                        if (!editorHasComposingSpan) resetComposingState(clearPreviousWord = true)
                    }
                }
            } finally {
                ic.endBatchEdit()
            }
            syncAutoShift(ic)
        } finally {
            swipeUnits = 0
            selectingForSwipe = false
            refreshSaveBanner(SaveWordTrigger.DELETION)
        }
    }

    override fun onKeyFeedback(action: KeyAction, keyXRatio: Float) {
        if (settings.vibrationEnabled && settings.vibrationStrength > 0) {
            // Visual slider 1..100% maps to physical 1..30% so haptics stay crisp and subtle.
            val visual = settings.vibrationStrength.coerceIn(1, 100)
            val physical = 1 + ((visual - 1) * 29) / 99
            run {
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
        synthetic: Boolean = false,
    ) {
        lastPluginReplacement = null
        val text = if (preserveCase || shiftState == ShiftState.OFF) rawOutput else rawOutput.uppercase()

        val isWordCharacter = text.length == 1 && activeLayer == KeyboardLayer.LETTERS && activePack.isWordChar(text[0])
        if (isWordCharacter && !isSensitiveField && !literalField) {
            editedWord = null
            lastAutoCorrection = null
            markInternalEditWindow()
            ic.beginBatchEdit()
            try {
                detachStaleComposingIfCursorMoved(ic)
                // A letter following a dot makes the preceding fragment part of a name or address.
                if (composingText.endsWith(".")) commitComposingAsIs(ic)
                if (composingText.isNotEmpty() && !editorHasComposingSpan) {
                    editorHasComposingSpan = reattachComposingSpan(ic, composingText.toString())
                    if (!editorHasComposingSpan) resetComposingState(clearPreviousWord = true)
                }
                if (composingText.length >= SpatialBeamDecoder.MAX_WORD_LENGTH) {
                    ic.finishComposingText()
                    resetComposingState(clearPreviousWord = true)
                }
                // Always clear any stray editor composing span before starting a fresh word at the current cursor.
                if (composingText.isEmpty()) {
                    ic.finishComposingText()
                    absorbAdjacentPrefixIntoComposing(ic)
                }
                composingText.append(text)
                if (ic.setComposingText(composingText.toString(), 1)) {
                    editorHasComposingSpan = true
                    if (currentTouches.isEmpty()) composingGeometry = keyboardView.geometry
                    currentTouches.add(TouchSample(touchX, touchY, text[0], synthetic = synthetic))
                } else {
                    ic.finishComposingText()
                    resetComposingState(clearPreviousWord = true)
                    if (!ic.commitText(text, 1)) return
                }
                bannerCursor.expectEdit(text.length)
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
            val punctuation = text.singleOrNull()?.let(TokenGuard::isPunctuation) == true
            if (punctuation) resumeEditedWord(ic) else editedWord = null
            if (activeLayer != KeyboardLayer.LETTERS && !punctuation && text != "...") commitComposingAsIs(ic)
            // Delay the decision on a first dot until Space, Enter or the next character.
            if (text == "." && composingText.isNotEmpty() && !composingText.endsWith(".") && !protectedToken) {
                if (editorHasComposingSpan && ic.setComposingText(composingText.toString() + ".", 1)) {
                    composingText.append('.')
                } else {
                    commitComposingAsIs(ic)
                    if (!ic.commitText(text, 1)) return
                }
                bannerCursor.expectEdit(1)
            } else if (composingText.isNotEmpty()) {
                if (text.any(TokenGuard::startsAddress)) protectedToken = true
                commitWithAutocorrectIfNeeded(ic, trailingSeparator = text)
            } else {
                ic.finishComposingText()
                if (!ic.commitText(text, 1)) return
                bannerCursor.expectEdit(text.length)
                lastAutoCorrection = if (punctuation) {
                    lastAutoCorrection?.appendSeparator(text, bannerCursor.position)
                } else null
            }
            if (shiftState == ShiftState.ONCE) {
                shiftState = ShiftState.OFF
                keyboardView.shiftState = shiftState
            }
            if (text in setOf(".", "!", "?", "…", "...") && composingText.isEmpty()) {
                forgetTypingContext()
            }
            syncAutoShift(ic)
            refreshSaveBanner(SaveWordTrigger.TYPING)
        }
    }

    private fun handleSpaceTap(ic: android.view.inputmethod.InputConnection) {
        lastPluginReplacement = null
        detachStaleComposingIfCursorMoved(ic)
        if (!isSensitiveField && settings.activeWordReplacements.isNotEmpty() && tryApplyWordReplacementOnSpace(ic)) {
            editedWord = null
            syncAutoShift(ic)
            hideSaveBanner()
            return
        }
        resumeEditedWord(ic)
        if (composingText.isNotEmpty()) {
            commitWithAutocorrectIfNeeded(ic, trailingSeparator = " ")
        } else {
            // Safeguard: finish any stray composing region so Space never replaces an existing word.
            ic.finishComposingText()
            if (ic.commitText(" ", 1)) {
                bannerCursor.expectEdit(1)
                lastAutoCorrection = lastAutoCorrection?.appendSeparator(" ", bannerCursor.position)
            }
        }
        syncAutoShift(ic)
        refreshSaveBanner(SaveWordTrigger.SPACE)
    }

    private fun tryApplyWordReplacementOnSpace(ic: InputConnection): Boolean {
        val rules = settings.activeWordReplacements
        val maxLength = rules.maxOfOrNull { it.trigger.length } ?: return false
        val window = readWindow(ic, maxLength + 1, forWord = true)
        val after = window?.after?.takeIf { it.isNotEmpty() } ?: ic.getTextAfterCursor(1, 0)
        if (after == null || after.firstOrNull()?.isWhitespace() == false || window?.selection?.isNotEmpty() == true) {
            commitComposingAsIs(ic)
            return false
        }
        if (window == null) {
            // An unrelated shortcut must not disable dictionary correction in a relative-only editor.
            if (composingText.isNotEmpty() && (!editorHasComposingSpan || !ic.getSelectedText(0).isNullOrEmpty() ||
                    ic.getTextBeforeCursor(composingText.length, 0)?.toString() != composingText.toString())) {
                commitComposingAsIs(ic)
            }
            return false
        }
        val match = WordReplacementMatcher.matchAtCursor(window, rules) ?: return false
        lastAutoCorrection = null
        when (replaceBefore(ic, window, match.matchedTrigger, match.replacement)) {
            WordEdit.UNCHANGED -> return false
            WordEdit.UNVERIFIED -> return true
            WordEdit.APPLIED -> Unit
        }
        lastAutoCorrection = LastAutoCorrection(
            cursorEnd = bannerCursor.position,
            originalTyped = match.matchedTrigger,
            committedWord = match.replacement,
            trailingSeparator = "",
            locale = activePack.code,
        )
        return true
    }

    private fun replaceBefore(
        ic: InputConnection, window: EditorWindow, expected: String, replacement: String,
    ): WordEdit {
        val session = inputSession
        fun current() = session == inputSession && currentInputConnection === ic &&
            !isSensitiveField && !isSensitiveEditor(currentInputEditorInfo)
        if (!current()) return WordEdit.UNVERIFIED
        val direct = editorHasComposingSpan && composingText.toString() == expected &&
            editorSelection.confirmsComposition(window.start, expected.length)
        markInternalEditWindow()
        if (!direct) commitComposingAsIs(ic)
        forgetTypingContext()
        val status = ic.writeReplacement(window, expected, replacement, direct, ::current) { readWindow(ic, it) }
        if (!current()) return WordEdit.UNVERIFIED
        if (direct) {
            if (status != WordEdit.APPLIED) ic.finishComposingText()
            resetComposingState(clearPreviousWord = false)
        }
        if (status == WordEdit.APPLIED) {
            bannerCursor.reset(window.start)
            bannerCursor.expectEdit(replacement.length - expected.length)
        }
        return status
    }

    private fun handleEnterTap(ic: android.view.inputmethod.InputConnection) {
        detachStaleComposingIfCursorMoved(ic)
        resumeEditedWord(ic)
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
        forgetTypingContext()
        syncAutoShift(ic)
        hideSaveBanner()
    }

    private fun handleBackspaceTap(ic: android.view.inputmethod.InputConnection) {
        lastPluginReplacement = null
        editedWord = null
        // Flush-cursor autocorrect revert:
        // 1st tap removes trailing space/separator so cursor sits flush against the corrected word;
        // 2nd tap (while flush) reverts the corrected word back to what the user typed.
        if (composingText.isEmpty() && lastAutoCorrection != null) {
            val undo = lastAutoCorrection!!
            lastAutoCorrection = null
            val window = readWindow(ic, undo.committedWord.length + undo.trailingSeparator.length + 1, forWord = true)
            if (window != null && window.selection.isEmpty() && undo.cursorEnd >= 0) {
                when (val action = AutocorrectUndoTracker.resolveBackspace(undo, window.before, window.start)) {
                    is BackspaceUndoAction.DeleteSeparatorOnly -> {
                        markInternalEditWindow()
                        ic.finishComposingText()
                        if (ic.deleteSurroundingText(action.separatorLength, 0)) {
                            bannerCursor.reset(window.start)
                            bannerCursor.expectEdit(-action.separatorLength)
                            lastAutoCorrection = action.updatedState
                            syncAutoShift(ic)
                            refreshSaveBanner(SaveWordTrigger.DELETION)
                        }
                        return
                    }
                    is BackspaceUndoAction.RevertWord -> {
                        if (replaceBefore(ic, window, undo.committedWord, action.originalTyped) == WordEdit.APPLIED) {
                            syncAutoShift(ic)
                            refreshSaveBanner(SaveWordTrigger.UNDO)
                        }
                        return
                    }
                    BackspaceUndoAction.None -> Unit
                }
            }
        }

        detachStaleComposingIfCursorMoved(ic)

        if (composingText.isNotEmpty()) {
            markInternalEditWindow()
            ic.beginBatchEdit()
            try {
                val updated = composingText.substring(0, composingText.lastIndex)
                val deleted = if (editorHasComposingSpan) ic.setComposingText(updated, 1)
                    else ic.deleteSurroundingText(1, 0)
                if (!deleted) return
                bannerCursor.expectEdit(-1)
                if (!composingText.endsWith(".") && currentTouches.isNotEmpty()) currentTouches.removeAt(currentTouches.lastIndex)
                composingText.deleteCharAt(composingText.lastIndex)
                if (!protectedToken && currentTouches.all { it.synthetic }) {
                    editedWord = EditedWord.capture(updated, composingSuffix, bannerCursor.position, activePack)
                }
                if (composingText.isEmpty()) {
                    if (editorHasComposingSpan) ic.finishComposingText()
                    editorHasComposingSpan = false
                    composingGeometry = null
                    composingSuffix = ""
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
            forgetTypingContext()
            if (!TextUtils.isEmpty(selected)) {
                if (ic.commitText("", 1)) {
                    bannerCursor.expectEdit(0)
                    rememberDeletion(ic, selected)
                }
            } else {
                val before = ic.getTextBeforeCursor(128, 0)?.toString()
                if (before.isNullOrEmpty()) {
                    sendDownUpKeyEvents(KeyEvent.KEYCODE_DEL)
                } else {
                    val units = EmojiDeletion.units(before)
                    if (ic.deleteSurroundingText(units, 0)) {
                        bannerCursor.expectEdit(-units)
                        rememberDeletion(ic, before.takeLast(units), before.dropLast(units))
                    }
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

    private fun rememberDeletion(ic: InputConnection, removed: CharSequence?, remainingBefore: String? = null) {
        if (isSensitiveField || literalField || removed.isNullOrEmpty() ||
            removed.length > SpatialBeamDecoder.MAX_WORD_LENGTH || !removed.all(activePack::isWordChar)) return
        // Editors can defer the deletion until endBatchEdit. The sides of the removed range stay the same.
        val before = remainingBefore ?: ic.getTextBeforeCursor(128, 0)?.toString() ?: return
        val after = ic.getTextAfterCursor(128, 0)?.toString() ?: return
        editedWord = EditedWord.capture(before, after, bannerCursor.position, activePack)
    }

    private fun resumeEditedWord(ic: InputConnection) {
        val edit = editedWord ?: return
        if (composingText.isNotEmpty()) return
        editedWord = null
        if (isSensitiveField || literalField || lastAutoCorrection != null || edit.end != bannerCursor.position) return
        val window = readWindow(ic, 128, 128, forWord = true) ?: return
        if (!edit.matches(window, activePack) || currentInputConnection !== ic) return
        if (!ic.setComposingRegion(edit.end - edit.text.length, edit.end)) return
        previousWord = AdjacentWordExtractor.extract(window.before, activePack::isWordChar).previousWord
        followsNumber = TokenGuard.followsNumber(window.before, edit.text.length)
        protectedToken = false
        startedBetweenWords = false
        editedWord = edit
        restoreComposingText(edit.text)
    }

    private fun absorbAdjacentPrefixIntoComposing(ic: android.view.inputmethod.InputConnection) {
        previousWord = null
        protectedToken = true
        startedBetweenWords = false
        followsNumber = false
        val nearby = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ic.getSurroundingText(128, 128, 0)?.let {
                if (it.offset == -1) {
                    editorSelection.relativeWindow(bannerCursor.position, it.text, it.selectionStart, it.selectionEnd, 128, 128)
                } else EditorWindow.read(it.text, it.offset, it.selectionStart, it.selectionEnd, 128, 128)
            }
        } else null
        val before = nearby?.before ?: ic.getTextBeforeCursor(128, 0)?.toString() ?: return
        val after = nearby?.after ?: ic.getTextAfterCursor(128, 0)?.toString() ?: return
        val extracted = AdjacentWordExtractor.extract(before, activePack::isWordChar)
        val prefix = extracted.currentWordPrefix
        composingSuffix = after.takeWhile(activePack::isWordChar)
        protectedToken = TokenGuard.protectsWord(before, after, prefix.length, composingSuffix.length)
        startedBetweenWords = TokenGuard.allowsSingleLetter(before, after)
        followsNumber = TokenGuard.followsNumber(before, prefix.length)
        previousWord = extracted.previousWord
        if (prefix.isEmpty()) return
        if (prefix.length >= SpatialBeamDecoder.MAX_WORD_LENGTH || !reattachComposingSpan(ic, prefix)) {
            protectedToken = true
            return
        }
        restoreComposingText(prefix)
    }

    private fun restoreComposingText(prefix: String) {
        markInternalEditWindow()
        composingText.setLength(0)
        composingText.append(prefix)
        currentTouches.clear()
        val visible = keyboardView.geometry
        val geom = if (activeLayer == KeyboardLayer.LETTERS) visible else
            LayoutBuilder.computeGeometry(activePack.letterRows, visible.width, visible.height)
        composingGeometry = geom
        for (ch in prefix) {
            val bounds = geom.keyForChar(ch)
            currentTouches.add(
                TouchSample(
                    x = bounds?.centerX ?: 0f,
                    y = bounds?.centerY ?: 0f,
                    literalChar = ch,
                    synthetic = true,
                )
            )
        }

        // Prefer non-destructive setComposingRegion when cursor offset is available so editors never flicker or drop state.
        editorHasComposingSpan = true
    }

    private fun reattachComposingSpan(ic: InputConnection, prefix: String): Boolean {
        if (prefix.isEmpty()) return false
        val window = readWindow(ic, prefix.length + 1, forWord = true) ?: return false
        if (window.selection.isNotEmpty() || !window.before.endsWith(prefix)) return false
        if (window.start > prefix.length && (window.before.length == prefix.length ||
                activePack.isWordChar(window.before.first()))) return false
        return ic.setComposingRegion(window.start - prefix.length, window.start)
    }

    private fun commitWithAutocorrectIfNeeded(
        ic: android.view.inputmethod.InputConnection,
        trailingSeparator: String,
    ) {
        val composing = composingText.toString()
        val original = composing.removeSuffix(".")
        val separator = if (composing.length != original.length) ".$trailingSeparator" else trailingSeparator
        val touchesSnapshot = currentTouches
        val geometry = composingGeometry ?: keyboardView.geometry
        val loc = activePack.code
        val wordEnd = bannerCursor.position - (composing.length - original.length)
        val edited = editedWord?.let { it.text == original && it.end == wordEnd } == true
        editedWord = null
        val eligible = !isSensitiveField && !literalField && !protectedToken && composingSuffix.isEmpty() &&
            original.length <= SpatialBeamDecoder.MAX_WORD_LENGTH
        val dict = if (eligible) dictionaryRepo.cached(loc) else null

        // Resolve Abyss autocorrect synchronously right on word boundary using warm trie cache.
        val singleLetter = original.length == 1 && loc == "ru" && startedBetweenWords &&
            separator.firstOrNull()?.let { it == ' ' || TokenGuard.isPunctuation(it) } == true
        val corrected = if (dict != null && (singleLetter || original.length >= 2)) {
            decoder.decode(
                touches = touchesSnapshot,
                literalWord = original,
                locale = loc,
                geometry = geometry,
                adaptiveProfile = touchProfile,
                dictionary = dict,
                personalDictionary = personalDictionary,
                previousWord = previousWord,
                mode = AutocorrectMode.ABYSS,
                suggestions = false,
                editedWord = edited,
                trailingSeparator = separator,
                followsNumber = followsNumber,
            ).autocorrectWord
        } else null
        val committed = corrected ?: original
        markInternalEditWindow()
        val written = if (editorHasComposingSpan) {
            ic.commitText(committed + separator, 1)
        } else {
            if (committed != original && reattachComposingSpan(ic, composing)) {
                ic.commitText(committed + separator, 1)
            } else {
                if (trailingSeparator.isNotEmpty() && ic.commitText(trailingSeparator, 1)) {
                    bannerCursor.expectEdit(trailingSeparator.length)
                }
                false
            }
        }
        if (!written) {
            lastAutoCorrection = null
            resetComposingState(clearPreviousWord = true)
            return
        }
        bannerCursor.expectEdit(committed.length - original.length + trailingSeparator.length)
        editorHasComposingSpan = false

        val changed = corrected != null && !corrected.equals(original, ignoreCase = true)
        lastAutoCorrection = if (changed) {
            LastAutoCorrection(original, committed, separator, loc, bannerCursor.position)
        } else null
        // Machine guesses and reconstructed taps are not evidence of user preference.
        if (eligible && original.isNotEmpty()) {
            if (!privateEditor && !changed && touchesSnapshot.any { !it.synthetic }) {
                if (dictionaryReady) {
                    personalDictionary.recordKnownWordUse(committed, loc)
                    previousWord?.takeIf { it == lastTypedWord }?.let {
                        personalDictionary.recordBigram(it, committed, loc)
                    }
                }
                if (touchReady && touchesSnapshot.size == committed.length) {
                    touchProfile.learnFromCommittedWord(loc, committed, touchesSnapshot, geometry)
                }
                lastTypedWord = committed
                markLearningDirtyAndMaybePersist()
            } else lastTypedWord = null
            previousWord = committed
            if (separator.any { it in ".!?…\n" }) forgetTypingContext()
        } else forgetTypingContext()

        resetComposingState(clearPreviousWord = false)
    }

    private fun detachStaleComposingIfCursorMoved(ic: android.view.inputmethod.InputConnection) {
        val nowMs = SystemClock.uptimeMillis()
        val pausedSinceLastTap = lastKeyTapMs > 0L && (nowMs - lastKeyTapMs) >= 180L
        lastKeyTapMs = nowMs
        if (composingText.isNotEmpty() && (!editorHasComposingSpan || pausedSinceLastTap)) {
            val before = ic.getTextBeforeCursor(composingText.length, 0)?.toString()
                ?: readWindow(ic, composingText.length, forWord = true)?.takeIf { it.selection.isEmpty() }?.before
            if (before != composingText.toString()) {
                ic.finishComposingText()
                resetComposingState(clearPreviousWord = false)
            }
        }
    }

    private fun commitComposingAsIs(ic: android.view.inputmethod.InputConnection) {
        editedWord = null
        if (composingText.isNotEmpty()) {
            if (editorHasComposingSpan) ic.finishComposingText()
            resetComposingState(clearPreviousWord = false)
        }
    }

    private fun resetComposingState(clearPreviousWord: Boolean) {
        followsNumber = false
        composingSuffix = ""
        if (clearPreviousWord) editedWord = null
        composingText.setLength(0)
        currentTouches.clear()
        composingGeometry = null
        editorHasComposingSpan = false
        offerSaveWord = null
        if (clearPreviousWord) forgetTypingContext()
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
        if (protectedToken && composingText.isNotEmpty()) return null
        val loc = activePack.code
        val dict = dictionaryRepo.cached(loc) ?: return null
        if (!dictionaryReady || personalDictionary.contains(word, loc) || SpatialBeamDecoder.isSupplemental(word, loc)) return null
        return word.takeUnless { dict.lookupFrequency(it) > 0 }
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
        if (selectingForSwipe) {
            renderSwipeDeleteCounter(swipeOffsets.indexOf(swipeUnits))
            return
        }
        val palette = resolvePalette()
        updatePluginButtonVisual(palette)

        val undoPlugin = lastPluginReplacement
        val saveWord = offerSaveWord.takeIf { bannerActive && !isSensitiveField }
        val stripText = palette.stripTextColor()
        val bannerKey = "${pendingResult != null}|${undoPlugin != null}|${saveWord.orEmpty()}|${palette.keyAction}|$stripText|${palette.keyText}"
        if (bannerKey == lastRenderedBannerKey) return
        lastRenderedBannerKey = bannerKey

        suggestionSlotsContainer.removeAllViews()

        // 1. Undo chip right after a DeepSeek replacement
        if (pendingResult != null && !isSensitiveField) {
            suggestionSlotsContainer.addView(
                makeActionChip(getString(R.string.insert_result), palette.keyAction, palette.keyText) {
                    val result = pendingResult ?: return@makeActionChip
                    val ic = currentInputConnection ?: return@makeActionChip
                    if (isSensitiveEditor(currentInputEditorInfo)) return@makeActionChip
                    commitComposingAsIs(ic)
                    val doc = readDocument(ic) ?: return@makeActionChip editorFailure()
                    if (doc.start != doc.end) return@makeActionChip editorFailure()
                    if (!doc.fits(result, removed = 0)) return@makeActionChip editorFailure(AnjiErrorCode.DEEPSEEK_LIMIT)
                    if (!ic.commitText(result, 1)) return@makeActionChip editorFailure()
                    pendingResult = null
                    forgetTypingContext()
                    lastAutoCorrection = null
                    bannerCursor.reset(doc.start + result.length)
                    hideSaveBanner()
                    renderSuggestionBar()
                }
            )
        } else if (undoPlugin != null) {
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
                    val locale = activePack.code
                    val session = inputSession
                    scope.launch {
                        try {
                            withContext(NonCancellable + Dispatchers.IO) {
                                preferences.editDictionary { it.addExplicit(saveWord, locale) }
                            }
                            if (session == inputSession) {
                                Toast.makeText(this@AnjiInputMethodService, getString(R.string.ime_word_saved, saveWord), Toast.LENGTH_SHORT).show()
                            }
                        } catch (e: AnjiException) {
                            storageError(e.errorCode)
                        }
                    }
                    hideSaveBanner()
                }
            )
        }
    }

    private fun renderSwipeDeleteCounter(charCount: Int) {
        if (!::suggestionSlotsContainer.isInitialized) return
        lastRenderedBannerKey = null
        val palette = resolvePalette()
        val tv = swipeCounter ?: TextView(this).apply {
            gravity = Gravity.CENTER
            typeface = Typeface.DEFAULT_BOLD
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            includeFontPadding = false
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.MATCH_PARENT,
            )
        }
        swipeCounter = tv
        tv.setTextColor(palette.stripTextColor())
        if (tv.parent == null) {
            suggestionSlotsContainer.removeAllViews()
            suggestionSlotsContainer.addView(tv)
        }
        tv.text = if (charCount > 0) resources.getQuantityString(R.plurals.ime_swipe_delete_count, charCount, charCount) else ""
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

    private fun readDocument(ic: InputConnection): PluginDocument? {
        val state = ic.getExtractedText(ExtractedTextRequest(), 0) ?: return null
        val text = state.text?.toString() ?: return null
        if (text.length > PluginDocument.LIMIT || state.partialStartOffset >= 0) return null
        val lo = minOf(state.selectionStart, state.selectionEnd)
        val hi = maxOf(state.selectionStart, state.selectionEnd)
        if (lo < 0 || hi > text.length) return null
        return PluginDocument.verified(
            text, state.startOffset, lo, hi, ic.getSelectedText(0)?.toString(),
            ic.getTextBeforeCursor(lo + 1, 0)?.toString(),
            ic.getTextAfterCursor(text.length - hi + 1, 0)?.toString(),
        )
    }

    private fun editorFailure(code: AnjiErrorCode = AnjiErrorCode.EDITOR_WRITE) {
        val message = when (code) {
            AnjiErrorCode.LOCAL_NETWORK -> R.string.local_error
            AnjiErrorCode.DEEPSEEK_LIMIT -> R.string.result_too_long
            AnjiErrorCode.EDITOR_UNCONFIRMED -> R.string.result_unconfirmed
            AnjiErrorCode.EDITOR_READ -> R.string.editor_read_failed
            AnjiErrorCode.EDITOR_WRITE -> R.string.editor_changed
            AnjiErrorCode.DEEPSEEK_INCOMPLETE -> R.string.incomplete_result
            AnjiErrorCode.DEEPSEEK_NO_TEXT -> R.string.ime_plugin_no_text
            else -> R.string.ime_plugin_error
        }
        Toast.makeText(this, getString(message, code.code), Toast.LENGTH_LONG).show()
    }

    private fun replaceVerified(ic: InputConnection, expected: PluginDocument, from: Int, to: Int, value: String): Boolean {
        ic.beginBatchEdit()
        try {
            if (readDocument(ic) != expected) return false
            if (!ic.setSelection(from, to)) return false
            if (readDocument(ic) != expected.copy(start = from, end = to)) return false
            if (!ic.commitText(value, 1)) {
                ic.setSelection(expected.start, expected.end)
                return false
            }
            bannerCursor.reset(from + value.length)
            lastAutoCorrection = null
            forgetTypingContext()
            hideSaveBanner()
        } finally {
            ic.endBatchEdit()
        }
        return true
    }

    private fun runDeepSeekPreset(preset: PromptPreset) {
        val ic = currentInputConnection ?: return
        if (isSensitiveField || isSensitiveEditor(currentInputEditorInfo) || isPluginBusy) return
        commitComposingAsIs(ic)
        val original = readDocument(ic) ?: return editorFailure(AnjiErrorCode.EDITOR_READ)
        val input = original.target
        if (input.isEmpty()) return editorFailure(AnjiErrorCode.DEEPSEEK_NO_TEXT)
        val session = inputSession
        val config = settings.deepSeek
        pendingResult = null
        lastPluginReplacement = null
        isPluginBusy = true
        renderSuggestionBar()
        pluginJob = scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    if (!LocalNetworkAccess.granted(this@AnjiInputMethodService) &&
                        ServerNetwork.needsPermission(config.serverUrl)) {
                        throw AnjiException(AnjiErrorCode.LOCAL_NETWORK, "Local network permission required")
                    }
                    ensureActive()
                    deepSeekPlugin.execute(input, preset, isSensitiveField = false, config = config)
                }
                if (session != inputSession || ic !== currentInputConnection || config != settings.deepSeek ||
                    isSensitiveEditor(currentInputEditorInfo) || isSensitiveField) return@launch
                if (!original.fits(result)) {
                    editorFailure(AnjiErrorCode.DEEPSEEK_LIMIT)
                } else if (replaceVerified(ic, original, original.from, original.to, result)) {
                    val undo = LastPluginReplacement(original, result)
                    if (readDocument(ic) == undo.expected) lastPluginReplacement = undo
                    else editorFailure(AnjiErrorCode.EDITOR_UNCONFIRMED)
                } else {
                    pendingResult = result
                    editorFailure()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (session == inputSession) {
                    val code = (e as? AnjiException)?.errorCode ?: AnjiErrorCode.DEEPSEEK_UNEXPECTED
                    editorFailure(code)
                }
            } finally {
                if (session == inputSession) {
                    isPluginBusy = false
                    renderSuggestionBar()
                }
            }
        }
    }

    private fun revertLastPluginReplacement() {
        val undo = lastPluginReplacement ?: return
        val ic = currentInputConnection ?: return
        val from = undo.original.from
        if (isSensitiveEditor(currentInputEditorInfo) ||
            !replaceVerified(ic, undo.expected, from, from + undo.result.length, undo.original.target)) {
            editorFailure()
        } else if (readDocument(ic)?.text != undo.original.text) {
            editorFailure(AnjiErrorCode.EDITOR_UNCONFIRMED)
        }
        lastPluginReplacement = null
        renderSuggestionBar()
    }

    private fun markLearningDirtyAndMaybePersist() {
        learningStateDirty = true
        val now = SystemClock.uptimeMillis()
        if (now - lastPersistMs >= 15_000L) {
            persistLearningStateAsync()
        }
    }

    private fun persistLearningStateAsync() {
        if ((!dictionaryReady && !touchReady) || !learningStateDirty || saving) return
        lastPersistMs = SystemClock.uptimeMillis()
        learningStateDirty = false
        saving = true
        scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            try {
                withContext(NonCancellable + Dispatchers.IO) {
                    if (dictionaryReady) preferences.savePersonalDictionary(personalDictionary)
                    if (touchReady) preferences.saveAdaptiveTouchProfile(touchProfile)
                }
            } catch (e: Exception) {
                learningStateDirty = true
                storageError((e as? AnjiException)?.errorCode ?: AnjiErrorCode.PERSONAL_DICT_SAVE)
                return@launch
            } finally {
                saving = false
            }
            if (!bannerActive && learningStateDirty) persistLearningStateAsync()
        }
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
