package com.yrmuq.anji.core.personal

import com.yrmuq.anji.core.dict.TextWordlistDict
import com.yrmuq.anji.core.errors.AnjiErrorCode
import com.yrmuq.anji.core.errors.AnjiException
import org.json.JSONArray
import org.json.JSONObject
import java.util.PriorityQueue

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
        internal const val MAX_CONTEXTS = 2048
        const val MAX_WORD_LENGTH = 48
        // Bound worst-case trie nodes, including keys without shared prefixes.
        internal const val MAX_INDEX_CHARS = 160_000
    }

    private val wordsByLocale = HashMap<String, LinkedHashMap<String, PersonalWordEntry>>()
    private val correctionTries = HashMap<String, TextWordlistDict>()
    private val blockedByLocale = HashMap<String, MutableSet<String>>()
    private val bigramsByLocale = HashMap<String, LinkedHashMap<String, Map<String, Int>>>()
    private var indexChars = 0
    internal var removedData = false
        private set
    var droppedPairs = 0
        private set
    private var revision = 0L
    private var sortedWords: List<PersonalWordEntry>? = null

    private fun invalidateWords() {
        revision++
        sortedWords = null
    }

    private fun indexCost(key: String) = if (key.length <= MAX_WORD_LENGTH) key.length else 0

    @Synchronized
    fun addExplicit(word: String, locale: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val clean = normalize(word) ?: return false
        val loc = locale.lowercase()
        if (clean.length > MAX_WORD_LENGTH || (loc != "ru" && loc != "en")) return false
        val key = clean.lowercase()
        if (key.length > MAX_WORD_LENGTH) return false
        val map = wordsByLocale.getOrPut(loc) { LinkedHashMap() }
        val existing = map[key]
        if (existing == null) {
            if (indexChars + key.length > MAX_INDEX_CHARS) {
                throw AnjiException(AnjiErrorCode.PERSONAL_DICT_LIMIT, "Personal dictionary index is full")
            }
            indexChars += key.length
            correctionTries[loc]?.addWord(key, COMMON_WORD_FREQUENCY)
        }
        blockedByLocale[loc]?.remove(key)
        invalidateWords()
        map[key] = if (existing != null) {
            existing.copy(word = clean, frequency = existing.frequency.coerceAtMost(9999) + 1)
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
        invalidateWords()
        wordsByLocale[loc]!![key] = existing.copy(frequency = existing.frequency.coerceAtMost(9999) + 1)
    }

    @Synchronized
    fun recordBigram(prevWord: String, nextWord: String, locale: String) {
        val prev = normalize(prevWord)?.lowercase() ?: return
        val next = normalize(nextWord)?.lowercase() ?: return
        if (prev.length !in 2..MAX_WORD_LENGTH || next.length !in 2..MAX_WORD_LENGTH) return
        val loc = locale.lowercase()
        if (loc !in listOf("ru", "en") || isBlocked(prev, loc) || isBlocked(next, loc)) return
        val localeMap = bigramsByLocale.getOrPut(loc) { LinkedHashMap() }
        val followers = LinkedHashMap(localeMap.remove(prev).orEmpty())
        followers[next] = (followers[next] ?: 0).coerceAtMost(Int.MAX_VALUE - 1) + 1
        if (followers.size > MAX_BIGRAMS_PER_PREV) {
            val weakest = followers.entries.minByOrNull { it.value }?.key
            if (weakest != null) followers.remove(weakest)
        }
        localeMap[prev] = followers
        if (localeMap.size > MAX_CONTEXTS) localeMap.remove(localeMap.keys.first())
    }

    @Synchronized
    fun removeOrBlock(word: String, locale: String, suppressSystemSuggestion: Boolean = true) {
        val clean = normalize(word) ?: return
        val loc = locale.lowercase()
        val key = clean.lowercase()
        if (wordsByLocale[loc]?.remove(key) != null) {
            removedData = true
            if (indexChars > MAX_INDEX_CHARS) correctionTries.clear() else correctionTries[loc]?.removeWord(key)
            indexChars -= indexCost(key)
        }
        invalidateWords()
        bigramsByLocale[loc]?.let { history ->
            history.remove(key)
            val it = history.entries.iterator()
            while (it.hasNext()) {
                val entry = it.next()
                if (key in entry.value) {
                    if (entry.value.size == 1) it.remove() else entry.setValue(entry.value - key)
                }
            }
        }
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
        correctionTries[locale]?.let { return it }
        // Keep oversized legacy entries editable but never expand them into trie nodes.
        var remaining = MAX_INDEX_CHARS
        if (indexChars > MAX_INDEX_CHARS) {
            val other = if (locale == "ru") "en" else "ru"
            val reserved = wordsByLocale[other]?.keys?.sumOf(::indexCost) ?: 0
            remaining -= minOf(reserved, MAX_INDEX_CHARS / 2)
        }
        val keys = words.keys.filter {
            val cost = indexCost(it)
            if (cost == 0 || cost > remaining) false
            else { remaining -= cost; true }
        }
        if (keys.isEmpty()) return null
        return TextWordlistDict.fromFrequencies(keys.associateWith { COMMON_WORD_FREQUENCY }, locale, "personal")
            .also { correctionTries[locale] = it }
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

    fun allWords(): List<PersonalWordEntry> {
        val (version, snapshot) = synchronized(this) {
            sortedWords?.let { return it }
            revision to wordsByLocale.values.flatMap { it.values }
        }
        val ordered = snapshot.sortedWith(
            compareBy<PersonalWordEntry> { it.locale }.thenByDescending { it.frequency }.thenBy { it.word },
        )
        synchronized(this) {
            if (revision == version) sortedWords = ordered
        }
        return ordered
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
        invalidateWords()
        indexChars = 0
        droppedPairs = 0
        correctionTries.clear()
        wordsByLocale.clear()
        blockedByLocale.clear()
        bigramsByLocale.clear()
    }

    @Synchronized
    fun clearHistory() {
        removedData = true
        droppedPairs = 0
        bigramsByLocale.clear()
    }

    @Synchronized
    internal fun copyForEdit() = PersonalDictionary().also { copy ->
        wordsByLocale.forEach { (key, value) -> copy.wordsByLocale[key] = LinkedHashMap(value) }
        blockedByLocale.forEach { (key, value) -> copy.blockedByLocale[key] = HashSet(value) }
        bigramsByLocale.forEach { (key, value) -> copy.bigramsByLocale[key] = LinkedHashMap(value) }
        copy.indexChars = indexChars
        copy.sortedWords = sortedWords
    }

    fun exportJson(): String = exportObject().toString()

    internal fun exportObject(includeWords: Boolean = true, includeHistory: Boolean = true): JSONObject {
        // Followers are replaced on write. Build the large JSON tree outside the typing lock.
        val words = if (includeWords) allWords() else emptyList()
        val (blocked, history) = synchronized(this) {
            Pair(
                if (includeWords) blockedByLocale.mapValues { it.value.toList() } else emptyMap(),
                if (includeHistory) bigramsByLocale.mapValues { LinkedHashMap(it.value) } else emptyMap(),
            )
        }
        val root = JSONObject()
        root.put("schemaVersion", SCHEMA_VERSION)

        val wordsArr = JSONArray()
        for (entry in words) {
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
        for ((loc, set) in blocked) {
            if (set.isNotEmpty()) {
                val arr = JSONArray()
                set.sorted().forEach { arr.put(it) }
                blockedObj.put(loc, arr)
            }
        }
        root.put("blocked", blockedObj)

        val bigramsObj = JSONObject()
        for ((loc, map) in history) {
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
        return root
    }

    fun importJson(jsonText: String, merge: Boolean = true) {
        val parsed = try {
            JSONObject(jsonText)
        } catch (e: Exception) {
            throw AnjiException(AnjiErrorCode.PERSONAL_DICT_BACKUP, "Invalid personal dictionary JSON", e)
        }
        importObject(parsed, merge)
    }

    internal fun importObject(parsed: JSONObject, merge: Boolean = false) {
        val version = parsed.optInt("schemaVersion", -1)
        if (version < 1 || version > SCHEMA_VERSION) {
            throw AnjiException(
                AnjiErrorCode.PERSONAL_DICT_SCHEMA,
                "Unsupported personal dictionary schemaVersion=$version",
            )
        }

        // Validate fully before mutating live state so originals stay untouched on error.
        val newWords = ArrayList<PersonalWordEntry>()
        require(parsed.optJSONArray("words") != null)
        require(!parsed.has("bigrams") || parsed.optJSONObject("bigrams") != null)
        require(!parsed.has("blocked") || parsed.optJSONObject("blocked") != null)
        val wordsArr = parsed.optJSONArray("words")
        if (wordsArr != null) {
            for (i in 0 until wordsArr.length()) {
                val item = wordsArr.getJSONObject(i)
                val word = requireNotNull(normalize(item.getString("word")))
                val locale = item.optString("locale", "").trim().lowercase()
                require(locale == "ru" || locale == "en")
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
                val arr = blockedObj.getJSONArray(loc)
                val set = newBlocked.getOrPut(loc) { HashSet() }
                for (i in 0 until arr.length()) {
                    normalize(arr.optString(i, ""))?.lowercase()?.let { set.add(it) }
                }
            }
        }

        val historySource = parsed.optJSONObject("bigrams")
        val hist = if (historySource == null) null else boundedHistory(historySource)

        synchronized(this) {
            if (!merge) clearAll()
            invalidateWords()
            for (entry in newWords) {
                correctionTries.remove(entry.locale)
                val map = wordsByLocale.getOrPut(entry.locale) { LinkedHashMap() }
                val key = entry.word.lowercase()
                val prev = map[key]
                if (prev == null) indexChars += indexCost(key)
                map[key] = prev?.copy(frequency = maxOf(prev.frequency, entry.frequency)) ?: entry
            }
            for ((loc, set) in newBlocked) blockedByLocale.getOrPut(loc) { HashSet() }.addAll(set)
            if (hist != null) {
                droppedPairs = hist.dropped
                for ((loc, records) in hist.records) {
                    val history = bigramsByLocale.getOrPut(loc) { LinkedHashMap() }
                    for ((prev, nextWords) in records) {
                        val existing = history.remove(prev)
                        history[prev] = if (existing.isNullOrEmpty()) nextWords else {
                            val merged = LinkedHashMap(existing)
                            for ((next, cnt) in nextWords) merged[next] = maxOf(merged[next] ?: 0, cnt)
                            strongest(merged)
                        }
                        if (history.size > MAX_CONTEXTS) history.remove(history.keys.first())
                    }
                }
            }
        }
    }

    private class History {
        val records = HashMap<String, LinkedHashMap<String, Map<String, Int>>>()
        var dropped = 0
    }

    private fun strongest(values: Map<String, Int>): Map<String, Int> =
        if (values.size <= MAX_BIGRAMS_PER_PREV) values else
            values.entries.sortedByDescending { it.value }.take(MAX_BIGRAMS_PER_PREV).associate { it.toPair() }

    internal fun droppedPairCount(source: JSONObject) = boundedHistory(source).dropped

    private fun boundedHistory(source: JSONObject): History {
        val result = History()
        source.keys().forEach { loc ->
            require(loc == "ru" || loc == "en")
            val contexts = source.getJSONObject(loc)
            val history = LinkedHashMap<String, Map<String, Int>>()
            // Legacy objects have no reliable time order. Keep frequent contexts first.
            val ranking = if (contexts.length() <= MAX_CONTEXTS) null else
                PriorityQueue(compareBy<Pair<String, Long>> { it.second }.thenBy { it.first })
            result.records[loc] = history
            contexts.keys().forEach { raw ->
                val prev = raw.lowercase()
                val next = contexts.getJSONObject(raw)
                require(prev.isNotBlank() && prev.none(Char::isWhitespace))
                val followers = LinkedHashMap<String, Int>()
                next.keys().forEach { key ->
                    val word = key.lowercase()
                    require(word.isNotBlank() && word.none(Char::isWhitespace))
                    val count = next.get(key)
                    require(count is Int && count > 0)
                    if (prev.length in 2..MAX_WORD_LENGTH && word.length in 2..MAX_WORD_LENGTH) {
                        require(followers.put(word, count) == null)
                    }
                }
                val accepted = strongest(followers)
                result.dropped += next.length() - accepted.size
                if (accepted.isNotEmpty()) {
                    require(history.put(prev, accepted) == null)
                    ranking?.add(prev to accepted.values.sumOf { it.toLong() })
                    if (history.size > MAX_CONTEXTS) {
                        val removed = requireNotNull(ranking).remove().first
                        result.dropped += history.remove(removed)!!.size
                    }
                }
            }
        }
        return result
    }

    internal fun prepareIndex() {
        correctionTrie("ru")
        correctionTrie("en")
    }

    // Only install fully parsed, indexed replacements that are no longer used elsewhere.
    @Synchronized
    internal fun install(other: PersonalDictionary, words: Boolean, history: Boolean) {
        if (words) {
            invalidateWords()
            indexChars = other.indexChars
            wordsByLocale.clear()
            wordsByLocale.putAll(other.wordsByLocale)
            correctionTries.clear()
            correctionTries.putAll(other.correctionTries)
            blockedByLocale.clear()
            blockedByLocale.putAll(other.blockedByLocale)
        }
        if (history) {
            clearHistory()
            bigramsByLocale.putAll(other.bigramsByLocale)
        }
    }

    private fun normalize(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) return null
        return trimmed
    }
}
