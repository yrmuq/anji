package com.yrmuq.anji.ime

import android.content.Context
import android.view.MotionEvent
import android.view.animation.AccelerateDecelerateInterpolator
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.PagerSnapHelper
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.abs
import kotlin.math.roundToInt

/** Full-width emoji grids with one continuous slide even for distant tab taps. */
internal class EmojiPager(context: Context) : RecyclerView(context) {
    private val pages = object : LinearLayoutManager(context, HORIZONTAL, false) {
        override fun calculateExtraLayoutSpace(state: State, extraLayoutSpace: IntArray) {
            extraLayoutSpace.fill(width)
        }
    }
    private val easing = AccelerateDecelerateInterpolator()
    private var position = 0f
    private var dragStart = 0f
    private var downX = 0f
    private var downY = 0f
    val currentItem get() = position.roundToInt()
    var onProgress: (Float) -> Unit = {}
    var onSettled: () -> Unit = {}

    init {
        layoutManager = pages
        itemAnimator = null
        setScrollingTouchSlop(TOUCH_SLOP_PAGING)
        PagerSnapHelper().attachToRecyclerView(this)
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragStart = position
                downX = event.x
                downY = event.y
            }
            MotionEvent.ACTION_MOVE -> if (abs(event.y - downY) > abs(event.x - downX)) return false
        }
        return super.onInterceptTouchEvent(event)
    }

    override fun fling(velocityX: Int, velocityY: Int): Boolean {
        // A reversed drag can end a few pixels past its starting point.
        if (abs(position - dragStart) < 0.05f) return false
        return super.fling(velocityX, velocityY)
    }

    override fun onScrolled(dx: Int, dy: Int) {
        super.onScrolled(dx, dy)
        val page = getChildAt(0) ?: return
        val index = getChildAdapterPosition(page)
        if (width == 0 || index == NO_POSITION) return
        val distance = if (layoutDirection == LAYOUT_DIRECTION_RTL) page.right - width else -page.left
        position = index + distance.toFloat() / width
        onProgress(position)
    }

    override fun onScrollStateChanged(state: Int) {
        super.onScrollStateChanged(state)
        if (state == SCROLL_STATE_IDLE) onSettled()
    }

    fun setCurrentItem(index: Int, animate: Boolean) {
        if (!animate || width == 0) {
            stopScroll()
            position = index.toFloat()
            pages.scrollToPositionWithOffset(index, 0)
            return
        }
        val distance = index - position
        val direction = if (layoutDirection == LAYOUT_DIRECTION_RTL) -1 else 1
        val pixels = (distance * width * direction).roundToInt()
        val duration = 200 + (abs(distance) * 24).roundToInt().coerceAtMost(180)
        if (pixels == 0) stopScroll() else smoothScrollBy(pixels, 0, easing, duration)
    }
}
