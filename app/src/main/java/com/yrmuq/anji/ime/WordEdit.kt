package com.yrmuq.anji.ime

import android.view.inputmethod.InputConnection
import com.yrmuq.anji.core.typing.EditorWindow

internal enum class WordEdit { APPLIED, UNCHANGED, UNVERIFIED }

/** UNVERIFIED consumes the key so a fallback space cannot overwrite an outstanding selection. */
internal fun InputConnection.writeReplacement(
    window: EditorWindow,
    expected: String,
    replacement: String,
    composing: Boolean,
    isCurrent: () -> Boolean,
    readWindow: (Int) -> EditorWindow?,
): WordEdit {
    val from = window.start - expected.length
    if (!isCurrent() || expected.isEmpty() || from < 0 ||
        window.selection.isNotEmpty() || !window.before.endsWith(expected)) return WordEdit.UNVERIFIED

    // Keep an acknowledged composition intact. Web editors may defer selection until endBatchEdit.
    if (composing) return if (commitText(replacement, 1)) WordEdit.APPLIED else WordEdit.UNVERIFIED

    fun selected(): Boolean {
        val left = (window.before.length - expected.length).coerceAtLeast(1)
        readWindow(left)?.let {
            return it.selects(from, expected) && window.confirmsSelectedSuffix(expected, it.before, it.selection, it.after)
        }
        return window.confirmsSelectedSuffix(
            expected, getTextBeforeCursor(left, 0), getSelectedText(0), getTextAfterCursor(1, 0),
        )
    }

    var inBatch = beginBatchEdit()
    try {
        if (!setSelection(from, window.start)) {
            return if (isCurrent() && readWindow(window.before.length) == window) WordEdit.UNCHANGED else WordEdit.UNVERIFIED
        }
        var verified = selected()
        if (!verified && inBatch) {
            endBatchEdit()
            inBatch = false
            if (!isCurrent()) return WordEdit.UNVERIFIED
            verified = selected()
        }
        if (!isCurrent()) return WordEdit.UNVERIFIED
        if (verified && commitText(replacement, 1)) return WordEdit.APPLIED
        if (isCurrent() && setSelection(window.start, window.start) && readWindow(window.before.length) == window) {
            return WordEdit.UNCHANGED
        }
        return WordEdit.UNVERIFIED
    } finally {
        if (inBatch) endBatchEdit()
    }
}
