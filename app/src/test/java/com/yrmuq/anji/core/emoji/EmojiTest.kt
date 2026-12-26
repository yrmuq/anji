package com.yrmuq.anji.core.emoji

import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class EmojiTest {
    @Test
    fun loadsBilingualCatalogWithoutFelines() {
        val all = EmojiCatalog.entries
        assertTrue(all.size > 1000)
        assertEquals((1..9).toSet(), all.map { it.category }.toSet())
        assertEquals(all.size, all.distinctBy { it.symbol }.size)
        for (term in listOf("РАКЕТА", "rocket", "🚀")) {
            assertTrue(EmojiCatalog.search(all, term).any { it.symbol == "🚀" })
        }
        assertEquals("🍕", EmojiCatalog.search(all, "pizza").first().symbol)
        assertEquals("🍕", EmojiCatalog.search(all, "пицца").first().symbol)
        assertTrue(EmojiCatalog.search(all, "сердце red").any { it.symbol == "❤️" })
        assertTrue(EmojiCatalog.search(all, "слёз").any { it.symbol == "😂" })
        assertTrue(all.none { it.symbol in setOf("🐱", "😿", "🐈‍⬛", "🐅", "🐆", "🦁") })
        assertTrue(EmojiCatalog.isHidden("new", "smiling kitten", "animal-mammal"))
        assertTrue(EmojiCatalog.isHidden("new", "unknown", "cat-face"))
        assertFalse(EmojiCatalog.isHidden("new", "caterpillar", "animal-bug"))
    }

    @Test
    fun recentIsUniqueBoundedAndPrivate() {
        val all = EmojiCatalog.entries.take(35).map { it.symbol }
        var recent = emptyList<String>()
        for (symbol in all) recent = EmojiCatalog.record(recent, symbol, false)
        assertEquals(all.reversed().take(30), recent)
        recent = EmojiCatalog.record(recent, all[10], false)
        assertEquals(all[10], recent.first())
        assertEquals(30, recent.distinct().size)
        assertEquals(recent, EmojiCatalog.record(recent, "🍕", true))
    }

    @Test
    fun deletesWholeEmojiIncludingVariantsNotShownInPicker() {
        val data = javaClass.classLoader!!.getResourceAsStream("jemoji/emojis.json")!!
        val entries = JSONArray(data.bufferedReader().use { it.readText() })
        for (i in 0 until entries.length()) {
            val item = entries.getJSONObject(i)
            if (item.getString("qualification") != "fully-qualified") continue
            val emoji = item.getString("emoji")
            assertEquals(emoji, emoji.length, EmojiDeletion.units("я" + emoji))
        }
        assertEquals(0, EmojiDeletion.units(""))
        assertEquals(2, EmojiDeletion.units("я🏽"))
        assertEquals(2, EmojiDeletion.units("я‍🚀"))
        assertEquals(1, EmojiDeletion.units("a👩🏽‍💻b"))
        assertEquals(4, EmojiDeletion.units("🇵🇱🇦🇲"))
        assertArrayEquals(intArrayOf(0, 7, 11, 12), EmojiDeletion.offsets("я🇦🇲👩🏽‍💻"))
    }
}
