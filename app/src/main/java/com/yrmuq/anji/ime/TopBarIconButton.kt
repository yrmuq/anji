package com.yrmuq.anji.ime

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

enum class TopBarIcon {
    CHEVRON_RIGHT,
    PASTE,
    SETTINGS,
    SELECT_ALL,
    COPY,
    DEEPSEEK,
}

/**
 * Crisp vector icon button for the IME top bar, matching KeyboardCanvasView's stroke weight and rounded corners.
 */
class TopBarIconButton(
    context: Context,
    var icon: TopBarIcon,
) : View(context) {

    var backgroundColorValue: Int = 0
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }
    var iconColorValue: Int = 0xFFFFFFFF.toInt()
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }
    var cornerRadiusPx: Float = 14f
        set(value) {
            field = value
            invalidate()
        }
    var flipHorizontally: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }
    var isBusy: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                alpha = if (value) 0.5f else 1.0f
                invalidate()
            }
        }

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rectF = RectF()
    private val path = Path()

    init {
        isClickable = true
        isFocusable = true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        bgPaint.color = backgroundColorValue
        rectF.set(0f, 0f, w, h)
        canvas.drawRoundRect(rectF, cornerRadiusPx, cornerRadiusPx, bgPaint)

        val size = min(w, h)
        val cx = w * 0.5f
        val cy = h * 0.5f
        strokePaint.color = iconColorValue
        strokePaint.strokeWidth = (size * 0.068f).coerceAtLeast(2.2f)
        fillPaint.color = iconColorValue

        canvas.save()
        if (flipHorizontally) {
            canvas.scale(-1f, 1f, cx, cy)
        }
        when (icon) {
            TopBarIcon.CHEVRON_RIGHT -> drawChevron(canvas, cx, cy, size * 0.20f)
            TopBarIcon.PASTE -> drawPaste(canvas, cx, cy, size * 0.27f)
            TopBarIcon.SETTINGS -> drawSettingsGear(canvas, cx, cy, size * 0.28f)
            TopBarIcon.SELECT_ALL -> drawSelectAll(canvas, cx, cy, size * 0.25f)
            TopBarIcon.COPY -> drawCopy(canvas, cx, cy, size * 0.25f)
            TopBarIcon.DEEPSEEK -> drawSparkle(canvas, cx, cy, size * 0.27f)
        }
        canvas.restore()
    }

    private fun drawChevron(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        path.reset()
        path.moveTo(cx - r * 0.35f, cy - r * 0.85f)
        path.lineTo(cx + r * 0.55f, cy)
        path.lineTo(cx - r * 0.35f, cy + r * 0.85f)
        canvas.drawPath(path, strokePaint)
    }

    private fun drawPaste(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        val bw = r * 0.78f
        val bh = r * 0.94f
        val rad = r * 0.22f
        // Clipboard body
        rectF.set(cx - bw, cy - bh * 0.72f, cx + bw, cy + bh)
        canvas.drawRoundRect(rectF, rad, rad, strokePaint)
        // Top clip handle
        rectF.set(cx - bw * 0.48f, cy - bh * 1.02f, cx + bw * 0.48f, cy - bh * 0.44f)
        canvas.drawRoundRect(rectF, rad * 0.65f, rad * 0.65f, bgPaint)
        canvas.drawRoundRect(rectF, rad * 0.65f, rad * 0.65f, strokePaint)
        // Subtle content line inside clipboard
        canvas.drawLine(cx - bw * 0.45f, cy + bh * 0.12f, cx + bw * 0.45f, cy + bh * 0.12f, strokePaint)
        canvas.drawLine(cx - bw * 0.45f, cy + bh * 0.52f, cx + bw * 0.20f, cy + bh * 0.52f, strokePaint)
    }

    private fun drawSettingsGear(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        val teeth = 6
        val rOuter = r * 1.06f
        val rBody = r * 0.74f
        val rHole = r * 0.37f
        val halfBase = Math.toRadians(15.5)
        val halfTop = Math.toRadians(9.5)
        val step = 2.0 * PI / teeth

        fun px(radius: Float, angle: Double): Float = cx + (radius * cos(angle)).toFloat()
        fun py(radius: Float, angle: Double): Float = cy + (radius * sin(angle)).toFloat()

        path.reset()
        path.fillType = Path.FillType.EVEN_ODD
        for (i in 0 until teeth) {
            val center = -PI / 2.0 + i * step
            val baseL = center - halfBase
            val topL = center - halfTop
            val topR = center + halfTop
            val baseR = center + halfBase
            val valleyMid = center + step * 0.5
            val nextBaseL = center + step - halfBase

            if (i == 0) {
                path.moveTo(px(rBody, baseL), py(rBody, baseL))
            } else {
                path.lineTo(px(rBody, baseL), py(rBody, baseL))
            }
            path.lineTo(px(rOuter, topL), py(rOuter, topL))
            path.lineTo(px(rOuter, topR), py(rOuter, topR))
            path.lineTo(px(rBody, baseR), py(rBody, baseR))
            path.quadTo(
                px(rBody * 1.033f, valleyMid),
                py(rBody * 1.033f, valleyMid),
                px(rBody, nextBaseL),
                py(rBody, nextBaseL),
            )
        }
        path.close()
        path.addCircle(cx, cy, rHole, Path.Direction.CCW)
        canvas.drawPath(path, fillPaint)
    }

    private fun drawSelectAll(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        val s = r * 0.92f
        val arm = r * 0.42f
        // Four corner brackets
        path.reset()
        // Top-left
        path.moveTo(cx - s, cy - s + arm)
        path.lineTo(cx - s, cy - s)
        path.lineTo(cx - s + arm, cy - s)
        // Top-right
        path.moveTo(cx + s - arm, cy - s)
        path.lineTo(cx + s, cy - s)
        path.lineTo(cx + s, cy - s + arm)
        // Bottom-right
        path.moveTo(cx + s, cy + s - arm)
        path.lineTo(cx + s, cy + s)
        path.lineTo(cx + s - arm, cy + s)
        // Bottom-left
        path.moveTo(cx - s + arm, cy + s)
        path.lineTo(cx - s, cy + s)
        path.lineTo(cx - s, cy + s - arm)
        canvas.drawPath(path, strokePaint)

        // Inner selected square
        val inner = r * 0.36f
        rectF.set(cx - inner, cy - inner, cx + inner, cy + inner)
        canvas.drawRoundRect(rectF, r * 0.14f, r * 0.14f, fillPaint)
    }

    private fun drawCopy(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        val sw = r * 0.68f
        val sh = r * 0.80f
        val off = r * 0.22f
        val rad = r * 0.20f
        // Back sheet (top-left L-outline)
        path.reset()
        path.moveTo(cx - sw - off + rad, cy + sh - off)
        path.lineTo(cx - sw - off, cy + sh - off - rad)
        path.lineTo(cx - sw - off, cy - sh - off + rad)
        path.quadTo(cx - sw - off, cy - sh - off, cx - sw - off + rad, cy - sh - off)
        path.lineTo(cx + sw - off - rad, cy - sh - off)
        path.quadTo(cx + sw - off, cy - sh - off, cx + sw - off, cy - sh - off + rad)
        canvas.drawPath(path, strokePaint)
        // Front sheet
        rectF.set(cx - sw + off, cy - sh + off, cx + sw + off, cy + sh + off)
        canvas.drawRoundRect(rectF, rad, rad, bgPaint)
        canvas.drawRoundRect(rectF, rad, rad, strokePaint)
    }

    private fun drawSparkle(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        // Main 4-point AI star
        val big = r * 0.88f
        val waist = r * 0.24f
        val ox = cx - r * 0.10f
        val oy = cy + r * 0.06f
        path.reset()
        path.moveTo(ox, oy - big)
        path.quadTo(ox + waist * 0.5f, oy - waist * 0.5f, ox + big, oy)
        path.quadTo(ox + waist * 0.5f, oy + waist * 0.5f, ox, oy + big)
        path.quadTo(ox - waist * 0.5f, oy + waist * 0.5f, ox - big, oy)
        path.quadTo(ox - waist * 0.5f, oy - waist * 0.5f, ox, oy - big)
        path.close()
        canvas.drawPath(path, fillPaint)

        // Small accent sparkle at top-right
        val sx = cx + r * 0.66f
        val sy = cy - r * 0.62f
        val sr = r * 0.28f
        val sw = sr * 0.30f
        path.reset()
        path.moveTo(sx, sy - sr)
        path.quadTo(sx + sw * 0.5f, sy - sw * 0.5f, sx + sr, sy)
        path.quadTo(sx + sw * 0.5f, sy + sw * 0.5f, sx, sy + sr)
        path.quadTo(sx - sw * 0.5f, sy + sw * 0.5f, sx - sr, sy)
        path.quadTo(sx - sw * 0.5f, sy - sw * 0.5f, sx, sy - sr)
        path.close()
        canvas.drawPath(path, fillPaint)
    }
}
