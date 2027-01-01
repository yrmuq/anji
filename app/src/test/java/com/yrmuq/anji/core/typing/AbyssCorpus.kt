package com.yrmuq.anji.core.typing

import com.yrmuq.anji.core.dict.TrieDictionary
import com.yrmuq.anji.core.layout.LayoutGeometry
import java.io.File
import java.util.Random

internal fun assetFile(name: String): File {
    val fromProp = System.getProperty("anji.dictDir")?.let { File(it, name) }
    if (fromProp != null && fromProp.isFile) return fromProp
    val candidates = listOf(
        File("build/generated/anji-assets/dictionaries/$name"),
        File("app/build/generated/anji-assets/dictionaries/$name"),
    )
    return candidates.first { it.isFile }
}

internal enum class InputKind { CLEAN, NEIGHBOR, SWAP, OMIT, REPEAT, MIXED, MIXED_TWO }

internal data class TypingCase(val kind: InputKind, val typed: String, val expected: String)

/** The expected spellings are independent of both the installed dictionary and the decoder. */
internal class AbyssCorpus(private val geometry: LayoutGeometry, locale: String) {
    private val words = requireNotNull(javaClass.getResourceAsStream("/abyss/$locale.txt"))
        .bufferedReader().use { it.readText().trim().split(Regex("\\s+")) }

    private val neighbors = words.flatMap { it.toList() }.distinct().associateWith { letter ->
        val key = requireNotNull(geometry.keyForChar(letter))
        require(key.spec.output == letter.toString()) { "Long-press letter: $letter" }
        geometry.nearbyCharKeys(key.centerX, key.centerY, 1.48f).map { it.first }.filter {
            it.isLetter() && it != letter && geometry.keyForChar(it)?.spec?.output == it.toString()
        }
    }

    init {
        require(words.size >= 1000 && words.toSet().size == words.size)
        require(words.all { it.length in 2..48 && it.all(Char::isLowerCase) })
    }

    // Seed each spelling separately so adding a word cannot change another word's typos.
    private fun mistakes(word: String) = buildList {
        val random = Random(word.hashCode().toLong() xor 0xA8B5L)
        fun miss(text: String, i: Int): String {
            val choices = neighbors.getValue(text[i])
            return text.replaceRange(i, i + 1, choices[random.nextInt(choices.size)].toString())
        }
        add(TypingCase(InputKind.NEIGHBOR, miss(word, random.nextInt(word.length)), word))
        for (i in 1 until word.length) {
            if (word[i - 1] == word[i]) continue
            val swapped = word.replaceRange(i - 1, i + 1, "${word[i]}${word[i - 1]}")
            add(TypingCase(InputKind.SWAP, swapped, word))
        }
        val index = random.nextInt(word.length)
        add(TypingCase(InputKind.REPEAT, word.replaceRange(index, index, word[index].toString()), word))
        if (word.length >= 4) {
            val i = 1 + random.nextInt(word.length - 2)
            val shorter = word.removeRange(i, i + 1)
            add(TypingCase(InputKind.OMIT, shorter, word))
            if (shorter.length >= 5) {
                val first = random.nextInt(shorter.length)
                val once = miss(shorter, first)
                add(TypingCase(InputKind.MIXED, once, word))
                val second = (first + 1 + random.nextInt(shorter.length - 1)) % shorter.length
                add(TypingCase(InputKind.MIXED_TWO, miss(once, second), word))
            }
        }
    }

    fun cases(dictionary: TrieDictionary): List<TypingCase> {
        val clean = words.map { TypingCase(InputKind.CLEAN, it, it) }
        val valid = words.toSet()
        val proposals = words.flatMap(::mistakes).groupBy { it.typed }
        // A real word or the same typo with multiple intended spellings needs context.
        val typos = proposals.mapNotNull { (typed, group) ->
            group.singleOrNull()?.takeUnless { typed in valid || dictionary.lookupFrequency(typed) > 0 }
        }
        println("${dictionary.metadata.locale}: excluded ${proposals.size - typos.size} real or ambiguous inputs")
        return (clean + typos).shuffled(Random(2027))
    }

    fun touches(text: String): List<TouchSample> {
        val random = Random(text.hashCode().toLong() xor 0x7A95L)
        return text.map { ch ->
            val key = requireNotNull(geometry.keyForChar(ch))
            val x = key.centerX + (random.nextFloat() - 0.5f) * key.width * 0.56f
            val y = key.centerY + (random.nextFloat() - 0.5f) * key.height * 0.56f
            check(geometry.findKeyAt(x, y)?.spec?.output == ch.toString())
            // The IME marks only restored letters as synthetic for these ordinary key taps.
            TouchSample(x, y, ch, timestampMs = 0L)
        }
    }
}
