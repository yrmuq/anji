package com.yrmuq.anji.core.dict

import com.yrmuq.anji.core.layout.LayoutGeometry
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets

/**
 * Lightweight runtime Hunspell `.dic` + `.aff` overlay dictionary used on top of the
 * primary frequency-ranked AOSP `.dict`. Stores only stems + reverse affix rules (~10x less RAM
 * than expanding 1.4M+ inflected words) for O(1)/microsecond membership checks and neighbor typo fallback.
 */
class HunspellOverlayDict private constructor(
    val locale: String,
    val updatedAtEpochSeconds: Long,
    private val stems: HashMap<String, String>,
    private val reverseSuffixes: HashMap<String, ArrayList<AffixRule>>,
    private val reversePrefixes: HashMap<String, ArrayList<AffixRule>>,
    private val maxSuffixLen: Int,
    private val maxPrefixLen: Int,
) {

    private data class AffixRule(
        val flag: Char,
        val strip: String,
        val add: String,
        val condRegex: Regex?,
    )

    companion object {
        private const val NEIGHBOR_RADIUS_SQ = 2.20f

        fun parse(
            dicStream: InputStream,
            affStream: InputStream,
            locale: String,
            updatedAtEpochSeconds: Long = 0L,
        ): HunspellOverlayDict {
            val reverseSuffixes = HashMap<String, ArrayList<AffixRule>>(512)
            val reversePrefixes = HashMap<String, ArrayList<AffixRule>>(128)
            var maxSfx = 0
            var maxPfx = 0

            BufferedReader(InputStreamReader(affStream, StandardCharsets.UTF_8)).use { reader ->
                while (true) {
                    val raw = reader.readLine() ?: break
                    val line = raw.trim()
                    if (line.isEmpty() || line.startsWith("#")) continue
                    val parts = line.split(Regex("\\s+"))
                    if (parts.size < 5) continue
                    val kind = parts[0]
                    if (kind != "SFX" && kind != "PFX") continue
                    if (parts[2] == "Y" || parts[2] == "N") continue
                    val flagStr = parts[1]
                    if (flagStr.length != 1) continue
                    val flag = flagStr[0]
                    val strip = if (parts[2] == "0") "" else parts[2].lowercase()
                    val addRaw = parts[3].substringBefore('/')
                    val add = if (addRaw == "0") "" else addRaw.lowercase()
                    val condStr = parts[4]
                    val condRegex = if (condStr == ".") {
                        null
                    } else {
                        runCatching {
                            val pattern = if (kind == "SFX") "${condStr.lowercase()}$" else "^${condStr.lowercase()}"
                            Regex(pattern)
                        }.getOrNull()
                    }
                    val rule = AffixRule(flag = flag, strip = strip, add = add, condRegex = condRegex)
                    if (kind == "SFX") {
                        reverseSuffixes.getOrPut(add) { ArrayList() }.add(rule)
                        if (add.length > maxSfx) maxSfx = add.length
                    } else {
                        reversePrefixes.getOrPut(add) { ArrayList() }.add(rule)
                        if (add.length > maxPfx) maxPfx = add.length
                    }
                }
            }

            val stems = HashMap<String, String>(160_000)
            BufferedReader(InputStreamReader(dicStream, StandardCharsets.UTF_8)).use { reader ->
                var firstLine = true
                while (true) {
                    val raw = reader.readLine() ?: break
                    val line = raw.trim().removePrefix("\uFEFF")
                    if (line.isEmpty()) continue
                    if (firstLine) {
                        firstLine = false
                        if (line.all { it.isDigit() }) continue
                    }
                    val slashIdx = line.indexOf('/')
                    val rawStem = (if (slashIdx >= 0) line.substring(0, slashIdx) else line).substringBefore('\t').trim()
                    if (rawStem.length < 2) continue
                    if (!rawStem.all { it.isLetter() || it == '-' || it == '\'' }) continue
                    // Skip ALL-CAPS acronyms (e.g. "ЧПУ", "КПК") so they never interfere with lowercase words.
                    val isAllCaps = rawStem.all { !it.isLetter() || it.isUpperCase() }
                    if (isAllCaps) continue

                    val flags = if (slashIdx >= 0) line.substring(slashIdx + 1).substringBefore('\t').trim() else ""
                    val key = rawStem.lowercase()
                    val existing = stems[key]
                    stems[key] = if (existing == null) flags else mergeFlags(existing, flags)
                }
            }

            return HunspellOverlayDict(
                locale = locale.lowercase(),
                updatedAtEpochSeconds = updatedAtEpochSeconds,
                stems = stems,
                reverseSuffixes = reverseSuffixes,
                reversePrefixes = reversePrefixes,
                maxSuffixLen = maxSfx.coerceAtMost(12),
                maxPrefixLen = maxPfx.coerceAtMost(8),
            )
        }

        private fun mergeFlags(a: String, b: String): String {
            if (b.isEmpty()) return a
            if (a.isEmpty()) return b
            val sb = StringBuilder(a)
            for (ch in b) {
                if (ch !in a) sb.append(ch)
            }
            return sb.toString()
        }
    }

    val stemCount: Int get() = stems.size

    fun contains(word: String): Boolean {
        if (word.length < 2) return false
        val lower = word.lowercase()
        if (stems.containsKey(lower)) return true

        // Check suffix rules (most Russian & English inflections)
        val maxS = minOf(maxSuffixLen, lower.length - 1)
        for (len in 0..maxS) {
            val suffix = if (len == 0) "" else lower.substring(lower.length - len)
            val rules = reverseSuffixes[suffix] ?: continue
            val stemBase = lower.substring(0, lower.length - len)
            for (rule in rules) {
                val candStem = if (rule.strip.isEmpty()) stemBase else stemBase + rule.strip
                val flags = stems[candStem] ?: continue
                if (rule.flag in flags && (rule.condRegex == null || rule.condRegex.containsMatchIn(candStem))) {
                    return true
                }
            }
        }

        // Check prefix rules
        val maxP = minOf(maxPrefixLen, lower.length - 1)
        for (len in 1..maxP) {
            val prefix = lower.substring(0, len)
            val rules = reversePrefixes[prefix] ?: continue
            val stemRest = lower.substring(len)
            for (rule in rules) {
                val candStem = if (rule.strip.isEmpty()) stemRest else rule.strip + stemRest
                val flags = stems[candStem] ?: continue
                if (rule.flag in flags && (rule.condRegex == null || rule.condRegex.containsMatchIn(candStem))) {
                    return true
                }
            }
        }
        return false
    }

    /**
     * Fast physical-neighbor typo fallback against the LibreOffice overlay when the primary
     * frequency dictionary has no match (e.g. newer inflections/modern words).
     */
    fun findCloseNeighborCorrection(literalWord: String, geometry: LayoutGeometry): String? {
        if (literalWord.length < 3 || contains(literalWord)) return null
        val lower = literalWord.lowercase()

        // 1. Single physical-neighbor substitution (strictly within immediate keyboard neighbors)
        var bestWord: String? = null
        var bestDist = Float.MAX_VALUE
        val chars = lower.toCharArray()
        for (i in chars.indices) {
            val orig = chars[i]
            val bounds = geometry.keyForChar(orig) ?: continue
            val neighbors = geometry.nearbyCharKeys(bounds.centerX, bounds.centerY, maxRadiusMultiplier = 1.48f)
            for ((candChar, distSq) in neighbors) {
                if (candChar == orig || distSq > NEIGHBOR_RADIUS_SQ) continue
                chars[i] = candChar
                val cand = String(chars)
                if (contains(cand) && distSq < bestDist) {
                    bestDist = distSq
                    bestWord = cand
                }
            }
            chars[i] = orig
        }
        if (bestWord != null) return applyCase(bestWord, literalWord)

        // 2. Adjacent transposition
        for (i in 0 until chars.lastIndex) {
            if (chars[i] == chars[i + 1]) continue
            val tmp = chars[i]
            chars[i] = chars[i + 1]
            chars[i + 1] = tmp
            val cand = String(chars)
            if (contains(cand)) return applyCase(cand, literalWord)
            chars[i + 1] = chars[i]
            chars[i] = tmp
        }

        // 3. Repeated-letter stutter removal ("приивет" -> "привет")
        for (i in 1 until lower.length) {
            if (lower[i] == lower[i - 1]) {
                val cand = lower.removeRange(i, i + 1)
                if (contains(cand)) return applyCase(cand, literalWord)
            }
        }

        return null
    }

    private fun applyCase(candidate: String, typed: String): String {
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
