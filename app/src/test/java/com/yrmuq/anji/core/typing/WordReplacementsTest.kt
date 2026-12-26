package com.yrmuq.anji.core.typing

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WordReplacementsTest {

    private val rules = listOf(
        WordReplacementRule("1", "@@", "user@example.com"),
        WordReplacementRule("2", "адр", "ул. Ленина, д. 10"),
        WordReplacementRule("3", "omw", "On my way!"),
    )

    @Test
    fun matchesSymbolAndWordTriggersCaseInsensitivelyWithExactOutput() {
        val emailAtStart = WordReplacementMatcher.matchTokenBeforeCursor("@@", rules)
        assertEquals(WordReplacementMatch("@@", "user@example.com"), emailAtStart)

        val emailAfterText = WordReplacementMatcher.matchTokenBeforeCursor("Почта: @@", rules)
        assertEquals(WordReplacementMatch("@@", "user@example.com"), emailAfterText)

        val emailAfterNewline = WordReplacementMatcher.matchTokenBeforeCursor("Строка 1\n@@", rules)
        assertEquals(WordReplacementMatch("@@", "user@example.com"), emailAfterNewline)

        // Auto-capitalized trigger still matches and outputs exact configured replacement
        val capRu = WordReplacementMatcher.matchTokenBeforeCursor("Адр", rules)
        assertEquals(WordReplacementMatch("Адр", "ул. Ленина, д. 10"), capRu)

        val capEn = WordReplacementMatcher.matchTokenBeforeCursor("Hey OMW", rules)
        assertEquals(WordReplacementMatch("OMW", "On my way!"), capEn)
    }

    @Test
    fun ignoresPartialWordsTrailingWhitespaceAndSupportsFlushBackspaceUndo() {
        assertNull(WordReplacementMatcher.matchTokenBeforeCursor("test@@", rules))
        assertNull(WordReplacementMatcher.matchTokenBeforeCursor("адрес", rules))
        assertNull(WordReplacementMatcher.matchTokenBeforeCursor("@@ ", rules))
        assertNull(WordReplacementMatcher.matchTokenBeforeCursor("", rules))

        // Immediate Backspace after no-trailing-space replacement reverts cleanly to the trigger
        val undoState = LastAutoCorrection(
            originalTyped = "@@",
            committedWord = "user@example.com",
            trailingSeparator = "",
            locale = "ru",
        )
        val action = AutocorrectUndoTracker.resolveBackspace(undoState, "Почта: user@example.com")
        assertEquals(
            BackspaceUndoAction.RevertWord(
                committedLength = "user@example.com".length,
                originalTyped = "@@",
                locale = "ru",
            ),
            action,
        )
    }
}
