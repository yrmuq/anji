package com.yrmuq.anji.core.personal

import com.yrmuq.anji.core.errors.AnjiErrorCode
import com.yrmuq.anji.core.errors.AnjiException
import org.json.JSONArray
import org.json.JSONObject

data class PersonalWordEntry(
    val word: String,
    val locale: String,
    val frequency: Int = 1,
    val addedAtMs: Long = System.currentTimeMillis(),
)

/**
 * Smart personal dictionary with strict anti-typo protection:
 * - Default mode is manual-only (explicit one-tap `+ word` in suggestion bar or settings).
 * - Optional strict auto-learning promotes an unknown word only after 4 confirmed uses,
 *   ignoring short fragments (<3 chars), non-letter noise, and 1-edit typos of common words.
 * - Unwanted words can be removed or suppressed in one gesture.
 */
class PersonalDictionary {
    companion object {
        const val SCHEMA_VERSION = 1
        const val PROMOTION_THRESHOLD = 4
        const val MIN_AUTO_LEARN_LENGTH = 3
        private const val MAX_PENDING_PER_LOCALE = 200
        private const val MAX_BIGRAMS_PER_PREV = 24
    }

    private val wordsByLocale = HashMap<String, LinkedHashMap<String, PersonalWordEntry>>()
    private val blockedByLocale = HashMap<String, MutableSet<String>>()
    private val pendingByLocale = HashMap<String, LinkedHashMap<String, Int>>()
    private val bigramsByLocale = HashMap<String, HashMap<String, LinkedHashMap<String, Int>>>()

    @Synchronized
    fun addExplicit(word: String, locale: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val clean = normalize(word) ?: return false
        val loc = locale.lowercase()
        blockedByLocale[loc]?.remove(clean.lowercase())
        pendingByLocale[loc]?.remove(clean.lowercase())
        val map = wordsByLocale.getOrPut(loc) { LinkedHashMap() }
        val key = clean.lowercase()
        val existing = map[key]
        map[key] = if (existing != null) {
            existing.copy(word = clean, frequency = existing.frequency + 1)
        } else {
            PersonalWordEntry(word = clean, locale = loc, frequency = 3, addedAtMs = nowMs)
        }
        return true
    }

    /**
     * Records an unknown word when optional strict auto-learning is enabled.
     * Never promotes short fragments (<3 chars), non-letter junk, blocked words, or
     * 1-edit typos of common dictionary words. Returns true only when promoted.
     */
    @Synchronized
    fun observeUnknownWord(
        word: String,
        locale: String,
        isCloseToCommonWord: Boolean = false,
        nowMs: Long = System.currentTimeMillis(),
    ): Boolean {
        val clean = normalize(word) ?: return false
        if (clean.length < MIN_AUTO_LEARN_LENGTH) return false
        if (!clean.all { it.isLetter() || it == '-' || it == '\'' }) return false
        if (clean.startsWith('-') || clean.endsWith('-')) return false
        if (isCloseToCommonWord) return false

        val loc = locale.lowercase()
        val key = clean.lowercase()

        if (isBlocked(key, loc)) return false

        val existing = wordsByLocale[loc]?.get(key)
        if (existing != null) {
            wordsByLocale[loc]!![key] = existing.copy(frequency = (existing.frequency + 1).coerceAtMost(10_000))
            return false
        }

        val pending = pendingByLocale.getOrPut(loc) { LinkedHashMap() }
        val count = (pending[key] ?: 0) + 1
        if (count >= PROMOTION_THRESHOLD) {
            pending.remove(key)
            addExplicit(clean, loc, nowMs)
            return true
        }
        pending[key] = count
        while (pending.size > MAX_PENDING_PER_LOCALE) {
            val oldest = pending.keys.firstOrNull() ?: break
            pending.remove(oldest)
        }
        return false
    }

    @Synchronized
    fun recordKnownWordUse(word: String, locale: String) {
        val clean = normalize(word) ?: return
        val loc = locale.lowercase()
        val key = clean.lowercase()
        val existing = wordsByLocale[loc]?.get(key) ?: return
        wordsByLocale[loc]!![key] = existing.copy(frequency = (existing.frequency + 1).coerceAtMost(10_000))
    }

    @Synchronized
    fun recordBigram(prevWord: String, nextWord: String, locale: String) {
        val prev = normalize(prevWord)?.lowercase() ?: return
        val next = normalize(nextWord)?.lowercase() ?: return
        if (prev.length < 2 || next.length < 2) return
        val loc = locale.lowercase()
        if (isBlocked(next, loc)) return
        val localeMap = bigramsByLocale.getOrPut(loc) { HashMap() }
        val followers = localeMap.getOrPut(prev) { LinkedHashMap() }
        followers[next] = (followers[next] ?: 0) + 1
        if (followers.size > MAX_BIGRAMS_PER_PREV) {
            val weakest = followers.entries.minByOrNull { it.value }?.key
            if (weakest != null) followers.remove(weakest)
        }
    }

    @Synchronized
    fun removeOrBlock(word: String, locale: String, suppressSystemSuggestion: Boolean = true) {
        val clean = normalize(word) ?: return
        val loc = locale.lowercase()
        val key = clean.lowercase()
        wordsByLocale[loc]?.remove(key)
        pendingByLocale[loc]?.remove(key)
        bigramsByLocale[loc]?.values?.forEach { it.remove(key) }
        if (suppressSystemSuggestion) {
            blockedByLocale.getOrPut(loc) { HashSet() }.add(key)
        }
    }

    @Synchronized
    fun contains(word: String, locale: String): Boolean {
        val key = normalize(word)?.lowercase() ?: return false
        return wordsByLocale[locale.lowercase()]?.containsKey(key) == true
    }

    @Synchronized
    fun isBlocked(word: String, locale: String): Boolean {
        val key = normalize(word)?.lowercase() ?: return false
        return blockedByLocale[locale.lowercase()]?.contains(key) == true
    }

    @Synchronized
    fun getFrequency(word: String, locale: String): Int {
        val key = normalize(word)?.lowercase() ?: return 0
        return wordsByLocale[locale.lowercase()]?.get(key)?.frequency ?: 0
    }

    @Synchronized
    fun wordsForLocale(locale: String): List<PersonalWordEntry> {
        return wordsByLocale[locale.lowercase()]
            ?.values
            ?.sortedWith(compareByDescending<PersonalWordEntry> { it.frequency }.thenBy { it.word })
            ?: emptyList()
    }

    @Synchronized
    fun allWords(): List<PersonalWordEntry> {
        return wordsByLocale.values
            .flatMap { it.values }
            .sortedWith(compareBy<PersonalWordEntry> { it.locale }.thenByDescending { it.frequency }.thenBy { it.word })
    }

    @Synchronized
    fun predictNextWords(prevWord: String, locale: String, limit: Int = 3): List<Pair<String, Int>> {
        val prev = normalize(prevWord)?.lowercase() ?: return emptyList()
        val loc = locale.lowercase()
        val followers = bigramsByLocale[loc]?.get(prev) ?: return emptyList()
        return followers.entries
            .filterNot { isBlocked(it.key, loc) }
            .sortedByDescending { it.value }
            .take(limit)
            .map { it.key to it.value }
    }

    @Synchronized
    fun clearAll() {
        wordsByLocale.clear()
        blockedByLocale.clear()
        pendingByLocale.clear()
        bigramsByLocale.clear()
    }

    @Synchronized
    fun exportJson(): String {
        val root = JSONObject()
        root.put("schemaVersion", SCHEMA_VERSION)

        val wordsArr = JSONArray()
        for (entry in allWords()) {
            wordsArr.put(
                JSONObject()
                    .put("word", entry.word)
                    .put("locale", entry.locale)
                    .put("frequency", entry.frequency)
                    .put("addedAtMs", entry.addedAtMs)
            )
        }
        root.put("words", wordsArr)

        val blockedObj = JSONObject()
        for ((loc, set) in blockedByLocale) {
            if (set.isNotEmpty()) {
                val arr = JSONArray()
                set.sorted().forEach { arr.put(it) }
                blockedObj.put(loc, arr)
            }
        }
        root.put("blocked", blockedObj)

        val bigramsObj = JSONObject()
        for ((loc, map) in bigramsByLocale) {
            val locObj = JSONObject()
            for ((prev, followers) in map) {
                val fObj = JSONObject()
                for ((next, cnt) in followers) {
                    fObj.put(next, cnt)
                }
                locObj.put(prev, fObj)
            }
            bigramsObj.put(loc, locObj)
        }
        root.put("bigrams", bigramsObj)
        return root.toString(2)
    }

    @Synchronized
    fun importJson(jsonText: String, merge: Boolean = true) {
        val parsed = try {
            JSONObject(jsonText)
        } catch (e: Exception) {
            throw AnjiException(AnjiErrorCode.PERSONAL_DICT_BACKUP, "Invalid personal dictionary JSON", e)
        }
        val version = parsed.optInt("schemaVersion", -1)
        if (version < 1 || version > SCHEMA_VERSION) {
            throw AnjiException(
                AnjiErrorCode.PERSONAL_DICT_BACKUP,
                "Unsupported personal dictionary schemaVersion=$version",
            )
        }

        // Validate fully before mutating live state so originals stay untouched on error.
        val newWords = ArrayList<PersonalWordEntry>()
        val wordsArr = parsed.optJSONArray("words")
        if (wordsArr != null) {
            for (i in 0 until wordsArr.length()) {
                val item = wordsArr.optJSONObject(i) ?: continue
                val word = normalize(item.optString("word", "")) ?: continue
                val locale = item.optString("locale", "").trim().lowercase()
                if (locale.isEmpty()) continue
                newWords.add(
                    PersonalWordEntry(
                        word = word,
                        locale = locale,
                        frequency = item.optInt("frequency", 1).coerceAtLeast(1),
                        addedAtMs = item.optLong("addedAtMs", System.currentTimeMillis()),
                    )
                )
            }
        }

        val newBlocked = HashMap<String, MutableSet<String>>()
        val blockedObj = parsed.optJSONObject("blocked")
        if (blockedObj != null) {
            val keys = blockedObj.keys()
            while (keys.hasNext()) {
                val loc = keys.next().lowercase()
                val arr = blockedObj.optJSONArray(loc) ?: continue
                val set = newBlocked.getOrPut(loc) { HashSet() }
                for (i in 0 until arr.length()) {
                    normalize(arr.optString(i, ""))?.lowercase()?.let { set.add(it) }
                }
            }
        }

        val newBigrams = HashMap<String, HashMap<String, LinkedHashMap<String, Int>>>()
        val bigramsObj = parsed.optJSONObject("bigrams")
        if (bigramsObj != null) {
            val locKeys = bigramsObj.keys()
            while (locKeys.hasNext()) {
                val loc = locKeys.next().lowercase()
                val locObj = bigramsObj.optJSONObject(loc) ?: continue
                val locMap = newBigrams.getOrPut(loc) { HashMap() }
                val prevKeys = locObj.keys()
                while (prevKeys.hasNext()) {
                    val prev = prevKeys.next().lowercase()
                    val fObj = locObj.optJSONObject(prev) ?: continue
                    val fMap = locMap.getOrPut(prev) { LinkedHashMap() }
                    val nextKeys = fObj.keys()
                    while (nextKeys.hasNext()) {
                        val next = nextKeys.next().lowercase()
                        val cnt = fObj.optInt(next, 1).coerceAtLeast(1)
                        fMap[next] = cnt
                    }
                }
            }
        }

        if (!merge) {
            clearAll()
        }
        for (entry in newWords) {
            val map = wordsByLocale.getOrPut(entry.locale) { LinkedHashMap() }
            val key = entry.word.lowercase()
            val prev = map[key]
            map[key] = if (prev != null) {
                prev.copy(frequency = maxOf(prev.frequency, entry.frequency))
            } else {
                entry
            }
        }
        for ((loc, set) in newBlocked) {
            blockedByLocale.getOrPut(loc) { HashSet() }.addAll(set)
        }
        for ((loc, locMap) in newBigrams) {
            val dstLoc = bigramsByLocale.getOrPut(loc) { HashMap() }
            for ((prev, fMap) in locMap) {
                val dstPrev = dstLoc.getOrPut(prev) { LinkedHashMap() }
                for ((next, cnt) in fMap) {
                    dstPrev[next] = maxOf(dstPrev[next] ?: 0, cnt)
                }
            }
        }
    }

    private fun normalize(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return null
        return trimmed
    }
}
