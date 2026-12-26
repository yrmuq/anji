package com.yrmuq.anji.data

import android.content.Context
import com.yrmuq.anji.core.dict.AospBinaryDict
import com.yrmuq.anji.core.dict.HunspellOverlayDict
import com.yrmuq.anji.core.dict.TrieDictionary
import java.util.Properties
import java.util.concurrent.ConcurrentHashMap

data class InstalledDictionaryInfo(
    val id: String,
    val displayTitle: String,
    val updatedAtEpochSeconds: Long,
)

class DictionaryRepository(context: Context) {
    private val appContext = context.applicationContext
    private val loadedCache = ConcurrentHashMap<String, TrieDictionary>()
    private val overlayCache = ConcurrentHashMap<String, HunspellOverlayDict>()
    @Volatile
    private var libreOfficeUpdatedEpochCached: Long? = null

    companion object {
        private val BUNDLED_LOCALES = listOf("ru", "en")
    }

    fun getDictionary(locale: String): TrieDictionary? {
        val loc = locale.lowercase()
        loadedCache[loc]?.let { return it }

        val assetPath = "dictionaries/main_$loc.dict"
        return try {
            appContext.assets.open(assetPath).use { stream ->
                AospBinaryDict.fromStream(stream, sourceName = "main_$loc.dict", fallbackLocale = loc)
            }.also {
                loadedCache[loc] = it
            }
        } catch (_: Exception) {
            null
        }
    }

    fun getOverlayDictionary(locale: String): HunspellOverlayDict? {
        val loc = locale.lowercase()
        overlayCache[loc]?.let { return it }

        val dicPath = "dictionaries/libreoffice_$loc.dic"
        val affPath = "dictionaries/libreoffice_$loc.aff"
        val updatedAt = readLibreOfficeUpdatedEpoch()
        return try {
            appContext.assets.open(dicPath).use { dicStream ->
                appContext.assets.open(affPath).use { affStream ->
                    HunspellOverlayDict.parse(
                        dicStream = dicStream,
                        affStream = affStream,
                        locale = loc,
                        updatedAtEpochSeconds = updatedAt,
                    )
                }
            }.also {
                overlayCache[loc] = it
            }
        } catch (_: Exception) {
            null
        }
    }

    fun readLibreOfficeUpdatedEpoch(): Long {
        libreOfficeUpdatedEpochCached?.let { return it }
        val parsed = runCatching {
            appContext.assets.open("dictionaries/libreoffice_meta.properties").use { stream ->
                Properties().apply { load(stream) }
                    .getProperty("updatedEpochSeconds")
                    ?.trim()
                    ?.toLongOrNull() ?: 0L
            }
        }.getOrDefault(0L)
        libreOfficeUpdatedEpochCached = parsed
        return parsed
    }

    fun listInstalled(): List<InstalledDictionaryInfo> {
        val result = ArrayList<InstalledDictionaryInfo>(3)
        for (loc in BUNDLED_LOCALES) {
            val title = when (loc) {
                "ru" -> "Русский"
                "en" -> "English"
                else -> loc.uppercase()
            }
            val cached = loadedCache[loc]
            val updatedAt = if (cached != null) {
                cached.metadata.updatedAtEpochSeconds
            } else {
                runCatching {
                    appContext.assets.open("dictionaries/main_$loc.dict").use { stream ->
                        AospBinaryDict.readMetadata(stream, sourceName = "main_$loc.dict", fallbackLocale = loc)
                            .updatedAtEpochSeconds
                    }
                }.getOrDefault(0L)
            }
            result.add(InstalledDictionaryInfo(id = loc, displayTitle = title, updatedAtEpochSeconds = updatedAt))
        }

        // 3rd row: LibreOffice overlay dictionary update date
        val loUpdated = readLibreOfficeUpdatedEpoch()
        result.add(
            InstalledDictionaryInfo(
                id = "libreoffice",
                displayTitle = "LibreOffice",
                updatedAtEpochSeconds = loUpdated,
            )
        )
        return result
    }
}
