package com.yrmuq.anji.ime

import android.content.Context
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.emoji2.bundled.BundledEmojiCompatConfig
import androidx.emoji2.text.EmojiCompat
import com.yrmuq.anji.R
import com.yrmuq.anji.core.emoji.EmojiCatalog
import com.yrmuq.anji.core.emoji.EmojiEntry
import com.yrmuq.anji.core.errors.AnjiErrorCode
import com.yrmuq.anji.core.layout.KeyAction
import com.yrmuq.anji.core.layout.KeySpec
import com.yrmuq.anji.core.layout.LanguagePack
import com.yrmuq.anji.core.layout.LanguageRegistry
import com.yrmuq.anji.core.layout.LayoutGeometry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

internal class EmojiPanel(
    context: Context,
    private val colors: KeyboardPalette,
    barHeight: Int,
    private val originalLanguage: LanguagePack,
    private val privateField: Boolean,
    private val listener: KeyboardCanvasView.Listener,
    private val insert: (String) -> Boolean,
    private val close: () -> Unit,
) : LinearLayout(context) {
    private val scope = CoroutineScope(Dispatchers.Main.immediate)
    private val compat = if (EmojiCompat.isConfigured()) EmojiCompat.get() else {
        val config = BundledEmojiCompatConfig(context.applicationContext, Dispatchers.IO.asExecutor())
        EmojiCompat.init(config.setUseAfterUpdatableSystemFonts(true))
    }
    private val fontCallback = object : EmojiCompat.InitCallback() {
        override fun onInitialized() = load()
        override fun onFailed(throwable: Throwable?) = load()
    }

    private val store = context.getSharedPreferences("emoji_history", Context.MODE_PRIVATE)
    private val labels = resources.getStringArray(R.array.emoji_categories)
    private val icons = listOf("🕘", "😀", "👋", "🌿", "🍕", "✈️", "⚽", "💡", "❤️", "🚩")
    private val bar = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    private val message = cell("", 13f)
    private val grid = SwipeGrid(context) { direction ->
        if (query.isEmpty()) showCategory((category + direction).coerceIn(0, icons.lastIndex))
    }
    private val keyboard = KeyboardCanvasView(context).also {
        it.palette = colors
        it.listener = SearchKeys()
        it.enterKeyIcon = EnterKeyIcon.SEARCH
    }
    private var language = originalLanguage
    private var category = 0
    private var loadFailed = false
    private var entries = emptyList<EmojiEntry>()
    private var recent = emptyList<String>()
    private var shown = emptyList<EmojiEntry>()
    private var query = ""
    private val searching get() = keyboard.visibility == VISIBLE

    private val cells = object : BaseAdapter() {
        override fun getCount() = shown.size
        override fun getItem(position: Int) = shown[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, recycled: View?, parent: ViewGroup): View {
            val item = getItem(position)
            return ((recycled as? TextView) ?: cell("", 24f).apply {
                layoutParams = android.widget.AbsListView.LayoutParams(LayoutParams.MATCH_PARENT, dp(44))
            }).apply {
                text = render(item.symbol)
                contentDescription = description(item)
            }
        }
    }

    init {
        orientation = VERTICAL
        setBackgroundColor(colors.background)
        addView(bar, LayoutParams(LayoutParams.MATCH_PARENT, barHeight))
        grid.apply {
            numColumns = GridView.AUTO_FIT
            columnWidth = dp(42)
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            adapter = cells
            setOnItemClickListener { _, _, position, _ ->
                listener.onKeyFeedback(KeyAction.CHARACTER, 0.5f)
                choose(shown[position])
            }
        }
        addView(grid, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(message, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(keyboard, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        showCategory(0)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (compat.loadState == EmojiCompat.LOAD_STATE_LOADING || compat.loadState == EmojiCompat.LOAD_STATE_DEFAULT) {
            compat.registerInitCallback(fontCallback)
        } else load()
    }

    override fun onDetachedFromWindow() {
        compat.unregisterInitCallback(fontCallback)
        scope.coroutineContext.cancelChildren()
        super.onDetachedFromWindow()
    }

    private companion object {
        @Volatile private var renderable: List<EmojiEntry>? = null

        fun supportedEntries(compat: EmojiCompat): List<EmojiEntry> {
            renderable?.let { return it }
            val fontReady = compat.loadState == EmojiCompat.LOAD_STATE_SUCCEEDED
            val paint = Paint()
            val supported = EmojiCatalog.entries.filter {
                paint.hasGlyph(it.symbol) || (fontReady &&
                    compat.getEmojiMatch(it.symbol, Int.MAX_VALUE) == EmojiCompat.EMOJI_SUPPORTED)
            }
            if (fontReady) renderable = supported
            return supported
        }
    }

    private fun load() {
        scope.launch {
            entries = withContext(Dispatchers.Default) {
                runCatching { supportedEntries(compat) }.getOrDefault(emptyList())
            }
            loadFailed = entries.isEmpty()
            val allowed = entries.mapTo(HashSet()) { it.symbol }
            recent = store.getString("recent", "").orEmpty().split(' ').filter { it in allowed }.distinct().take(30)
            when {
                searching -> updateSearch()
                query.isNotBlank() -> expandResults()
                else -> showCategory(if (category == 0 && recent.isEmpty()) 1 else category)
            }
        }
    }

    private fun render(symbol: String): CharSequence =
        if (compat.loadState == EmojiCompat.LOAD_STATE_SUCCEEDED) compat.process(symbol) ?: symbol else symbol

    private fun description(entry: EmojiEntry) =
        if (resources.configuration.locales[0].language == "ru") entry.russian else entry.english

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun cell(label: CharSequence, size: Float) = TextView(context).apply {
        text = label
        setTextSize(TypedValue.COMPLEX_UNIT_DIP, size * resources.configuration.fontScale.coerceIn(1f, 1.2f))
        gravity = Gravity.CENTER
        setTextColor(colors.keyText)
        setSingleLine()
        ellipsize = TextUtils.TruncateAt.START
    }

    private fun button(label: CharSequence, hint: String, size: Float = 18f, action: () -> Unit) =
        cell(label, size).apply {
            contentDescription = hint
            layoutParams = LayoutParams(dp(40), LayoutParams.MATCH_PARENT)
            setOnClickListener {
                listener.onKeyFeedback(KeyAction.CHARACTER, 0.5f)
                action()
            }
        }

    private fun scrollRow(): LinearLayout {
        val row = LinearLayout(context)
        val scroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(row, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
        }
        bar.addView(scroll, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        return row
    }

    private fun showCategory(index: Int) {
        category = index
        query = ""
        keyboard.visibility = GONE
        bar.removeAllViews()
        bar.addView(button(if (originalLanguage.code == "ru") "АБВ" else "ABC", context.getString(R.string.cd_back), 14f, close))
        bar.addView(button(render("🔎"), context.getString(R.string.emoji_search)) { beginSearch() })
        val tabs = scrollRow()
        icons.forEachIndexed { i, icon ->
            val tab = button(render(icon), labels[i]) { showCategory(i) }
            if (i == index) {
                tab.isSelected = true
                tab.background = GradientDrawable().apply {
                    cornerRadius = dp(12).toFloat()
                    setColor(this@EmojiPanel.colors.keyPressed)
                }
                tab.post { tab.requestRectangleOnScreen(android.graphics.Rect(0, 0, tab.width, tab.height), true) }
            }
            tabs.addView(tab)
        }
        bar.addView(button("⌫", context.getString(R.string.btn_delete), 21f) {
            listener.onBackspaceRepeat(false)
        })
        val items = if (index == 0) recent.mapNotNull(entries.associateBy { it.symbol }::get)
            else entries.filter { it.category == index }
        showGrid(items, if (entries.isEmpty()) R.string.emoji_loading else R.string.emoji_no_recent)
    }

    private fun showGrid(items: List<EmojiEntry>, empty: Int) {
        shown = items
        cells.notifyDataSetChanged()
        grid.setSelection(0)
        grid.visibility = if (items.isEmpty()) GONE else VISIBLE
        message.visibility = if (items.isEmpty()) VISIBLE else GONE
        if (loadFailed) {
            message.text = context.getString(R.string.toast_error_code, AnjiErrorCode.EMOJI_CATALOG.code)
        } else message.setText(empty)
    }

    private fun choose(entry: EmojiEntry) {
        if (!insert(entry.symbol)) return
        if (!privateField) {
            recent = EmojiCatalog.record(recent, entry.symbol, privateField)
            store.edit().putString("recent", recent.joinToString(" ")).apply()
        }
        if (searching || query.isNotEmpty()) showCategory(if (recent.isEmpty()) category else 0)
    }

    private fun beginSearch() {
        grid.visibility = GONE
        message.visibility = GONE
        keyboard.visibility = VISIBLE
        keyboard.spaceLanguageLabel = language.displayName
        keyboard.setRows(language.letterRows)
        updateSearch()
    }

    private fun updateSearch() {
        bar.removeAllViews()
        bar.addView(button("‹", context.getString(R.string.cd_back), 28f) { showCategory(category) })
        val hint = context.getString(R.string.emoji_search)
        val field = cell(query.ifEmpty { hint }, 14f)
        field.background = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            setColor(this@EmojiPanel.colors.keyNormal)
        }
        field.setOnClickListener { if (query.isNotBlank()) expandResults() }
        bar.addView(field, LayoutParams(0, LayoutParams.MATCH_PARENT, if (query.isBlank()) 4f else 0.65f))
        val row = scrollRow()
        if (query.isNotBlank()) {
            val hits = EmojiCatalog.search(entries, query)
            if (hits.isEmpty()) row.addView(cell(context.getString(R.string.emoji_no_results), 12f))
            hits.take(12).forEach { entry ->
                row.addView(button(render(entry.symbol), description(entry), 22f) { choose(entry) })
            }
        }
        bar.addView(button("×", context.getString(R.string.emoji_clear), 22f) { query = ""; updateSearch() })
    }

    private fun expandResults() {
        if (query.isBlank()) return showCategory(category)
        keyboard.visibility = GONE
        bar.removeAllViews()
        bar.addView(button("‹", context.getString(R.string.cd_back), 28f) { beginSearch() })
        bar.addView(cell(query, 15f).apply { setOnClickListener { beginSearch() } }, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        bar.addView(button("×", context.getString(R.string.emoji_clear), 22f) { showCategory(category) })
        showGrid(EmojiCatalog.search(entries, query), R.string.emoji_no_results)
    }

    // Search keys never use the host editor's input connection.
    private inner class SearchKeys : KeyboardCanvasView.Listener {
        override fun onKeyTap(spec: KeySpec, touchX: Float, touchY: Float, geometry: LayoutGeometry) {
            when (spec.action) {
                KeyAction.LANGUAGE_SWITCH -> { language = LanguageRegistry().nextAfter(language.code); beginSearch() }
                KeyAction.CHARACTER -> onLongPressCharacter(spec.output)
                KeyAction.SPACE -> onLongPressCharacter(" ")
                KeyAction.ENTER -> expandResults()
                KeyAction.BACKSPACE -> onBackspaceRepeat(false)
                KeyAction.SYMBOLS -> keyboard.setRows(language.symbolRows)
                KeyAction.SYMBOLS_MORE -> keyboard.setRows(language.moreSymbolRows)
                KeyAction.LETTERS -> keyboard.setRows(language.letterRows)
                KeyAction.SHIFT -> keyboard.shiftState =
                    if (keyboard.shiftState == ShiftState.OFF) ShiftState.ONCE else ShiftState.OFF
            }
        }

        override fun onLongPressCharacter(output: String) {
            if (query.length >= 64) return
            query += if (keyboard.shiftState == ShiftState.OFF) output else output.uppercase()
            keyboard.shiftState = ShiftState.OFF
            updateSearch()
        }

        override fun onGlobeHold() = showCategory(category)
        override fun onBackspaceRepeat(deleteWord: Boolean) = onBackspaceSwipeCommit(1)
        override fun onBackspaceSwipeAvailableChars() = query.length
        override fun onBackspaceSwipeSelectionChanged(charCount: Int) = Unit
        override fun onBackspaceSwipeCommit(charCount: Int) {
            query = query.dropLast(charCount)
            updateSearch()
        }
        override fun onKeyFeedback(action: KeyAction, keyXRatio: Float) = listener.onKeyFeedback(action, keyXRatio)
    }
}

private class SwipeGrid(context: Context, val change: (Int) -> Unit) : GridView(context) {
    private var x = 0f
    private var y = 0f
    private var horizontal = false

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> { x = event.x; y = event.y; horizontal = false }
            MotionEvent.ACTION_MOVE -> if (!horizontal && abs(x - event.x) > width * 0.12f &&
                abs(x - event.x) > abs(y - event.y) * 1.5f) {
                horizontal = true
                val cancel = MotionEvent.obtain(event)
                cancel.action = MotionEvent.ACTION_CANCEL
                super.onTouchEvent(cancel)
                cancel.recycle()
            }
            MotionEvent.ACTION_UP -> if (horizontal) change(if (event.x < x) 1 else -1)
        }
        return horizontal || super.onTouchEvent(event)
    }
}
