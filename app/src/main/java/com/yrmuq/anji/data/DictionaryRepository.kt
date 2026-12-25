package com.yrmuq.anji.data

import android.content.Context
import com.yrmuq.anji.core.dict.AospBinaryDict
import com.yrmuq.anji.core.dict.TrieDictionary
import java.util.concurrent.ConcurrentHashMap

data class InstalledDictionaryInfo(
    val locale: String,
    val sourceName: String,
    val updatedAtEpochSeconds: Long,
)

class DictionaryRepository(context: Context) {
    private val appContext = context.applicationContext
    private val loadedCache = ConcurrentHashMap<String, TrieDictionary>()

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

    fun listInstalled(): List<InstalledDictionaryInfo> {
        val result = ArrayList<InstalledDictionaryInfo>(BUNDLED_LOCALES.size)
        for (loc in BUNDLED_LOCALES) {
            val cached = loadedCache[loc]
            if (cached != null) {
                result.add(
                    InstalledDictionaryInfo(
                        locale = loc,
                        sourceName = cached.metadata.sourceName.ifBlank { "main_$loc.dict" },
                        updatedAtEpochSeconds = cached.metadata.updatedAtEpochSeconds,
                    )
                )
                continue
            }
            val meta = runCatching {
                appContext.assets.open("dictionaries/main_$loc.dict").use { stream ->
                    AospBinaryDict.readMetadata(stream, sourceName = "main_$loc.dict", fallbackLocale = loc)
                }
            }.getOrNull()
            if (meta != null) {
                result.add(
                    InstalledDictionaryInfo(
                        locale = loc,
                        sourceName = meta.sourceName,
                        updatedAtEpochSeconds = meta.updatedAtEpochSeconds,
                    )
                )
            }
        }
        return result
    }
}
