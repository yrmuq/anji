package com.yrmuq.anji.core.emoji

import org.json.JSONArray
import org.json.JSONObject

internal data class EmojiEntry(
    val symbol: String,
    val category: Int,
    val english: String,
    val russian: String,
    val terms: String,
) {
    val normalizedSymbol = EmojiCatalog.normalize(symbol)
    val normalizedEn = EmojiCatalog.normalize(english)
    val normalizedRu = EmojiCatalog.normalize(russian)
}

internal object EmojiCatalog {
    const val RECENT_LIMIT = 30

    // Index zero is reserved for local history.
    private val categories = listOf(
        "Recent", "Smileys & Emotion", "People & Body", "Animals & Nature", "Food & Drink",
        "Travel & Places", "Activities", "Objects", "Symbols", "Flags",
    )
    private val felines = Regex(
        """\b(cats?|kittens?|kitty|kitties|lions?|tigers?|leopards?|panthers?|jaguars?|cheetahs?|pumas?|lynx|cougars?|bobcats?|ocelots?|felines?|wildcats?|caracals?|servals?)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val hidden = setOf("😺", "😸", "😹", "😻", "😼", "😽", "🙀", "😿", "😾", "🐱", "🐈", "🐈‍⬛", "🦁", "🐯", "🐅", "🐆")
    private val spaces = Regex("""\s+""")

    internal fun isHidden(symbol: String, description: String, subgroup: String): Boolean =
        symbol.replace("\uFE0F", "") in hidden || subgroup == "cat-face" || felines.containsMatchIn(description)

    private fun resource(path: String): String =
        checkNotNull(javaClass.classLoader?.getResourceAsStream(path)) { path }.bufferedReader().use { it.readText() }

    internal fun normalize(value: String) = value.lowercase().replace('ё', 'е').replace("\uFE0F", "")

    private fun Any?.terms() = when (this) {
        is JSONArray -> (0 until length()).joinToString(" ") { optString(it) }
        is String -> this
        else -> ""
    }

    val entries: List<EmojiEntry> by lazy {
        val catalog = JSONArray(resource("jemoji/emojis.json"))
        val russian = JSONObject(resource("emoji_sources/description/ru.json"))
        val keywords = JSONObject(resource("emoji_sources/keyword/ru.json"))
        val seen = HashSet<String>()
        buildList {
            for (i in 0 until catalog.length()) {
                val item = catalog.getJSONObject(i)
                if (item.optString("qualification") != "fully-qualified" ||
                    item.optBoolean("hasFitzpatrick") || item.optBoolean("hasHairStyle")) continue
                val symbol = item.getString("emoji")
                val en = item.getString("description")
                if (isHidden(symbol, en, item.optString("subgroup")) || !seen.add(symbol)) continue
                val index = categories.indexOf(item.optString("group")).takeIf { it > 0 } ?: categories.indexOf("Symbols")
                val plain = symbol.replace("\uFE0F", "")
                val ru = russian.optString(symbol, russian.optString(plain))
                val extra = (keywords.opt(symbol) ?: keywords.opt(plain)).terms()
                val aliases = item.opt("githubAliases").terms().replace('_', ' ').replace(':', ' ')
                val terms = normalize("$symbol $en $ru $extra $aliases " + item.opt("keywords").terms())
                add(EmojiEntry(symbol, index, en, ru.ifBlank { en }, terms))
            }
        }.also { check(it.isNotEmpty()) }
    }

    fun search(source: List<EmojiEntry>, query: String): List<EmojiEntry> {
        val text = normalize(query.trim())
        if (text.isEmpty()) return source
        val tokens = text.split(spaces)
        val matches = List(4) { mutableListOf<EmojiEntry>() }
        for (entry in source) {
            if (tokens.size == 1) {
                if (text !in entry.terms) continue
            } else if (!tokens.all { it in entry.terms }) continue
            val en = entry.normalizedEn
            val ru = entry.normalizedRu
            val rank = when {
                text == entry.normalizedSymbol || text == en || text == ru -> 0
                en.startsWith(text) || ru.startsWith(text) -> 1
                text in en || text in ru -> 2
                else -> 3
            }
            matches[rank].add(entry)
        }
        return matches.flatten()
    }

    fun record(recent: List<String>, symbol: String, privateField: Boolean): List<String> =
        if (privateField) recent else (listOf(symbol) + recent).distinct().take(RECENT_LIMIT)
}
