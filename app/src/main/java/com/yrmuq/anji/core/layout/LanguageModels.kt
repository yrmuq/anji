package com.yrmuq.anji.core.layout

enum class KeyAction {
    CHARACTER,
    SHIFT,
    BACKSPACE,
    SYMBOLS,
    LETTERS,
    SYMBOLS_MORE,
    LANGUAGE_SWITCH,
    SPACE,
    ENTER,
}

data class KeySpec(
    val label: String,
    val output: String = label,
    val action: KeyAction = KeyAction.CHARACTER,
    val weight: Float = 1.0f,
    val longPressChars: List<String> = emptyList(),
)

data class KeyBounds(
    val spec: KeySpec,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val centerX: Float get() = (left + right) * 0.5f
    val centerY: Float get() = (top + bottom) * 0.5f
    val width: Float get() = right - left
    val height: Float get() = bottom - top

    fun contains(x: Float, y: Float): Boolean = x in left..right && y in top..bottom
}

data class LayoutGeometry(
    val width: Float,
    val height: Float,
    val keys: List<KeyBounds>,
) {
    private val charKeyMap: Map<Char, KeyBounds> by lazy {
        buildMap {
            for (k in this@LayoutGeometry.keys) {
                if (k.spec.action == KeyAction.CHARACTER && k.spec.output.length == 1) {
                    val ch = k.spec.output[0].lowercaseChar()
                    putIfAbsent(ch, k)
                }
            }
        }
    }

    val averageKeyWidth: Float by lazy {
        val charKeys = keys.filter { it.spec.action == KeyAction.CHARACTER && it.spec.output.length == 1 }
        if (charKeys.isEmpty()) 100f else charKeys.map { it.width }.average().toFloat()
    }

    val averageKeyHeight: Float by lazy {
        val charKeys = keys.filter { it.spec.action == KeyAction.CHARACTER && it.spec.output.length == 1 }
        if (charKeys.isEmpty()) 120f else charKeys.map { it.height }.average().toFloat()
    }

    // The correction search looks up the same letters thousands of times.
    // Index frequent alphabets directly so Cyrillic chars do not require boxing.
    private val letterKeys: Array<KeyBounds?> by lazy {
        arrayOfNulls<KeyBounds>(0x500).also { indexed ->
            for ((ch, key) in charKeyMap) {
                if (ch.code < indexed.size) indexed[ch.code] = key
                for (variant in key.spec.longPressChars) {
                    val letter = variant.singleOrNull()?.lowercaseChar() ?: continue
                    if (letter.isLetter() && letter.code < indexed.size) indexed[letter.code] = key
                }
            }
        }
    }

    fun keyForChar(ch: Char): KeyBounds? {
        val lower = ch.lowercaseChar()
        return if (lower.code < 0x500) letterKeys[lower.code] else charKeyMap[lower]
    }

    fun findKeyAt(x: Float, y: Float): KeyBounds? {
        keys.firstOrNull { it.contains(x, y) }?.let { return it }
        // Guard the gap above the spacebar so tapping the lower edge of Row-3 letters never fires Space.
        val spaceKey = keys.firstOrNull { it.spec.action == KeyAction.SPACE }
        val candidates = if (spaceKey != null && y < spaceKey.top) {
            keys.filter { it.spec.action != KeyAction.SPACE }
        } else {
            keys
        }
        return candidates.minByOrNull { k ->
            val dx = x - k.centerX
            val dy = y - k.centerY
            dx * dx + dy * dy
        }
    }

    fun nearbyCharKeys(x: Float, y: Float, maxRadiusMultiplier: Float = 1.9f): List<Pair<Char, Float>> {
        val rx = averageKeyWidth.coerceAtLeast(1f)
        val ry = averageKeyHeight.coerceAtLeast(1f)
        val maxDistSq = maxRadiusMultiplier * maxRadiusMultiplier
        val result = ArrayList<Pair<Char, Float>>(12)
        for ((ch, bounds) in charKeyMap) {
            val dx = (x - bounds.centerX) / rx
            val dy = (y - bounds.centerY) / ry
            val distSq = dx * dx + dy * dy
            if (distSq <= maxDistSq) {
                result.add(ch to distSq)
                if (ch == 'е') result.add('ё' to (distSq + 0.08f))
                if (ch == 'ь') result.add('ъ' to (distSq + 0.08f))
            }
        }
        result.sortBy { it.second }
        return result
    }
}

interface LanguagePack {
    val code: String
    val displayName: String
    val shortLabel: String
    val letterRows: List<List<KeySpec>>
    val symbolRows: List<List<KeySpec>>
    val moreSymbolRows: List<List<KeySpec>>

    fun isWordChar(ch: Char): Boolean
}

object LayoutBuilder {
    // Exact ratios measured from 1080px reference keyboard screenshots
    fun gridHeight(width: Int, screenHeight: Int): Int =
        minOf(width * GRID_HEIGHT_RATIO, screenHeight * 0.48f).toInt().coerceAtLeast(1)

    const val OUTER_MARGIN_X_RATIO = 18f / 1080f        // 0.0167 * W
    const val KEY_GAP_X_RATIO = 12f / 1080f             // 0.0111 * W
    const val ROW_HEIGHT_RATIO = 121.5f / 1080f         // 0.1125 * W
    const val ROW_GAP_Y_RATIO = 24f / 1080f             // 0.0222 * W
    const val GRID_HEIGHT_RATIO = ROW_HEIGHT_RATIO * 4f + ROW_GAP_Y_RATIO * 3f // 0.5167 * W
    const val TOP_BAR_HEIGHT_RATIO = 118f / 1080f       // 0.1093 * W
    const val TOP_CHIP_SIZE_RATIO = 81f / 1080f         // 0.0750 * W
    const val KEY_CORNER_RADIUS_RATIO = 14f / 1080f     // 0.0130 * W

    /**
     * Computes exact pixel bounds for each key (already excluding outer margins and inter-key gaps),
     * matching the reference keyboard proportions identically across all screen widths and densities.
     */
    fun computeGeometry(
        rows: List<List<KeySpec>>,
        totalWidth: Float,
        totalHeight: Float,
    ): LayoutGeometry {
        if (rows.isEmpty() || totalWidth <= 0f || totalHeight <= 0f) {
            return LayoutGeometry(totalWidth, totalHeight, emptyList())
        }
        val outerMarginX = totalWidth * OUTER_MARGIN_X_RATIO
        val keyGapX = totalWidth * KEY_GAP_X_RATIO
        val usableWidth = (totalWidth - outerMarginX * 2f).coerceAtLeast(1f)

        val rowCount = rows.size
        val rowGapY = totalHeight * (ROW_GAP_Y_RATIO / GRID_HEIGHT_RATIO)
        val keyHeight = ((totalHeight - rowGapY * (rowCount - 1)) / rowCount).coerceAtLeast(1f)

        // Standard 10-column letter key width (used to compute exact centered indent for 9-key row)
        val tenKeyWidth = (usableWidth - keyGapX * 9f) / 10f
        val result = ArrayList<KeyBounds>(40)

        rows.forEachIndexed { rowIdx, row ->
            val top = rowIdx * (keyHeight + rowGapY)
            val bottom = top + keyHeight
            val isCenteredNineLetterRow = row.size == 9 && row.all { it.action == KeyAction.CHARACTER }

            val rowMarginX = if (isCenteredNineLetterRow) {
                outerMarginX + (tenKeyWidth + keyGapX) * 0.5f
            } else {
                outerMarginX
            }
            val rowUsableWidth = (totalWidth - rowMarginX * 2f - keyGapX * (row.size - 1)).coerceAtLeast(1f)
            val totalWeight = row.sumOf { it.weight.toDouble() }.toFloat().coerceAtLeast(1f)
            var cursorX = rowMarginX

            for (spec in row) {
                val keyW = rowUsableWidth * (spec.weight / totalWeight)
                result.add(KeyBounds(spec, cursorX, top, cursorX + keyW, bottom))
                cursorX += keyW + keyGapX
            }
        }
        return LayoutGeometry(totalWidth, totalHeight, result)
    }

    fun sharedSymbolRows(langLabel: String): List<List<KeySpec>> = listOf(
        listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0").map { KeySpec(it) },
        listOf(
            KeySpec("@"), KeySpec("#"), KeySpec("₽", longPressChars = listOf("$", "€", "£")),
            KeySpec("_"), KeySpec("&"), KeySpec("-", longPressChars = listOf("—", "–")),
            KeySpec("+"), KeySpec("(", longPressChars = listOf("[", "{", "<")),
            KeySpec(")", longPressChars = listOf("]", "}", ">")), KeySpec("/"),
        ),
        listOf(
            KeySpec("=\\<", action = KeyAction.SYMBOLS_MORE, weight = 1.564f),
            KeySpec("*"), KeySpec("\"", longPressChars = listOf("«", "»")),
            KeySpec("'"), KeySpec(":"), KeySpec(";"), KeySpec("!"), KeySpec("?"),
            KeySpec("⌫", action = KeyAction.BACKSPACE, weight = 1.564f),
        ),
        listOf(
            KeySpec(if (langLabel == "RU") "ABC" else "АБВ", action = KeyAction.LETTERS, weight = 1.564f),
            KeySpec(",", weight = 1.0f),
            KeySpec(langLabel, action = KeyAction.LANGUAGE_SWITCH, weight = 1.0f),
            KeySpec(" ", action = KeyAction.SPACE, weight = 4.372f),
            KeySpec(".", weight = 1.0f, longPressChars = listOf("...", "!", "?")),
            KeySpec("↵", action = KeyAction.ENTER, weight = 1.564f),
        ),
    )

    fun sharedMoreSymbolRows(langLabel: String): List<List<KeySpec>> = listOf(
        listOf("~", "`", "|", "•", "√", "π", "÷", "×", "§", "Δ").map { KeySpec(it) },
        listOf("£", "¢", "€", "¥", "^", "°", "=", "{", "}", "\\").map { KeySpec(it) },
        listOf(
            KeySpec("?123", action = KeyAction.SYMBOLS, weight = 1.564f),
            KeySpec("%"), KeySpec("©"), KeySpec("®"), KeySpec("™"),
            KeySpec("✓"), KeySpec("["), KeySpec("]"),
            KeySpec("⌫", action = KeyAction.BACKSPACE, weight = 1.564f),
        ),
        listOf(
            KeySpec(if (langLabel == "RU") "ABC" else "АБВ", action = KeyAction.LETTERS, weight = 1.564f),
            KeySpec("<", weight = 1.0f),
            KeySpec(langLabel, action = KeyAction.LANGUAGE_SWITCH, weight = 1.0f),
            KeySpec(" ", action = KeyAction.SPACE, weight = 4.372f),
            KeySpec(">", weight = 1.0f),
            KeySpec("↵", action = KeyAction.ENTER, weight = 1.564f),
        ),
    )
}

object RussianLanguagePack : LanguagePack {
    override val code: String = "ru"
    override val displayName: String = "Русский"
    override val shortLabel: String = "RU"

    override val letterRows: List<List<KeySpec>> = listOf(
        listOf(
            KeySpec("й", longPressChars = listOf("1")),
            KeySpec("ц", longPressChars = listOf("2")),
            KeySpec("у", longPressChars = listOf("3")),
            KeySpec("к", longPressChars = listOf("4")),
            KeySpec("е", longPressChars = listOf("ё", "5")),
            KeySpec("н", longPressChars = listOf("6")),
            KeySpec("г", longPressChars = listOf("7")),
            KeySpec("ш", longPressChars = listOf("8")),
            KeySpec("щ", longPressChars = listOf("9")),
            KeySpec("з", longPressChars = listOf("0")),
            KeySpec("х"),
        ),
        listOf(
            KeySpec("ф"),
            KeySpec("ы"),
            KeySpec("в"),
            KeySpec("а"),
            KeySpec("п"),
            KeySpec("р"),
            KeySpec("о"),
            KeySpec("л"),
            KeySpec("д"),
            KeySpec("ж"),
            KeySpec("э"),
        ),
        listOf(
            KeySpec("⇧", action = KeyAction.SHIFT, weight = 1.579f),
            KeySpec("я"),
            KeySpec("ч"),
            KeySpec("с"),
            KeySpec("м"),
            KeySpec("и"),
            KeySpec("т"),
            KeySpec("ь", longPressChars = listOf("ъ")),
            KeySpec("б"),
            KeySpec("ю"),
            KeySpec("⌫", action = KeyAction.BACKSPACE, weight = 1.579f),
        ),
        listOf(
            KeySpec("?123", action = KeyAction.SYMBOLS, weight = 1.564f),
            KeySpec(",", weight = 1.0f, longPressChars = listOf(";", ":", "—")),
            KeySpec("EN", action = KeyAction.LANGUAGE_SWITCH, weight = 1.0f),
            KeySpec(" ", action = KeyAction.SPACE, weight = 4.372f),
            KeySpec(".", weight = 1.0f, longPressChars = listOf("?", "!", "…", "-")),
            KeySpec("↵", action = KeyAction.ENTER, weight = 1.564f),
        ),
    )

    override val symbolRows: List<List<KeySpec>> = LayoutBuilder.sharedSymbolRows("EN")
    override val moreSymbolRows: List<List<KeySpec>> = LayoutBuilder.sharedMoreSymbolRows("EN")

    override fun isWordChar(ch: Char): Boolean {
        val c = ch.lowercaseChar()
        return c in 'а'..'я' || c == 'ё' || c == '-'
    }
}

object EnglishLanguagePack : LanguagePack {
    override val code: String = "en"
    override val displayName: String = "English"
    override val shortLabel: String = "EN"

    override val letterRows: List<List<KeySpec>> = listOf(
        listOf(
            KeySpec("q", longPressChars = listOf("1")),
            KeySpec("w", longPressChars = listOf("2")),
            KeySpec("e", longPressChars = listOf("3", "é", "è")),
            KeySpec("r", longPressChars = listOf("4")),
            KeySpec("t", longPressChars = listOf("5")),
            KeySpec("y", longPressChars = listOf("6")),
            KeySpec("u", longPressChars = listOf("7", "ü", "ú")),
            KeySpec("i", longPressChars = listOf("8", "í", "ï")),
            KeySpec("o", longPressChars = listOf("9", "ó", "ö")),
            KeySpec("p", longPressChars = listOf("0")),
        ),
        listOf(
            KeySpec("a", longPressChars = listOf("á", "ä", "@")),
            KeySpec("s", longPressChars = listOf("ß", "$")),
            KeySpec("d"),
            KeySpec("f"),
            KeySpec("g"),
            KeySpec("h"),
            KeySpec("j"),
            KeySpec("k"),
            KeySpec("l"),
        ),
        listOf(
            KeySpec("⇧", action = KeyAction.SHIFT, weight = 1.564f),
            KeySpec("z"),
            KeySpec("x"),
            KeySpec("c", longPressChars = listOf("ç")),
            KeySpec("v"),
            KeySpec("b"),
            KeySpec("n", longPressChars = listOf("ñ")),
            KeySpec("m"),
            KeySpec("⌫", action = KeyAction.BACKSPACE, weight = 1.564f),
        ),
        listOf(
            KeySpec("?123", action = KeyAction.SYMBOLS, weight = 1.564f),
            KeySpec(",", weight = 1.0f, longPressChars = listOf(";", ":", "'")),
            KeySpec("RU", action = KeyAction.LANGUAGE_SWITCH, weight = 1.0f),
            KeySpec(" ", action = KeyAction.SPACE, weight = 4.372f),
            KeySpec(".", weight = 1.0f, longPressChars = listOf("?", "!", "…", "-")),
            KeySpec("↵", action = KeyAction.ENTER, weight = 1.564f),
        ),
    )

    override val symbolRows: List<List<KeySpec>> = LayoutBuilder.sharedSymbolRows("RU")
    override val moreSymbolRows: List<List<KeySpec>> = LayoutBuilder.sharedMoreSymbolRows("RU")

    override fun isWordChar(ch: Char): Boolean {
        val c = ch.lowercaseChar()
        return c in 'a'..'z' || c in "éèüúíïóöáäßçñ" || c == '\'' || c == '-'
    }
}

class LanguageRegistry(
    initialPacks: List<LanguagePack> = listOf(RussianLanguagePack, EnglishLanguagePack),
) {
    private val packs = LinkedHashMap<String, LanguagePack>()

    init {
        initialPacks.forEach { register(it) }
    }

    fun register(pack: LanguagePack) {
        packs[pack.code.lowercase()] = pack
    }

    fun get(code: String): LanguagePack = packs[code.lowercase()] ?: packs.values.first()

    fun all(): List<LanguagePack> = packs.values.toList()

    fun nextAfter(currentCode: String): LanguagePack {
        val list = packs.values.toList()
        if (list.isEmpty()) return RussianLanguagePack
        val idx = list.indexOfFirst { it.code.equals(currentCode, ignoreCase = true) }
        return list[(idx + 1) % list.size]
    }
}
