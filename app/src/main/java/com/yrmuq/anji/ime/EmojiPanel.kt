package com.yrmuq.anji.ime

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.emoji2.bundled.BundledEmojiCompatConfig
import androidx.emoji2.text.EmojiCompat
import androidx.recyclerview.widget.RecyclerView
import com.yrmuq.anji.R
import com.yrmuq.anji.data.EmojiHistory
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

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

    private val history = EmojiHistory(context)
    private val labels = resources.getStringArray(R.array.emoji_categories)
    private val icons = listOf("🕘", "😀", "👋", "🌿", "🍕", "✈️", "⚽", "💡", "❤️", "🚩")
    private val bar = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
    private val pager = EmojiPager(context)
    private val tabs = CategoryTabs()
    private val tabScroll = HorizontalScrollView(context).apply {
        isHorizontalScrollBarEnabled = false
        addView(tabs, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
    }

    private val results = EmojiGrid()
    private val keyboard = KeyboardCanvasView(context).also {
        it.palette = colors
        it.listener = SearchKeys()
        it.enterKeyIcon = EnterKeyIcon.SEARCH
    }
    private var language = originalLanguage
    private val category get() = pager.currentItem
    private var recentChanged = false
    private var loadFailed = false
    private var entries = emptyList<EmojiEntry>()
    private var recent = emptyList<String>()
    private var bySymbol = emptyMap<String, EmojiEntry>()
    private var query = ""
    private var searchJob: Job? = null
    private var matches = emptyList<EmojiEntry>()
    private lateinit var queryField: TextView
    private lateinit var emptyResult: TextView
    private var shortcuts = emptyList<TextView>()
    private val searching get() = keyboard.visibility == VISIBLE

    private val pages = object : RecyclerView.Adapter<EmojiGrid>() {
        override fun getItemCount() = icons.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = EmojiGrid()

        override fun onBindViewHolder(holder: EmojiGrid, position: Int) {
            val items = if (position == 0) recent.mapNotNull(bySymbol::get)
                else entries.filter { it.category == position }
            holder.show(items, if (entries.isEmpty()) R.string.emoji_loading else R.string.emoji_no_recent)
        }
    }

    init {
        orientation = VERTICAL
        setBackgroundColor(colors.background)
        addView(bar, LayoutParams(LayoutParams.MATCH_PARENT, barHeight))
        pager.adapter = pages
        pager.onProgress = { position ->
            tabs.moveTo(position)
            tabs.select(position.roundToInt())
        }
        pager.onSettled = {
            // Keep the grid stable while picking several recent emoji in a row.
            if (category != 0 && recentChanged) pager.post { refreshRecent() }
        }
        addView(pager, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(results.itemView, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        addView(keyboard, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        showCategory(0)
    }

    private inner class EmojiGrid : RecyclerView.ViewHolder(FrameLayout(context)) {
        private var items = emptyList<EmojiEntry>()
        private val message = cell("", 13f)
        private val grid = GridView(context)
        private val cells = object : BaseAdapter() {
            override fun getCount() = items.size
            override fun getItem(position: Int) = items[position]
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
            val frame = itemView as FrameLayout
            frame.layoutParams = ViewGroup.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
            frame.addView(grid)
            frame.addView(message)
            grid.numColumns = GridView.AUTO_FIT
            grid.columnWidth = dp(42)
            grid.stretchMode = GridView.STRETCH_COLUMN_WIDTH
            grid.setOnItemClickListener { _, _, position, _ ->
                listener.onKeyFeedback(KeyAction.CHARACTER, 0.5f)
                choose(items[position])
            }
        }

        fun show(entries: List<EmojiEntry>, empty: Int) {
            items = entries
            message.text = if (loadFailed) {
                context.getString(R.string.toast_error_code, AnjiErrorCode.EMOJI_CATALOG.code)
            } else context.getString(empty)
            grid.visibility = if (items.isEmpty()) GONE else VISIBLE
            message.visibility = if (items.isEmpty()) VISIBLE else GONE
            grid.adapter = cells
        }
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
            bySymbol = entries.associateBy { it.symbol }
            recent = history.load().filter { it in bySymbol }
            pages.notifyDataSetChanged()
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

    private inner class CategoryTabs : LinearLayout(context) {
        private val highlight = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colors.keyPressed }
        private val radius = dp(12).toFloat()
        private val tabWidth = dp(40)
        private var offset = 0f

        init {
            setWillNotDraw(false)
            icons.forEachIndexed { index, icon ->
                addView(button(render(icon), labels[index]) { pager.setCurrentItem(index, true) })
            }
        }

        fun select(index: Int) {
            for (i in 0 until childCount) getChildAt(i).isSelected = i == index
        }

        fun moveTo(position: Float) {
            offset = (if (layoutDirection == LAYOUT_DIRECTION_RTL) icons.lastIndex - position else position) * tabWidth
            invalidate()
            val scroll = parent as? HorizontalScrollView ?: return
            if (scroll.width < tabWidth) return
            val left = offset.roundToInt()
            val right = left + tabWidth
            when {
                left < scroll.scrollX -> scroll.scrollTo(left, 0)
                right > scroll.scrollX + scroll.width -> scroll.scrollTo(right - scroll.width, 0)
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            canvas.drawRoundRect(offset, 0f, offset + tabWidth, height.toFloat(), radius, radius, highlight)
        }
    }

    private fun showCategory(index: Int) {
        searchJob?.cancel()
        query = ""
        keyboard.visibility = GONE
        results.itemView.visibility = GONE
        pager.visibility = VISIBLE
        pager.setCurrentItem(index, false)
        bar.removeAllViews()
        bar.addView(button(if (originalLanguage.code == "ru") "АБВ" else "ABC", context.getString(R.string.cd_back), 14f, close))
        bar.addView(button(render("🔎"), context.getString(R.string.emoji_search)) { beginSearch() })
        bar.addView(tabScroll, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        tabs.select(index)
        tabs.moveTo(index.toFloat())
        bar.addView(button("⌫", context.getString(R.string.btn_delete), 21f) {
            listener.onBackspaceRepeat(false)
        })
    }

    private fun refreshRecent() {
        recentChanged = false
        pages.notifyItemChanged(0)
    }

    private fun choose(entry: EmojiEntry) {
        if (!insert(entry.symbol)) return
        if (!privateField) {
            recent = EmojiCatalog.record(recent, entry.symbol, privateField)
            history.edit(recent).apply()
            if (category != 0 || searching || query.isNotEmpty()) refreshRecent() else recentChanged = true
        }
        if (searching || query.isNotEmpty()) showCategory(if (recent.isEmpty()) category else 0)
    }

    private fun beginSearch() {
        pager.visibility = GONE
        results.itemView.visibility = GONE
        keyboard.visibility = VISIBLE
        keyboard.spaceLanguageLabel = language.displayName
        keyboard.setRows(language.letterRows)
        bar.removeAllViews()
        bar.addView(button("‹", context.getString(R.string.cd_back), 28f) { showCategory(category) })
        queryField = cell("", 14f).apply {
            hint = context.getString(R.string.emoji_search)
            setHintTextColor(currentTextColor)
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(this@EmojiPanel.colors.keyNormal)
            }
            setOnClickListener { if (query.isNotBlank()) expandResults() }
        }
        bar.addView(queryField, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        val row = scrollRow()
        emptyResult = cell(context.getString(R.string.emoji_no_results), 12f)
        row.addView(emptyResult)
        shortcuts = List(12) { index ->
            button("", "", 22f) { matches.getOrNull(index)?.let(::choose) }.also { row.addView(it) }
        }
        bar.addView(button("×", context.getString(R.string.emoji_clear), 22f) { query = ""; updateSearch() })
        updateSearch()
    }

    private fun findMatches(show: (List<EmojiEntry>) -> Unit) {
        searchJob?.cancel()
        val needle = query
        val source = entries
        searchJob = scope.launch {
            val hits = withContext(Dispatchers.Default) { EmojiCatalog.search(source, needle) }
            show(hits)
        }
    }

    private fun updateSearch() {
        searchJob?.cancel()
        queryField.text = query
        val params = queryField.layoutParams as LayoutParams
        params.weight = if (query.isBlank()) 4f else 0.65f
        queryField.layoutParams = params
        emptyResult.visibility = GONE
        matches = emptyList()
        shortcuts.forEach { it.visibility = GONE }
        if (query.isBlank()) return
        findMatches { hits ->
            matches = hits
            if (hits.isEmpty()) emptyResult.visibility = VISIBLE
            shortcuts.forEachIndexed { index, button ->
                val item = hits.getOrNull(index) ?: return@forEachIndexed
                button.text = render(item.symbol)
                button.contentDescription = description(item)
                button.visibility = VISIBLE
            }
        }
    }

    private fun expandResults() {
        if (query.isBlank()) return showCategory(category)
        keyboard.visibility = GONE
        bar.removeAllViews()
        bar.addView(button("‹", context.getString(R.string.cd_back), 28f) { beginSearch() })
        bar.addView(cell(query, 15f).apply { setOnClickListener { beginSearch() } }, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        bar.addView(button("×", context.getString(R.string.emoji_clear), 22f) { showCategory(category) })
        results.itemView.visibility = VISIBLE
        results.show(emptyList(), R.string.emoji_loading)
        findMatches { results.show(it, R.string.emoji_no_results) }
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
