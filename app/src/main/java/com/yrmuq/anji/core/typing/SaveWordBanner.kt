package com.yrmuq.anji.core.typing

import com.yrmuq.anji.core.layout.LanguagePack

internal enum class SaveWordTrigger {
    TYPING, DELETION, SPACE, UNDO, CURSOR;

    val delayMs: Long get() = if (this == TYPING || this == DELETION) 500L else 0L
}

internal object SaveWordBanner {
    const val CONTEXT = 128

    fun wordAtCursor(before: String, after: String, pack: LanguagePack, trigger: SaveWordTrigger): String? {
        var end = before.length
        var right = 0
        // At the start of a tapped word prefer that word. Space and deletion look back instead.
        if (trigger == SaveWordTrigger.CURSOR || before.lastOrNull()?.let(pack::isWordChar) == true) {
            while (right < after.length && pack.isWordChar(after[right])) right++
        }
        if (trigger == SaveWordTrigger.CURSOR && right == 0 && after.firstOrNull().isTokenChar()) return null
        if (right == 0) {
            if (end > 0 && before[end - 1] == ' ') end--
            while (end > 0 && TokenGuard.isPunctuation(before[end - 1])) end--
        }
        var start = end
        while (start > 0 && pack.isWordChar(before[start - 1])) start--

        // Never save one side of a clipped word or a mixed-language identifier.
        if ((start == 0 && before.length >= CONTEXT) || right >= CONTEXT) return null
        if (before.getOrNull(start - 1).isTokenChar()) return null
        if (end == before.length && after.getOrNull(right).isTokenChar()) return null
        if (TokenGuard.isAddressAtCursor(before.substring(0, end), if (end == before.length) after else "")) return null
        val word = (before.substring(start, end) + after.substring(0, right)).trim('-', '\'')
        return word.takeIf { it.length in 2..SpatialBeamDecoder.MAX_WORD_LENGTH && it.any(Char::isLetter) }
    }

    private fun Char?.isTokenChar() = this != null && (isLetterOrDigit() || this == '_')
}

/** Editor acknowledgements of keyboard edits must not turn a delayed banner into an instant one. */
internal class SaveWordCursor {
    var position = -1
        private set
    private val pending = ArrayDeque<Int>()

    fun reset(cursor: Int) {
        position = cursor
        pending.clear()
    }

    fun expectEdit(delta: Int) {
        if (position < 0) return
        position = (position + delta).coerceAtLeast(0)
        // Some editors never send selection updates.
        if (pending.size >= 32) pending.removeFirst()
        pending.addLast(position)
    }

    fun isKeyboardMove(cursor: Int): Boolean {
        val index = pending.indexOf(cursor)
        if (index < 0) {
            reset(cursor)
            return false
        }
        repeat(index + 1) { pending.removeFirst() }
        return true
    }
}


internal object TokenGuard {
    private const val PUNCTUATION = ".,!?;:…»”’()[]{}<>\""

    fun isPunctuation(ch: Char) = ch in PUNCTUATION
    fun startsAddress(separator: Char) = separator.isDigit() || separator in "@#_/:\\"

    // Read the same line before the whole word, including any prefix restored after an edit.
    fun followsNumber(before: String, prefixLength: Int = 0): Boolean {
        var i = before.length - prefixLength - 1
        while (i >= 0 && before[i].isWhitespace() && before[i] != '\n' && before[i] != '\r') i--
        return i >= 0 && before[i].isDigit()
    }

    fun allowsSingleLetter(before: String, after: String): Boolean =
        before.lastOrNull()?.isLetterOrDigit() != true && after.firstOrNull()?.isLetterOrDigit() != true &&
            !followsNumber(before)

    fun isAddressAtCursor(before: String, after: String): Boolean {
        val tail = after.takeWhile { !it.isWhitespace() }.trimEnd('.', ':', '!', '?', '…', ',', ';')
        return isAddress(before + tail)
    }

    // Letters in a different layout are part of the same token, not separators.
    fun protectsWord(before: String, after: String, prefixLength: Int, suffixLength: Int): Boolean =
        before.getOrNull(before.length - prefixLength - 1)?.isLetterOrDigit() == true ||
            after.getOrNull(suffixLength)?.isLetterOrDigit() == true || isAddressAtCursor(before, after)

    fun isAddress(before: String): Boolean {
        val token = before.takeLastWhile { !it.isWhitespace() }
        return token.any(::startsAddress) ||
            token.indices.any { i -> token[i] == '.' && i > 0 && token[i - 1].isLetterOrDigit() }
    }
}
