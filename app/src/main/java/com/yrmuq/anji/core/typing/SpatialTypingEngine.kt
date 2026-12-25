package com.yrmuq.anji.core.typing

import com.yrmuq.anji.core.dict.TrieDictionary
import com.yrmuq.anji.core.errors.AnjiErrorCode
import com.yrmuq.anji.core.errors.AnjiException
import com.yrmuq.anji.core.layout.LayoutGeometry
import com.yrmuq.anji.core.personal.PersonalDictionary
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.ln

enum class AutocorrectAggressiveness {
    OFF,
    MILD,
    MEDIUM,
    MAXIMUM,
}

data class TouchSample(
    val x: Float,
    val y: Float,
    val literalChar: Char,
    val timestampMs: Long = System.currentTimeMillis(),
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
)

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
    ): BackspaceUndoAction {
        if (state == null) return BackspaceUndoAction.None
        if (state.trailingSeparator.isNotEmpty()) {
            val fullSuffix = state.committedWord + state.trailingSeparator
            if (textBeforeCursor.endsWith(fullSuffix)) {
                return BackspaceUndoAction.DeleteSeparatorOnly(
                    separatorLength = state.trailingSeparator.length,
                    updatedState = state.copy(trailingSeparator = ""),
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
            prevEnd--
        }
        var prevStart = prevEnd
        while (prevStart > 0 && isWordChar(textBeforeCursor[prevStart - 1])) {
            prevStart--
        }
        val prevWord = if (prevEnd > prevStart) textBeforeCursor.substring(prevStart, prevEnd) else null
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
        if (committedWord.length != touches.size || committedWord.length < 2) return
        val loc = locale.lowercase()
        val keyW = geometry.averageKeyWidth.coerceAtLeast(1f)
        val keyH = geometry.averageKeyHeight.coerceAtLeast(1f)
        val keyMap = perLocaleKeyOffsets.getOrPut(loc) { HashMap() }
        val global = perLocaleGlobalOffset.getOrPut(loc) { KeyOffset() }

        for (i in committedWord.indices) {
            val ch = committedWord[i].lowercaseChar()
            val bounds = geometry.keyForChar(ch) ?: continue
            val touch = touches[i]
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
            throw AnjiException(AnjiErrorCode.ADAPTIVE_TOUCH_STORAGE, "Invalid adaptive touch profile JSON", e)
        }
        val ver = root.optInt("schemaVersion", -1)
        if (ver < 1 || ver > SCHEMA_VERSION) {
            throw AnjiException(AnjiErrorCode.ADAPTIVE_TOUCH_STORAGE, "Unsupported touch profile schema $ver")
        }
        val newGlobal = HashMap<String, KeyOffset>()
        val newKeys = HashMap<String, HashMap<Char, KeyOffset>>()
        val localesObj = root.optJSONObject("locales")
        if (localesObj != null) {
            val lKeys = localesObj.keys()
            while (lKeys.hasNext()) {
                val loc = lKeys.next().lowercase()
                val locObj = localesObj.optJSONObject(loc) ?: continue
                locObj.optJSONObject("global")?.let { g ->
                    newGlobal[loc] = KeyOffset(
                        dxRatio = g.optDouble("dx", 0.0).toFloat().coerceIn(-MAX_OFFSET_RATIO, MAX_OFFSET_RATIO),
                        dyRatio = g.optDouble("dy", 0.0).toFloat().coerceIn(-MAX_OFFSET_RATIO, MAX_OFFSET_RATIO),
                        samples = g.optInt("n", 0).coerceAtLeast(0),
                    )
                }
                val keysObj = locObj.optJSONObject("keys") ?: continue
                val map = HashMap<Char, KeyOffset>()
                val cKeys = keysObj.keys()
                while (cKeys.hasNext()) {
                    val cStr = cKeys.next()
                    if (cStr.length != 1) continue
                    val o = keysObj.optJSONObject(cStr) ?: continue
                    map[cStr[0]] = KeyOffset(
                        dxRatio = o.optDouble("dx", 0.0).toFloat().coerceIn(-MAX_OFFSET_RATIO, MAX_OFFSET_RATIO),
                        dyRatio = o.optDouble("dy", 0.0).toFloat().coerceIn(-MAX_OFFSET_RATIO, MAX_OFFSET_RATIO),
                        samples = o.optInt("n", 0).coerceAtLeast(0),
                    )
                }
                newKeys[loc] = map
            }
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
        val pendingTransposedTap: Int = -1,
    )

    companion object {
        private const val BEAM_WIDTH = 56
        private const val MAX_EDITS = 2
        private const val MAX_LENGTH_DELTA = 2
        private const val NEIGHBOR_RADIUS_SQ = 2.20 // ~1.48 key-units covers all 8 immediate physical neighbors
        private const val SPATIAL_NEIGHBOR_WEIGHT = 2.15
        private const val SPATIAL_FAR_PENALTY = 5.20
        private const val OMISSION_COST = 2.25
        private const val PUNCT_OMISSION_COST = 0.45
        private const val INSERTION_COST = 2.65
        private const val REPEAT_INSERTION_COST = 1.75
        private const val TRANSPOSITION_COST = 1.45
        private const val CASE_EXACT_BONUS = 0.12
    }

    fun decode(
        touches: List<TouchSample>,
        literalWord: String,
        locale: String,
        geometry: LayoutGeometry,
        adaptiveProfile: AdaptiveTouchProfile,
        dictionary: TrieDictionary?,
        personalDictionary: PersonalDictionary,
        previousWord: String?,
        aggressiveness: AutocorrectAggressiveness,
    ): TypingPredictions {
        if (literalWord.isEmpty() || touches.isEmpty()) {
            return TypingPredictions(emptyList(), null, null)
        }

        val loc = locale.lowercase()
        val adjustedTaps = touches.map { tap ->
            val (ax, ay) = adaptiveProfile.adjustTouch(loc, tap.x, tap.y, geometry, tap.literalChar)
            ax to ay
        }

        val bigramBoosts = HashMap<String, Double>()
        if (!previousWord.isNullOrBlank()) {
            dictionary?.predictNextWords(previousWord, 12)?.forEach { (w, weight) ->
                bigramBoosts[w.lowercase()] = (bigramBoosts[w.lowercase()] ?: 0.0) + 1.35 + ln(weight.toDouble() + 1.0) * 0.40
            }
            personalDictionary.predictNextWords(previousWord, loc, 12).forEach { (w, cnt) ->
                bigramBoosts[w.lowercase()] = (bigramBoosts[w.lowercase()] ?: 0.0) + 1.75 + ln(cnt.toDouble() + 1.0) * 0.50
            }
        }

        val candidates = LinkedHashMap<String, SuggestionCandidate>()
        val n = touches.size
        val minAllowedLen = (n - MAX_LENGTH_DELTA).coerceAtLeast(if (n >= 2) 2 else 1)
        val maxAllowedLen = n + MAX_LENGTH_DELTA

        // 1. Score trie dictionary via spatial beam search (strict -2..+2 length corridor & neighbor priority)
        if (dictionary != null) {
            val trieMatches = runSpatialBeam(
                dictionary = dictionary,
                touches = touches,
                adjustedTaps = adjustedTaps,
                geometry = geometry,
                bigramBoosts = bigramBoosts,
                minAllowedLen = minAllowedLen,
                maxAllowedLen = maxAllowedLen,
            )
            for ((word, score) in trieMatches) {
                if (word.any { it.isWhitespace() }) continue
                if (word.length !in minAllowedLen..maxAllowedLen) continue
                if (personalDictionary.isBlocked(word, loc)) continue
                val cased = applyCasePattern(word, literalWord)
                val key = cased.lowercase()
                val existing = candidates[key]
                if (existing == null || score > existing.score) {
                    candidates[key] = SuggestionCandidate(
                        word = cased,
                        score = score,
                        isLiteral = cased.equals(literalWord, ignoreCase = true),
                        isFromPersonal = false,
                    )
                }
            }
        }

        // 2. Score personal dictionary entries strictly within -2..+2 length corridor
        for (entry in personalDictionary.wordsForLocale(loc)) {
            if (entry.word.any { it.isWhitespace() }) continue
            if (personalDictionary.isBlocked(entry.word, loc)) continue
            val w = entry.word
            if (w.length !in minAllowedLen..maxAllowedLen) continue
            val cost = spatialWordCost(w, touches, adjustedTaps, geometry)
            if (cost.isInfinite() || cost > 8.5) continue
            val freqScore = 2.4 + ln(entry.frequency.toDouble() + 2.0) * 0.65
            val contextBoost = bigramBoosts[w.lowercase()] ?: 0.0
            val score = freqScore + contextBoost - cost
            val cased = if (w.any { it.isUpperCase() }) w else applyCasePattern(w, literalWord)
            val key = cased.lowercase()
            val existing = candidates[key]
            if (existing == null || score > existing.score) {
                candidates[key] = SuggestionCandidate(
                    word = cased,
                    score = score,
                    isLiteral = cased.equals(literalWord, ignoreCase = true),
                    isFromPersonal = true,
                )
            }
        }

        val literalFreq = dictionary?.lookupFrequency(literalWord) ?: 0
        val literalInPersonal = personalDictionary.contains(literalWord, loc)
        val literalIsKnown = (literalFreq > 0 && !personalDictionary.isBlocked(literalWord, loc)) || literalInPersonal

        val sorted = candidates.values
            .filter { it.word.length in minAllowedLen..maxAllowedLen && it.word.none { ch -> ch.isWhitespace() } }
            .sortedByDescending { it.score }
        val top = sorted.firstOrNull()
        val literalCandidate = candidates[literalWord.lowercase()]

        val autocorrectWord = chooseAutocorrect(
            literalWord = literalWord,
            literalIsKnown = literalIsKnown,
            literalInPersonal = literalInPersonal,
            literalFreq = literalFreq,
            literalCandidate = literalCandidate,
            topCandidate = top,
            sortedCandidates = sorted,
            dictionary = dictionary,
            geometry = geometry,
            aggressiveness = aggressiveness,
            minAllowedLen = minAllowedLen,
            maxAllowedLen = maxAllowedLen,
        )

        // Build final 3-slot suggestion bar (center primary, left/right alternatives)
        val finalSuggestions = ArrayList<SuggestionCandidate>(3)
        if (top != null) {
            finalSuggestions.add(top)
        }
        if (!literalWord.equals(top?.word, ignoreCase = true)) {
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

        val offerSave = if (!literalIsKnown && literalWord.length >= 2) literalWord else null
        return TypingPredictions(
            suggestions = finalSuggestions,
            autocorrectWord = autocorrectWord,
            offerSaveWord = offerSave,
        )
    }

    private fun runSpatialBeam(
        dictionary: TrieDictionary,
        touches: List<TouchSample>,
        adjustedTaps: List<Pair<Float, Float>>,
        geometry: LayoutGeometry,
        bigramBoosts: Map<String, Double>,
        minAllowedLen: Int,
        maxAllowedLen: Int,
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

        fun recordCandidate(word: String, freq: Int, cost: Double, completionPenalty: Double = 0.0) {
            if (freq <= 0 || word.isEmpty() || word.any { it.isWhitespace() }) return
            if (word.length !in minAllowedLen..maxAllowedLen) return
            // Moderate frequency weight with strong rare-word suppression so archaic entries (freq < 50)
            // never steal typos from everyday words, while preserving physical neighbor priority.
            val freqScore = ln(freq.toDouble() + 1.0) * 0.62
            val rareWordPenalty = when {
                freq >= 50 -> 0.0
                freq >= 30 -> (50 - freq) * 0.095
                else -> 1.90 + (30 - freq) * 0.10
            }
            val ctx = bigramBoosts[word.lowercase()] ?: 0.0
            val effectiveWordLen = word.count { it != '-' && it != '\'' }
            val lengthDiffPenalty = abs(effectiveWordLen - totalTaps) * 0.45
            val totalScore = freqScore + ctx - cost - completionPenalty - lengthDiffPenalty - rareWordPenalty
            val key = word.lowercase()
            val prev = finished[key]
            if (prev == null || totalScore > prev) {
                finished[key] = totalScore
            }
        }

        // Expand beam step-by-step across trie depths within strict +2 ceiling (extra room for internal hyphens/apostrophes)
        val maxSteps = totalTaps + MAX_LENGTH_DELTA + 2
        for (step in 0 until maxSteps) {
            if (beam.isEmpty()) break
            val nextBeam = ArrayList<BeamState>(BEAM_WIDTH * 3)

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
                        nextBeam.add(
                            state.copy(
                                consumedTaps = state.consumedTaps + 1,
                                spatialCost = skipCost,
                                editsUsed = state.editsUsed + 1,
                            )
                        )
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
                                nextBeam.add(
                                    BeamState(
                                        groupRef = node.childRef,
                                        matchedText = state.matchedText + edge,
                                        consumedTaps = tapIdx,
                                        spatialCost = punctCost,
                                        editsUsed = state.editsUsed,
                                        terminalFreq = node.frequency,
                                    )
                                )
                            }
                        }

                        // Normal spatial match at tapIdx (strongly favoring immediate physical key neighbors)
                        val distCost = charTapCost(edgeChar, tapIdx, touches, adjustedTaps, geometry)
                        if (distCost < 5.0) {
                            val newCost = state.spatialCost + distCost
                            val nextConsumed = tapIdx + 1
                            val newWord = state.matchedText + edge
                            if (nextConsumed == totalTaps && node.frequency > 0) {
                                recordCandidate(newWord, node.frequency, newCost)
                            }
                            nextBeam.add(
                                BeamState(
                                    groupRef = node.childRef,
                                    matchedText = newWord,
                                    consumedTaps = nextConsumed,
                                    spatialCost = newCost,
                                    editsUsed = state.editsUsed,
                                    terminalFreq = node.frequency,
                                )
                            )
                        }

                        // Transposition: match edgeChar against tapIdx + 1, immediately resolving tapIdx
                        if (state.pendingTransposedTap == -1 && state.editsUsed < maxAllowedEdits && tapIdx + 1 < totalTaps) {
                            val swapDist = charTapCost(edgeChar, tapIdx + 1, touches, adjustedTaps, geometry)
                            if (swapDist < 1.8) {
                                val swapCost = state.spatialCost + swapDist + TRANSPOSITION_COST
                                if (swapCost < 9.5 && node.childRef >= 0) {
                                    for (secondNode in dictionary.readChildren(node.childRef)) {
                                        if (secondNode.text.length == 1) {
                                            val secondChar = secondNode.text[0].lowercaseChar()
                                            val secondDist = charTapCost(secondChar, tapIdx, touches, adjustedTaps, geometry)
                                            if (secondDist < 1.8) {
                                                val combinedCost = swapCost + secondDist
                                                val combinedWord = state.matchedText + edge + secondNode.text
                                                val nextConsumed = tapIdx + 2
                                                if (nextConsumed == totalTaps && secondNode.frequency > 0) {
                                                    recordCandidate(combinedWord, secondNode.frequency, combinedCost)
                                                }
                                                nextBeam.add(
                                                    BeamState(
                                                        groupRef = secondNode.childRef,
                                                        matchedText = combinedWord,
                                                        consumedTaps = nextConsumed,
                                                        spatialCost = combinedCost,
                                                        editsUsed = state.editsUsed + 1,
                                                        terminalFreq = secondNode.frequency,
                                                    )
                                                )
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
                                nextBeam.add(
                                    BeamState(
                                        groupRef = node.childRef,
                                        matchedText = state.matchedText + edge,
                                        consumedTaps = tapIdx,
                                        spatialCost = omitCost,
                                        editsUsed = state.editsUsed + 1,
                                        terminalFreq = node.frequency,
                                    )
                                )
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
                            val c = charTapCost(ec, t, touches, adjustedTaps, geometry)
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
                                nextBeam.add(
                                    BeamState(
                                        groupRef = node.childRef,
                                        matchedText = newWord,
                                        consumedTaps = t,
                                        spatialCost = newCost,
                                        editsUsed = state.editsUsed,
                                        terminalFreq = node.frequency,
                                    )
                                )
                            } else if (extraChars in 1..MAX_LENGTH_DELTA && node.frequency > 0 && newCost < 4.5) {
                                // Strict +2 prefix completion on compressed leaf
                                recordCandidate(
                                    word = newWord,
                                    freq = node.frequency,
                                    cost = newCost,
                                    completionPenalty = completionPenalty(edge.substring(k)),
                                )
                            }
                        }
                    }
                }
            }

            // Prune beam favoring tap progress and low edit count so blind omissions never evict real spatial matches
            beam = nextBeam
                .sortedBy { it.spatialCost + it.editsUsed * 0.65 - it.consumedTaps * 1.15 }
                .take(BEAM_WIDTH)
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
        val distSq = (dx * dx + dy * dy).toDouble()
        val exactDiscount = if (candidateChar == literal) -CASE_EXACT_BONUS else 0.0
        val ёDiscount = if ((candidateChar == 'ё' && literal == 'е') || (candidateChar == 'ъ' && literal == 'ь')) 0.16 else 0.0
        val neighborPenalty = if (candidateChar != literal && distSq > NEIGHBOR_RADIUS_SQ) SPATIAL_FAR_PENALTY else 0.0
        return (distSq * SPATIAL_NEIGHBOR_WEIGHT + neighborPenalty + exactDiscount + ёDiscount).coerceAtLeast(0.0)
    }

    private fun spatialWordCost(
        word: String,
        touches: List<TouchSample>,
        adjustedTaps: List<Pair<Float, Float>>,
        geometry: LayoutGeometry,
    ): Double {
        val wLower = word.lowercase()
        val n = touches.size
        val m = wLower.length
        if (abs(m - n) > MAX_LENGTH_DELTA) return Double.POSITIVE_INFINITY
        if (m == n) {
            var sum = 0.0
            for (i in 0 until n) {
                sum += charTapCost(wLower[i], i, touches, adjustedTaps, geometry)
            }
            return sum
        }
        if (m > n && wLower.startsWith(touches.map { it.literalChar.lowercaseChar() }.joinToString(""))) {
            return 1.3 + (m - n) * 0.65
        }
        // Edit distance fallback for personal dictionary words within -2..+2
        val dist = damerauLevenshtein(touches.map { it.literalChar.lowercaseChar() }.joinToString(""), wLower)
        return if (dist <= 2) dist * 2.8 else Double.POSITIVE_INFINITY
    }

    private fun damerauLevenshtein(a: String, b: String): Int {
        val m = a.length
        val n = b.length
        val dp = Array(m + 1) { IntArray(n + 1) }
        for (i in 0..m) dp[i][0] = i
        for (j in 0..n) dp[0][j] = j
        for (i in 1..m) {
            for (j in 1..n) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                var v = minOf(dp[i - 1][j] + 1, dp[i][j - 1] + 1, dp[i - 1][j - 1] + cost)
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                    v = minOf(v, dp[i - 2][j - 2] + 1)
                }
                dp[i][j] = v
            }
        }
        return dp[m][n]
    }

    private fun chooseAutocorrect(
        literalWord: String,
        literalIsKnown: Boolean,
        literalInPersonal: Boolean,
        literalFreq: Int,
        literalCandidate: SuggestionCandidate?,
        topCandidate: SuggestionCandidate?,
        sortedCandidates: List<SuggestionCandidate>,
        dictionary: TrieDictionary?,
        geometry: LayoutGeometry,
        aggressiveness: AutocorrectAggressiveness,
        minAllowedLen: Int,
        maxAllowedLen: Int,
    ): String? {
        if (aggressiveness == AutocorrectAggressiveness.OFF) return null
        if (literalWord.length < 2) return null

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
        if (!literalInPersonal && !literalIsAllCaps && effectiveLiteralFreq in 1..45 &&
            (aggressiveness == AutocorrectAggressiveness.MEDIUM || aggressiveness == AutocorrectAggressiveness.MAXIMUM)
        ) {
            val rareOverride = findUltraCommonNeighborOverride(
                literalWord = literalWord,
                literalFreq = effectiveLiteralFreq,
                sortedCandidates = sortedCandidates,
                dictionary = dictionary,
                geometry = geometry,
            )
            if (rareOverride != null) return rareOverride
        }

        if (topCandidate == null) return null
        if (topCandidate.word.any { it.isWhitespace() }) return null
        if (topCandidate.word.length !in minAllowedLen..maxAllowedLen) return null
        if (topCandidate.word.equals(literalWord, ignoreCase = true)) return null

        val topScore = topCandidate.score
        val litScore = literalCandidate?.score ?: -6.0
        val margin = topScore - litScore
        val extraLen = (literalWord.length - 4).coerceAtLeast(0)

        return when (aggressiveness) {
            AutocorrectAggressiveness.OFF -> null
            AutocorrectAggressiveness.MILD -> {
                val minScore = -0.5 - extraLen * 0.25
                if (!literalIsKnown && topScore > minScore && abs(topCandidate.word.length - literalWord.length) <= 1) {
                    topCandidate.word
                } else {
                    null
                }
            }
            AutocorrectAggressiveness.MEDIUM -> {
                val lenDiff = abs(topCandidate.word.length - literalWord.length)
                val minScore = -1.6 - extraLen * 0.45 + if (lenDiff >= 2) 2.0 else 0.0
                if (!literalIsKnown && topScore > minScore && lenDiff <= 2) {
                    topCandidate.word
                } else if (literalIsKnown && !literalInPersonal && literalFreq < 35 && margin > 2.2 && topCandidate.word.length == literalWord.length) {
                    topCandidate.word
                } else {
                    null
                }
            }
            AutocorrectAggressiveness.MAXIMUM -> {
                val minScore = -2.4 - extraLen * 0.55
                if (!literalIsKnown && topScore > minScore) {
                    topCandidate.word
                } else if (literalIsKnown && !literalInPersonal && margin > 1.5 && topCandidate.word.length == literalWord.length) {
                    topCandidate.word
                } else {
                    null
                }
            }
        }
    }

    private fun findUltraCommonNeighborOverride(
        literalWord: String,
        literalFreq: Int,
        sortedCandidates: List<SuggestionCandidate>,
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
            var diffIdx = -1
            var diffCount = 0
            for (i in lowerLit.indices) {
                if (lowerLit[i] != lowerW[i]) {
                    diffIdx = i
                    diffCount++
                    if (diffCount > 1) break
                }
            }
            if (diffCount != 1 || diffIdx < 0) continue

            val b1 = geometry.keyForChar(lowerLit[diffIdx]) ?: continue
            val b2 = geometry.keyForChar(lowerW[diffIdx]) ?: continue
            val dx = (b1.centerX - b2.centerX) / geometry.averageKeyWidth.coerceAtLeast(1f)
            val dy = (b1.centerY - b2.centerY) / geometry.averageKeyHeight.coerceAtLeast(1f)
            if ((dx * dx + dy * dy).toDouble() > NEIGHBOR_RADIUS_SQ) continue

            val candFreq = dictionary.lookupFrequency(lowerW)
            if (candFreq >= 130 && candFreq >= literalFreq * 3.5 && candFreq > bestFreq) {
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
 * Checks whether an unknown word is within 1 single-character edit (deletion, transposition,
 * or common-alphabet substitution/insertion) of a high-frequency word in the base dictionary.
 * Used to keep typos out of automatic personal-dictionary learning.
 */
object CommonWordTypoGuard {
    fun isOneEditFromCommonWord(
        word: String,
        dictionary: TrieDictionary?,
        locale: String,
        minFrequency: Int = 75,
    ): Boolean {
        if (dictionary == null || word.length < 3 || word.length > 24) return false
        val lower = word.lowercase()
        val alphabet = if (locale.equals("ru", ignoreCase = true)) {
            "абвгдеёжзийклмнопрстуфхцчшщъыьэюя"
        } else {
            "abcdefghijklmnopqrstuvwxyz"
        }

        // 1. Single deletion (user typed an extra letter: "приивет" -> "привет")
        for (i in lower.indices) {
            val cand = lower.removeRange(i, i + 1)
            if (dictionary.lookupFrequency(cand) >= minFrequency) return true
        }
        // 2. Adjacent transposition ("првиет" -> "привет")
        val chars = lower.toCharArray()
        for (i in 0 until chars.lastIndex) {
            val tmp = chars[i]
            chars[i] = chars[i + 1]
            chars[i + 1] = tmp
            if (dictionary.lookupFrequency(String(chars)) >= minFrequency) return true
            chars[i + 1] = chars[i]
            chars[i] = tmp
        }
        // 3. Single substitution ("привкт" -> "привет")
        for (i in chars.indices) {
            val orig = chars[i]
            for (ch in alphabet) {
                if (ch == orig) continue
                chars[i] = ch
                if (dictionary.lookupFrequency(String(chars)) >= minFrequency) return true
            }
            chars[i] = orig
        }
        // 4. Single insertion (user skipped one letter: "привт" -> "привет")
        val sb = StringBuilder(lower.length + 1)
        for (i in 0..lower.length) {
            for (ch in alphabet) {
                sb.setLength(0)
                sb.append(lower, 0, i).append(ch).append(lower, i, lower.length)
                if (dictionary.lookupFrequency(sb.toString()) >= minFrequency) return true
            }
        }
        return false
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
