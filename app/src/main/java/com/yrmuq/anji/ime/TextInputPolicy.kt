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
    if (variation == InputType.TYPE_TEXT_VARIATION_WEB_EDIT_TEXT) return false
    if (type and InputType.TYPE_TEXT_FLAG_MULTI_LINE == 0) return true
    return when (variation) {
        InputType.TYPE_TEXT_VARIATION_SHORT_MESSAGE, InputType.TYPE_TEXT_VARIATION_LONG_MESSAGE -> false
        InputType.TYPE_TEXT_VARIATION_NORMAL -> imeOptions and EditorInfo.IME_MASK_ACTION != EditorInfo.IME_ACTION_SEND
        else -> true
    }
}
