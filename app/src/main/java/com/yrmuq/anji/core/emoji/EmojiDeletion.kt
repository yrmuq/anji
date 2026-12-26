package com.yrmuq.anji.core.emoji

/** Offsets for Android editors use UTF-16 units. One step can cover many units. */
internal object EmojiDeletion {
    private const val JOINER = 0x200D
    private fun Int.flagLetter() = this in 0x1F1E6..0x1F1FF
    private fun Int.suffix() = this in 0xFE0E..0xFE0F || this in 0x1F3FB..0x1F3FF ||
        this == 0x20E3 || this in 0xE0020..0xE007F

    private fun previous(text: String, end: Int): Int {
        var pos = end
        fun pop(): Int {
            val cp = text.codePointBefore(pos)
            pos -= Character.charCount(cp)
            return cp
        }
        var cp = pop()
        if (cp.flagLetter()) {
            var start = pos
            while (start >= 2 && text.codePointBefore(start).flagLetter()) start -= 2
            if ((end - start) % 4 == 0) pos -= 2
            return pos
        }
        while (true) {
            while (pos > 0 && cp.suffix()) {
                val base = text.codePointBefore(pos)
                if (cp in 0x1F3FB..0x1F3FF && !isEmojiBase(base)) return pos
                if (cp in 0xE0020..0xE007F && base !in 0xE0020..0xE007F && base != 0x1F3F4) return pos
                cp = pop()
            }
            if (pos <= 1 || text.codePointBefore(pos) != JOINER || !isEmojiBase(cp)) return pos
            val join = pos
            pos--
            cp = pop()
            if (!cp.suffix() && !isEmojiBase(cp)) return join
        }
    }

    private fun isEmojiBase(cp: Int) = cp in 0x1F000..0x1FAFF || cp in 0x2300..0x2BFF ||
        cp == 0x2194 || cp == 0x2195 || cp == 0x3030 || cp == 0x3297 || cp == 0x3299

    fun offsets(text: String): IntArray {
        var pos = text.length
        val result = IntArray(pos + 1)
        var index = 0
        while (pos > 0) {
            pos = previous(text, pos)
            result[++index] = text.length - pos
        }
        return result.copyOf(index + 1)
    }

    fun units(text: String): Int = if (text.isEmpty()) 0 else text.length - previous(text, text.length)
}
