package com.yrmuq.anji.core.typing

/** A bounded read of the editor. Positions in this snapshot are absolute. */
internal data class EditorWindow(
    val before: String,
    val selection: String,
    val after: String,
    val start: Int,
) {
    val end: Int get() = start + selection.length

    fun selects(from: Int, expected: String): Boolean = start == from && selection == expected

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
