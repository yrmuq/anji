package com.yrmuq.anji.core.gesture

import kotlin.math.floor

/**
 * Character-by-character swipe-left deletion controller anchored on the Backspace key.
 * Dragging further left selects more characters before the cursor; sliding right shrinks
 * the selection back toward zero; releasing deletes the exact selected character count.
 */
class BackspaceSwipeController(
    private val activationSlopPx: Float = 24f,
    private val pixelsPerChar: Float = 28f,
) {
    private var anchorX: Float = 0f
    private var active: Boolean = false
    private var selectedCharCount: Int = 0
    private var maxAvailableChars: Int = Int.MAX_VALUE

    val isSwiping: Boolean get() = active
    val currentSelectionCount: Int get() = selectedCharCount

    fun onTouchDown(x: Float, availableCharsBeforeCursor: Int = Int.MAX_VALUE) {
        anchorX = x
        active = false
        selectedCharCount = 0
        maxAvailableChars = availableCharsBeforeCursor.coerceAtLeast(0)
    }

    /**
     * Updates selection count as the finger moves horizontally.
     * Returns the new character selection count if it changed, or null if unchanged.
     */
    fun onTouchMove(x: Float, available: (() -> Int)? = null): Int? {
        val dragLeftPx = anchorX - x
        if (!active) {
            if (dragLeftPx < activationSlopPx) return null
            if (available != null) maxAvailableChars = available().coerceAtLeast(0)
            active = true
        }
        val effectivePx = (dragLeftPx - activationSlopPx).coerceAtLeast(0f)
        val rawChars = if (dragLeftPx < activationSlopPx * 0.5f) {
            0
        } else {
            floor(effectivePx / pixelsPerChar.coerceAtLeast(1f)).toInt() + 1
        }
        val clamped = rawChars.coerceIn(0, maxAvailableChars)
        if (clamped == selectedCharCount) return null
        selectedCharCount = clamped
        return clamped
    }

    /**
     * Completes the gesture and returns the exact number of characters to delete
     * (0 if the gesture never entered swipe mode or was dragged back to zero).
     */
    fun onTouchUp(): Int {
        val count = if (active) selectedCharCount else 0
        reset()
        return count
    }

    fun reset() {
        active = false
        selectedCharCount = 0
    }
}
