package com.yrmuq.anji.core.dict

import com.yrmuq.anji.core.errors.AnjiErrorCode
import com.yrmuq.anji.core.errors.AnjiException
import java.io.BufferedReader
import java.io.File
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap

data class DictMetadata(
    val locale: String,
    val description: String,
    val formatVersion: Int,
    val wordCountHint: Int = 0,
    val sourceName: String = "",
    val updatedAtEpochSeconds: Long = 0L,
)

data class TrieNode(
    val text: String,
    val frequency: Int,
    val childRef: Int,
    val hasBigrams: Boolean,
    val nodeRef: Int,
)

/**
 * Common read-only trie interface implemented by both binary AOSP `.dict`
 * files and imported plain-text / `.combined` wordlists.
 */
interface TrieDictionary {
    val metadata: DictMetadata
    val rootRef: Int

    fun readChildren(groupRef: Int): List<TrieNode>
    fun lookupFrequency(word: String): Int
    fun isArchaic(word: String): Boolean = false
    fun effectiveFrequency(word: String, raw: Int): Int = if (raw > 1 && isArchaic(word)) 1 else raw
    fun predictNextWords(prevWord: String, limit: Int = 3): List<Pair<String, Int>>
}

/**
 * Native reader for AOSP LatinIME / HeliBoard binary `.dict` format (version 2 / 201 / 202).
 * Traverses PTNode arrays directly on the raw byte array without inflating millions of strings into RAM.
 */
class AospBinaryDict private constructor(
    private val data: ByteArray,
    private val bodyStart: Int,
    override val metadata: DictMetadata,
) : TrieDictionary {

    override val rootRef: Int = 0
    private val bodyLength: Int = data.size - bodyStart
    // Cache hot upper-level trie node groups so beam decoding avoids repeated byte decoding & allocations.
    private val groupCache = ConcurrentHashMap<Int, List<TrieNode>>(512)
    private val maxCachedGroups = 2048
    // Load the Russian index with the dictionary, away from the first keystroke.
    private val archaisms = if (metadata.locale == "ru") RussianArchaisms else null

    override fun isArchaic(word: String): Boolean = archaisms?.contains(word) == true

    companion object {
        private const val MAGIC = 0x9bc13afe.toInt()
        private const val TERMINATOR_CHAR = 0x1f

        fun fromFile(file: File, fallbackLocale: String = ""): AospBinaryDict {
            val bytes = try {
                file.readBytes()
            } catch (e: Exception) {
                throw AnjiException(AnjiErrorCode.DICT_BINARY_FILE, "Cannot read dictionary file ${file.name}", e)
            }
            return fromBytes(bytes, sourceName = file.name, fallbackLocale = fallbackLocale)
        }

        fun fromStream(input: InputStream, sourceName: String = "", fallbackLocale: String = ""): AospBinaryDict {
            val bytes = try {
                input.readBytes()
            } catch (e: Exception) {
                throw AnjiException(AnjiErrorCode.DICT_BINARY_STREAM, "Cannot read dictionary stream $sourceName", e)
            }
            return fromBytes(bytes, sourceName = sourceName, fallbackLocale = fallbackLocale)
        }

        fun readMetadata(input: InputStream, sourceName: String = "", fallbackLocale: String = ""): DictMetadata {
            val prefix = ByteArray(12)
            var read = 0
            while (read < prefix.size) {
                val n = input.read(prefix, read, prefix.size - read)
                if (n <= 0) break
                read += n
            }
            if (read < 12) {
                throw AnjiException(AnjiErrorCode.DICT_TRUNCATED, "Dictionary header is too small ($read bytes)")
            }
            val magic = readIntBE(prefix, 0)
            if (magic != MAGIC) {
                throw AnjiException(
                    AnjiErrorCode.DICT_BINARY_PARSE,
                    "Invalid .dict magic: 0x${magic.toUInt().toString(16)}",
                )
            }
            val version = readUShortBE(prefix, 4)
            val headerSize = readIntBE(prefix, 8)
            if (headerSize < 12 || headerSize > 65_536) {
                throw AnjiException(AnjiErrorCode.DICT_HEADER_SIZE, "Invalid .dict header size: $headerSize")
            }
            val headerBytes = ByteArray(headerSize)
            System.arraycopy(prefix, 0, headerBytes, 0, 12)
            var pos = 12
            while (pos < headerSize) {
                val n = input.read(headerBytes, pos, headerSize - pos)
                if (n <= 0) break
                pos += n
            }
            val attrs = parseHeaderAttributes(headerBytes, 12, pos)
            val localeRaw = attrs["locale"].orEmpty().ifBlank { fallbackLocale }
            val normalizedLocale = localeRaw.substringBefore('_').substringBefore('-').lowercase()
            val description = attrs["description"].orEmpty().ifBlank { sourceName }
            val updatedAt = attrs["date"]?.toLongOrNull() ?: 0L
            return DictMetadata(
                locale = normalizedLocale,
                description = description,
                formatVersion = version,
                sourceName = sourceName,
                updatedAtEpochSeconds = updatedAt,
            )
        }

        fun fromBytes(bytes: ByteArray, sourceName: String = "", fallbackLocale: String = ""): AospBinaryDict {
            if (bytes.size < 16) {
                throw AnjiException(AnjiErrorCode.DICT_TRUNCATED, "Dictionary file is too small (${bytes.size} bytes)")
            }
            val magic = readIntBE(bytes, 0)
            if (magic != MAGIC) {
                throw AnjiException(
                    AnjiErrorCode.DICT_BINARY_PARSE,
                    "Invalid .dict magic: 0x${magic.toUInt().toString(16)}",
                )
            }
            val version = readUShortBE(bytes, 4)
            if (version !in setOf(2, 201, 202)) {
                throw AnjiException(
                    AnjiErrorCode.DICT_VERSION,
                    "Unsupported .dict format version: $version",
                )
            }
            val headerSize = readIntBE(bytes, 8)
            if (headerSize < 12 || headerSize >= bytes.size) {
                throw AnjiException(
                    AnjiErrorCode.DICT_HEADER_SIZE,
                    "Invalid .dict header size: $headerSize",
                )
            }

            val attrs = parseHeaderAttributes(bytes, 12, headerSize)
            val localeRaw = attrs["locale"].orEmpty().ifBlank { fallbackLocale }
            val normalizedLocale = localeRaw.substringBefore('_').substringBefore('-').lowercase()
            val description = attrs["description"].orEmpty().ifBlank { sourceName }
            val updatedAt = attrs["date"]?.toLongOrNull() ?: 0L

            return AospBinaryDict(
                data = bytes,
                bodyStart = headerSize,
                metadata = DictMetadata(
                    locale = normalizedLocale,
                    description = description,
                    formatVersion = version,
                    sourceName = sourceName,
                    updatedAtEpochSeconds = updatedAt,
                ),
            )
        }

        private fun parseHeaderAttributes(bytes: ByteArray, start: Int, end: Int): Map<String, String> {
            val tokens = ArrayList<String>()
            var pos = start
            while (pos < end) {
                var sep = pos
                while (sep < end && bytes[sep].toInt() != TERMINATOR_CHAR && bytes[sep].toInt() != 0) {
                    sep++
                }
                if (sep > pos) {
                    tokens.add(String(bytes, pos, sep - pos, StandardCharsets.UTF_8))
                }
                pos = sep + 1
            }
            val map = LinkedHashMap<String, String>()
            var i = 0
            while (i + 1 < tokens.size) {
                map[tokens[i]] = tokens[i + 1]
                i += 2
            }
            return map
        }

        private fun readIntBE(b: ByteArray, off: Int): Int =
            ((b[off].toInt() and 0xFF) shl 24) or
                ((b[off + 1].toInt() and 0xFF) shl 16) or
                ((b[off + 2].toInt() and 0xFF) shl 8) or
                (b[off + 3].toInt() and 0xFF)

        private fun readUShortBE(b: ByteArray, off: Int): Int =
            ((b[off].toInt() and 0xFF) shl 8) or (b[off + 1].toInt() and 0xFF)
    }

    private fun ubyte(bodyOffset: Int): Int = data[bodyStart + bodyOffset].toInt() and 0xFF

    private fun readNodeCount(bodyOffset: Int): Long {
        val b = ubyte(bodyOffset)
        return if (b < 0x80) {
            (b.toLong() shl 32) or ((bodyOffset + 1).toLong() and 0xFFFFFFFFL)
        } else {
            val count = ((b and 0x7F) shl 8) or ubyte(bodyOffset + 1)
            (count.toLong() shl 32) or ((bodyOffset + 2).toLong() and 0xFFFFFFFFL)
        }
    }

    override fun readChildren(groupRef: Int): List<TrieNode> {
        if (groupRef < 0 || groupRef >= bodyLength) return emptyList()
        groupCache[groupRef]?.let { return it }
        val countAndPos = readNodeCount(groupRef)
        val count = (countAndPos ushr 32).toInt()
        var pos = countAndPos.toInt()
        val result = ArrayList<TrieNode>(count)
        val sb = StringBuilder(16)

        for (i in 0 until count) {
            if (pos >= bodyLength) break
            val nodeStart = pos
            val flags = ubyte(pos++)
            val addrType = flags and 0xC0
            val isMulti = (flags and 0x20) != 0
            val isTerminal = (flags and 0x10) != 0
            val hasShortcuts = (flags and 0x08) != 0
            val hasBigrams = (flags and 0x04) != 0
            val isNotAWord = (flags and 0x02) != 0

            sb.setLength(0)
            if (isMulti) {
                while (pos < bodyLength) {
                    val b = ubyte(pos++)
                    if (b == TERMINATOR_CHAR) break
                    val cp = if (b < 0x20) {
                        val b1 = ubyte(pos++)
                        val b2 = ubyte(pos++)
                        (b shl 16) or (b1 shl 8) or b2
                    } else {
                        b
                    }
                    sb.appendCodePoint(cp)
                }
            } else if (pos < bodyLength) {
                val b = ubyte(pos++)
                if (b != TERMINATOR_CHAR) {
                    val cp = if (b < 0x20) {
                        val b1 = ubyte(pos++)
                        val b2 = ubyte(pos++)
                        (b shl 16) or (b1 shl 8) or b2
                    } else {
                        b
                    }
                    if (cp > 0) sb.appendCodePoint(cp)
                }
            }

            val freq = if (isTerminal && pos < bodyLength) {
                val raw = ubyte(pos++)
                if (isNotAWord) -1 else raw
            } else {
                -1
            }

            var childRef = -1
            val addrStart = pos
            when (addrType) {
                0x40 -> {
                    val rel = ubyte(pos++)
                    if (rel != 0) childRef = addrStart + rel
                }
                0x80 -> {
                    val rel = (ubyte(pos) shl 8) or ubyte(pos + 1)
                    pos += 2
                    if (rel != 0) childRef = addrStart + rel
                }
                0xC0 -> {
                    val rel = (ubyte(pos) shl 16) or (ubyte(pos + 1) shl 8) or ubyte(pos + 2)
                    pos += 3
                    if (rel != 0) childRef = addrStart + rel
                }
            }

            if (hasShortcuts && pos + 1 < bodyLength) {
                val scLen = (ubyte(pos) shl 8) or ubyte(pos + 1)
                pos += scLen
            }

            if (hasBigrams) {
                while (pos < bodyLength) {
                    val bf = ubyte(pos++)
                    val bAddrType = bf and 0x30
                    val hasMore = (bf and 0x80) != 0
                    pos += when (bAddrType) {
                        0x10 -> 1
                        0x20 -> 2
                        0x30 -> 3
                        else -> 0
                    }
                    if (!hasMore) break
                }
            }

            result.add(TrieNode(sb.toString(), freq, childRef, hasBigrams, nodeStart))
        }
        if (groupCache.size < maxCachedGroups) {
            groupCache.putIfAbsent(groupRef, result)
        }
        return result
    }

    override fun lookupFrequency(word: String): Int {
        if (word.isEmpty()) return 0
        val exact = lookupNode(word)
        if (exact != null && exact.frequency > 0) return effectiveFrequency(word, exact.frequency)
        val lower = word.lowercase()
        if (lower != word) {
            val lNode = lookupNode(lower)
            if (lNode != null && lNode.frequency > 0) return effectiveFrequency(lower, lNode.frequency)
        }
        return 0
    }

    override fun predictNextWords(prevWord: String, limit: Int): List<Pair<String, Int>> {
        if (prevWord.isEmpty() || limit <= 0) return emptyList()
        // A capitalized prefix in the trie may have no predictions of its own.
        val node = lookupNode(prevWord)?.takeIf { it.hasBigrams }
            ?: prevWord.lowercase().takeIf { it != prevWord }?.let(::lookupNode)?.takeIf { it.hasBigrams }
            ?: return emptyList()
        val rawBigrams = readBigramsForNode(node.nodeRef)
        if (rawBigrams.isEmpty()) return emptyList()

        val resolved = ArrayList<Pair<String, Int>>(rawBigrams.size)
        for ((targetOff, bProb) in rawBigrams) {
            val word = resolveWordByNodeOffset(targetOff) ?: continue
            resolved.add(word to effectiveFrequency(word, (bProb + 1) * 16))
            if (resolved.size >= limit) break
        }
        return resolved
    }

    private fun lookupNode(word: String): TrieNode? {
        var groupRef = rootRef
        var idx = 0
        val len = word.length
        while (idx < len && groupRef >= 0) {
            val children = readChildren(groupRef)
            var matched: TrieNode? = null
            for (node in children) {
                val t = node.text
                if (t.isNotEmpty() && idx + t.length <= len && word.regionMatches(idx, t, 0, t.length)) {
                    matched = node
                    break
                }
            }
            if (matched == null) return null
            idx += matched.text.length
            if (idx == len) return matched
            groupRef = matched.childRef
        }
        return null
    }

    private fun readBigramsForNode(nodeRef: Int): List<Pair<Int, Int>> {
        var pos = nodeRef
        if (pos < 0 || pos >= bodyLength) return emptyList()
        val flags = ubyte(pos++)
        val addrType = flags and 0xC0
        val isMulti = (flags and 0x20) != 0
        val isTerminal = (flags and 0x10) != 0
        val hasShortcuts = (flags and 0x08) != 0
        val hasBigrams = (flags and 0x04) != 0
        if (!hasBigrams) return emptyList()

        if (isMulti) {
            while (pos < bodyLength) {
                val b = ubyte(pos++)
                if (b == TERMINATOR_CHAR) break
                if (b < 0x20) pos += 2
            }
        } else if (pos < bodyLength) {
            val b = ubyte(pos++)
            if (b != TERMINATOR_CHAR && b < 0x20) pos += 2
        }
        if (isTerminal) pos++
        pos += when (addrType) {
            0x40 -> 1
            0x80 -> 2
            0xC0 -> 3
            else -> 0
        }
        if (hasShortcuts && pos + 1 < bodyLength) {
            pos += (ubyte(pos) shl 8) or ubyte(pos + 1)
        }

        val out = ArrayList<Pair<Int, Int>>(6)
        while (pos < bodyLength) {
            val bf = ubyte(pos++)
            val bProb = bf and 0x0F
            val bAddrType = bf and 0x30
            val sign = if ((bf and 0x40) != 0) -1 else 1
            val hasMore = (bf and 0x80) != 0
            val bAddrPos = pos
            val rel = when (bAddrType) {
                0x10 -> ubyte(pos++)
                0x20 -> {
                    val v = (ubyte(pos) shl 8) or ubyte(pos + 1)
                    pos += 2
                    v
                }
                0x30 -> {
                    val v = (ubyte(pos) shl 16) or (ubyte(pos + 1) shl 8) or ubyte(pos + 2)
                    pos += 3
                    v
                }
                else -> 0
            }
            val target = bAddrPos + sign * rel
            if (target in 0 until bodyLength) {
                out.add(target to bProb)
            }
            if (!hasMore) break
        }
        return out
    }

    private fun resolveWordByNodeOffset(targetOff: Int): String? {
        var groupRef = rootRef
        val sb = StringBuilder(24)
        var depthGuard = 0
        while (groupRef >= 0 && depthGuard++ < 64) {
            val children = readChildren(groupRef)
            var bestChild: TrieNode? = null
            for (node in children) {
                if (node.nodeRef == targetOff) {
                    sb.append(node.text)
                    return sb.toString()
                }
                if (node.childRef in 0..targetOff) {
                    if (bestChild == null || node.childRef > bestChild.childRef) {
                        bestChild = node
                    }
                }
            }
            if (bestChild == null) return null
            sb.append(bestChild.text)
            groupRef = bestChild.childRef
        }
        return null
    }
}

/**
 * In-memory trie dictionary built from plain text frequency wordlists or AOSP `.combined` files.
 */
class TextWordlistDict private constructor(
    override val metadata: DictMetadata,
    private val groups: MutableList<List<TrieNode>>,
    private val wordFreqs: MutableMap<String, Int>,
    private val bigrams: Map<String, List<Pair<String, Int>>>,
) : TrieDictionary {

    override val rootRef: Int = 0

    // Append only the changed path and keep published child lists immutable.
    @Synchronized
    internal fun addWord(word: String, frequency: Int) {
        wordFreqs[word] = frequency
        var group = 0
        for ((i, ch) in word.withIndex()) {
            val nodes = groups[group]
            val idx = nodes.indexOfFirst { it.text[0] == ch }
            val old = nodes.getOrNull(idx) ?: TrieNode(ch.toString(), -1, -1, false, -1)
            val updated = when {
                i == word.lastIndex -> old.copy(frequency = frequency)
                old.childRef < 0 -> old.copy(childRef = groups.size).also { groups.add(emptyList()) }
                else -> old
            }
            if (updated !== old) {
                groups[group] = nodes.toMutableList().apply { if (idx < 0) add(updated) else set(idx, updated) }
            }
            group = updated.childRef
        }
    }

    // Existing readers may still hold a child reference, so never reuse detached groups.
    @Synchronized
    internal fun removeWord(word: String) {
        if (wordFreqs.remove(word) == null) return
        val path = IntArray(word.length)
        var group = rootRef
        for ((i, ch) in word.withIndex()) {
            path[i] = group
            group = groups[group].first { it.text[0] == ch }.childRef
        }
        for (i in word.indices.reversed()) {
            group = path[i]
            val children = groups[group].toMutableList()
            val index = children.indexOfFirst { it.text[0] == word[i] }
            val old = children[index]
            val updated = if (i == word.lastIndex) old.copy(frequency = -1) else old.copy(childRef = -1)
            if (updated.frequency >= 0 || updated.childRef >= 0) children[index] = updated
            else children.removeAt(index)
            groups[group] = children.ifEmpty { emptyList() }
            if (children.isNotEmpty()) break
        }
    }

    @Synchronized
    override fun readChildren(groupRef: Int): List<TrieNode> =
        if (groupRef in groups.indices) groups[groupRef] else emptyList()

    @Synchronized
    override fun lookupFrequency(word: String): Int =
        wordFreqs[word] ?: wordFreqs[word.lowercase()] ?: 0

    override fun predictNextWords(prevWord: String, limit: Int): List<Pair<String, Int>> =
        bigrams[prevWord.lowercase()]?.take(limit) ?: emptyList()

    companion object {
        fun parse(
            input: InputStream,
            locale: String,
            sourceName: String = "imported.txt",
        ): TextWordlistDict {
            val wordFreqs = LinkedHashMap<String, Int>()
            val bigramMap = HashMap<String, MutableList<Pair<String, Int>>>()
            var detectedLocale = locale.lowercase()
            var currentWordForBigram: String? = null

            try {
                BufferedReader(InputStreamReader(input, StandardCharsets.UTF_8)).use { reader ->
                    var lineNo = 0
                    while (true) {
                        val rawLine = reader.readLine() ?: break
                        lineNo++
                        val line = rawLine.trim().removePrefix("\uFEFF")
                        if (line.isEmpty() || line.startsWith("#")) continue

                        if (line.startsWith("dictionary=")) {
                            val parts = line.split(',')
                            for (p in parts) {
                                if (p.startsWith("locale=")) {
                                    detectedLocale = p.substringAfter('=').substringBefore('_').lowercase()
                                }
                            }
                            continue
                        }

                        if (line.startsWith("word=")) {
                            // AOSP .combined format: word=hello,f=150,...
                            val parts = line.split(',')
                            val word = parts.firstOrNull { it.startsWith("word=") }?.substringAfter('=')?.trim()
                            val freq = parts.firstOrNull { it.startsWith("f=") }?.substringAfter('=')?.toIntOrNull() ?: 100
                            if (!word.isNullOrEmpty()) {
                                val clamped = freq.coerceIn(1, 255)
                                wordFreqs[word] = maxOf(wordFreqs[word] ?: 0, clamped)
                                currentWordForBigram = word.lowercase()
                            }
                            continue
                        }

                        if (line.startsWith("bigram=")) {
                            val prev = currentWordForBigram ?: continue
                            val parts = line.split(',')
                            val next = parts.firstOrNull { it.startsWith("bigram=") }?.substringAfter('=')?.trim()
                            val freq = parts.firstOrNull { it.startsWith("f=") }?.substringAfter('=')?.toIntOrNull() ?: 64
                            if (!next.isNullOrEmpty()) {
                                bigramMap.getOrPut(prev) { ArrayList() }.add(next to freq.coerceIn(1, 255))
                            }
                            continue
                        }

                        // Plain wordlist: "word", "word 120", or "word\t120"
                        val split = line.split('\t', ' ', ';').filter { it.isNotEmpty() }
                        val word = split.firstOrNull() ?: continue
                        val freq = split.getOrNull(1)?.toIntOrNull()?.coerceIn(1, 255) ?: 100
                        wordFreqs[word] = maxOf(wordFreqs[word] ?: 0, freq)
                        currentWordForBigram = word.lowercase()
                    }
                }
            } catch (e: Exception) {
                throw AnjiException(AnjiErrorCode.DICT_TEXT_READ, "Failed to read wordlist $sourceName", e)
            }

            if (wordFreqs.isEmpty()) {
                throw AnjiException(AnjiErrorCode.DICT_TEXT_PARSE, "Wordlist $sourceName contains no words")
            }

            val sortedBigrams = bigramMap.mapValues { (_, list) ->
                list.sortedByDescending { it.second }.distinctBy { it.first.lowercase() }
            }
            return fromFrequencies(wordFreqs, detectedLocale, sourceName, sortedBigrams)
        }

        internal fun fromFrequencies(
            wordFreqs: Map<String, Int>,
            locale: String,
            sourceName: String,
            bigrams: Map<String, List<Pair<String, Int>>> = emptyMap(),
        ): TextWordlistDict {
            // Most groups contain a single letter. Allocate a lookup map only for broad branches.
            val groups = arrayListOf<MutableList<TrieNode>>(ArrayList(1))
            val wide = hashMapOf<Int, MutableMap<Char, Int>>()
            val labels = hashMapOf<Char, String>()
            for ((word, freq) in wordFreqs) {
                var group = 0
                for ((i, ch) in word.withIndex()) {
                    val nodes = groups[group]
                    val lookup = if (nodes.size < 12) null else wide.getOrPut(group) {
                        nodes.indices.associateByTo(hashMapOf()) { nodes[it].text[0] }
                    }
                    val index = if (lookup != null) lookup[ch] ?: -1 else nodes.indexOfFirst { it.text[0] == ch }
                    val old = nodes.getOrNull(index)
                    val frequency = if (i == word.lastIndex) freq else old?.frequency ?: -1
                    var child = old?.childRef ?: -1
                    if (i != word.lastIndex && child < 0) {
                        child = groups.size
                        groups.add(ArrayList(1))
                    }
                    if (old == null) {
                        lookup?.put(ch, nodes.size)
                        nodes.add(TrieNode(labels.getOrPut(ch) { ch.toString() }, frequency, child, false, -1))
                    } else if (old.childRef != child || old.frequency != frequency) {
                        nodes[index] = old.copy(frequency = frequency, childRef = child)
                    }
                    group = child
                }
            }

            return TextWordlistDict(
                metadata = DictMetadata(
                    locale = locale.ifBlank { "en" },
                    description = sourceName,
                    formatVersion = 1,
                    wordCountHint = wordFreqs.size,
                    sourceName = sourceName,
                ),
                groups = ArrayList<List<TrieNode>>(groups),
                wordFreqs = wordFreqs.toMutableMap(),
                bigrams = bigrams,
            )
        }
    }
}
