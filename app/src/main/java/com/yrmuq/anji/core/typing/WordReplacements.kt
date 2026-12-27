package com.yrmuq.anji.core.typing

data class WordReplacementRule(
    val id: String,
    val trigger: String,
    val replacement: String,
)

data class WordReplacementMatch(
    val matchedTrigger: String,
    val replacement: String,
)

object WordReplacementMatcher {
    internal fun matchAtCursor(window: EditorWindow, rules: List<WordReplacementRule>): WordReplacementMatch? {
        if (window.selection.isNotEmpty() || window.after.firstOrNull()?.isWhitespace() == false) return null
        val match = matchTokenBeforeCursor(window.before, rules) ?: return null
        if (window.start > window.before.length && match.matchedTrigger.length == window.before.length) return null
        return match
    }

    /**
     * Matches the contiguous non-whitespace token immediately before the cursor against
     * user-defined replacement rules (case-insensitive trigger match, exact replacement output).
     */
    fun matchTokenBeforeCursor(
        textBeforeCursor: String,
        rules: List<WordReplacementRule>,
    ): WordReplacementMatch? {
        if (textBeforeCursor.isEmpty() || rules.isEmpty()) return null
        if (textBeforeCursor.last().isWhitespace()) return null

        var start = textBeforeCursor.length
        while (start > 0 && !textBeforeCursor[start - 1].isWhitespace()) {
            start--
        }
        val token = textBeforeCursor.substring(start)
        if (token.isEmpty()) return null

        for (rule in rules) {
            val trigger = rule.trigger.trim()
            if (trigger.isEmpty() || rule.replacement.isEmpty()) continue
            if (token.equals(trigger, ignoreCase = true)) {
                return WordReplacementMatch(
                    matchedTrigger = token,
                    replacement = rule.replacement,
                )
            }
        }
        return null
    }
}
