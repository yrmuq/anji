package com.yrmuq.anji.data

import android.content.Context
import com.yrmuq.anji.core.dict.AospBinaryDict
import com.yrmuq.anji.core.dict.TrieDictionary
import java.util.concurrent.ConcurrentHashMap

data class InstalledDictionaryInfo(
    val id: String,
    val displayTitle: String,
    val updatedAtEpochSeconds: Long,
)

class DictionaryRepository(context: Context) {
    private val appContext = context.applicationContext
    private val loadedCache = ConcurrentHashMap<String, TrieDictionary>()

    companion object {
        private val BUNDLED_LOCALES = listOf("ru", "en")
    }

    fun cached(locale: String): TrieDictionary? = loadedCache[locale]

    private val lastFailures = HashMap<String, Long>()

    @Synchronized
    fun getDictionary(locale: String): TrieDictionary? {
        val loc = locale.lowercase()
        loadedCache[loc]?.let { return it }

        val now = android.os.SystemClock.elapsedRealtime()
        if (lastFailures[loc]?.let { now - it < 60_000L } == true) return null
        val assetPath = "dictionaries/main_$loc.dict"
        return try {
            appContext.assets.open(assetPath).use { stream ->
                AospBinaryDict.fromStream(stream, sourceName = "main_$loc.dict", fallbackLocale = loc)
            }.also {
                loadedCache[loc] = it
            }
        } catch (_: Exception) {
            lastFailures[loc] = now
            null
        }
    }

    fun listInstalled(): List<InstalledDictionaryInfo> {
        val result = ArrayList<InstalledDictionaryInfo>(BUNDLED_LOCALES.size)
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
        return result
    }
}
