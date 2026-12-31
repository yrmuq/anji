package com.yrmuq.anji.ime

import android.text.InputType
import android.view.inputmethod.EditorInfo

/** Some chat editors disable platform suggestions even for ordinary prose. */
internal fun preferLiteralInput(type: Int, imeOptions: Int): Boolean {
    if (type and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT) return true
    val variation = type and InputType.TYPE_MASK_VARIATION
    when (variation) {
        InputType.TYPE_TEXT_VARIATION_URI, InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS,
        InputType.TYPE_TEXT_VARIATION_WEB_EMAIL_ADDRESS, InputType.TYPE_TEXT_VARIATION_PASSWORD,
        InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD, InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD -> return true
    }
    if (type and InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS == 0) return false
    return when (variation) {
        InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT, InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE,
        InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE -> false
        InputType.TYPE_TEXT_VARIATION_NORMAL -> {
            // Chat apps often draw their own Send button and leave the keyboard action unset.
            val action = imeOptions and EditorInfo.IME_MASK_ACTION
            val prose = InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_IME_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
            when (action) {
                EditorInfo.IME_ACTION_SEND -> false
                EditorInfo.IME_ACTION_NEXT, EditorInfo.IME_ACTION_PREVIOUS, EditorInfo.IME_ACTION_SEARCH -> true
                else -> type and prose == 0
            }
        }
        else -> true
    }
}
