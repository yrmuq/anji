package com.yrmuq.anji.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.yrmuq.anji.R
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import androidx.core.content.ContextCompat
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Exact design tokens from ui-design.html, with light-mode mirror and optional Material You tinting.
 */
data class AnjiUiPalette(
    val bg: Int,
    val surface: Int,
    val surface2: Int,
    val text: Int,
    val muted: Int,
    val border: Int,
    val borderStrong: Int,
    val accent: Int,
    val accentSoft: Int,
    val accentFg: Int,
    val danger: Int,
    val dangerFg: Int,
    val success: Int,
    val warning: Int,
    val isDark: Boolean,
) {
    companion object {
        val DARK_FIXED = AnjiUiPalette(
            bg = Color.parseColor("#14161C"),
            surface = Color.parseColor("#1B1E26"),
            surface2 = Color.parseColor("#242936"),
            text = Color.parseColor("#EEF1F7"),
            muted = Color.parseColor("#939BB0"),
            border = withAlpha(Color.WHITE, 0.12f),
            borderStrong = withAlpha(Color.WHITE, 0.24f),
            accent = Color.parseColor("#7AA2FF"),
            accentSoft = withAlpha(Color.parseColor("#7AA2FF"), 0.16f),
            accentFg = Color.parseColor("#0B1020"),
            danger = Color.parseColor("#FF6B7A"),
            dangerFg = Color.parseColor("#2A070C"),
            success = Color.parseColor("#2ECC71"),
            warning = Color.parseColor("#F5B82E"),
            isDark = true,
        )

        val LIGHT_FIXED = AnjiUiPalette(
            bg = Color.parseColor("#F2F4F9"),
            surface = Color.parseColor("#FFFFFF"),
            surface2 = Color.parseColor("#E8ECF5"),
            text = Color.parseColor("#151822"),
            muted = Color.parseColor("#5D667D"),
            border = withAlpha(Color.parseColor("#151822"), 0.10f),
            borderStrong = withAlpha(Color.parseColor("#151822"), 0.22f),
            accent = Color.parseColor("#3B6EF6"),
            accentSoft = withAlpha(Color.parseColor("#3B6EF6"), 0.14f),
            accentFg = Color.parseColor("#FFFFFF"),
            danger = Color.parseColor("#E5485B"),
            dangerFg = Color.parseColor("#FFFFFF"),
            success = Color.parseColor("#24A85B"),
            warning = Color.parseColor("#E5A31A"),
            isDark = false,
        )

        fun resolve(context: Context, isDark: Boolean, dynamicColor: Boolean): AnjiUiPalette {
            if (!dynamicColor || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                return if (isDark) DARK_FIXED else LIGHT_FIXED
            }
            fun c(resId: Int): Int = ContextCompat.getColor(context, resId)
            return if (isDark) {
                val accent = c(android.R.color.system_accent1_200)
                val accentFg = c(android.R.color.system_accent1_900)
                val bg = blend(c(android.R.color.system_neutral1_900), Color.BLACK, 0.24f)
                val surface = c(android.R.color.system_neutral1_900)
                val surface2 = blend(c(android.R.color.system_neutral2_800), c(android.R.color.system_neutral1_800), 0.45f)
                AnjiUiPalette(
                    bg = bg,
                    surface = surface,
                    surface2 = surface2,
                    text = c(android.R.color.system_neutral1_50),
                    muted = c(android.R.color.system_neutral2_300),
                    border = withAlpha(Color.WHITE, 0.12f),
                    borderStrong = withAlpha(Color.WHITE, 0.24f),
                    accent = accent,
                    accentSoft = withAlpha(accent, 0.16f),
                    accentFg = accentFg,
                    danger = Color.parseColor("#FF6B7A"),
                    dangerFg = Color.parseColor("#2A070C"),
                    success = Color.parseColor("#2ECC71"),
                    warning = Color.parseColor("#F5B82E"),
                    isDark = true,
                )
            } else {
                val accent = c(android.R.color.system_accent1_600)
                val accentFg = c(android.R.color.system_neutral1_0)
                val text = c(android.R.color.system_neutral1_900)
                AnjiUiPalette(
                    bg = c(android.R.color.system_neutral1_50),
                    surface = c(android.R.color.system_neutral1_0),
                    surface2 = c(android.R.color.system_neutral2_100),
                    text = text,
                    muted = c(android.R.color.system_neutral2_600),
                    border = withAlpha(text, 0.10f),
                    borderStrong = withAlpha(text, 0.22f),
                    accent = accent,
                    accentSoft = withAlpha(accent, 0.15f),
                    accentFg = accentFg,
                    danger = Color.parseColor("#E5485B"),
                    dangerFg = Color.parseColor("#FFFFFF"),
                    success = Color.parseColor("#24A85B"),
                    warning = Color.parseColor("#E5A31A"),
                    isDark = false,
                )
            }
        }

        fun withAlpha(color: Int, alphaFraction: Float): Int {
            val a = (alphaFraction.coerceIn(0f, 1f) * 255f).roundToInt()
            return Color.argb(a, Color.red(color), Color.green(color), Color.blue(color))
        }

        fun blend(a: Int, b: Int, ratio: Float): Int {
            val inv = 1f - ratio
            val r = (Color.red(a) * inv + Color.red(b) * ratio).roundToInt().coerceIn(0, 255)
            val g = (Color.green(a) * inv + Color.green(b) * ratio).roundToInt().coerceIn(0, 255)
            val bl = (Color.blue(a) * inv + Color.blue(b) * ratio).roundToInt().coerceIn(0, 255)
            return Color.rgb(r, g, bl)
        }
    }
}

enum class PillButtonVariant {
    PRIMARY,
    SECONDARY,
    DANGER,
}

enum class VersionBadgeState {
    UNKNOWN,
    UP_TO_DATE,
    UPDATE_AVAILABLE,
}

private fun View.dpF(value: Float): Float = value * resources.displayMetrics.density
private fun View.dpI(value: Float): Int = (value * resources.displayMetrics.density).roundToInt()

/**
 * Pill Switch matching ui-design.html (4.12):
 * 46x26dp capsule, hollow outlined OFF + muted 18dp thumb, solid accent ON + 20dp accent-fg thumb,
 * with liquid stretchy glide animation (stretching to 28dp & 0.91 scaleY mid-transition).
 */
class AnjiPillSwitch(
    context: Context,
    private val palette: AnjiUiPalette,
    initialChecked: Boolean,
    private val onCheckedChange: (Boolean) -> Unit,
) : View(context) {

    var isChecked: Boolean = initialChecked
        private set

    private var progress: Float = if (initialChecked) 1f else 0f
    private var stretchFactor: Float = 0f
    private var animator: ValueAnimator? = null

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rectF = RectF()
    private val glideInterpolator = PathInterpolator(0.22f, 1f, 0.36f, 1f)

    init {
        isClickable = true
        isFocusable = true
        setOnClickListener { toggle() }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(dpI(46f), dpI(26f))
    }

    fun toggle() {
        setChecked(!isChecked, animate = true, notify = true)
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = "android.widget.Switch"
        info.isCheckable = true
        @Suppress("DEPRECATION")
        info.isChecked = isChecked
    }

    override fun onInitializeAccessibilityEvent(event: AccessibilityEvent) {
        super.onInitializeAccessibilityEvent(event)
        event.className = "android.widget.Switch"
        event.isChecked = isChecked
    }

    fun setChecked(checked: Boolean, animate: Boolean = false, notify: Boolean = false) {
        if (isChecked == checked && !animate) return
        isChecked = checked
        sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
        animator?.cancel()
        val target = if (checked) 1f else 0f
        if (!animate) {
            progress = target
            stretchFactor = 0f
            invalidate()
        } else {
            val start = progress
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 320L
                interpolator = glideInterpolator
                addUpdateListener { anim ->
                    val t = anim.animatedValue as Float
                    progress = start + (target - start) * t
                    // Liquid stretch peaks near t=0.32 and settles cleanly back to 0
                    stretchFactor = if (t < 0.38f) {
                        (t / 0.38f)
                    } else {
                        ((1f - t) / 0.62f).coerceAtLeast(0f)
                    }
                    invalidate()
                }
                start()
            }
        }
        if (notify) onCheckedChange(checked)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val strokeW = dpF(2f)
        val halfStroke = strokeW * 0.5f
        val radius = h * 0.5f

        // Track fill fades in with accent as progress approaches 1
        if (progress > 0.01f) {
            trackPaint.color = AnjiUiPalette.withAlpha(palette.accent, progress)
            rectF.set(0f, 0f, w, h)
            canvas.drawRoundRect(rectF, radius, radius, trackPaint)
        }

        // Track border transitions from borderStrong to accent
        strokePaint.strokeWidth = strokeW
        strokePaint.color = blendArgb(palette.borderStrong, palette.accent, progress)
        rectF.set(halfStroke, halfStroke, w - halfStroke, h - halfStroke)
        canvas.drawRoundRect(rectF, radius - halfStroke, radius - halfStroke, strokePaint)

        // Liquid stretchy thumb
        val restSize = dpF(18f + 2f * progress)
        val thumbW = restSize + (dpF(28f) - restSize) * stretchFactor
        val thumbH = restSize * (1f - 0.09f * stretchFactor)
        val minLeft = dpF(4f)
        val maxLeft = w - dpF(3f) - thumbW
        val left = minLeft + (maxLeft - minLeft) * progress
        val top = (h - thumbH) * 0.5f

        thumbPaint.color = blendArgb(palette.muted, palette.accentFg, progress)
        rectF.set(left, top, left + thumbW, top + thumbH)
        canvas.drawRoundRect(rectF, thumbH * 0.5f, thumbH * 0.5f, thumbPaint)
    }

    private fun blendArgb(c1: Int, c2: Int, t: Float): Int {
        val clamped = t.coerceIn(0f, 1f)
        val inv = 1f - clamped
        val a = (Color.alpha(c1) * inv + Color.alpha(c2) * clamped).roundToInt()
        val r = (Color.red(c1) * inv + Color.red(c2) * clamped).roundToInt()
        val g = (Color.green(c1) * inv + Color.green(c2) * clamped).roundToInt()
        val b = (Color.blue(c1) * inv + Color.blue(c2) * clamped).roundToInt()
        return Color.argb(a, r, g, b)
    }
}

/**
 * Capsule Slider matching ui-design.html (3.1.1):
 * 26dp capsule track + filled accent pill (min 24dp) + 18dp inner ball (70% alpha)
 * that stretches horizontally to 23.5x16dp while dragging right and scales track Y to 1.06 while dragging.
 * Scroll-safe: tapping the track does nothing; value changes ONLY when grabbing the circle and dragging horizontally.
 */
class AnjiCapsuleSlider(
    context: Context,
    private val palette: AnjiUiPalette,
    label: String,
    initialPercent: Int,
    private val minPercent: Int = 0,
    private val onChanged: (Int, (Int) -> Unit) -> Unit,
    private val onReleasePreview: (Int) -> Unit,
) : LinearLayout(context) {

    private var valuePercent: Int = initialPercent.coerceIn(minPercent, 100)
    private val valueLabel: TextView
    private val trackView: SliderTrackView

    init {
        orientation = VERTICAL
        setPadding(0, dpI(4f), 0, dpI(8f))

        val metaRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dpI(4f)
            }
        }
        metaRow.addView(TextView(context).apply {
            text = label
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.muted)
            layoutParams = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        })
        valueLabel = TextView(context).apply {
            text = context.getString(R.string.percent_value, valuePercent)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(palette.text)
        }
        metaRow.addView(valueLabel)
        addView(metaRow)

        trackView = SliderTrackView(context).apply {
            isFocusable = true
            contentDescription = label
        }
        addView(
            trackView,
            LayoutParams(LayoutParams.MATCH_PARENT, dpI(38f)),
        )
    }

    private inner class SliderTrackView(context: Context) : View(context) {
        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
        private var thumbArmed = false
        private var isDragging = false
        private var downX = 0f
        private var downY = 0f
        private var dragStretch = 0f
        private var trackScale = 1f
        private var stretchAnim: ValueAnimator? = null
        private var scaleAnim: ValueAnimator? = null
        private val releaseStretchRunnable = Runnable { animateStretch(0f) }

        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val ballPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val rectF = RectF()
        private val ease = PathInterpolator(0.22f, 1f, 0.36f, 1f)

        override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
            super.onInitializeAccessibilityNodeInfo(info)
            info.className = "android.widget.SeekBar"
            info.isScrollable = true
            @Suppress("DEPRECATION")
            info.rangeInfo = AccessibilityNodeInfo.RangeInfo.obtain(
                AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_INT, minPercent.toFloat(), 100f, valuePercent.toFloat(),
            )
            info.addAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS)
            if (valuePercent < 100) info.addAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)
            if (valuePercent > minPercent) info.addAction(AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
        }

        override fun performAccessibilityAction(action: Int, arguments: Bundle?): Boolean = when (action) {
            AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> step(valuePercent + 1)
            AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> step(valuePercent - 1)
            AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id ->
                arguments?.getFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, Float.NaN)
                    ?.takeIf { it.isFinite() }?.let { step(it.roundToInt()) } ?: false
            else -> super.performAccessibilityAction(action, arguments)
        }

        override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_PLUS -> step(valuePercent + 1)
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MINUS -> step(valuePercent - 1)
            else -> super.onKeyDown(keyCode, event)
        }

        private fun commitValue() {
            val attempted = valuePercent
            onChanged(attempted) { previous ->
                if (!isDragging && valuePercent == attempted) {
                    valuePercent = previous.coerceIn(minPercent, 100)
                    valueLabel.text = context.getString(R.string.percent_value, valuePercent)
                    invalidate()
                    sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_SELECTED)
                }
            }
        }

        private fun step(next: Int): Boolean {
            val value = next.coerceIn(minPercent, 100)
            if (value == valuePercent) return false
            valuePercent = value
            valueLabel.text = context.getString(R.string.percent_value, value)
            commitValue()
            onReleasePreview(value)
            invalidate()
            sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_SELECTED)
            return true
        }

        private fun normalizedFraction(): Float {
            val span = (100 - minPercent).coerceAtLeast(1)
            return ((valuePercent - minPercent).toFloat() / span.toFloat()).coerceIn(0f, 1f)
        }

        private fun currentBallCenterX(viewWidth: Float): Float {
            val minFill = dpF(24f)
            val fillW = (minFill + (viewWidth - minFill) * normalizedFraction()).coerceIn(minFill, viewWidth)
            return (fillW - dpF(12f)).coerceIn(dpF(12f), (viewWidth - dpF(12f)).coerceAtLeast(dpF(12f)))
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val ballCx = currentBallCenterX(width.toFloat().coerceAtLeast(1f))
                    // Only arm drag when the user touches directly on/near the thumb circle; ignore bar taps.
                    if (abs(event.x - ballCx) > dpF(26f)) {
                        thumbArmed = false
                        isDragging = false
                        return false
                    }
                    thumbArmed = true
                    isDragging = false
                    downX = event.x
                    downY = event.y
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!thumbArmed) return false
                    val dx = event.x - downX
                    val dy = event.y - downY
                    if (!isDragging) {
                        if (abs(dy) > touchSlop && abs(dy) >= abs(dx)) {
                            // User is scrolling vertically; release control cleanly without changing value.
                            thumbArmed = false
                            parent?.requestDisallowInterceptTouchEvent(false)
                            return false
                        }
                        if (abs(dx) > touchSlop && abs(dx) > abs(dy) * 1.3f) {
                            isDragging = true
                            parent?.requestDisallowInterceptTouchEvent(true)
                            animateScale(1.06f)
                        } else {
                            return true
                        }
                    }
                    updateFromX(event.x)
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val wasDragging = isDragging
                    thumbArmed = false
                    isDragging = false
                    parent?.requestDisallowInterceptTouchEvent(false)
                    removeCallbacks(releaseStretchRunnable)
                    animateStretch(0f)
                    animateScale(1f)
                    if (wasDragging) {
                        commitValue()
                        if (event.actionMasked == MotionEvent.ACTION_UP) onReleasePreview(valuePercent)
                    }
                    return wasDragging
                }
            }
            return super.onTouchEvent(event)
        }

        private fun updateFromX(x: Float) {
            val w = width.toFloat().coerceAtLeast(1f)
            val usable = (w - dpF(24f)).coerceAtLeast(1f)
            val fraction = ((x - dpF(12f)) / usable).coerceIn(0f, 1f)
            val span = (100 - minPercent).coerceAtLeast(1)
            val pct = (minPercent + (fraction * span).roundToInt()).coerceIn(minPercent, 100)
            if (pct != valuePercent) {
                if (pct > valuePercent) {
                    animateStretch(1f)
                    removeCallbacks(releaseStretchRunnable)
                    postDelayed(releaseStretchRunnable, 180L)
                } else {
                    removeCallbacks(releaseStretchRunnable)
                    animateStretch(0f)
                }
                valuePercent = pct
                valueLabel.text = context.getString(R.string.percent_value, valuePercent)
                invalidate()
            }
        }

        private fun animateStretch(target: Float) {
            stretchAnim?.cancel()
            stretchAnim = ValueAnimator.ofFloat(dragStretch, target).apply {
                duration = 190L
                interpolator = ease
                addUpdateListener {
                    dragStretch = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }

        private fun animateScale(target: Float) {
            scaleAnim?.cancel()
            scaleAnim = ValueAnimator.ofFloat(trackScale, target).apply {
                duration = 150L
                addUpdateListener {
                    trackScale = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            val trackH = dpF(26f) * trackScale
            val top = (h - trackH) * 0.5f
            val bottom = top + trackH
            val radius = trackH * 0.5f
            val borderW = dpF(1f)

            // Outer capsule track
            trackPaint.color = palette.surface2
            rectF.set(0f, top, w, bottom)
            canvas.drawRoundRect(rectF, radius, radius, trackPaint)

            // Fill capsule: 24dp + (w - 24dp) * fraction
            val minFill = dpF(24f)
            val fillW = (minFill + (w - minFill) * normalizedFraction()).coerceIn(minFill, w)
            fillPaint.color = palette.accent
            rectF.set(0f, top, fillW, bottom)
            canvas.drawRoundRect(rectF, radius, radius, fillPaint)

            // Inner ball (18x18 at rest, 23.5x16 when dragging right, 70% accent-fg)
            val ballW = dpF(18f + 5.5f * dragStretch)
            val ballH = dpF(18f - 2.0f * dragStretch)
            val ballRight = (fillW - dpF(3f)).coerceAtLeast(ballW + dpF(3f))
            val ballLeft = (ballRight - ballW).coerceAtLeast(dpF(3f))
            val ballTop = (h - ballH) * 0.5f
            ballPaint.color = AnjiUiPalette.withAlpha(palette.accentFg, 0.70f)
            rectF.set(ballLeft, ballTop, ballLeft + ballW, ballTop + ballH)
            canvas.drawRoundRect(rectF, ballH * 0.5f, ballH * 0.5f, ballPaint)

            // Subtle border stroke
            borderPaint.strokeWidth = borderW
            borderPaint.color = palette.border
            rectF.set(borderW * 0.5f, top + borderW * 0.5f, w - borderW * 0.5f, bottom - borderW * 0.5f)
            canvas.drawRoundRect(rectF, radius, radius, borderPaint)
        }
    }
}

/**
 * Soft Pill Compact Dropdown Menu matching ui-design.html (6.1):
 * Auto-width capsule trigger, rotating chevron, floating 24dp rounded popover with 999dp pill items.
 */
class AnjiPillDropdown(
    context: Context,
    private val palette: AnjiUiPalette,
    private val options: List<String>,
    initialIndex: Int,
    private val onSelected: (Int) -> Unit,
) : LinearLayout(context) {

    var selectedIndex: Int = initialIndex.coerceIn(0, (options.size - 1).coerceAtLeast(0))
        private set

    private var isOpen = false
    private val valueText: TextView
    private val chevronView: ChevronIconView
    private var popup: PopupWindow? = null

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        isClickable = true
        isFocusable = true
        minimumHeight = dpI(40f)
        setPadding(dpI(16f), dpI(9f), dpI(14f), dpI(9f))

        valueText = TextView(context).apply {
            text = options.getOrElse(selectedIndex) { "" }
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            maxLines = 1
        }
        addView(valueText, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginEnd = dpI(10f)
        })

        chevronView = ChevronIconView(context)
        addView(chevronView, LayoutParams(dpI(16f), dpI(16f)))

        updateTriggerVisual()
        setOnClickListener {
            if (isOpen) popup?.dismiss() else showMenuPopup()
        }
    }

    fun showSelection(index: Int) {
        selectedIndex = index
        valueText.text = options[index]
    }

    private fun updateTriggerVisual() {
        val bg = GradientDrawable().apply {
            cornerRadius = dpF(999f)
            if (isOpen) {
                setColor(palette.accentSoft)
                setStroke(dpI(1.5f), palette.accent)
            } else {
                setColor(palette.surface2)
                setStroke(dpI(1.5f), Color.TRANSPARENT)
            }
        }
        background = bg
        val fg = if (isOpen) palette.accent else palette.text
        valueText.setTextColor(fg)
        chevronView.iconColor = fg
        chevronView.animate().rotation(if (isOpen) 180f else 0f).setDuration(180L).start()
    }

    private fun showMenuPopup() {
        val container = LinearLayout(context).apply {
            orientation = VERTICAL
            val p = dpI(7f)
            setPadding(p, p, p, p)
            background = GradientDrawable().apply {
                setColor(palette.surface)
                cornerRadius = dpF(24f)
                setStroke(dpI(1f), palette.border)
            }
        }

        options.forEachIndexed { idx, label ->
            val selected = idx == selectedIndex
            val opt = TextView(context).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                typeface = if (selected) Typeface.DEFAULT_BOLD else Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(if (selected) palette.accentFg else palette.text)
                setPadding(dpI(15f), dpI(10f), dpI(15f), dpI(10f))
                background = GradientDrawable().apply {
                    cornerRadius = dpF(999f)
                    setColor(if (selected) palette.accent else Color.TRANSPARENT)
                }
                layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    if (idx > 0) topMargin = dpI(2f)
                }
                setOnClickListener {
                    if (idx != selectedIndex) {
                        showSelection(idx)
                        onSelected(idx)
                    }
                    popup?.dismiss()
                }
            }
            container.addView(opt)
        }

        val pw = PopupWindow(
            container,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            true,
        ).apply {
            elevation = dpF(14f)
            isOutsideTouchable = true
            setOnDismissListener {
                isOpen = false
                updateTriggerVisual()
            }
        }
        popup = pw
        isOpen = true
        updateTriggerVisual()
        container.measure(
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
            MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED),
        )
        pw.width = maxOf(container.measuredWidth, width)
        pw.showAsDropDown(this, 0, dpI(8f))
    }

    private class ChevronIconView(context: Context) : View(context) {
        var iconColor: Int = Color.WHITE
            set(value) {
                field = value
                invalidate()
            }
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val path = Path()

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            paint.color = iconColor
            paint.strokeWidth = dpF(2.0f)
            path.reset()
            path.moveTo(w * 0.25f, h * 0.38f)
            path.lineTo(w * 0.50f, h * 0.64f)
            path.lineTo(w * 0.75f, h * 0.38f)
            canvas.drawPath(path, paint)
        }
    }
}

/**
 * Crisp vector Back button (pill outline + rounded left arrow) matching ui-design.html.
 */
class AnjiBackButton(
    context: Context,
    private val palette: AnjiUiPalette,
    onClick: () -> Unit,
) : View(context) {

    private var pressed = false
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val rectF = RectF()
    private val path = Path()

    init {
        isClickable = true
        isFocusable = true
        setOnTouchListener { v, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    pressed = true
                    v.animate().scaleX(0.95f).scaleY(0.95f).setDuration(90L).start()
                    invalidate()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    pressed = false
                    v.animate().scaleX(1f).scaleY(1f).setDuration(120L).start()
                    invalidate()
                }
            }
            false
        }
        setOnClickListener { onClick() }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(dpI(44f), dpI(40f))
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        val stroke = dpF(1.5f)
        val radius = h * 0.5f

        bgPaint.color = if (pressed) palette.surface2 else palette.surface
        rectF.set(0f, 0f, w, h)
        canvas.drawRoundRect(rectF, radius, radius, bgPaint)

        borderPaint.color = palette.borderStrong
        borderPaint.strokeWidth = stroke
        rectF.set(stroke * 0.5f, stroke * 0.5f, w - stroke * 0.5f, h - stroke * 0.5f)
        canvas.drawRoundRect(rectF, radius, radius, borderPaint)

        // Clean left arrow (←)
        val cx = w * 0.5f
        val cy = h * 0.5f
        val arm = dpF(6.5f)
        arrowPaint.color = palette.text
        arrowPaint.strokeWidth = dpF(2.1f)
        canvas.drawLine(cx - arm, cy, cx + arm, cy, arrowPaint)
        path.reset()
        path.moveTo(cx - arm + dpF(5.2f), cy - dpF(5.2f))
        path.lineTo(cx - arm, cy)
        path.lineTo(cx - arm + dpF(5.2f), cy + dpF(5.2f))
        canvas.drawPath(path, arrowPaint)
    }
}

/**
 * Green circle + checkmark (up to date) or yellow circle + 'i' (update available).
 */
class AnjiVersionBadgeView(
    context: Context,
    private val palette: AnjiUiPalette,
    initialState: VersionBadgeState = VersionBadgeState.UP_TO_DATE,
) : View(context) {

    var badgeState: VersionBadgeState = initialState
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    private val circlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val path = Path()

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val sz = dpI(22f)
        setMeasuredDimension(sz, sz)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width * 0.5f
        val cy = height * 0.5f
        val r = (minOf(width, height) * 0.5f) - dpF(0.5f)

        when (badgeState) {
            VersionBadgeState.UNKNOWN -> {
                strokePaint.color = palette.muted
                strokePaint.strokeWidth = dpF(2f)
                canvas.drawCircle(cx, cy, r - dpF(1f), strokePaint)
                canvas.drawLine(cx - r * 0.35f, cy, cx + r * 0.35f, cy, strokePaint)
            }
            VersionBadgeState.UP_TO_DATE -> {
                circlePaint.color = palette.success
                canvas.drawCircle(cx, cy, r, circlePaint)
                strokePaint.color = Color.WHITE
                strokePaint.strokeWidth = dpF(2.1f)
                path.reset()
                path.moveTo(cx - r * 0.42f, cy + r * 0.04f)
                path.lineTo(cx - r * 0.10f, cy + r * 0.36f)
                path.lineTo(cx + r * 0.44f, cy - r * 0.30f)
                canvas.drawPath(path, strokePaint)
            }
            VersionBadgeState.UPDATE_AVAILABLE -> {
                circlePaint.color = palette.warning
                canvas.drawCircle(cx, cy, r, circlePaint)
                val ink = Color.parseColor("#1D1604")
                fillPaint.color = ink
                strokePaint.color = ink
                strokePaint.strokeWidth = dpF(2.1f)
                canvas.drawCircle(cx, cy - r * 0.36f, dpF(1.3f), fillPaint)
                canvas.drawLine(cx, cy - r * 0.05f, cx, cy + r * 0.42f, strokePaint)
            }
        }
    }
}

/**
 * Factory helpers matching ui-design.html cards, pill buttons, and pill text inputs.
 */
object AnjiUiComponents {

    fun makeCard(
        context: Context,
        palette: AnjiUiPalette,
        heading: String? = null,
        populate: (LinearLayout) -> Unit,
    ): LinearLayout {
        val d = context.resources.displayMetrics.density
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (16f * d).roundToInt()
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                setColor(palette.surface)
                cornerRadius = 18f * d
                setStroke((1f * d).roundToInt().coerceAtLeast(1), palette.border)
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = (14f * d).roundToInt() }
        }
        if (!heading.isNullOrBlank()) {
            card.addView(TextView(context).apply {
                text = heading
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(palette.muted)
                setPadding(0, 0, 0, (12f * d).roundToInt())
            })
        }
        populate(card)
        return card
    }

    fun makePillButton(
        context: Context,
        palette: AnjiUiPalette,
        label: String,
        variant: PillButtonVariant,
        onClick: () -> Unit,
    ): TextView {
        val d = context.resources.displayMetrics.density
        val normalBg = GradientDrawable().apply {
            cornerRadius = 999f * d
            when (variant) {
                PillButtonVariant.PRIMARY -> setColor(palette.accent)
                PillButtonVariant.SECONDARY -> {
                    setColor(Color.TRANSPARENT)
                    setStroke((1.5f * d).roundToInt().coerceAtLeast(1), palette.borderStrong)
                }
                PillButtonVariant.DANGER -> setColor(palette.danger)
            }
        }
        val pressedBg = GradientDrawable().apply {
            cornerRadius = 999f * d
            when (variant) {
                PillButtonVariant.PRIMARY -> setColor(palette.accent)
                PillButtonVariant.SECONDARY -> {
                    setColor(palette.surface2)
                    setStroke((1.5f * d).roundToInt().coerceAtLeast(1), palette.borderStrong)
                }
                PillButtonVariant.DANGER -> setColor(palette.danger)
            }
        }
        return TextView(context).apply {
            text = label
            gravity = Gravity.CENTER
            maxLines = 1
            minimumHeight = (40f * d).roundToInt()
            setPadding((16f * d).roundToInt(), (9f * d).roundToInt(), (16f * d).roundToInt(), (9f * d).roundToInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(
                when (variant) {
                    PillButtonVariant.PRIMARY -> palette.accentFg
                    PillButtonVariant.SECONDARY -> palette.text
                    PillButtonVariant.DANGER -> palette.dangerFg
                }
            )
            background = normalBg
            isClickable = true
            isFocusable = true
            setOnTouchListener { v, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        v.animate().scaleX(0.96f).scaleY(0.96f).setDuration(90L).start()
                        v.background = pressedBg
                        if (variant != PillButtonVariant.SECONDARY) v.alpha = 0.88f
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        v.animate().scaleX(1f).scaleY(1f).setDuration(120L).start()
                        v.background = normalBg
                        v.alpha = 1f
                    }
                }
                false
            }
            setOnClickListener { onClick() }
        }
    }

    fun makePillInput(
        context: Context,
        palette: AnjiUiPalette,
        hintText: String,
        initialText: String = "",
        multiline: Boolean = false,
        inputTypeFlags: Int = InputType.TYPE_CLASS_TEXT,
    ): EditText {
        val d = context.resources.displayMetrics.density
        val radius = if (multiline) 18f * d else 999f * d
        fun makeBg(focused: Boolean): GradientDrawable = GradientDrawable().apply {
            cornerRadius = radius
            setColor(if (focused) palette.accentSoft else palette.surface2)
            setStroke(
                (1.5f * d).roundToInt().coerceAtLeast(1),
                if (focused) palette.accent else palette.borderStrong,
            )
        }
        return EditText(context).apply {
            hint = hintText
            setText(initialText)
            inputType = if (multiline) {
                inputTypeFlags or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            } else {
                inputTypeFlags
            }
            if (multiline) {
                minLines = 3
                maxLines = 6
                gravity = Gravity.TOP or Gravity.START
            } else {
                isSingleLine = true
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
            }
            minimumHeight = (40f * d).roundToInt()
            setPadding((16f * d).roundToInt(), (9f * d).roundToInt(), (16f * d).roundToInt(), (9f * d).roundToInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.text)
            setHintTextColor(palette.muted)
            background = makeBg(false)
            setOnFocusChangeListener { _, hasFocus ->
                background = makeBg(hasFocus)
            }
        }
    }
}
