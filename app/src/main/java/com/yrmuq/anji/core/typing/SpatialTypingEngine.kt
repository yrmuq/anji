package com.yrmuq.anji.core.typing

import com.yrmuq.anji.core.dict.TrieDictionary
import com.yrmuq.anji.core.dict.TextWordlistDict
import com.yrmuq.anji.core.errors.AnjiErrorCode
import com.yrmuq.anji.core.errors.AnjiException
import com.yrmuq.anji.core.layout.LayoutGeometry
import com.yrmuq.anji.core.personal.PersonalDictionary
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.ln

/** Single internal autocorrection engine mode (code-only; hidden from UI). */
enum class AutocorrectMode {
    ABYSS,
}

data class TouchSample @JvmOverloads constructor(
    val x: Float,
    val y: Float,
    val literalChar: Char,
    val timestampMs: Long = System.currentTimeMillis(),
    val synthetic: Boolean = false,
)

data class SuggestionCandidate(
    val word: String,
    val score: Double,
    val isLiteral: Boolean = false,
    val isFromPersonal: Boolean = false,
)

data class TypingPredictions(
    val suggestions: List<SuggestionCandidate>,
    val autocorrectWord: String?,
    val offerSaveWord: String?,
)

data class LastAutoCorrection(
    val originalTyped: String,
    val committedWord: String,
    val trailingSeparator: String,
    val locale: String,
    val cursorEnd: Int = -1,
) {
    fun appendSeparator(text: String, cursor: Int): LastAutoCorrection? {
        if (cursorEnd < 0 || cursor != cursorEnd + text.length || trailingSeparator.length + text.length > 8) return null
        return copy(trailingSeparator = trailingSeparator + text, cursorEnd = cursor)
    }
}

sealed interface BackspaceUndoAction {
    /** Cursor had a separator (e.g. space) after the corrected word: delete only the separator first. */
    data class DeleteSeparatorOnly(
        val separatorLength: Int,
        val updatedState: LastAutoCorrection,
    ) : BackspaceUndoAction

    /** Cursor is now flush against the corrected word: revert it back to originalTyped. */
    data class RevertWord(
        val committedLength: Int,
        val originalTyped: String,
        val locale: String,
    ) : BackspaceUndoAction

    data object None : BackspaceUndoAction
}

/**
 * Enforces flush-cursor autocorrect revert:
 * - If a space/separator sits between cursor and corrected word, 1st backspace deletes only the separator.
 * - 2nd backspace (now flush against the corrected word) reverts the word back to what the user typed.
 */
object AutocorrectUndoTracker {
    fun resolveBackspace(
        state: LastAutoCorrection?,
        textBeforeCursor: String,
        cursor: Int = -1,
    ): BackspaceUndoAction {
        if (state == null || state.cursorEnd >= 0 && cursor != state.cursorEnd) return BackspaceUndoAction.None
        if (state.trailingSeparator.isNotEmpty()) {
            val fullSuffix = state.committedWord + state.trailingSeparator
            if (textBeforeCursor.endsWith(fullSuffix)) {
                val remaining = state.trailingSeparator.dropLast(1)
                return BackspaceUndoAction.DeleteSeparatorOnly(
                    separatorLength = 1,
                    updatedState = state.copy(trailingSeparator = remaining, cursorEnd = (cursor - 1).coerceAtLeast(-1)),
                )
            }
            return BackspaceUndoAction.None
        }
        if (textBeforeCursor.endsWith(state.committedWord)) {
            return BackspaceUndoAction.RevertWord(
                committedLength = state.committedWord.length,
                originalTyped = state.originalTyped,
                locale = state.locale,
            )
        }
        return BackspaceUndoAction.None
    }
}

data class AdjacentWordContext(
    val currentWordPrefix: String,
    val previousWord: String?,
)

/**
 * Extracts all contiguous language-valid characters immediately preceding the cursor
 * up to the first space or non-word separator, plus the word before that separator.
 */
object AdjacentWordExtractor {
    fun extract(textBeforeCursor: String, isWordChar: (Char) -> Boolean): AdjacentWordContext {
        if (textBeforeCursor.isEmpty()) return AdjacentWordContext("", null)
        var wordStart = textBeforeCursor.length
        while (wordStart > 0 && isWordChar(textBeforeCursor[wordStart - 1])) {
            wordStart--
        }
        val prefix = textBeforeCursor.substring(wordStart)

        var prevEnd = wordStart
        while (prevEnd > 0 && !isWordChar(textBeforeCursor[prevEnd - 1])) {
            if (textBeforeCursor[prevEnd - 1] in ".!?…\n") return AdjacentWordContext(prefix, null)
            prevEnd--
        }
        var prevStart = prevEnd
        while (prevStart > 0 && isWordChar(textBeforeCursor[prevStart - 1])) {
            prevStart--
        }
        val token = textBeforeCursor.substring(0, wordStart).trimEnd()
        val prevWord = if (prevEnd > prevStart && !TokenGuard.isAddress(token)) {
            textBeforeCursor.substring(prevStart, prevEnd)
        } else null
        return AdjacentWordContext(currentWordPrefix = prefix, previousWord = prevWord)
    }
}

/**
 * Learns per-key and global touch drift (dx, dy normalized by key width/height) using
 * bounded exponential moving averages so personal thumb habits steadily improve accuracy.
 */
class AdaptiveTouchProfile {
    companion object {
        const val SCHEMA_VERSION = 1
        private const val ALPHA_KEY = 0.14f
        private const val ALPHA_GLOBAL = 0.06f
        private const val MAX_OFFSET_RATIO = 0.28f
    }

    private data class KeyOffset(var dxRatio: Float = 0f, var dyRatio: Float = 0f, var samples: Int = 0)

    private val perLocaleKeyOffsets = HashMap<String, HashMap<Char, KeyOffset>>()
    private val perLocaleGlobalOffset = HashMap<String, KeyOffset>()

    @Synchronized
    fun adjustTouch(locale: String, x: Float, y: Float, geometry: LayoutGeometry, hintChar: Char): Pair<Float, Float> {
        val loc = locale.lowercase()
        val global = perLocaleGlobalOffset[loc]
        val keyOff = perLocaleKeyOffsets[loc]?.get(hintChar.lowercaseChar())
        val dxRatio = (global?.dxRatio ?: 0f) * 0.45f + (keyOff?.dxRatio ?: 0f) * 0.55f
        val dyRatio = (global?.dyRatio ?: 0f) * 0.45f + (keyOff?.dyRatio ?: 0f) * 0.55f
        val adjustedX = x - dxRatio * geometry.averageKeyWidth
        val adjustedY = y - dyRatio * geometry.averageKeyHeight
        return adjustedX to adjustedY
    }

    /**
     * Updates touch drift when a word is committed cleanly with the same length as taps.
     */
    @Synchronized
    fun learnFromCommittedWord(
        locale: String,
        committedWord: String,
        touches: List<TouchSample>,
        geometry: LayoutGeometry,
    ) {
        if (committedWord.length != touches.size || committedWord.length < 2 || touches.all { it.synthetic }) return
        val loc = locale.lowercase()
        val keyW = geometry.averageKeyWidth.coerceAtLeast(1f)
        val keyH = geometry.averageKeyHeight.coerceAtLeast(1f)
        val keyMap = perLocaleKeyOffsets.getOrPut(loc) { HashMap() }
        val global = perLocaleGlobalOffset.getOrPut(loc) { KeyOffset() }

        for (i in committedWord.indices) {
            val ch = committedWord[i].lowercaseChar()
            val bounds = geometry.keyForChar(ch) ?: continue
            val touch = touches[i]
            if (touch.synthetic) continue
            val dxRatio = (touch.x - bounds.centerX) / keyW
            val dyRatio = (touch.y - bounds.centerY) / keyH
            // Ignore wild outliers (>1.25 key away) so accidental taps never skew the profile.
            if (abs(dxRatio) > 1.25f || abs(dyRatio) > 1.25f) continue

            val k = keyMap.getOrPut(ch) { KeyOffset() }
            k.dxRatio = ((1f - ALPHA_KEY) * k.dxRatio + ALPHA_KEY * dxRatio)
                .coerceIn(-MAX_OFFSET_RATIO, MAX_OFFSET_RATIO)
            k.dyRatio = ((1f - ALPHA_KEY) * k.dyRatio + ALPHA_KEY * dyRatio)
                .coerceIn(-MAX_OFFSET_RATIO, MAX_OFFSET_RATIO)
            k.samples++

            global.dxRatio = ((1f - ALPHA_GLOBAL) * global.dxRatio + ALPHA_GLOBAL * dxRatio)
                .coerceIn(-MAX_OFFSET_RATIO * 0.7f, MAX_OFFSET_RATIO * 0.7f)
            global.dyRatio = ((1f - ALPHA_GLOBAL) * global.dyRatio + ALPHA_GLOBAL * dyRatio)
                .coerceIn(-MAX_OFFSET_RATIO * 0.7f, MAX_OFFSET_RATIO * 0.7f)
            global.samples++
        }
    }

    @Synchronized
    fun reset() {
        perLocaleKeyOffsets.clear()
        perLocaleGlobalOffset.clear()
    }

    @Synchronized
    fun exportJson(): String {
        val root = JSONObject().put("schemaVersion", SCHEMA_VERSION)
        val localesObj = JSONObject()
        val allLocales = (perLocaleKeyOffsets.keys + perLocaleGlobalOffset.keys).distinct()
        for (loc in allLocales) {
            val locObj = JSONObject()
            perLocaleGlobalOffset[loc]?.let { g ->
                locObj.put(
                    "global",
                    JSONObject().put("dx", g.dxRatio.toDouble()).put("dy", g.dyRatio.toDouble()).put("n", g.samples),
                )
            }
            val keysObj = JSONObject()
            perLocaleKeyOffsets[loc]?.forEach { (ch, off) ->
                keysObj.put(
                    ch.toString(),
                    JSONObject().put("dx", off.dxRatio.toDouble()).put("dy", off.dyRatio.toDouble()).put("n", off.samples),
                )
            }
            locObj.put("keys", keysObj)
            localesObj.put(loc, locObj)
        }
        root.put("locales", localesObj)
        return root.toString()
    }

    @Synchronized
    fun importJson(jsonText: String) {
        val root = try {
            JSONObject(jsonText)
        } catch (e: Exception) {
            throw AnjiException(AnjiErrorCode.ADAPTIVE_TOUCH_JSON, "Invalid adaptive touch profile JSON", e)
        }
        val ver = root.optInt("schemaVersion", -1)
        if (ver < 1 || ver > SCHEMA_VERSION) {
            throw AnjiException(AnjiErrorCode.ADAPTIVE_TOUCH_SCHEMA, "Unsupported touch profile schema $ver")
        }
        val newGlobal = HashMap<String, KeyOffset>()
        val newKeys = HashMap<String, HashMap<Char, KeyOffset>>()
        fun offset(entry: JSONObject): KeyOffset {
            fun value(name: String): Float {
                val value = (entry.get(name) as Number).toFloat()
                require(value in -MAX_OFFSET_RATIO..MAX_OFFSET_RATIO)
                return value
            }
            val samples = entry.get("n") as Int
            require(samples >= 0)
            return KeyOffset(value("dx"), value("dy"), samples)
        }
        try {
            val localesObj = root.getJSONObject("locales")
            val lKeys = localesObj.keys()
            while (lKeys.hasNext()) {
                val loc = lKeys.next()
                require(loc == "ru" || loc == "en")
                val locObj = localesObj.getJSONObject(loc)
                if (locObj.has("global")) newGlobal[loc] = offset(locObj.getJSONObject("global"))
                val keysObj = locObj.getJSONObject("keys")
                val map = HashMap<Char, KeyOffset>()
                val cKeys = keysObj.keys()
                while (cKeys.hasNext()) {
                    val cStr = cKeys.next()
                    require(cStr.length == 1)
                    map[cStr[0]] = offset(keysObj.getJSONObject(cStr))
                }
                newKeys[loc] = map
            }
        } catch (e: Exception) {
            throw AnjiException(AnjiErrorCode.ADAPTIVE_TOUCH_JSON, "Incomplete adaptive touch profile", e)
        }
        perLocaleGlobalOffset.clear()
        perLocaleGlobalOffset.putAll(newGlobal)
        perLocaleKeyOffsets.clear()
        perLocaleKeyOffsets.putAll(newKeys)
    }
}

/**
 * Spatial beam-search decoder over a TrieDictionary + PersonalDictionary.
 * Evaluates exact tap coordinates (not just hard key boundaries) alongside transpositions,
 * omissions, accidental extra taps, word frequency, and bigram context fit.
 */
class SpatialBeamDecoder {
    private data class BeamState(
        val groupRef: Int,
        val matchedText: String,
        val consumedTaps: Int,
        val spatialCost: Double,
        val editsUsed: Int,
        val terminalFreq: Int,
    ) {
        val rank = rankOf(spatialCost, editsUsed, consumedTaps)
    }

    companion object {
        private fun rankOf(cost: Double, edits: Int, taps: Int) = cost + edits * 0.65 - taps * 1.15
        const val MAX_WORD_LENGTH = 48
        private val supplemental = mapOf(
            "ru" to TextWordlistDict.fromFrequencies(
                listOf("перезапустилась", "перезапустился", "перезапустилось", "перезапустились")
                    .associateWith { 160 }, "ru", "supplemental",
            ),
            "en" to TextWordlistDict.fromFrequencies(mapOf("anji" to 90), "en", "supplemental"),
        )

        fun isSupplemental(word: String, locale: String) = (supplemental[locale]?.lookupFrequency(word) ?: 0) > 0

        private const val BEAM_WIDTH = 56
        private const val MAX_EDITS = 2
        private const val MAX_LENGTH_DELTA = 2
        private const val BASE_MIN_SCORE = -1.6
        private const val COMMON_WORD_FREQUENCY = 130
        private const val MODERN_NEIGHBOR_FREQUENCY = 100
        private val BY_SCORE = compareByDescending<SuggestionCandidate> { it.score }
        // Only a viable two-letter correction should displace a longer completion.
        private val TWO_LETTER_FIRST = compareByDescending<SuggestionCandidate> {
            it.word.length == 2 && it.score > BASE_MIN_SCORE
        }.then(BY_SCORE)
        private const val MIN_FREQUENCY_RATIO = 1.5
        private const val NEIGHBOR_RADIUS_SQ = 2.20 // ~1.48 key-units covers all 8 immediate physical neighbors
        private const val SPATIAL_NEIGHBOR_WEIGHT = 2.15
        private const val DISTANT_KEY_COST = 4.85
        private const val OMISSION_COST = 2.25
        private const val PUNCT_OMISSION_COST = 0.45
        private const val INSERTION_COST = 2.65
        private const val REPEAT_INSERTION_COST = 1.75
        private const val TRANSPOSITION_COST = 1.45
        private const val CASE_EXACT_BONUS = 0.12
        private val RU_SENTENCE_STARTERS = setOf("нам", "нужно")
        private val RU_BEFORE_ONO = setOf(
            "вот", "где", "как", "когда", "куда", "откуда", "почему", "зачем", "что", "чтобы", "если", "пусть", "пока",
        )
        private const val RU_SINGLE_LETTERS = "иоаяеу"
        // The dictionary does not distinguish abbreviations or unit symbols from ordinary words.
        private val RU_ABBREVIATIONS = setOf(
            "гл", "гр", "дн", "др", "кв", "кл", "кн", "пл", "пр", "св", "ст", "ул", "уч", "шт",
            "пн", "вт", "ср", "чт", "пт", "сб", "вс",
            "обл", "пос", "руб", "стр", "экз", "напр",
        )
        // Keep ordinary words that also have a unit sense (на, in, bar) out of these lists.
        private val RU_UNITS = setOf(
            "мм", "см", "дм", "км", "мкм", "нм", "га", "кв", "куб", "мл", "мкл", "дл", "сл", "гл",
            "мкг", "мг", "кг", "гр", "кгс", "кт", "шт", "руб", "коп",
            "нс", "мкс", "мс", "сек", "мин", "сут", "нед", "мес", "гц", "кгц", "мгц", "ггц", "тгц",
            "па", "гпа", "кпа", "мпа", "атм", "дж", "кдж", "мдж", "ккал", "эв",
            "вт", "мвт", "квт", "гвт", "мв", "мкв", "ма", "мка", "ач", "мач", "втч", "квтч", "ом",
            "мкф", "нф", "пф", "вб", "тл", "лм", "лк", "кд", "бк", "зв",
            "кб", "мб", "гб", "тб", "пб", "кбит", "мбит", "гбит", "тбит", "кбайт", "мбайт", "гбайт", "тбайт",
        )
        private val EN_UNITS = setOf(
            "mm", "cm", "dm", "km", "nm", "ha", "ft", "yd", "mi", "sq", "ml", "cl", "dl", "gal",
            "mg", "mcg", "kg", "oz", "lb", "lbs", "mph", "kph", "fps", "ms", "ns", "sec", "min", "hr", "hrs",
            "hz", "khz", "mhz", "ghz", "thz", "kpa", "mpa", "hpa", "psi", "atm", "kj", "mj", "kcal",
            "kw", "mw", "gw", "wh", "kwh", "kv", "mv", "ma", "mah", "ohm", "lm", "lx", "db",
            "kb", "mb", "gb", "tb", "pb", "kbit", "mbit", "gbit", "kbps", "mbps", "gbps",
        )
        private val RU_EXCLUDED = RU_ABBREVIATIONS + RU_UNITS
    }

    @JvmOverloads
    fun decode(
        touches: List<TouchSample>,
        literalWord: String,
        locale: String,
        geometry: LayoutGeometry,
        adaptiveProfile: AdaptiveTouchProfile,
        dictionary: TrieDictionary?,
        personalDictionary: PersonalDictionary,
        previousWord: String?,
        mode: AutocorrectMode = AutocorrectMode.ABYSS,
        suggestions: Boolean = true,
        editedWord: Boolean = false,
        trailingSeparator: String = "",
        followsNumber: Boolean = false,
    ): TypingPredictions {
        if (literalWord.length !in 1..MAX_WORD_LENGTH || touches.size !in 1..MAX_WORD_LENGTH ||
            isSupplemental(literalWord, locale) ||
            locale == "en" && literalWord.any { it.isLetter() && it.code > 127 } ||
            literalWord.length in 2..5 && literalWord.all(Char::isUpperCase)) {
            return TypingPredictions(emptyList(), null, null)
        }

        val loc = locale.lowercase()
        val units = when (loc) {
            "ru" -> RU_UNITS
            "en" -> EN_UNITS
            else -> emptySet()
        }
        val key = literalWord.lowercase()
        val hasPeriod = trailingSeparator.startsWith('.')
        val dottedAbbreviation = loc == "ru" && hasPeriod && key in RU_ABBREVIATIONS
        if (dottedAbbreviation || followsNumber && (key.length == 1 || key in units)) {
            return TypingPredictions(emptyList(), null, null)
        }
        val excluded = when {
            loc == "ru" && !hasPeriod -> if (followsNumber) RU_ABBREVIATIONS else RU_EXCLUDED
            !followsNumber -> units
            else -> emptySet()
        }
        val singleLetter = if (literalWord.length == 1 && loc == "ru" && dictionary != null) {
            correctSingleLetter(literalWord, touches, geometry, personalDictionary)
        } else null
        if (literalWord.length == 1 && !suggestions) return TypingPredictions(emptyList(), singleLetter, null)
        // An unknown spelling such as дл should still receive the ordinary typo search.
        val rawFrequency = dictionary?.lookupFrequency(literalWord) ?: 0
        val abbreviation = key in excluded && (rawFrequency > 0 || loc == "ru" && key in RU_ABBREVIATIONS)
        val literalFreq = if (abbreviation) 0 else rawFrequency
        if (!suggestions && literalFreq >= 100) return TypingPredictions(emptyList(), null, null)
        val literalInPersonal = personalDictionary.contains(literalWord, loc)
        if (!suggestions && literalInPersonal) return TypingPredictions(emptyList(), null, null)
        val literalIsKnown = (literalFreq > 0 && !personalDictionary.isBlocked(literalWord, loc)) || literalInPersonal
        val bareAbbreviation = abbreviation && !literalInPersonal
        val archaic = loc == "ru" && literalFreq == 1 && dictionary?.isArchaic(key) == true
        val modern = if (archaic && !literalInPersonal && mode == AutocorrectMode.ABYSS && isRussianSpelling(literalWord)) {
            modernNeighbor(literalWord, geometry, dictionary, personalDictionary, excluded)
        } else null
        if (archaic && !suggestions) return TypingPredictions(emptyList(), modern, null)
        val adjustedTaps = touches.map { tap ->
            if (tap.synthetic) tap.x to tap.y
            else adaptiveProfile.adjustTouch(loc, tap.x, tap.y, geometry, tap.literalChar)
        }

        val candidates = LinkedHashMap<String, SuggestionCandidate>()
        val n = touches.size
        val minAllowedLen = (n - MAX_LENGTH_DELTA).coerceAtLeast(if (n >= 2) 2 else 1)
        val maxAllowedLen = n + MAX_LENGTH_DELTA

        val interjection = key == "ого" && trailingSeparator.firstOrNull()?.let { it in "!?…,)" } == true
        val checkRussianNeighbor = loc == "ru" && literalIsKnown && !literalInPersonal && !interjection &&
            literalFreq in 1..99 && n >= 3 && literalWord.length == n && literalWord.drop(1).all { it.isLowerCase() }
        val bigramBoosts = contextBoosts(
            previousWord, loc, dictionary, personalDictionary, geometry, touches,
            knownNeighbor = literalWord.takeIf { checkRussianNeighbor },
        )

        // A common known word at the centers of the tapped keys cannot lose to a neighbor
        // without contextual evidence. Keep the full search for drift and learned phrases.
        if (!suggestions && literalIsKnown && literalFreq > 55 &&
            (!checkRussianNeighbor || bigramBoosts.keys.none { isSingleNeighborMiss(literalWord, it, geometry) } &&
                touches.indices.all { i ->
                charTapCost(touches[i].literalChar.lowercaseChar(), i, touches, adjustedTaps, geometry) == 0.0
            })) return TypingPredictions(emptyList(), null, null)

        val personalTrie = personalDictionary.correctionTrie(loc)
        val extra = supplemental[loc]?.takeIf { dictionary != null && loc == "ru" && n in 12..19 }
        // Different paths through all dictionaries compare the same tap and letter.
        val tapCosts = DoubleArray(n * 64) { Double.NaN }
        for (source in listOfNotNull(personalTrie, dictionary, extra)) {
            val matches = runSpatialBeam(
                dictionary = source,
                tapCosts = tapCosts,
                touches = touches,
                adjustedTaps = adjustedTaps,
                geometry = geometry,
                bigramBoosts = bigramBoosts,
                minAllowedLen = minAllowedLen,
                maxAllowedLen = maxAllowedLen,
                literalFirstIsLower = literalWord.first().isLowerCase(),
                unknownLiteral = literalWord.takeUnless { literalIsKnown },
                usage = if (source === personalTrie) {
                    { word -> personalDictionary.getFrequency(word, loc) }
                } else null,
            )
            for ((word, score) in matches) {
                if (source !== personalTrie && word in excluded) continue
                if (bareAbbreviation && source === dictionary) {
                    // Allow a common completion (чт → что) when no close two-letter word fits.
                    val completion = word.length == n + 1 && word.startsWith(literalWord, ignoreCase = true)
                    if (!completion && !isSingleNeighborMiss(literalWord, word, geometry)) continue
                    if (source.lookupFrequency(word) < COMMON_WORD_FREQUENCY) continue
                }
                if (personalDictionary.isBlocked(word, loc)) continue
                val saved = personalDictionary.savedEntry(word, loc)
                if (source === personalTrie && saved == null) continue
                val cased = saved?.word?.takeIf { it.any(Char::isUpperCase) } ?: applyCasePattern(word, literalWord)
                val existing = candidates[word]
                if (existing == null || score > existing.score) {
                    candidates[word] = SuggestionCandidate(
                        word = cased,
                        score = score,
                        isLiteral = cased.equals(literalWord, ignoreCase = true),
                        isFromPersonal = saved != null,
                    )
                }
            }
        }

        val order = if (literalWord.length == 2 && !literalIsKnown) TWO_LETTER_FIRST else BY_SCORE
        val sorted = candidates.values
            .filter { it.word.length in minAllowedLen..maxAllowedLen && it.word.none { ch -> ch.isWhitespace() } }
            .sortedWith(order)
        val top = sorted.firstOrNull()
        val literalCandidate = candidates[literalWord.lowercase()]

        val primary = if (archaic) modern else if (literalWord.length == 1) singleLetter else chooseAutocorrectAbyss(
            literalWord = literalWord,
            literalIsKnown = literalIsKnown,
            literalInPersonal = literalInPersonal,
            literalFreq = literalFreq,
            sortedCandidates = sorted,
            personalTrie = personalTrie,
            neighborContext = bigramBoosts.keys.takeIf { checkRussianNeighbor },
            dictionary = dictionary,
            geometry = geometry,
            mode = mode,
            minAllowedLen = minAllowedLen,
            maxAllowedLen = maxAllowedLen,
        )

        // A restored prefix is still part of the spelling once the user edits the word.
        val checkMixed = primary == null && n >= 5
        val spellingSource = dictionary ?: personalTrie
        val autocorrectWord = if (loc == "ru" && spellingSource != null && !literalIsKnown && !bareAbbreviation &&
            (checkMixed || dictionary != null && top?.isFromPersonal != true) &&
            n == literalWord.length && n >= 3 && (editedWord || touches.any { !it.synthetic }) &&
            isRussianSpelling(literalWord)) {
            val correction = recoverVerbEnding(literalWord, geometry, spellingSource, personalDictionary, primary)
                ?: recoverRussianSpelling(literalWord, spellingSource, geometry, personalDictionary, primary,
                    top, personalTrie, checkMixed, excluded) ?: primary
            if (n == 5 && correction != null && correction.length <= n && dictionary != null &&
                !isSingleEdit(literalWord, correction) && !personalDictionary.contains(correction, loc)) {
                reviewOmission(literalWord, correction, dictionary, personalTrie, geometry, personalDictionary)
            } else correction
        } else primary
        if (!suggestions) return TypingPredictions(emptyList(), autocorrectWord, null)

        // Build final 3-slot suggestion bar (center primary, left/right alternatives)
        val finalSuggestions = ArrayList<SuggestionCandidate>(3)
        if (autocorrectWord != null && autocorrectWord != primary) {
            finalSuggestions.add(sorted.firstOrNull { it.word == autocorrectWord } ?: SuggestionCandidate(
                autocorrectWord, top?.score ?: 0.0, isFromPersonal = personalDictionary.contains(autocorrectWord, loc),
            ))
        } else if (top != null) {
            finalSuggestions.add(top)
        }
        if (!literalWord.equals(finalSuggestions.firstOrNull()?.word, ignoreCase = true)) {
            finalSuggestions.add(
                SuggestionCandidate(
                    word = literalWord,
                    score = literalCandidate?.score ?: -10.0,
                    isLiteral = true,
                    isFromPersonal = literalInPersonal,
                )
            )
        }
        for (cand in sorted) {
            if (finalSuggestions.size >= 3) break
            if (finalSuggestions.none { it.word.equals(cand.word, ignoreCase = true) }) {
                finalSuggestions.add(cand)
            }
        }

        val offerSave = if (!literalIsKnown && !abbreviation && literalWord.length >= 2) literalWord else null
        return TypingPredictions(
            suggestions = finalSuggestions,
            autocorrectWord = autocorrectWord,
            offerSaveWord = offerSave,
        )
    }

    private fun contextBoosts(
        previousWord: String?,
        locale: String,
        dictionary: TrieDictionary?,
        personal: PersonalDictionary,
        geometry: LayoutGeometry,
        touches: List<TouchSample>,
        knownNeighbor: String?,
    ): Map<String, Double> {
        val boosts = HashMap<String, Double>()
        if (!previousWord.isNullOrBlank()) {
            dictionary?.predictNextWords(previousWord, 12)?.forEach { (word, weight) ->
                val key = word.lowercase()
                boosts[key] = (boosts[key] ?: 0.0) + 1.35 + ln(weight + 1.0) * 0.40
            }
        }

        // Give common Russian phrases missing from the dictionary one ordinary bigram's weight.
        if (knownNeighbor != null) {
            val hints = when {
                knownNeighbor.equals("ого", ignoreCase = true) &&
                    (previousWord?.lowercase() in RU_BEFORE_ONO || nearLeftEdge(touches[1], geometry)) -> setOf("оно")
                previousWord.isNullOrBlank() -> RU_SENTENCE_STARTERS
                previousWord.equals("к", ignoreCase = true) || "мне" in boosts -> setOf("нам")
                else -> emptySet()
            }
            for (hint in hints) {
                if (isSingleNeighborMiss(knownNeighbor, hint, geometry)) boosts.putIfAbsent(hint, 2.5)
            }
        }

        if (!previousWord.isNullOrBlank()) {
            for ((word, count) in personal.predictNextWords(previousWord, locale, 12)) {
                // A single uncorrected typo also gets recorded. Require repetition for known-word overrides.
                if (knownNeighbor != null && count == 1) continue
                val key = word.lowercase()
                boosts[key] = (boosts[key] ?: 0.0) + 1.75 + ln(count + 1.0) * 0.50
            }
        }
        return boosts
    }

    // Keep only the best paths, preserving encounter order for equal ranks.
    // Test the cutoff before allocating a candidate string or a new state.
    private class Beam {
        val states = ArrayList<BeamState>(BEAM_WIDTH)
        fun offer(ref: Int, prefix: String, edge: String, taps: Int, cost: Double, edits: Int, frequency: Int) {
            val rank = rankOf(cost, edits, taps)
            if (states.size == BEAM_WIDTH && rank >= states.last().rank) return
            var lo = 0
            var hi = states.size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (rank < states[mid].rank) hi = mid else lo = mid + 1
            }
            if (states.size == BEAM_WIDTH) states.removeAt(BEAM_WIDTH - 1)
            val word = if (edge.isEmpty()) prefix else prefix + edge
            states.add(lo, BeamState(ref, word, taps, cost, edits, frequency))
        }
    }

    private fun runSpatialBeam(
        dictionary: TrieDictionary,
        tapCosts: DoubleArray,
        touches: List<TouchSample>,
        adjustedTaps: List<Pair<Float, Float>>,
        geometry: LayoutGeometry,
        bigramBoosts: Map<String, Double>,
        minAllowedLen: Int,
        maxAllowedLen: Int,
        literalFirstIsLower: Boolean,
        unknownLiteral: String?,
        usage: ((String) -> Int)?,
    ): List<Pair<String, Double>> {
        val totalTaps = touches.size
        val maxAllowedEdits = if (totalTaps <= 2) 1 else MAX_EDITS
        var beam = listOf(
            BeamState(
                groupRef = dictionary.rootRef,
                matchedText = "",
                consumedTaps = 0,
                spatialCost = 0.0,
                editsUsed = 0,
                terminalFreq = -1,
            )
        )
        val finished = LinkedHashMap<String, Double>()

        fun costAt(ch: Char, index: Int): Double {
            val letter = when (ch) {
                in 'а'..'я' -> ch - 'а'
                in 'a'..'z' -> 32 + (ch - 'a')
                'ё' -> 58
                '-' -> 59
                '\'' -> 60
                else -> return charTapCost(ch, index, touches, adjustedTaps, geometry)
            }
            val slot = index * 64 + letter
            val cached = tapCosts[slot]
            if (!cached.isNaN()) return cached
            return charTapCost(ch, index, touches, adjustedTaps, geometry).also { tapCosts[slot] = it }
        }

        fun recordCandidate(word: String, raw: Int, cost: Double, completionPenalty: Double = 0.0) {
            if (raw <= 0 || word.isEmpty() || word.any { it.isWhitespace() }) return
            if (word.length !in minAllowedLen..maxAllowedLen) return
            val freq = dictionary.effectiveFrequency(word, raw)
            val freqScore = ln(freq.toDouble() + (usage?.invoke(word) ?: 0) + 1.0) * 0.62
            val rareWordPenalty = when {
                freq >= 50 -> 0.0
                // Trust five or more matching letters over a completion that changes the ending.
                freq >= 10 && unknownLiteral != null && word.length >= 6 && word.first().isLowerCase() &&
                    isSingleNeighborMiss(unknownLiteral, word, geometry) -> 0.0
                freq >= 30 -> (50 - freq) * 0.095
                else -> 1.90 + (30 - freq) * 0.10
            }
            // Capitalized-only proper nouns (e.g. "Сарой") should not hijack lowercase mid-sentence typos.
            val properNounPenalty = if (literalFirstIsLower && word[0].isUpperCase()) 1.85 else 0.0
            // Unstressed е and и are often confused even though their keys are far apart.
            val vowelBonus = if (unknownLiteral != null && word.length >= 5 && word.length == unknownLiteral.length &&
                freq >= 75 && word.indices.count { word[it] != unknownLiteral[it].lowercaseChar() } == 1 &&
                word.indices.any { i ->
                    val typed = unknownLiteral[i].lowercaseChar()
                    (word[i] == 'и' && typed == 'е') || (word[i] == 'е' && typed == 'и')
                }) 2.4 else 0.0
            val ctx = (bigramBoosts[word.lowercase()] ?: 0.0) + vowelBonus
            val effectiveWordLen = word.count { it != '-' && it != '\'' }
            val lengthDiffPenalty = abs(effectiveWordLen - totalTaps) * 0.45
            val totalScore = freqScore + ctx - cost - completionPenalty - lengthDiffPenalty - rareWordPenalty - properNounPenalty
            val key = word.lowercase()
            val prev = finished[key]
            if (prev == null || totalScore > prev) {
                finished[key] = totalScore
            }
        }

        // Check a single exact swap independently of how the dictionary groups letters into nodes.
        if (unknownLiteral != null && unknownLiteral.length == totalTaps && totalTaps >= 2) {
            val typed = CharArray(totalTaps) { unknownLiteral[it].lowercaseChar() }
            val cost = TRANSPOSITION_COST + touches.indices.sumOf { i ->
                costAt(typed[i], i)
            }
            // The beam may discard a distant е/и substitution before the word ends.
            if (totalTaps >= 5) {
                for (i in typed.indices) {
                    val original = typed[i]
                    typed[i] = when (original) {
                        'е' -> 'и'
                        'и' -> 'е'
                        else -> continue
                    }
                    val variant = typed.concatToString()
                    val frequency = dictionary.lookupFrequency(variant)
                    if (frequency >= 75) recordCandidate(variant, frequency, cost - TRANSPOSITION_COST + DISTANT_KEY_COST)
                    typed[i] = original
                }
            }
            for (i in 0 until typed.lastIndex) {
                val a = typed[i]
                val b = typed[i + 1]
                if (a == b || !a.isLetter() || !b.isLetter()) continue
                typed[i] = b
                typed[i + 1] = a
                val swapped = typed.concatToString()
                typed[i] = a
                typed[i + 1] = b
                val freq = dictionary.lookupFrequency(swapped)
                if (freq > 0) recordCandidate(swapped, freq, cost)
            }
        }

        // Expand beam step-by-step across trie depths within strict +2 ceiling (extra room for internal hyphens/apostrophes)
        val maxSteps = totalTaps + MAX_LENGTH_DELTA + 2
        for (step in 0 until maxSteps) {
            if (beam.isEmpty()) break
            val nextBeam = Beam()

            for (state in beam) {
                if (state.matchedText.length > maxAllowedLen) continue

                // Already consumed all taps: allow exact match or up to +2 char completion
                if (state.consumedTaps >= totalTaps) {
                    if (state.terminalFreq > 0) {
                        recordCandidate(state.matchedText, state.terminalFreq, state.spatialCost)
                    }
                    val remainingRoom = maxAllowedLen - state.matchedText.length
                    if (state.groupRef >= 0 && state.editsUsed == 0 && remainingRoom in 1..MAX_LENGTH_DELTA) {
                        collectBestCompletions(
                            dictionary = dictionary,
                            groupRef = state.groupRef,
                            prefix = state.matchedText,
                            baseCost = state.spatialCost,
                            maxExtraChars = remainingRoom,
                            out = ::recordCandidate,
                        )
                    }
                    continue
                }

                // Insertion (accidental extra tap; repeated/stuttered taps cost less than stray letters)
                if (state.editsUsed < maxAllowedEdits && totalTaps >= 3 && state.consumedTaps > 0) {
                    val isRepeatTap = touches[state.consumedTaps].literalChar.equals(
                        touches[state.consumedTaps - 1].literalChar,
                        ignoreCase = true,
                    )
                    val skipCost = state.spatialCost + if (isRepeatTap) REPEAT_INSERTION_COST else INSERTION_COST
                    if (skipCost < 9.5) {
                        nextBeam.offer(state.groupRef, state.matchedText, "", state.consumedTaps + 1,
                            skipCost, state.editsUsed + 1, state.terminalFreq)
                    }
                }

                if (state.groupRef < 0) continue
                val children = dictionary.readChildren(state.groupRef)
                val tapIdx = state.consumedTaps

                for (node in children) {
                    val edge = node.text
                    if (edge.isEmpty() || edge.any { it.isWhitespace() }) continue
                    if (state.matchedText.length + edge.length > maxAllowedLen) continue

                    // Match multi-char or single-char PTNode edge against upcoming taps
                    if (edge.length == 1) {
                        val edgeChar = edge[0].lowercaseChar()

                        // Internal dictionary hyphen/apostrophe ("что-то", "из-за", "don't") can be inserted cheaply without using an edit
                        if ((edgeChar == '-' || edgeChar == '\'') && tapIdx > 0 && touches[tapIdx].literalChar != edgeChar) {
                            val punctCost = state.spatialCost + PUNCT_OMISSION_COST
                            if (punctCost < 9.5) {
                                nextBeam.offer(node.childRef, state.matchedText, edge, tapIdx,
                                    punctCost, state.editsUsed, node.frequency)
                            }
                        }

                        // Normal spatial match at tapIdx (strongly favoring immediate physical key neighbors)
                        val distCost = costAt(edgeChar, tapIdx)
                        if (distCost < 5.0) {
                            val newCost = state.spatialCost + distCost
                            val nextConsumed = tapIdx + 1
                            if (nextConsumed == totalTaps && node.frequency > 0) {
                                recordCandidate(state.matchedText + edge, node.frequency, newCost)
                            }
                            nextBeam.offer(node.childRef, state.matchedText, edge, nextConsumed,
                                newCost, state.editsUsed, node.frequency)
                        }

                        // Keep approximate swaps for words with other missed or misplaced taps.
                        if (state.editsUsed < maxAllowedEdits && tapIdx + 1 < totalTaps) {
                            val swapDist = costAt(edgeChar, tapIdx + 1)
                            if (swapDist < 1.8) {
                                val swapCost = state.spatialCost + swapDist + TRANSPOSITION_COST
                                if (swapCost < 9.5 && node.childRef >= 0) {
                                    for (secondNode in dictionary.readChildren(node.childRef)) {
                                        if (secondNode.text.length == 1) {
                                            val secondChar = secondNode.text[0].lowercaseChar()
                                            val secondDist = costAt(secondChar, tapIdx)
                                            if (secondDist < 1.8) {
                                                val combinedCost = swapCost + secondDist
                                                val combinedWord = state.matchedText + edge + secondNode.text
                                                val nextConsumed = tapIdx + 2
                                                if (nextConsumed == totalTaps && secondNode.frequency > 0) {
                                                    recordCandidate(combinedWord, secondNode.frequency, combinedCost)
                                                }
                                                nextBeam.offer(secondNode.childRef, combinedWord, "", nextConsumed,
                                                    combinedCost, state.editsUsed + 1, secondNode.frequency)
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        // Omission (user skipped a letter in the word): advance trie without consuming tap
                        if (edgeChar != '-' && edgeChar != '\'' && state.editsUsed < maxAllowedEdits && totalTaps >= 3 && tapIdx > 0) {
                            val omitCost = state.spatialCost + OMISSION_COST
                            if (omitCost < 9.0) {
                                nextBeam.offer(node.childRef, state.matchedText, edge, tapIdx,
                                    omitCost, state.editsUsed + 1, node.frequency)
                            }
                        }
                    } else {
                        // Multi-character compressed PTNode edge (AOSP Patricia Trie leaf/branch), allowing internal '-' / '\''
                        var k = 0
                        var t = tapIdx
                        var edgeCost = 0.0
                        var viable = true
                        while (k < edge.length && t < totalTaps) {
                            val ec = edge[k].lowercaseChar()
                            val litT = touches[t].literalChar.lowercaseChar()
                            if ((ec == '-' || ec == '\'') && litT != ec && (state.matchedText.isNotEmpty() || k > 0)) {
                                edgeCost += PUNCT_OMISSION_COST
                                k++
                                continue
                            }
                            val c = costAt(ec, t)
                            if (c >= 5.0) {
                                viable = false
                                break
                            }
                            edgeCost += c
                            if (edgeCost > 8.5) {
                                viable = false
                                break
                            }
                            k++
                            t++
                        }
                        if (viable) {
                            val extraChars = edge.length - k
                            val newWord = state.matchedText + edge
                            val newCost = state.spatialCost + edgeCost
                            if (extraChars == 0) {
                                if (t == totalTaps && node.frequency > 0) {
                                    recordCandidate(newWord, node.frequency, newCost)
                                }
                                nextBeam.offer(node.childRef, newWord, "", t,
                                    newCost, state.editsUsed, node.frequency)
                            } else if (extraChars in 1..MAX_LENGTH_DELTA && node.frequency > 0 && newCost < 4.5) {
                                // Strict +2 prefix completion on compressed leaf
                                recordCandidate(
                                    word = newWord,
                                    raw = node.frequency,
                                    cost = newCost,
                                    completionPenalty = completionPenalty(edge.substring(k)),
                                )
                            }
                        }
                    }
                }
            }

            beam = nextBeam.states
        }

        // Flush any remaining terminal states
        for (state in beam) {
            if (state.consumedTaps >= totalTaps && state.terminalFreq > 0) {
                recordCandidate(state.matchedText, state.terminalFreq, state.spatialCost)
            }
        }

        return finished.entries
            .sortedByDescending { it.value }
            .take(12)
            .map { it.key to it.value }
    }

    private fun completionPenalty(extraText: String): Double {
        val base = 0.85 + extraText.length * 0.55
        return if (extraText.length == 1 && extraText[0].lowercaseChar() == 'ь') {
            base - 0.35
        } else {
            base
        }
    }

    private fun collectBestCompletions(
        dictionary: TrieDictionary,
        groupRef: Int,
        prefix: String,
        baseCost: Double,
        maxExtraChars: Int,
        out: (String, Int, Double, Double) -> Unit,
    ) {
        if (groupRef < 0 || maxExtraChars <= 0) return
        val children = dictionary.readChildren(groupRef)
        var grandBranches = 0
        for (node in children) {
            if (node.text.any { it.isWhitespace() }) continue
            val w = prefix + node.text
            val extra = node.text.length
            if (extra > maxExtraChars) continue
            if (node.frequency > 0) {
                out(w, node.frequency, baseCost, completionPenalty(node.text))
            }
            if (node.childRef >= 0 && extra < maxExtraChars && grandBranches < 12) {
                grandBranches++
                for (grand in dictionary.readChildren(node.childRef)) {
                    if (grand.text.any { it.isWhitespace() }) continue
                    if (grand.frequency > 0 && extra + grand.text.length <= maxExtraChars) {
                        out(w + grand.text, grand.frequency, baseCost, completionPenalty(node.text + grand.text))
                    }
                }
            }
        }
    }

    private fun charTapCost(
        candidateChar: Char,
        tapIdx: Int,
        touches: List<TouchSample>,
        adjustedTaps: List<Pair<Float, Float>>,
        geometry: LayoutGeometry,
    ): Double {
        val literal = touches[tapIdx].literalChar.lowercaseChar()
        val bounds = geometry.keyForChar(candidateChar)
        if (bounds == null) {
            return if (candidateChar == literal) 0.0 else 9.0
        }
        val (ax, ay) = adjustedTaps[tapIdx]
        val dx = (ax - bounds.centerX) / geometry.averageKeyWidth.coerceAtLeast(1f)
        val dy = (ay - bounds.centerY) / geometry.averageKeyHeight.coerceAtLeast(1f)
        val tapDistance = (dx * dx + dy * dy).toDouble()
        // A tap on the far side of the key must not hide an adjacent two-letter spelling.
        val distSq = if (touches.size == 2 && candidateChar != literal) {
            minOf(tapDistance, keyDistanceSquared(literal, candidateChar, geometry))
        } else tapDistance
        val exactDiscount = if (candidateChar == literal) -CASE_EXACT_BONUS else 0.0
        val ёDiscount = if ((candidateChar == 'ё' && literal == 'е') || (candidateChar == 'ъ' && literal == 'ь')) 0.16 else 0.0
        // A distant letter can be a spelling error. Keep it behind nearby keys in either dictionary.
        if (candidateChar != literal && distSq > NEIGHBOR_RADIUS_SQ) {
            return if (touches.size >= 4) DISTANT_KEY_COST else Double.POSITIVE_INFINITY
        }
        return (distSq * SPATIAL_NEIGHBOR_WEIGHT + exactDiscount + ёDiscount).coerceAtLeast(0.0)
    }

    private fun chooseAutocorrectAbyss(
        literalWord: String,
        literalIsKnown: Boolean,
        literalInPersonal: Boolean,
        literalFreq: Int,
        sortedCandidates: List<SuggestionCandidate>,
        personalTrie: TrieDictionary?,
        neighborContext: Set<String>?,
        dictionary: TrieDictionary?,
        geometry: LayoutGeometry,
        mode: AutocorrectMode,
        minAllowedLen: Int,
        maxAllowedLen: Int,
    ): String? {
        if (mode != AutocorrectMode.ABYSS) return null

        // Rare dictionary artifact or ALL-CAPS acronym (e.g. "де" freq=30, "КПК" freq=37) vs ultra-common neighbor ("же", "как"):
        // never override words explicitly saved in the user's personal dictionary or typed intentionally in ALL-CAPS.
        val literalIsAllCaps = literalWord.length > 1 &&
            literalWord.any { it.isLetter() } &&
            literalWord.all { !it.isLetter() || it.isUpperCase() }
        val effectiveLiteralFreq = if (literalFreq > 0) {
            literalFreq
        } else if (!literalIsAllCaps && dictionary != null) {
            dictionary.lookupFrequency(literalWord.uppercase())
        } else {
            0
        }
        if (!literalInPersonal && !literalIsAllCaps && effectiveLiteralFreq in 1..55) {
            val rareOverride = findUltraCommonNeighborOverride(
                literalWord = literalWord,
                literalFreq = effectiveLiteralFreq,
                sortedCandidates = sortedCandidates,
                personalTrie = personalTrie,
                dictionary = dictionary,
                geometry = geometry,
            )
            if (rareOverride != null) return rareOverride
        }

        if (literalIsKnown) {
            if (neighborContext == null || dictionary == null || literalWord.lowercase() in neighborContext) return null
            val literal = sortedCandidates.firstOrNull { it.isLiteral } ?: return null
            val alternative = sortedCandidates.firstOrNull { !it.isLiteral } ?: return null
            val word = alternative.word.lowercase()
            // With context, tolerate a near tie. Otherwise the neighboring key must win on tap evidence.
            val margin = if (word in neighborContext) 0.9 else 0.0
            if (alternative.score + margin <= literal.score || !isSingleNeighborMiss(literalWord, word, geometry)) return null
            val frequency = maxOf(dictionary.lookupFrequency(word), personalTrie?.lookupFrequency(word) ?: 0)
            return alternative.word.takeIf { frequency >= 130 && frequency >= literalFreq * MIN_FREQUENCY_RATIO }
        }
        val topCandidate = sortedCandidates.firstOrNull() ?: return null
        val runnerUp = sortedCandidates.getOrNull(1)
        if (!topCandidate.isFromPersonal && runnerUp != null && topCandidate.score - runnerUp.score < 0.08 &&
            literalWord.length >= 5 && topCandidate.word.length > literalWord.length &&
            runnerUp.word.length < literalWord.length) return null
        if (topCandidate.word.any { it.isWhitespace() }) return null
        if (topCandidate.word.length !in minAllowedLen..maxAllowedLen) return null
        if (topCandidate.word.equals(literalWord, ignoreCase = true)) return null

        val extraLen = (literalWord.length - 4).coerceAtLeast(0)
        val lenDiff = abs(topCandidate.word.length - literalWord.length)
        val minScore = BASE_MIN_SCORE - extraLen * 0.45 + if (lenDiff >= 2) 2.0 else 0.0
        return if (topCandidate.score > minScore && lenDiff <= 2) {
            topCandidate.word
        } else {
            null
        }
    }

    private fun isRussianSpelling(literal: String) = literal.indices.all { i ->
        val c = if (i == 0) literal[i].lowercaseChar() else literal[i]
        c in 'а'..'я' || c == 'ё'
    }

    // A real historical word warrants only one neighboring key miss and a clear modern alternative.
    private fun modernNeighbor(
        literal: String, geometry: LayoutGeometry, dictionary: TrieDictionary,
        personal: PersonalDictionary, excluded: Set<String>,
    ): String? {
        var best: String? = null
        var first = 0
        var second = 0
        val saved = personal.correctionTrie("ru")
        fun consider(word: String, edits: Int, frequency: Int, source: TrieDictionary) {
            if (frequency < MODERN_NEIGHBOR_FREQUENCY || personal.isBlocked(word, "ru")) return
            if (source !== saved && (word in excluded || personal.contains(word, "ru"))) return
            if (frequency > first) {
                second = first
                first = frequency
                best = word
            } else second = maxOf(second, frequency)
        }
        val typed = literal.lowercase()
        visitRussianSpellings(typed, geometry, dictionary, 1, -1, ::consider)
        if (saved != null) visitRussianSpellings(typed, geometry, saved, 1, -1, ::consider)
        if (first < second * MIN_FREQUENCY_RATIO) return null
        return best?.let { russianSpellingCase(it, literal, personal) }
    }

    // A single substitution, swapped pair or extra tap already explains the shorter or equal-length choice.
    private fun isSingleEdit(literal: String, correction: String): Boolean {
        val typed = literal.lowercase()
        val word = correction.lowercase()
        if (word.length !in typed.length - 1..typed.length) return false
        val first = word.indices.firstOrNull { typed[it] != word[it] } ?: return true
        fun sameTail(from: Int, offset: Int = 0) = typed.regionMatches(from + offset, word, from, word.length - from)
        if (typed.length > word.length) return sameTail(first, offset = 1)
        if (sameTail(first + 1)) return true
        return typed[first] == word[first + 1] && typed[first + 1] == word[first] && sameTail(first + 2)
    }

    /** A competing omission can veto a multi-edit guess even when it cannot safely replace it. */
    private fun reviewOmission(
        literal: String, correction: String, dictionary: TrieDictionary, personalTrie: TrieDictionary?,
        geometry: LayoutGeometry, personal: PersonalDictionary,
    ): String? {
        val typed = literal.lowercase()
        val current = dictionary.lookupFrequency(correction)
        var best: String? = null
        var bestFrequency = 0
        var runnerUp = current
        fun compare(word: String, edits: Int, frequency: Int, source: TrieDictionary) {
            if (personal.isBlocked(word, "ru")) return
            // A saved spelling also present in the bundled dictionary must not compete with itself.
            if (source !== personalTrie && (personalTrie?.lookupFrequency(word) ?: 0) > 0) return
            if (frequency > bestFrequency) {
                runnerUp = maxOf(runnerUp, bestFrequency)
                bestFrequency = frequency
                best = word
            } else runnerUp = maxOf(runnerUp, frequency)
        }

        visitRussianSpellings(typed, geometry, dictionary, maxDirect = 0, maxAfterSkip = 2, ::compare)
        if (personalTrie != null) {
            visitRussianSpellings(typed, geometry, personalTrie, maxDirect = 0, maxAfterSkip = 2, ::compare)
        }
        val word = best ?: return correction
        if (bestFrequency < current) return correction
        if (bestFrequency < runnerUp * MIN_FREQUENCY_RATIO) return null
        return russianSpellingCase(word, literal, personal)
    }

    // A missing final soft sign and a neighboring vowel miss can make a shorter noun win.
    private fun recoverVerbEnding(
        literal: String, geometry: LayoutGeometry, dictionary: TrieDictionary, personal: PersonalDictionary,
        primary: String?,
    ): String? {
        if (literal.length !in 4 until MAX_WORD_LENGTH || !literal.endsWith('ш')) return null
        val typed = literal.lowercase()
        val stem = typed.dropLast(2)
        val vowel = typed[typed.lastIndex - 1]
        fun available(word: String) = !personal.isBlocked(word, "ru") &&
            (dictionary.lookupFrequency(word) > 0 || personal.contains(word, "ru"))

        if (vowel in "еиё" && available(typed + 'ь')) return russianSpellingCase(typed + 'ь', literal, personal)
        if (primary != null && isSingleEdit(typed, primary)) return null
        var best: String? = null
        for (ending in "еиё") {
            if (vowel == ending || !areNeighbors(vowel, ending, geometry)) continue
            val word = stem + ending + "шь"
            if (!available(word)) continue
            if (best != null) return null
            best = word
        }
        return best?.let { russianSpellingCase(it, literal, personal) }
    }

    /** Recover close spellings that the spatial search could not confidently commit. */
    private fun recoverRussianSpelling(
        literal: String, dictionary: TrieDictionary, geometry: LayoutGeometry, personal: PersonalDictionary,
        primary: String?, top: SuggestionCandidate?, personalTrie: TrieDictionary?, checkMixed: Boolean,
        excluded: Set<String>,
    ): String? {
        val n = literal.length
        if (primary != null) {
            val weakLengthChange = primary.length != n && top != null && top.score < 0
            val rareAcronym = n <= 5 && dictionary.lookupFrequency(literal.uppercase()) in 1..55
            if (!weakLengthChange && !rareAcronym) return null
        }
        val typed = literal.lowercase()
        val maxMisses = when {
            !checkMixed -> 1
            n <= 8 -> 3
            else -> 2
        }
        val maxAfterSkip = when {
            n < 5 -> -1
            primary != null -> if (primary.length < n && n >= 8) 0 else -1
            else -> 2
        }
        var best: String? = null
        var bestEdits = Int.MAX_VALUE
        var bestFrequency = 0
        var runnerUpFrequency = 0
        var closerSpelling = false
        var mixedWord: String? = null
        var mixedConflict = false

        fun consider(word: String, edits: Int, frequency: Int, source: TrieDictionary) {
            if (edits !in 1..bestEdits || frequency <= 0) return
            if (source !== personalTrie && word in excluded && !personal.contains(word, "ru")) return
            // Count even rare alternatives before ranking. One spelling in both dictionaries counts once.
            val consecutiveMisses = if (edits == 3 && word.length == n && frequency >= 130) {
                val first = typed.indices.first { typed[it] != word[it] }
                first > 0 && first + 3 < n && (first..first + 2).all { typed[it] != word[it] }
            } else false
            if (checkMixed && (edits <= 2 || word.length > n || consecutiveMisses)) {
                if (word.length <= n || edits == 1 || mixedWord != null && mixedWord != word) mixedConflict = true
                else mixedWord = word
            }
            if (source === personalTrie || top?.isFromPersonal == true) return
            // Leave existing corrections in charge when they would already choose a spelling.
            if (word.length > n && (edits == 3 || edits == 2 && n < 8)) return
            if (edits < 3) closerSpelling = true
            val eligible = when {
                edits == 1 && primary == null -> true
                word.length > n -> frequency >= 50
                edits == 1 -> frequency >= if (n >= 6) 50 else 130
                else -> consecutiveMisses
            }
            if (!eligible || personal.isBlocked(word, "ru") || word == best) return
            if (edits < bestEdits) {
                bestEdits = edits
                bestFrequency = 0
                runnerUpFrequency = 0
            }
            if (frequency > bestFrequency) {
                runnerUpFrequency = bestFrequency
                bestFrequency = frequency
                best = word
            } else runnerUpFrequency = maxOf(runnerUpFrequency, frequency)
        }

        visitRussianSpellings(typed, geometry, dictionary, maxMisses, maxAfterSkip, ::consider)
        if (checkMixed && !mixedConflict && personalTrie != null && personalTrie !== dictionary) {
            visitRussianSpellings(typed, geometry, personalTrie, maxMisses, maxAfterSkip, ::consider)
        }
        if (primary == null) {
            // A swapped pair or a doubled tap also represents one typing error.
            for (i in 1 until n) {
                val a = typed[i - 1]
                val b = typed[i]
                val variant = if (a == b) typed.removeRange(i, i + 1) else typed.replaceRange(i - 1, i + 1, "$b$a")
                consider(variant, 1, dictionary.lookupFrequency(variant), dictionary)
            }
        }
        // Only use a frequency lead to resolve competing single edits when no correction was chosen.
        if (runnerUpFrequency > 0) {
            if (primary != null || bestEdits != 1 || bestFrequency < runnerUpFrequency * MIN_FREQUENCY_RATIO) return null
        }
        if (bestEdits == 3 && closerSpelling) return null
        val word = best ?: mixedWord?.takeUnless { mixedConflict || personal.isBlocked(it, "ru") } ?: return null
        return russianSpellingCase(word, literal, personal)
    }

    private fun russianSpellingCase(word: String, literal: String, personal: PersonalDictionary): String =
        personal.savedEntry(word, "ru")?.word?.takeIf { it.any(Char::isUpperCase) } ?: applyCasePattern(word, literal)

    private fun visitRussianSpellings(
        typed: String, geometry: LayoutGeometry, dictionary: TrieDictionary, maxDirect: Int, maxAfterSkip: Int,
        consider: (String, Int, Int, TrieDictionary) -> Unit,
    ) {
        val n = typed.length
        val maxMisses = maxOf(maxDirect, maxAfterSkip)
        val impossible = maxMisses + 1
        val buffer = CharArray(n + 1)

        fun cost(a: Char, b: Char): Int = when {
            a == b -> 0
            areNeighbors(a, b, geometry) -> 1
            else -> impossible
        }

        fun visit(source: TrieDictionary, ref: Int, depth: Int, direct: Int, omitted: Int) {
            nodes@ for (node in source.readChildren(ref)) {
                val length = depth + node.text.length
                if (node.text.isEmpty() || length > n + 1) continue
                var exact = direct
                var skipped = omitted
                for (i in node.text.indices) {
                    val index = depth + i
                    val ch = node.text[i]
                    if (ch !in 'а'..'я' && ch != 'ё') continue@nodes
                    buffer[index] = ch
                    // A compressed node can contain the missing letter anywhere, including at its start.
                    if (index > 0 && maxAfterSkip >= 0) {
                        if (skipped <= maxAfterSkip) skipped += cost(typed[index - 1], ch)
                        if (index < n) skipped = minOf(skipped, exact)
                    }
                    exact = if (index < n && exact <= maxMisses) exact + cost(typed[index], ch) else impossible
                    if (exact > maxMisses && skipped > maxAfterSkip) continue@nodes
                }
                if (node.frequency > 0) {
                    val edits = when {
                        length == n && exact in 1..maxDirect -> exact
                        length == n + 1 && skipped <= maxAfterSkip -> skipped + 1
                        else -> 0
                    }
                    if (edits > 0) {
                        val word = buffer.concatToString(0, length)
                        consider(word, edits, source.effectiveFrequency(word, node.frequency), source)
                    }
                }
                if (node.childRef >= 0 && (length < n || length == n && skipped <= maxAfterSkip)) {
                    visit(source, node.childRef, length, exact, skipped)
                }
            }
        }
        visit(dictionary, dictionary.rootRef, 0, 0, impossible)
    }

    private fun correctSingleLetter(
        typed: String, touches: List<TouchSample>, geometry: LayoutGeometry, personal: PersonalDictionary,
    ): String? {
        val tap = touches.singleOrNull() ?: return null
        val letter = typed.first().lowercaseChar()
        if (tap.synthetic || tap.literalChar.lowercaseChar() != letter || letter !in 'а'..'я' ||
            letter in RU_SINGLE_LETTERS || letter in "вксбж" || personal.contains(typed, "ru")) return null

        val key = geometry.keyForChar(letter) ?: return null
        val width = geometry.averageKeyWidth.coerceAtLeast(1f)
        val height = geometry.averageKeyHeight.coerceAtLeast(1f)
        val dx = (tap.x - key.centerX) / width
        val dy = (tap.y - key.centerY) / height
        // Use the actual tap so a learned offset can never move a central press to the edge.
        if (maxOf(abs(dx), abs(dy)) < 0.30f) return null

        var best: Char? = null
        var nearest = Float.POSITIVE_INFINITY
        var second = Float.POSITIVE_INFINITY
        for (target in RU_SINGLE_LETTERS) {
            val next = geometry.keyForChar(target) ?: continue
            val x = (next.centerX - key.centerX) / width
            val y = (next.centerY - key.centerY) / height
            if (x * x + y * y > NEIGHBOR_RADIUS_SQ) continue
            val distance = (x - dx) * (x - dx) + (y - dy) * (y - dy)
            if (distance < nearest) {
                second = nearest
                nearest = distance
                best = target
            } else second = minOf(second, distance)
        }
        val word = best?.toString() ?: return null
        if (nearest > 0.85f * 0.85f || second - nearest < 0.12f || personal.isBlocked(word, "ru")) return null
        return applyCasePattern(word, typed)
    }

    private fun nearLeftEdge(tap: TouchSample, geometry: LayoutGeometry): Boolean {
        if (tap.synthetic) return false
        val key = geometry.keyForChar(tap.literalChar) ?: return false
        return tap.x <= key.centerX - key.width * 0.30f
    }

    private fun isSingleNeighborMiss(typed: String, word: String, geometry: LayoutGeometry): Boolean {
        if (typed.length != word.length) return false
        var miss = -1
        for (i in typed.indices) {
            if (typed[i].equals(word[i], ignoreCase = true)) continue
            if (miss >= 0) return false
            miss = i
        }
        if (miss < 0) return false
        return areNeighbors(typed[miss], word[miss], geometry)
    }

    private fun areNeighbors(a: Char, b: Char, geometry: LayoutGeometry): Boolean =
        keyDistanceSquared(a, b, geometry) <= NEIGHBOR_RADIUS_SQ

    private fun keyDistanceSquared(a: Char, b: Char, geometry: LayoutGeometry): Double {
        val from = geometry.keyForChar(a) ?: return Double.POSITIVE_INFINITY
        val to = geometry.keyForChar(b) ?: return Double.POSITIVE_INFINITY
        val dx = (from.centerX - to.centerX) / geometry.averageKeyWidth.coerceAtLeast(1f)
        val dy = (from.centerY - to.centerY) / geometry.averageKeyHeight.coerceAtLeast(1f)
        return (dx * dx + dy * dy).toDouble()
    }

    private fun findUltraCommonNeighborOverride(
        literalWord: String,
        literalFreq: Int,
        sortedCandidates: List<SuggestionCandidate>,
        personalTrie: TrieDictionary?,
        dictionary: TrieDictionary?,
        geometry: LayoutGeometry,
    ): String? {
        if (dictionary == null) return null
        val lowerLit = literalWord.lowercase()
        var bestWord: String? = null
        var bestFreq = 0

        for (cand in sortedCandidates) {
            val w = cand.word
            if (w.length != literalWord.length || w.equals(literalWord, ignoreCase = true)) continue
            if (w.any { it.isWhitespace() }) continue
            val lowerW = w.lowercase()
            if (!isSingleNeighborMiss(lowerLit, lowerW, geometry)) continue

            // Require lowercase frequency so capitalized-only proper nouns never hijack lowercase words.
            val candFreq = maxOf(dictionary.lookupFrequency(lowerW), personalTrie?.lookupFrequency(lowerW) ?: 0)
            val minCandFreq = if (literalFreq > 45) 150 else COMMON_WORD_FREQUENCY
            if (candFreq >= minCandFreq && candFreq >= literalFreq * 3.0 && candFreq > bestFreq) {
                bestFreq = candFreq
                bestWord = w
            }
        }
        return bestWord
    }

    private fun applyCasePattern(candidate: String, typed: String): String {
        if (typed.isEmpty() || candidate.isEmpty()) return candidate
        if (typed.length > 1 && typed.all { it.isUpperCase() || !it.isLetter() } && typed.any { it.isUpperCase() }) {
            return candidate.uppercase()
        }
        if (typed[0].isUpperCase()) {
            return candidate.replaceFirstChar { it.uppercaseChar() }
        }
        return candidate
    }
}

class NextWordPredictor {
    fun predict(
        previousWord: String?,
        locale: String,
        dictionary: TrieDictionary?,
        personalDictionary: PersonalDictionary,
        limit: Int = 3,
    ): List<String> {
        if (previousWord.isNullOrBlank()) return emptyList()
        val loc = locale.lowercase()
        val scores = LinkedHashMap<String, Double>()

        personalDictionary.predictNextWords(previousWord, loc, limit * 2).forEach { (w, cnt) ->
            if (!personalDictionary.isBlocked(w, loc)) {
                scores[w.lowercase()] = (scores[w.lowercase()] ?: 0.0) + 120.0 + cnt * 25.0
            }
        }
        dictionary?.predictNextWords(previousWord, limit * 2)?.forEach { (w, weight) ->
            if (!personalDictionary.isBlocked(w, loc)) {
                scores[w.lowercase()] = (scores[w.lowercase()] ?: 0.0) + weight.toDouble()
            }
        }

        return scores.entries
            .sortedByDescending { it.value }
            .take(limit)
            .map { it.key }
    }
}

/**
 * Determines whether Shift should automatically engage based strictly on the text before the cursor:
 * true at the start of an empty field, after a newline, or after sentence-ending punctuation
 * followed by space (". ", "! ", "? "), regardless of whether the cursor got there by typing or deletion.
 */
object AutoCapsResolver {
    fun shouldCapitalize(textBeforeCursor: String): Boolean {
        if (textBeforeCursor.isEmpty()) return true
        val last = textBeforeCursor.last()
        if (last == '\n') return true
        if (last == ' ' || last == '\t') {
            var idx = textBeforeCursor.length - 1
            while (idx >= 0 && (textBeforeCursor[idx] == ' ' || textBeforeCursor[idx] == '\t')) {
                idx--
            }
            if (idx < 0) return true
            val prev = textBeforeCursor[idx]
            return prev == '.' || prev == '!' || prev == '?' || prev == '\n'
        }
        return false
    }
}
