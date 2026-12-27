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
    fun replacementRequiresTwoBoundariesAndNoSelection() {
        fun match(text: String, cursor: Int, end: Int = cursor, offset: Int = 0): String? {
            val window = requireNotNull(EditorWindow.read(text, offset, cursor, end, 4, 1))
            return WordReplacementMatcher.matchAtCursor(window, rules)?.replacement
        }
        assertEquals("user@example.com", match("@@", 2))
        assertEquals("On my way!", match("go omw next", 6))
        assertEquals("On my way!", match(" OMW", 4, offset = 19))
        assertNull(match("omword", 3))
        assertNull(match("omw text", 3, 5))
        assertNull(match("omw", 3, offset = 10))
        assertNull(match("test@@", 6))
        assertNull(match("@@example", 2))
    }

    @Test
    fun editorReadRejectsMissingTextInvalidPositionsAndDifferentSelections() {
        assertNull(EditorWindow.read(null, 0, 0, 0, 1, 1))
        assertNull(EditorWindow.read("abc", -1, 0, 0, 1, 1))
        assertNull(EditorWindow.read("abc", 0, 4, 4, 1, 1))
        assertNull(EditorWindow.read("abc", Int.MAX_VALUE, 2, 2, 1, 1))
        val origin = requireNotNull(EditorWindow.read("абвгд", 30, 4, 4, 4, 1))
        val selection = requireNotNull(EditorWindow.read("абвгд", 30, 2, 4, 4, 1))
        assertEquals(34, origin.start)
        assertEquals(true, selection.selects(32, "вг"))
        assertEquals(true, selection.matchesSwipe(origin, 2))
        assertEquals(true, origin.matchesSwipe(origin, 0))
        assertEquals(false, selection.copy(selection = "аа").matchesSwipe(origin, 2))
        assertEquals(false, selection.copy(start = 4).matchesSwipe(origin, 2))
        assertEquals(false, selection.copy(after = "е").matchesSwipe(origin, 2))
        assertEquals(false, selection.matchesSwipe(origin, 1))
    }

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
