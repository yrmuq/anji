package com.yrmuq.anji.ime

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.os.Bundle
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.customview.widget.ExploreByTouchHelper
import com.yrmuq.anji.R
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import androidx.core.content.ContextCompat
import com.yrmuq.anji.core.gesture.BackspaceSwipeController
import com.yrmuq.anji.core.layout.KeyAction
import com.yrmuq.anji.core.layout.KeyBounds
import com.yrmuq.anji.core.layout.KeySpec
import com.yrmuq.anji.core.layout.LayoutBuilder
import com.yrmuq.anji.core.layout.LayoutGeometry
import kotlin.math.abs

enum class ShiftState {
    OFF,
    ONCE,
    CAPS_LOCK,
}

enum class EnterKeyIcon {
    NEWLINE,
    SEARCH,
    GO,
    SEND,
    DONE,
    NEXT,
}

data class KeyboardPalette(
    val background: Int,
    val keyNormal: Int,
    val keyAction: Int,
    val keyAccent: Int,
    val keyAccentContent: Int,
    val keyPressed: Int,
    val keyText: Int,
    val keyHintText: Int,
    val popupBg: Int,
    val popupText: Int,
    val divider: Int,
) {
    companion object {
        val LIGHT = KeyboardPalette(
            background = Color.parseColor("#EFECEB"),
            keyNormal = Color.parseColor("#FFFFFF"),
            keyAction = Color.parseColor("#DDD5D3"),
            keyAccent = Color.parseColor("#F5D0CA"),
            keyAccentContent = Color.parseColor("#3B1F1B"),
            keyPressed = Color.parseColor("#CFC5C3"),
            keyText = Color.parseColor("#1D1716"),
            keyHintText = Color.parseColor("#6B5E5B"),
            popupBg = Color.parseColor("#3B312F"),
            popupText = Color.parseColor("#FFFFFF"),
            divider = Color.parseColor("#D5CCC9"),
        )

        val DARK = KeyboardPalette(
            background = Color.parseColor("#1F1918"),
            keyNormal = Color.parseColor("#332A28"),
            keyAction = Color.parseColor("#4D3E3B"),
            keyAccent = Color.parseColor("#F7D8D3"),
            keyAccentContent = Color.parseColor("#381E1A"),
            keyPressed = Color.parseColor("#5F4E4B"),
            keyText = Color.parseColor("#F5ECEA"),
            keyHintText = Color.parseColor("#B8AAA7"),
            popupBg = Color.parseColor("#5B4A47"),
            popupText = Color.parseColor("#FFFFFF"),
            divider = Color.parseColor("#352B29"),
        )

        fun resolve(context: Context, isDark: Boolean, dynamicColor: Boolean): KeyboardPalette {
            if (!dynamicColor || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                return if (isDark) DARK else LIGHT
            }
            fun c(resId: Int): Int = ContextCompat.getColor(context, resId)
            return if (isDark) {
                KeyboardPalette(
                    background = blend(c(android.R.color.system_neutral1_900), Color.BLACK, 0.22f),
                    keyNormal = blend(c(android.R.color.system_neutral1_800), c(android.R.color.system_neutral2_900), 0.35f),
                    keyAction = blend(c(android.R.color.system_neutral2_700), c(android.R.color.system_neutral2_800), 0.45f),
                    keyAccent = c(android.R.color.system_accent1_100),
                    keyAccentContent = c(android.R.color.system_accent1_900),
                    keyPressed = c(android.R.color.system_neutral2_600),
                    keyText = c(android.R.color.system_neutral1_50),
                    keyHintText = c(android.R.color.system_neutral2_300),
                    popupBg = c(android.R.color.system_neutral2_700),
                    popupText = c(android.R.color.system_neutral1_50),
                    divider = c(android.R.color.system_neutral2_800),
                )
            } else {
                KeyboardPalette(
                    background = c(android.R.color.system_neutral1_100),
                    keyNormal = c(android.R.color.system_neutral1_0),
                    keyAction = c(android.R.color.system_neutral2_200),
                    keyAccent = c(android.R.color.system_accent1_200),
                    keyAccentContent = c(android.R.color.system_accent1_900),
                    keyPressed = c(android.R.color.system_neutral2_300),
                    keyText = c(android.R.color.system_neutral1_900),
                    keyHintText = c(android.R.color.system_neutral2_600),
                    popupBg = c(android.R.color.system_accent1_700),
                    popupText = c(android.R.color.system_neutral1_0),
                    divider = c(android.R.color.system_neutral2_300),
                )
            }
        }

        private fun blend(a: Int, b: Int, ratio: Float): Int {
            val inv = 1f - ratio
            val r = (Color.red(a) * inv + Color.red(b) * ratio).toInt().coerceIn(0, 255)
            val g = (Color.green(a) * inv + Color.green(b) * ratio).toInt().coerceIn(0, 255)
            val bl = (Color.blue(a) * inv + Color.blue(b) * ratio).toInt().coerceIn(0, 255)
            return Color.rgb(r, g, bl)
        }
    }
}

class KeyboardCanvasView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    interface Listener {
        fun onKeyTap(spec: KeySpec, touchX: Float, touchY: Float, geometry: LayoutGeometry)
        fun onVirtualKeyTap(key: KeyBounds, geometry: LayoutGeometry) =
            onKeyTap(key.spec, key.centerX, key.centerY, geometry)
        fun onGlobeHold()
        fun onLongPressCharacter(output: String)
        fun onBackspaceRepeat(deleteWord: Boolean)
        fun onBackspaceSwipeAvailableChars(): Int
        fun onBackspaceSwipeSelectionChanged(charCount: Int)
        fun onBackspaceSwipeCommit(charCount: Int)
        fun onKeyFeedback(action: KeyAction, keyXRatio: Float)
    }

    var listener: Listener? = null
    var palette: KeyboardPalette = KeyboardPalette.DARK
        set(value) {
            field = value
            invalidate()
        }
    var shiftState: ShiftState = ShiftState.OFF
        set(value) {
            field = value
            keysHelper.invalidateRoot()
            invalidate()
        }
    var enterKeyIcon: EnterKeyIcon = EnterKeyIcon.NEWLINE
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }
    var spaceLanguageLabel: String = "Русский"
        set(value) {
            field = value
            invalidate()
        }

    private var rows: List<List<KeySpec>> = emptyList()
    var geometry: LayoutGeometry = LayoutGeometry(0f, 0f, emptyList())
        private set

    private fun keyLabel(spec: KeySpec): String {
        val label = when (spec.action) {
            KeyAction.CHARACTER -> return displayLabelFor(spec)
            KeyAction.BACKSPACE -> R.string.cd_backspace
            KeyAction.LANGUAGE_SWITCH -> R.string.cd_language
            KeyAction.SHIFT -> R.string.cd_shift
            KeyAction.ENTER -> R.string.cd_enter
            KeyAction.SPACE -> R.string.cd_space
            KeyAction.SYMBOLS, KeyAction.SYMBOLS_MORE -> R.string.cd_symbols
            KeyAction.LETTERS -> R.string.cd_letters
        }
        return context.getString(label)
    }

    private val alternatives = intArrayOf(R.id.key_alternative_1, R.id.key_alternative_2, R.id.key_alternative_3, R.id.key_alternative_4)
    private val keysHelper = object : ExploreByTouchHelper(this) {
        override fun getVirtualViewAt(x: Float, y: Float): Int {
            val hit = geometry.findKeyAt(x, y) ?: return INVALID_ID
            return geometry.keys.indexOf(hit)
        }

        override fun getVisibleVirtualViews(ids: MutableList<Int>) {
            geometry.keys.indices.forEach { ids.add(it) }
        }

        override fun onPopulateNodeForVirtualView(id: Int, info: AccessibilityNodeInfoCompat) {
            val key = geometry.keys.getOrNull(id)
            if (key == null) {
                info.contentDescription = ""
                info.setBoundsInParent(Rect())
                return
            }
            info.className = "android.widget.Button"
            info.contentDescription = keyLabel(key.spec)
            info.setBoundsInParent(Rect(key.left.toInt(), key.top.toInt(), key.right.toInt(), key.bottom.toInt()))
            info.isClickable = true
            info.addAction(AccessibilityNodeInfo.ACTION_CLICK)
            if (key.spec.action == KeyAction.LANGUAGE_SWITCH) {
                info.isLongClickable = true
                info.addAction(AccessibilityNodeInfoCompat.AccessibilityActionCompat(
                    AccessibilityNodeInfo.ACTION_LONG_CLICK, context.getString(R.string.cd_emoji),
                ))
            }
            key.spec.longPressChars.forEachIndexed { index, text ->
                info.addAction(AccessibilityNodeInfoCompat.AccessibilityActionCompat(
                    alternatives[index], applyShiftToDisplay(text),
                ))
            }
        }

        override fun onPerformActionForVirtualView(id: Int, action: Int, args: Bundle?): Boolean {
            val key = geometry.keys.getOrNull(id) ?: return false
            val sink = listener ?: return false
            when (action) {
                AccessibilityNodeInfo.ACTION_CLICK -> {
                    sink.onKeyFeedback(key.spec.action, key.centerX / width.coerceAtLeast(1))
                    sink.onVirtualKeyTap(key, geometry)
                    sendEventForVirtualView(id, AccessibilityEvent.TYPE_VIEW_CLICKED)
                }
                AccessibilityNodeInfo.ACTION_LONG_CLICK -> {
                    if (key.spec.action != KeyAction.LANGUAGE_SWITCH) return false
                    sink.onGlobeHold()
                }
                else -> {
                    val choice = key.spec.longPressChars.getOrNull(alternatives.indexOf(action)) ?: return false
                    sink.onLongPressCharacter(applyShiftToDisplay(choice))
                }
            }
            return true
        }
    }

    init {
        ViewCompat.setAccessibilityDelegate(this, keysHelper)
    }

    override fun dispatchHoverEvent(event: MotionEvent) = keysHelper.dispatchHoverEvent(event) || super.dispatchHoverEvent(event)

    override fun dispatchKeyEvent(event: KeyEvent) = keysHelper.dispatchKeyEvent(event) || super.dispatchKeyEvent(event)

    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) {
        super.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
        keysHelper.onFocusChanged(gainFocus, direction, previouslyFocusedRect)
    }

    private var pressedKey: KeyBounds? = null
    private var activePointerId: Int = MotionEvent.INVALID_POINTER_ID
    private var lastActiveX: Float = 0f
    private var lastActiveY: Float = 0f
    private var longPressChoices: List<String> = emptyList()
    private var selectedLongPressIdx: Int = 0
    private var longPressOriginKey: KeyBounds? = null
    private var downX: Float = 0f
    private var downY: Float = 0f

    private val density = resources.displayMetrics.density
    private val backspaceSwipe = BackspaceSwipeController(
        activationSlopPx = 20f * density,
        pixelsPerChar = 12f * density,
    )
    private var isBackspaceHold = false
    private var backspaceRepeatCount = 0

    private val handler = Handler(Looper.getMainLooper())
    private val longPressRunnable = Runnable {
        val key = pressedKey ?: return@Runnable
        if (key.spec.action == KeyAction.BACKSPACE) {
            if (!backspaceSwipe.isSwiping) {
                isBackspaceHold = true
                backspaceRepeatCount = 0
                backspaceRepeatRunnable.run()
            }
            return@Runnable
        }
        if (key.spec.action == KeyAction.LANGUAGE_SWITCH) {
            pressedKey = null
            activePointerId = MotionEvent.INVALID_POINTER_ID
            invalidate()
            listener?.onGlobeHold()
            return@Runnable
        }
        val alts = key.spec.longPressChars
        if (alts.isNotEmpty()) {
            longPressOriginKey = key
            longPressChoices = alts.map { applyShiftToDisplay(it) }
            selectedLongPressIdx = 0
            val xRatio = if (width > 0) (key.centerX / width.toFloat()).coerceIn(0f, 1f) else 0.5f
            listener?.onKeyFeedback(key.spec.action, xRatio)
            invalidate()
        }
    }

    private val backspaceRepeatRunnable = object : Runnable {
        override fun run() {
            if (!isBackspaceHold || backspaceSwipe.isSwiping) return
            backspaceRepeatCount++
            listener?.onBackspaceRepeat(deleteWord = backspaceRepeatCount > 8)
            val delay = if (backspaceRepeatCount > 8) 120L else 60L
            if (isBackspaceHold) handler.postDelayed(this, delay)
        }
    }

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val keyPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
    }
    private val iconStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val iconFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val popupPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rectF = RectF()
    private val iconPath = Path()

    fun setRows(newRows: List<List<KeySpec>>) {
        rows = newRows
        recomputeGeometry()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val measuredW = MeasureSpec.getSize(widthMeasureSpec).coerceAtLeast(1)
        val screenHeight = (resources.configuration.screenHeightDp * density).toInt()
        val desiredH = LayoutBuilder.gridHeight(measuredW, screenHeight)
        setMeasuredDimension(measuredW, resolveSize(desiredH, heightMeasureSpec))
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        recomputeGeometry()
    }

    private fun recomputeGeometry() {
        geometry = LayoutBuilder.computeGeometry(
            rows = rows,
            totalWidth = width.toFloat(),
            totalHeight = height.toFloat(),
        )
        keysHelper.invalidateRoot()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        bgPaint.color = palette.background
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

        val w = minOf(width.toFloat(), height / LayoutBuilder.GRID_HEIGHT_RATIO).coerceAtLeast(1f)
        val cornerRadius = w * LayoutBuilder.KEY_CORNER_RADIUS_RATIO

        for (kb in geometry.keys) {
            val isPressed = pressedKey == kb
            val isBottomPunct = kb.spec.action == KeyAction.CHARACTER && (kb.spec.output == "," || kb.spec.output == ".")
            val isTonalAction = isBottomPunct || (kb.spec.action != KeyAction.CHARACTER && kb.spec.action != KeyAction.SPACE)

            keyPaint.color = when {
                isPressed -> palette.keyPressed
                kb.spec.action == KeyAction.ENTER -> palette.keyAccent
                kb.spec.action == KeyAction.SHIFT && shiftState != ShiftState.OFF -> palette.keyAccent
                isTonalAction -> palette.keyAction
                else -> palette.keyNormal
            }

            // KeyBounds already account for exact outer margins and inter-key gaps.
            rectF.set(kb.left, kb.top, kb.right, kb.bottom)
            canvas.drawRoundRect(rectF, cornerRadius, cornerRadius, keyPaint)

            val cx = rectF.centerX()
            val cy = rectF.centerY()
            when (kb.spec.action) {
                KeyAction.SHIFT -> drawShiftIcon(canvas, cx, cy, w)
                KeyAction.BACKSPACE -> drawBackspaceIcon(canvas, cx, cy, w, palette.keyText)
                KeyAction.LANGUAGE_SWITCH -> drawGlobeIcon(canvas, cx, cy, w, palette.keyText)
                KeyAction.ENTER -> drawEnterIcon(canvas, cx, cy, w, palette.keyAccentContent)
                KeyAction.SPACE -> {
                    textPaint.color = palette.keyHintText
                    textPaint.textSize = w * 0.0365f
                    textPaint.typeface = Typeface.create("sans-serif", Typeface.NORMAL)
                    val ty = cy - (textPaint.descent() + textPaint.ascent()) * 0.5f
                    canvas.drawText(spaceLanguageLabel, cx, ty, textPaint)
                }
                else -> {
                    val label = displayLabelFor(kb.spec)
                    textPaint.color = palette.keyText
                    textPaint.textSize = when {
                        label.length > 2 -> w * 0.0375f
                        isBottomPunct -> w * 0.059f
                        else -> w * 0.059f
                    }
                    textPaint.typeface = Typeface.create("sans-serif", Typeface.NORMAL)
                    val ty = cy - (textPaint.descent() + textPaint.ascent()) * 0.5f
                    canvas.drawText(label, cx, ty, textPaint)
                }
            }
        }

        if (longPressChoices.isNotEmpty() && longPressOriginKey != null) {
            drawLongPressPopup(canvas, longPressOriginKey!!, longPressChoices, selectedLongPressIdx)
        }
    }

    private fun drawShiftIcon(canvas: Canvas, cx: Float, cy: Float, w: Float) {
        val color = if (shiftState != ShiftState.OFF) palette.keyAccentContent else palette.keyText
        val s = w * 0.0255f
        iconPath.reset()
        iconPath.moveTo(cx, cy - s * 0.92f)
        iconPath.lineTo(cx + s * 0.98f, cy + s * 0.08f)
        iconPath.lineTo(cx + s * 0.44f, cy + s * 0.08f)
        iconPath.lineTo(cx + s * 0.44f, cy + s * 0.80f)
        iconPath.lineTo(cx - s * 0.44f, cy + s * 0.80f)
        iconPath.lineTo(cx - s * 0.44f, cy + s * 0.08f)
        iconPath.lineTo(cx - s * 0.98f, cy + s * 0.08f)
        iconPath.close()

        if (shiftState == ShiftState.OFF) {
            iconStrokePaint.color = color
            iconStrokePaint.strokeWidth = w * 0.0052f
            canvas.drawPath(iconPath, iconStrokePaint)
        } else {
            iconFillPaint.color = color
            canvas.drawPath(iconPath, iconFillPaint)
            if (shiftState == ShiftState.CAPS_LOCK) {
                iconStrokePaint.color = color
                iconStrokePaint.strokeWidth = w * 0.0055f
                canvas.drawLine(cx - s * 0.55f, cy + s * 1.16f, cx + s * 0.55f, cy + s * 1.16f, iconStrokePaint)
            }
        }
    }

    private fun drawBackspaceIcon(canvas: Canvas, cx: Float, cy: Float, w: Float, color: Int) {
        val bw = w * 0.0305f
        val bh = w * 0.0205f
        iconStrokePaint.color = color
        iconStrokePaint.strokeWidth = w * 0.0048f

        iconPath.reset()
        iconPath.moveTo(cx - bw, cy)
        iconPath.lineTo(cx - bw * 0.42f, cy - bh)
        iconPath.lineTo(cx + bw * 0.92f, cy - bh)
        iconPath.lineTo(cx + bw * 0.92f, cy + bh)
        iconPath.lineTo(cx - bw * 0.42f, cy + bh)
        iconPath.close()
        canvas.drawPath(iconPath, iconStrokePaint)

        val xOff = bw * 0.22f
        val xr = w * 0.0096f
        canvas.drawLine(cx + xOff - xr, cy - xr, cx + xOff + xr, cy + xr, iconStrokePaint)
        canvas.drawLine(cx + xOff + xr, cy - xr, cx + xOff - xr, cy + xr, iconStrokePaint)
    }

    private fun drawGlobeIcon(canvas: Canvas, cx: Float, cy: Float, w: Float, color: Int) {
        val r = w * 0.0255f
        iconStrokePaint.color = color
        iconStrokePaint.strokeWidth = w * 0.0044f
        canvas.drawCircle(cx, cy, r, iconStrokePaint)
        rectF.set(cx - r * 0.48f, cy - r, cx + r * 0.48f, cy + r)
        canvas.drawOval(rectF, iconStrokePaint)
        canvas.drawLine(cx - r, cy, cx + r, cy, iconStrokePaint)
        canvas.drawLine(cx - r * 0.85f, cy - r * 0.45f, cx + r * 0.85f, cy - r * 0.45f, iconStrokePaint)
        canvas.drawLine(cx - r * 0.85f, cy + r * 0.45f, cx + r * 0.85f, cy + r * 0.45f, iconStrokePaint)
    }

    private fun drawEnterIcon(canvas: Canvas, cx: Float, cy: Float, w: Float, color: Int) {
        iconStrokePaint.color = color
        iconStrokePaint.strokeWidth = w * 0.0052f
        when (enterKeyIcon) {
            EnterKeyIcon.NEWLINE -> {
                val ew = w * 0.0245f
                val eh = w * 0.0155f
                iconPath.reset()
                iconPath.moveTo(cx + ew * 0.85f, cy - eh * 0.72f)
                iconPath.lineTo(cx + ew * 0.85f, cy + eh * 0.32f)
                iconPath.lineTo(cx - ew * 0.85f, cy + eh * 0.32f)
                canvas.drawPath(iconPath, iconStrokePaint)

                val ah = w * 0.0112f
                canvas.drawLine(cx - ew * 0.85f, cy + eh * 0.32f, cx - ew * 0.85f + ah, cy + eh * 0.32f - ah, iconStrokePaint)
                canvas.drawLine(cx - ew * 0.85f, cy + eh * 0.32f, cx - ew * 0.85f + ah, cy + eh * 0.32f + ah, iconStrokePaint)
            }
            EnterKeyIcon.SEARCH -> {
                val r = w * 0.0175f
                val ox = cx - r * 0.25f
                val oy = cy - r * 0.25f
                canvas.drawCircle(ox, oy, r, iconStrokePaint)
                canvas.drawLine(ox + r * 0.72f, oy + r * 0.72f, ox + r * 1.55f, oy + r * 1.55f, iconStrokePaint)
            }
            EnterKeyIcon.DONE -> {
                val s = w * 0.024f
                iconPath.reset()
                iconPath.moveTo(cx - s * 0.90f, cy + s * 0.05f)
                iconPath.lineTo(cx - s * 0.20f, cy + s * 0.72f)
                iconPath.lineTo(cx + s * 0.95f, cy - s * 0.62f)
                canvas.drawPath(iconPath, iconStrokePaint)
            }
            EnterKeyIcon.GO -> {
                val ew = w * 0.024f
                val ah = w * 0.012f
                canvas.drawLine(cx - ew * 0.85f, cy, cx + ew * 0.85f, cy, iconStrokePaint)
                canvas.drawLine(cx + ew * 0.85f, cy, cx + ew * 0.85f - ah, cy - ah, iconStrokePaint)
                canvas.drawLine(cx + ew * 0.85f, cy, cx + ew * 0.85f - ah, cy + ah, iconStrokePaint)
            }
            EnterKeyIcon.NEXT -> {
                val ew = w * 0.023f
                val ah = w * 0.011f
                canvas.drawLine(cx - ew * 0.90f, cy, cx + ew * 0.45f, cy, iconStrokePaint)
                canvas.drawLine(cx + ew * 0.45f, cy, cx + ew * 0.45f - ah, cy - ah, iconStrokePaint)
                canvas.drawLine(cx + ew * 0.45f, cy, cx + ew * 0.45f - ah, cy + ah, iconStrokePaint)
                canvas.drawLine(cx + ew * 0.92f, cy - ew * 0.55f, cx + ew * 0.92f, cy + ew * 0.55f, iconStrokePaint)
            }
            EnterKeyIcon.SEND -> {
                val s = w * 0.025f
                iconFillPaint.color = color
                iconPath.reset()
                iconPath.moveTo(cx - s * 0.90f, cy - s * 0.72f)
                iconPath.lineTo(cx + s * 0.98f, cy)
                iconPath.lineTo(cx - s * 0.90f, cy + s * 0.72f)
                iconPath.lineTo(cx - s * 0.52f, cy)
                iconPath.close()
                canvas.drawPath(iconPath, iconFillPaint)
            }
        }
    }

    private fun drawLongPressPopup(canvas: Canvas, origin: KeyBounds, choices: List<String>, selected: Int) {
        val cellW = 42f * density
        val cellH = 44f * density
        val totalW = cellW * choices.size
        val left = (origin.centerX - totalW * 0.5f)
            .coerceIn(4f * density, (width - totalW - 4f * density).coerceAtLeast(4f * density))
        val top = (origin.top - cellH - 6f * density).coerceAtLeast(2f * density)

        popupPaint.color = palette.popupBg
        rectF.set(left, top, left + totalW, top + cellH)
        canvas.drawRoundRect(rectF, 10f * density, 10f * density, popupPaint)

        choices.forEachIndexed { idx, label ->
            val cellLeft = left + idx * cellW
            if (idx == selected) {
                keyPaint.color = palette.keyAccent
                rectF.set(cellLeft + 3f * density, top + 3f * density, cellLeft + cellW - 3f * density, top + cellH - 3f * density)
                canvas.drawRoundRect(rectF, 7f * density, 7f * density, keyPaint)
            }
            textPaint.color = if (idx == selected) palette.keyAccentContent else palette.popupText
            textPaint.textSize = 19f * density
            val ty = top + cellH * 0.5f - (textPaint.descent() + textPaint.ascent()) * 0.5f
            canvas.drawText(label, cellLeft + cellW * 0.5f, ty, textPaint)
        }
    }

    private fun displayLabelFor(spec: KeySpec): String {
        return when (spec.action) {
            KeyAction.CHARACTER -> applyShiftToDisplay(spec.label)
            else -> spec.label
        }
    }

    private fun applyShiftToDisplay(text: String): String {
        if (shiftState == ShiftState.OFF) return text
        return text.uppercase()
    }

    override fun onDetachedFromWindow() {
        cancelActiveTouch()
        super.onDetachedFromWindow()
    }

    fun cancelActiveTouch() {
        cancelTimers()
        backspaceSwipe.reset()
        isBackspaceHold = false
        pressedKey = null
        activePointerId = MotionEvent.INVALID_POINTER_ID
        longPressChoices = emptyList()
        longPressOriginKey = null
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (activePointerId == MotionEvent.INVALID_POINTER_ID && event.actionMasked != MotionEvent.ACTION_DOWN) return true
        val actionIndex = event.actionIndex
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                startPointerTouch(event, actionIndex)
                return true
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                if (backspaceSwipe.isSwiping || isBackspaceHold || longPressChoices.isNotEmpty()) return true
                // Fast two-thumb typing: commit the previous finger's key immediately when the second thumb lands.
                val prevKey = pressedKey
                if (prevKey != null &&
                    prevKey.spec.action != KeyAction.BACKSPACE &&
                    longPressChoices.isEmpty()
                ) {
                    cancelTimers()
                    pressedKey = null
                    listener?.onKeyTap(prevKey.spec, lastActiveX, lastActiveY, geometry)
                } else if (prevKey != null && prevKey.spec.action == KeyAction.BACKSPACE && !backspaceSwipe.isSwiping && !isBackspaceHold) {
                    cancelTimers()
                    backspaceSwipe.reset()
                    pressedKey = null
                    listener?.onKeyTap(prevKey.spec, lastActiveX, lastActiveY, geometry)
                }
                startPointerTouch(event, actionIndex)
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                val ptrIdx = if (activePointerId != MotionEvent.INVALID_POINTER_ID) {
                    event.findPointerIndex(activePointerId)
                } else {
                    0
                }
                if (ptrIdx < 0) return true
                val x = event.getX(ptrIdx)
                val y = event.getY(ptrIdx)
                lastActiveX = x
                lastActiveY = y

                val key = pressedKey
                if (key != null && key.spec.action == KeyAction.BACKSPACE) {
                    if (isBackspaceHold) return true
                    val newCount = backspaceSwipe.onTouchMove(x) { listener?.onBackspaceSwipeAvailableChars() ?: 0 }
                    if (backspaceSwipe.isSwiping) {
                        cancelTimers()
                        isBackspaceHold = false
                        if (newCount != null) {
                            listener?.onBackspaceSwipeSelectionChanged(newCount)
                        }
                    }
                    return true
                }

                if (longPressChoices.isNotEmpty() && longPressOriginKey != null) {
                    val cellW = 42f * density
                    val totalW = cellW * longPressChoices.size
                    val left = (longPressOriginKey!!.centerX - totalW * 0.5f)
                        .coerceIn(4f * density, (width - totalW - 4f * density).coerceAtLeast(4f * density))
                    val idx = ((x - left) / cellW).toInt().coerceIn(0, longPressChoices.lastIndex)
                    if (idx != selectedLongPressIdx) {
                        selectedLongPressIdx = idx
                        invalidate()
                    }
                    return true
                }

                if (abs(x - downX) > 22f * density || abs(y - downY) > 22f * density) {
                    handler.removeCallbacks(longPressRunnable)
                    val movedKey = geometry.findKeyAt(x, y)
                    if (movedKey != pressedKey) {
                        pressedKey = movedKey
                        invalidate()
                    }
                }
                return true
            }

            MotionEvent.ACTION_POINTER_UP -> {
                val liftedId = event.getPointerId(actionIndex)
                if (liftedId == activePointerId) {
                    finishActivePointerTouch(event.getX(actionIndex), event.getY(actionIndex))
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                val liftedId = event.getPointerId(actionIndex)
                if (liftedId == activePointerId || activePointerId == MotionEvent.INVALID_POINTER_ID) {
                    finishActivePointerTouch(event.getX(actionIndex), event.getY(actionIndex))
                }
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                if (backspaceSwipe.isSwiping) listener?.onBackspaceSwipeCommit(0)
                cancelActiveTouch()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun startPointerTouch(event: MotionEvent, pointerIndex: Int) {
        val x = event.getX(pointerIndex)
        val y = event.getY(pointerIndex)
        cancelTimers()
        longPressChoices = emptyList()
        longPressOriginKey = null
        isBackspaceHold = false
        activePointerId = event.getPointerId(pointerIndex)
        downX = x
        downY = y
        lastActiveX = x
        lastActiveY = y

        val key = geometry.findKeyAt(x, y)
        pressedKey = key
        if (key != null) {
            val xRatio = if (width > 0) (key.centerX / width.toFloat()).coerceIn(0f, 1f) else 0.5f
            listener?.onKeyFeedback(key.spec.action, xRatio)
            if (key.spec.action == KeyAction.BACKSPACE) {
                backspaceSwipe.onTouchDown(x)
                handler.postDelayed(longPressRunnable, 380L)
            } else if (key.spec.action == KeyAction.LANGUAGE_SWITCH || key.spec.longPressChars.isNotEmpty()) {
                handler.postDelayed(longPressRunnable, 340L)
            }
        }
        invalidate()
    }

    private fun finishActivePointerTouch(x: Float, y: Float) {
        cancelTimers()
        val key = pressedKey
        pressedKey = null
        activePointerId = MotionEvent.INVALID_POINTER_ID

        if (key != null && key.spec.action == KeyAction.BACKSPACE) {
            if (backspaceSwipe.isSwiping) {
                listener?.onBackspaceSwipeCommit(backspaceSwipe.onTouchUp())
            } else if (!isBackspaceHold) {
                backspaceSwipe.reset()
                listener?.onKeyTap(key.spec, x, y, geometry)
            } else {
                backspaceSwipe.reset()
            }
            isBackspaceHold = false
            invalidate()
            return
        }

        if (longPressChoices.isNotEmpty()) {
            val chosen = longPressChoices.getOrNull(selectedLongPressIdx)
            longPressChoices = emptyList()
            longPressOriginKey = null
            if (chosen != null) {
                listener?.onLongPressCharacter(chosen)
            }
            invalidate()
            return
        }

        if (key != null) {
            listener?.onKeyTap(key.spec, x, y, geometry)
        }
        invalidate()
    }

    private fun cancelTimers() {
        handler.removeCallbacks(longPressRunnable)
        handler.removeCallbacks(backspaceRepeatRunnable)
    }
}
