package com.yrmuq.anji.core.typing

import com.yrmuq.anji.core.layout.LanguagePack

/** Only resume a word the keyboard actually edited, at the end of that same word. */
internal data class EditedWord(val text: String, val end: Int) {
    fun matches(window: EditorWindow, pack: LanguagePack): Boolean {
        if (window.start != end || window.selection.isNotEmpty()) return false
        if (window.before.length == text.length && end > text.length) return false
        return capture(window.before, window.after, window.start, pack) == this
    }

    companion object {
        fun capture(before: String, after: String, cursor: Int, pack: LanguagePack): EditedWord? {
            val prefix = before.takeLastWhile(pack::isWordChar)
            val suffix = after.takeWhile(pack::isWordChar)
            val length = prefix.length + suffix.length
            if (length !in 2..SpatialBeamDecoder.MAX_WORD_LENGTH || cursor < before.length ||
                cursor > Int.MAX_VALUE - suffix.length ||
                TokenGuard.protectsWord(before, after, prefix.length, suffix.length)) return null
            val word = prefix + suffix
            if (!word.first().isLetter() || !word.last().isLetter()) return null
            return EditedWord(word, cursor + suffix.length)
        }
    }
}

/** Last selection and composing range reported by this editor session. */
internal data class EditorSelection(
    val start: Int = -1,
    val end: Int = -1,
    val composingStart: Int = -1,
    val composingEnd: Int = -1,
) {
    fun confirmsCursor(expected: Int): Boolean = start >= 0 && start == end && start == expected

    fun confirmsComposition(cursor: Int, length: Int): Boolean =
        length in 1..cursor && confirmsCursor(cursor) && composingStart == cursor - length && composingEnd == cursor

    fun relativeWindow(
        expected: Int, text: CharSequence?, from: Int, to: Int, left: Int, right: Int,
    ): EditorWindow? {
        if (!confirmsCursor(expected) || from != to || from !in 0..start) return null
        return EditorWindow.read(text, start - from, from, to, left, right)
    }

    // A clipped fragment is not necessarily at document offset zero.
    fun windowAtCursor(
        expected: Int, before: CharSequence?, selected: CharSequence?, after: CharSequence?,
    ): EditorWindow? {
        if (!confirmsCursor(expected) || !selected.isNullOrEmpty() || before == null || after == null ||
            before.length > start || after.length > Int.MAX_VALUE - end) return null
        return EditorWindow(before.toString(), "", after.toString(), start)
    }
}

/** A bounded read of the editor. Positions in this snapshot are absolute. */
internal data class EditorWindow(
    val before: String,
    val selection: String,
    val after: String,
    val start: Int,
) {
    val end: Int get() = start + selection.length

    fun selects(from: Int, expected: String): Boolean = start == from && selection == expected

    fun confirmsSelectedSuffix(
        expected: String, left: CharSequence?, selected: CharSequence?, right: CharSequence?,
    ): Boolean = selection.isEmpty() && before.endsWith(expected) &&
        selected?.toString() == expected && left?.toString() == before.dropLast(expected.length) &&
        right?.toString() == after

    fun matchesSwipe(origin: EditorWindow, units: Int): Boolean =
        units in 0..origin.before.length && end == origin.start &&
            selection == origin.before.takeLast(units) && before.endsWith(origin.before.dropLast(units)) &&
            after == origin.after

    companion object {
        fun read(
            text: CharSequence?, offset: Int, selectionStart: Int, selectionEnd: Int,
            left: Int, right: Int,
        ): EditorWindow? {
            if (text == null || offset < 0 || offset > Int.MAX_VALUE - text.length ||
                selectionStart !in 0..text.length || selectionEnd !in selectionStart..text.length) return null
            return EditorWindow(
                text.substring((selectionStart - left).coerceAtLeast(0), selectionStart),
                text.substring(selectionStart, selectionEnd),
                text.substring(selectionEnd, selectionEnd + minOf(right, text.length - selectionEnd)),
                offset + selectionStart,
            )
        }
    }
}
