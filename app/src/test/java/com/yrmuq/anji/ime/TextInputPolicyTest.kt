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
    fun messageFieldsStayCorrectableRegardlessOfLineCountOrSendButton() {
        for (type in listOf(restricted, multi)) {
            for (variation in listOf(
                InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE, InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE,
                InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT,
            )) {
                assertFalse(preferLiteralInput(type or variation, EditorInfo.IME_ACTION_NONE))
            }
            assertFalse(preferLiteralInput(type, EditorInfo.IME_ACTION_SEND or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING))
        }
        assertFalse(preferLiteralInput(plain, 0))
        assertFalse(preferLiteralInput(multi, EditorInfo.IME_ACTION_DONE))
        assertFalse(preferLiteralInput(multi, EditorInfo.IME_ACTION_NONE or EditorInfo.IME_FLAG_NO_ENTER_ACTION))
        assertFalse(preferLiteralInput(restricted or InputType.TYPE_TEXT_FLAG_IME_MULTI_LINE, 0))
        assertFalse(preferLiteralInput(restricted or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES, 0))
        assertFalse(preferLiteralInput(restricted or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT, 0))
        assertFalse(preferLiteralInput(multi or InputType.TYPE_TEXT_FLAG_AUTO_COMPLETE, 0))
    }

    @Test
    fun doNotTreatFiltersOrRestrictedFormFieldsAsMessages() {
        assertTrue(preferLiteralInput(restricted or InputType.TYPE_TEXT_VARIATION_FILTER, EditorInfo.IME_ACTION_SEND))
        assertTrue(preferLiteralInput(restricted or InputType.TYPE_TEXT_VARIATION_PERSON_NAME, EditorInfo.IME_ACTION_SEND))
        assertTrue(preferLiteralInput(restricted, 0))
        assertTrue(preferLiteralInput(multi, EditorInfo.IME_ACTION_SEARCH))
        assertTrue(preferLiteralInput(restricted, EditorInfo.IME_ACTION_SEARCH))
        assertTrue(preferLiteralInput(restricted, EditorInfo.IME_ACTION_NEXT))
        assertTrue(preferLiteralInput(restricted or InputType.TYPE_TEXT_FLAG_AUTO_COMPLETE, 0))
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
