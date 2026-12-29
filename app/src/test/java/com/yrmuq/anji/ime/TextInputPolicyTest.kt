package com.yrmuq.anji.ime

import android.text.InputType
import android.view.inputmethod.EditorInfo
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TextInputPolicyTest {
    private val plain = InputType.TYPE_CLASS_TEXT
    private val restricted = plain or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
    private val multi = restricted or InputType.TYPE_TEXT_FLAG_MULTI_LINE

    @Test
    fun chatEditorsCanCorrectTextWithoutEnablingAllNoSuggestionsFields() {
        assertFalse(preferLiteralInput(plain, 0))
        assertFalse(preferLiteralInput(restricted or InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT, 0))
        assertFalse(preferLiteralInput(multi or InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE, 0))
        assertFalse(preferLiteralInput(multi or InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE, 0))
        assertFalse(preferLiteralInput(multi, EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING))
        assertTrue(preferLiteralInput(multi, EditorInfo.IME_ACTION_DONE))
        assertTrue(preferLiteralInput(restricted, EditorInfo.IME_ACTION_SEND))
    }

    @Test
    fun chatFlagsNeverRelaxPasswordAddressOrNonTextFields() {
        for (variation in listOf(
            InputType.TYPE_TEXT_VARIATION_PASSWORD, InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD,
            InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD, InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS,
            InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_URI,
        )) {
            assertTrue(preferLiteralInput(plain or variation, 0))
            assertTrue(preferLiteralInput(multi or variation, EditorInfo.IME_ACTION_SEND))
        }
        assertTrue(preferLiteralInput(InputType.TYPE_CLASS_NUMBER, EditorInfo.IME_ACTION_SEND))
        assertTrue(preferLiteralInput(InputType.TYPE_CLASS_PHONE, EditorInfo.IME_ACTION_SEND))
    }
}
