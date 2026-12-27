package com.yrmuq.anji.core.personal

import com.yrmuq.anji.core.dict.TextWordlistDict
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
 * Manual-only personal dictionary:
 * - Words are added exclusively through explicit user actions (`+ word` banner or My Dictionary settings).
 * - Unwanted words can be removed or suppressed in one gesture.
 */
class PersonalDictionary {
    companion object {
        const val SCHEMA_VERSION = 1
        private const val MAX_BIGRAMS_PER_PREV = 24
        private const val COMMON_WORD_FREQUENCY = 255
    }

    private val wordsByLocale = HashMap<String, LinkedHashMap<String, PersonalWordEntry>>()
    private val correctionTries = HashMap<String, TextWordlistDict>()
    private val blockedByLocale = HashMap<String, MutableSet<String>>()
    private val bigramsByLocale = HashMap<String, HashMap<String, LinkedHashMap<String, Int>>>()

    @Synchronized
    fun addExplicit(word: String, locale: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val clean = normalize(word) ?: return false
        val loc = locale.lowercase()
        blockedByLocale[loc]?.remove(clean.lowercase())
        val map = wordsByLocale.getOrPut(loc) { LinkedHashMap() }
        val key = clean.lowercase()
        val existing = map[key]
        if (existing == null) correctionTries.remove(loc)
        map[key] = if (existing != null) {
            existing.copy(word = clean, frequency = existing.frequency + 1)
        } else {
            PersonalWordEntry(word = clean, locale = loc, frequency = 3, addedAtMs = nowMs)
        }
        return true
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
        if (wordsByLocale[loc]?.remove(key) != null) correctionTries.remove(loc)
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

    // Cache spelling only. Ranking reads the live usage count without rebuilding the trie.
    @Synchronized
    internal fun correctionTrie(locale: String): TextWordlistDict? {
        val words = wordsByLocale[locale] ?: return null
        if (words.isEmpty()) return null
        return correctionTries.getOrPut(locale) {
            TextWordlistDict.fromFrequencies(words.mapValues { COMMON_WORD_FREQUENCY }, locale, "personal")
        }
    }

    @Synchronized
    internal fun savedEntry(lowercaseWord: String, locale: String): PersonalWordEntry? =
        wordsByLocale[locale]?.get(lowercaseWord)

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
        correctionTries.clear()
        wordsByLocale.clear()
        blockedByLocale.clear()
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
                AnjiErrorCode.PERSONAL_DICT_SCHEMA,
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
            correctionTries.remove(entry.locale)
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
