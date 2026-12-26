package com.yrmuq.anji.core.dict

import com.yrmuq.anji.core.layout.LayoutBuilder
import com.yrmuq.anji.core.layout.RussianLanguagePack
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.util.Properties

class HunspellOverlayDictTest {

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
    fun parsesPinnedLibreOfficeDictionariesAndExpandsInflections() {
        val metaFile = assetFile("libreoffice_meta.properties")
        val props = Properties().apply { metaFile.inputStream().use { load(it) } }
        val updatedEpoch = props.getProperty("updatedEpochSeconds")?.toLongOrNull() ?: 0L
        assertTrue("Expected positive LibreOffice commit timestamp", updatedEpoch > 1_700_000_000L)

        val ruOverlay = assetFile("libreoffice_ru.dic").inputStream().use { dic ->
            assetFile("libreoffice_ru.aff").inputStream().use { aff ->
                HunspellOverlayDict.parse(dic, aff, locale = "ru", updatedAtEpochSeconds = updatedEpoch)
            }
        }
        assertTrue("Expected >100k Russian stems, got ${ruOverlay.stemCount}", ruOverlay.stemCount > 100_000)
        assertTrue(ruOverlay.contains("абажур"))
        assertTrue(ruOverlay.contains("абажурами"))
        assertFalse("ALL-CAPS acronyms should be excluded", ruOverlay.contains("чпу"))

        val enOverlay = assetFile("libreoffice_en.dic").inputStream().use { dic ->
            assetFile("libreoffice_en.aff").inputStream().use { aff ->
                HunspellOverlayDict.parse(dic, aff, locale = "en", updatedAtEpochSeconds = updatedEpoch)
            }
        }
        assertTrue("Expected >30k English stems, got ${enOverlay.stemCount}", enOverlay.stemCount > 30_000)
        assertTrue(enOverlay.contains("keyboard"))
        assertTrue(enOverlay.contains("keyboards"))
    }

    @Test
    fun findsPhysicalNeighborTypoCorrectionFromOverlay() {
        val dic = "2\nнейросеть/A\nтелеграм\n"
        val aff = "SFX A Y 1\nSFX A ь и ь\n"
        val overlay = HunspellOverlayDict.parse(
            ByteArrayInputStream(dic.toByteArray()),
            ByteArrayInputStream(aff.toByteArray()),
            locale = "ru",
        )
        assertTrue(overlay.contains("нейросеть"))
        assertTrue(overlay.contains("нейросети"))

        val geom = LayoutBuilder.computeGeometry(
            RussianLanguagePack.letterRows,
            1080f,
            1080f * LayoutBuilder.GRID_HEIGHT_RATIO,
        )
        // 'к' is right next to 'е' on RU layout: "нейроскти" -> "нейросети"
        assertEquals("нейросети", overlay.findCloseNeighborCorrection("нейроскти", geom))
        assertEquals("Нейросети", overlay.findCloseNeighborCorrection("Нейроскти", geom))
    }
}
