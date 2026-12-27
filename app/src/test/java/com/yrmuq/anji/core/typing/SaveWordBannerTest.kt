package com.yrmuq.anji.core.typing

import com.yrmuq.anji.core.layout.EnglishLanguagePack
import com.yrmuq.anji.core.layout.RussianLanguagePack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SaveWordBannerTest {
    private fun word(before: String, after: String = "", trigger: SaveWordTrigger = SaveWordTrigger.CURSOR) =
        SaveWordBanner.wordAtCursor(before, after, RussianLanguagePack, trigger)

    @Test
    fun delaysOnlyTypingAndDeletion() {
        assertEquals(500L, SaveWordTrigger.TYPING.delayMs)
        assertEquals(500L, SaveWordTrigger.DELETION.delayMs)
        assertEquals(0L, SaveWordTrigger.SPACE.delayMs)
        assertEquals(0L, SaveWordTrigger.UNDO.delayMs)
        assertEquals(0L, SaveWordTrigger.CURSOR.delayMs)
        assertEquals("Анжи", word("Это Анжи", trigger = SaveWordTrigger.TYPING))
        assertEquals("Едиснтвенное", word("Едиснтвенное", trigger = SaveWordTrigger.UNDO))
    }

    @Test
    fun retrievesPreviousWordAfterSeparatorsAndDeletion() {
        for (sep in listOf("", " ", ", ", ". ", "! ", "? ", ": ", "; ", "… ", "?! ", "». ")) {
            val text = "Пишу «Анжи$sep"
            assertEquals(sep, "Анжи", word(text, trigger = SaveWordTrigger.DELETION))
            if (sep.endsWith(' ')) assertEquals(sep, "Анжи", word(text, "дальше", SaveWordTrigger.SPACE))
        }
        assertNull(word("Анжи  "))
        assertNull(word("Анжи.\n"))
        assertNull(word("Анжи 🍊 "))
        assertNull(word("Анжи я", trigger = SaveWordTrigger.TYPING))
        assertNull(word("Анжи я ", trigger = SaveWordTrigger.SPACE))
    }

    @Test
    fun tapFindsWholeWordWithoutCrossingLanguagesOrClipping() {
        val name = "Ёжик-Анжи"
        for (cursor in 0..name.length) {
            assertEquals(name, word("До " + name.take(cursor), name.drop(cursor) + ", после"))
        }
        assertEquals("BrightFox's", SaveWordBanner.wordAtCursor("A Bri", "ghtFox's.", EnglishLanguagePack,
            SaveWordTrigger.CURSOR))
        assertNull(word("BrightFox "))
        assertNull(word("Ан", "жи42"))
        assertNull(word("xyzАнжи"))
        assertNull(word("Анжи", "abc"))
        assertNull(word("--"))
        assertNull(word("я".repeat(SaveWordBanner.CONTEXT)))
        assertNull(word("Ан", "ж".repeat(SaveWordBanner.CONTEXT)))
    }

    @Test
    fun typingAndDeletionCallbacksDoNotCountAsManualTaps() {
        val cursor = SaveWordCursor()
        cursor.reset(8)
        cursor.expectEdit(1)
        cursor.expectEdit(1)
        assertTrue(cursor.isKeyboardMove(10))
        cursor.expectEdit(-1)
        assertTrue(cursor.isKeyboardMove(9))
        cursor.expectEdit(-3)
        assertFalse(cursor.isKeyboardMove(2))
        cursor.expectEdit(1)
        assertTrue(cursor.isKeyboardMove(3))
        assertFalse(cursor.isKeyboardMove(6))
    }
}
