package com.yrmuq.anji.core.dict

import com.yrmuq.anji.core.errors.AnjiErrorCode
import com.yrmuq.anji.core.errors.AnjiException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File

class DictionaryEngineTest {

    private fun assetFile(name: String): File {
        val fromProp = System.getProperty("anji.dictDir")?.let { File(it, name) }
        if (fromProp != null && fromProp.isFile) return fromProp
        val candidates = listOf(
            File("build/generated/anji-assets/dictionaries/$name"),
            File("app/build/generated/anji-assets/dictionaries/$name"),
        )
        return candidates.first { it.isFile }
    }

    @Test
    fun parsesRealPinnedRussianAndEnglishAospDictionaries() {
        val ru = AospBinaryDict.fromFile(assetFile("main_ru.dict"), fallbackLocale = "ru")
        assertEquals("ru", ru.metadata.locale)
        assertTrue("Expected non-zero update timestamp in RU dict header", ru.metadata.updatedAtEpochSeconds > 0L)
        val ruHeaderMeta = assetFile("main_ru.dict").inputStream().use { AospBinaryDict.readMetadata(it, "main_ru.dict", "ru") }
        assertEquals(ru.metadata.updatedAtEpochSeconds, ruHeaderMeta.updatedAtEpochSeconds)
        assertTrue(ru.lookupFrequency("привет") > 0)
        assertTrue(ru.lookupFrequency("приветом") > 0)
        assertTrue(ru.lookupFrequency("ёлка") > 0)
        val ruNext = ru.predictNextWords("спасибо", 3).map { it.first }
        assertTrue("Expected bigram predictions for 'спасибо', got $ruNext", ruNext.isNotEmpty())

        assertEquals(ru.predictNextWords("нам"), ru.predictNextWords("Нам"))

        val en = AospBinaryDict.fromFile(assetFile("main_en.dict"), fallbackLocale = "en")
        assertEquals("en", en.metadata.locale)
        assertTrue("Expected non-zero update timestamp in EN dict header", en.metadata.updatedAtEpochSeconds > 0L)
        assertTrue(en.lookupFrequency("hello") > 0)
        assertTrue(en.lookupFrequency("keyboard") > 0)
        val enNext = en.predictNextWords("good", 3).map { it.first }
        assertTrue("Expected bigram predictions for 'good', got $enNext", enNext.isNotEmpty())
    }

    @Test
    fun rejectsCorruptBinaryDictionaryWithErrorCode() {
        try {
            AospBinaryDict.fromBytes(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16))
            throw AssertionError("Expected AnjiException")
        } catch (e: AnjiException) {
            assertEquals(AnjiErrorCode.DICT_BINARY_PARSE, e.errorCode)
        }
    }

    @Test
    fun parsesPlainTextAndCombinedWordlists() {
        val combined = """
            dictionary=main:ru,locale=ru_RU
            word=тест,f=180
             bigram=клавиатуры,f=120
            word=клавиатуры,f=140
            нейросеть 150
        """.trimIndent()
        val dict = TextWordlistDict.parse(ByteArrayInputStream(combined.toByteArray()), locale = "ru")
        assertEquals("ru", dict.metadata.locale)
        assertEquals(180, dict.lookupFrequency("тест"))
        assertEquals(150, dict.lookupFrequency("нейросеть"))
        assertEquals(listOf("клавиатуры"), dict.predictNextWords("тест", 3).map { it.first })
    }

    @Test
    fun rejectsEmptyTextWordlistWithErrorCode() {
        try {
            TextWordlistDict.parse(ByteArrayInputStream("# comment only\n   \n".toByteArray()), locale = "en")
            throw AssertionError("Expected AnjiException")
        } catch (e: AnjiException) {
            assertEquals(AnjiErrorCode.DICT_TEXT_PARSE, e.errorCode)
        }
    }
}
