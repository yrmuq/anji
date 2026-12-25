package com.yrmuq.anji.data

import android.content.Context
import com.yrmuq.anji.core.dict.AospBinaryDict
import com.yrmuq.anji.core.dict.TextWordlistDict
import com.yrmuq.anji.core.dict.TrieDictionary
import com.yrmuq.anji.core.errors.AnjiErrorCode
import com.yrmuq.anji.core.errors.AnjiException
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class InstalledDictionaryInfo(
    val locale: String,
    val sourceName: String,
    val isCustomOverride: Boolean,
    val sizeBytes: Long,
)

class DictionaryRepository(
    context: Context,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build(),
) {
    private val appContext = context.applicationContext
    private val customDir = File(appContext.filesDir, "dictionaries").apply { mkdirs() }
    private val loadedCache = ConcurrentHashMap<String, TrieDictionary>()

    fun getDictionary(locale: String): TrieDictionary? {
        val loc = locale.lowercase()
        loadedCache[loc]?.let { return it }

        val customDictFile = File(customDir, "main_$loc.dict")
        if (customDictFile.exists()) {
            return AospBinaryDict.fromFile(customDictFile, fallbackLocale = loc).also {
                loadedCache[loc] = it
            }
        }
        val customTxtFile = File(customDir, "main_$loc.txt")
        if (customTxtFile.exists()) {
            return customTxtFile.inputStream().use {
                TextWordlistDict.parse(it, locale = loc, sourceName = customTxtFile.name)
            }.also {
                loadedCache[loc] = it
            }
        }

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

    fun invalidateLocale(locale: String) {
        loadedCache.remove(locale.lowercase())
    }

    fun importFromStream(
        input: InputStream,
        fileName: String,
        targetLocale: String,
    ): TrieDictionary {
        val loc = targetLocale.lowercase()
        val bytes = try {
            input.readBytes()
        } catch (e: Exception) {
            throw AnjiException(AnjiErrorCode.DICT_TEXT_PARSE, "Failed reading $fileName", e)
        }
        return installBytes(bytes, fileName, loc)
    }

    fun downloadFromUrl(url: String, targetLocale: String): TrieDictionary {
        val trimmed = url.trim()
        if (!trimmed.startsWith("https://") && !trimmed.startsWith("http://")) {
            throw AnjiException(AnjiErrorCode.DICT_DOWNLOAD, "Dictionary URL must start with http:// or https://")
        }
        val request = Request.Builder().url(trimmed).get().build()
        val response = try {
            httpClient.newCall(request).execute()
        } catch (e: Exception) {
            throw AnjiException(AnjiErrorCode.DICT_DOWNLOAD, "Failed to download dictionary", e)
        }
        response.use { resp ->
            if (!resp.isSuccessful) {
                throw AnjiException(AnjiErrorCode.DICT_DOWNLOAD, "Server returned HTTP ${resp.code}")
            }
            val bytes = resp.body?.bytes()
                ?: throw AnjiException(AnjiErrorCode.DICT_DOWNLOAD, "Empty dictionary response")
            val name = trimmed.substringAfterLast('/').ifBlank { "downloaded.dict" }
            return installBytes(bytes, name, targetLocale.lowercase())
        }
    }

    fun resetCustomDictionary(locale: String) {
        val loc = locale.lowercase()
        File(customDir, "main_$loc.dict").delete()
        File(customDir, "main_$loc.txt").delete()
        loadedCache.remove(loc)
    }

    fun listInstalled(): List<InstalledDictionaryInfo> {
        val result = ArrayList<InstalledDictionaryInfo>()
        val locales = LinkedHashSet<String>()
        locales.add("ru")
        locales.add("en")
        customDir.listFiles()?.forEach { f ->
            val name = f.name
            if (name.startsWith("main_") && (name.endsWith(".dict") || name.endsWith(".txt"))) {
                val loc = name.removePrefix("main_").substringBefore('.').lowercase()
                if (loc.isNotEmpty()) locales.add(loc)
            }
        }

        for (loc in locales) {
            val customDict = File(customDir, "main_$loc.dict")
            val customTxt = File(customDir, "main_$loc.txt")
            when {
                customDict.exists() -> result.add(
                    InstalledDictionaryInfo(loc, customDict.name, true, customDict.length())
                )
                customTxt.exists() -> result.add(
                    InstalledDictionaryInfo(loc, customTxt.name, true, customTxt.length())
                )
                else -> {
                    val assetSize = try {
                        appContext.assets.openFd("dictionaries/main_$loc.dict").use { it.length }
                    } catch (_: Exception) {
                        try {
                            appContext.assets.open("dictionaries/main_$loc.dict").use { it.available().toLong() }
                        } catch (_: Exception) {
                            0L
                        }
                    }
                    if (assetSize > 0L) {
                        result.add(InstalledDictionaryInfo(loc, "main_$loc.dict", false, assetSize))
                    }
                }
            }
        }
        return result
    }

    private fun installBytes(bytes: ByteArray, fileName: String, locale: String): TrieDictionary {
        val isBinary = bytes.size >= 4 &&
            bytes[0] == 0x9b.toByte() &&
            bytes[1] == 0xc1.toByte() &&
            bytes[2] == 0x3a.toByte() &&
            bytes[3] == 0xfe.toByte()

        return if (isBinary || fileName.endsWith(".dict", ignoreCase = true)) {
            val parsed = AospBinaryDict.fromBytes(bytes, sourceName = fileName, fallbackLocale = locale)
            val resolvedLocale = locale.ifBlank { parsed.metadata.locale.ifBlank { "en" } }
            val dst = File(customDir, "main_$resolvedLocale.dict")
            val tmp = File(customDir, "main_$resolvedLocale.dict.tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(dst)) {
                dst.writeBytes(bytes)
                tmp.delete()
            }
            File(customDir, "main_$resolvedLocale.txt").delete()
            loadedCache[resolvedLocale] = parsed
            parsed
        } else {
            val parsed = bytes.inputStream().use {
                TextWordlistDict.parse(it, locale = locale, sourceName = fileName)
            }
            val resolvedLocale = locale.ifBlank { parsed.metadata.locale.ifBlank { "en" } }
            val dst = File(customDir, "main_$resolvedLocale.txt")
            val tmp = File(customDir, "main_$resolvedLocale.txt.tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(dst)) {
                dst.writeBytes(bytes)
                tmp.delete()
            }
            File(customDir, "main_$resolvedLocale.dict").delete()
            loadedCache[resolvedLocale] = parsed
            parsed
        }
    }
}
