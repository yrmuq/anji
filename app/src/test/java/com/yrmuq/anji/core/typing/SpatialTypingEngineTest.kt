package com.yrmuq.anji.core.typing

import com.yrmuq.anji.core.dict.AospBinaryDict
import com.yrmuq.anji.core.layout.EnglishLanguagePack
import com.yrmuq.anji.core.layout.LayoutBuilder
import com.yrmuq.anji.core.layout.LayoutGeometry
import com.yrmuq.anji.core.layout.RussianLanguagePack
import com.yrmuq.anji.core.personal.PersonalDictionary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SpatialTypingEngineTest {

    private val decoder = SpatialBeamDecoder()

    private fun assetFile(name: String): File {
        val fromProp = System.getProperty("anji.dictDir")?.let { File(it, name) }
        if (fromProp != null && fromProp.isFile) return fromProp
        val candidates = listOf(
            File("build/generated/anji-assets/dictionaries/$name"),
            File("app/build/generated/anji-assets/dictionaries/$name"),
        )
        return candidates.first { it.isFile }
    }

    private fun ruGeometry(): LayoutGeometry =
        LayoutBuilder.computeGeometry(RussianLanguagePack.letterRows, 1080f, 700f)

    private fun enGeometry(): LayoutGeometry =
        LayoutBuilder.computeGeometry(EnglishLanguagePack.letterRows, 1080f, 700f)

    private fun tapFor(geometry: LayoutGeometry, ch: Char, dxRatio: Float = 0f, dyRatio: Float = 0f): TouchSample {
        val b = geometry.keyForChar(ch) ?: error("Missing key $ch")
        val x = b.centerX + dxRatio * geometry.averageKeyWidth
        val y = b.centerY + dyRatio * geometry.averageKeyHeight
        val landed = geometry.findKeyAt(x, y)?.spec?.output?.firstOrNull() ?: ch
        return TouchSample(x, y, landed)
    }

    @Test
    fun recoversRussianWordFromAdjacentKeyMissAndTransposition() {
        val ruDict = AospBinaryDict.fromFile(assetFile("main_ru.dict"), fallbackLocale = "ru")
        val geom = ruGeometry()
        val profile = AdaptiveTouchProfile()
        val personal = PersonalDictionary()

        // Tap "привет" where the 5th tap misses slightly left from 'е' onto 'к' ("привкт")
        val touchesMiss = listOf(
            tapFor(geom, 'п'),
            tapFor(geom, 'р'),
            tapFor(geom, 'и'),
            tapFor(geom, 'в'),
            tapFor(geom, 'к', dxRatio = 0.38f),
            tapFor(geom, 'т'),
        )
        val resMiss = decoder.decode(
            touches = touchesMiss,
            literalWord = "привкт",
            locale = "ru",
            geometry = geom,
            adaptiveProfile = profile,
            dictionary = ruDict,
            personalDictionary = personal,
            previousWord = null,
            aggressiveness = AutocorrectAggressiveness.MEDIUM,
        )
        assertEquals("привет", resMiss.autocorrectWord)

        // Transposition: "првиет" -> "привет"
        val touchesSwap = "првиет".map { tapFor(geom, it) }
        val resSwap = decoder.decode(
            touches = touchesSwap,
            literalWord = "првиет",
            locale = "ru",
            geometry = geom,
            adaptiveProfile = profile,
            dictionary = ruDict,
            personalDictionary = personal,
            previousWord = null,
            aggressiveness = AutocorrectAggressiveness.MEDIUM,
        )
        assertEquals("привет", resSwap.autocorrectWord)
    }

    @Test
    fun respectsAutocorrectOffAndStrictLanguageSeparation() {
        val ruDict = AospBinaryDict.fromFile(assetFile("main_ru.dict"), fallbackLocale = "ru")
        val enDict = AospBinaryDict.fromFile(assetFile("main_en.dict"), fallbackLocale = "en")
        val enGeom = enGeometry()
        val profile = AdaptiveTouchProfile()
        val personal = PersonalDictionary()

        // Off mode never autocorrects even with obvious typo "helo"
        val offRes = decoder.decode(
            touches = "helo".map { tapFor(enGeom, it) },
            literalWord = "helo",
            locale = "en",
            geometry = enGeom,
            adaptiveProfile = profile,
            dictionary = enDict,
            personalDictionary = personal,
            previousWord = null,
            aggressiveness = AutocorrectAggressiveness.OFF,
        )
        assertNull(offRes.autocorrectWord)
        assertTrue(offRes.suggestions.any { it.word == "hello" })

        // Personal RU word must never leak into EN suggestions
        personal.addExplicit("анжиклава", "ru")
        val enRes = decoder.decode(
            touches = "hello".map { tapFor(enGeom, it) },
            literalWord = "hello",
            locale = "en",
            geometry = enGeom,
            adaptiveProfile = profile,
            dictionary = enDict,
            personalDictionary = personal,
            previousWord = null,
            aggressiveness = AutocorrectAggressiveness.MEDIUM,
        )
        assertTrue(enRes.suggestions.none { it.word == "анжиклава" })
        assertTrue(ruDict.lookupFrequency("hello") == 0)
    }

    @Test
    fun learnsAdaptiveTouchOffsetAndPersistsJson() {
        val geom = enGeometry()
        val profile = AdaptiveTouchProfile()
        val word = "hello"

        // Simulate user consistently tapping 0.25 key-widths to the right of every letter
        repeat(10) {
            val shifted = word.map { tapFor(geom, it, dxRatio = 0.25f, dyRatio = 0f) }
            profile.learnFromCommittedWord("en", word, shifted, geom)
        }

        val hBounds = geom.keyForChar('h')!!
        val rawX = hBounds.centerX + 0.25f * geom.averageKeyWidth
        val (adjX, _) = profile.adjustTouch("en", rawX, hBounds.centerY, geom, 'h')
        assertTrue("Adjusted touch should pull back toward key center", adjX < rawX - 5f)

        val exported = profile.exportJson()
        val restored = AdaptiveTouchProfile()
        restored.importJson(exported)
        val (adjRestoredX, _) = restored.adjustTouch("en", rawX, hBounds.centerY, geom, 'h')
        assertEquals(adjX, adjRestoredX, 0.5f)
    }

    @Test
    fun englishSecondRowIsCenteredWithEqualKeyWidths() {
        val geom = enGeometry()
        val q = geom.keyForChar('q')!!
        val a = geom.keyForChar('a')!!
        val l = geom.keyForChar('l')!!
        assertEquals(q.width, a.width, 0.5f)
        assertEquals(q.width, l.width, 0.5f)
        assertEquals(q.width * 0.5f, a.left, 1.0f)
        assertEquals(1080f - q.width * 0.5f, l.right, 1.0f)
    }

    @Test
    fun russianAndEnglishBottomRowsShareIdenticalGeometry() {
        val ru = ruGeometry().keys.takeLast(6)
        val en = enGeometry().keys.takeLast(6)
        for (i in ru.indices) {
            assertEquals("Bottom key $i left mismatch", ru[i].left, en[i].left, 0.5f)
            assertEquals("Bottom key $i right mismatch", ru[i].right, en[i].right, 0.5f)
        }
        assertEquals("Русский", RussianLanguagePack.displayName)
        assertEquals("English", EnglishLanguagePack.displayName)
    }
}
