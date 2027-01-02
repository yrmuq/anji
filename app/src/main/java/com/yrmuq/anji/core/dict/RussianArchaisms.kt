package com.yrmuq.anji.core.dict

import java.util.zip.GZIPInputStream

/** Sorted spellings share one string instead of keeping a separate object per inflection. */
internal object RussianArchaisms {
    private val words = GZIPInputStream(checkNotNull(javaClass.getResourceAsStream("/ru-archaic.txt.gz")))
        .bufferedReader().use {
            it.readLine() // Extraction date and source checksum.
            it.readText()
        }
    private val starts = IntArray(words.count { it == '\n' }).also { offsets ->
        var start = 0
        for (i in offsets.indices) {
            offsets[i] = start
            start = words.indexOf('\n', start) + 1
        }
    }

    operator fun contains(word: String): Boolean {
        if (word.length < 2) return false
        var low = 0
        var high = starts.lastIndex
        while (low <= high) {
            val mid = (low + high) ushr 1
            val start = starts[mid]
            var i = 0
            while (i < word.length && words[start + i] == word[i]) i++
            val next = words[start + i]
            if (i == word.length && next == '\n') return true
            if (i == word.length || next > word[i]) high = mid - 1 else low = mid + 1
        }
        return false
    }
}
