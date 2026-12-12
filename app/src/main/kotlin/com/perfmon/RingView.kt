package com.perfmon

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import kotlin.math.min

/**
 * Circular gauge matching the dashboard rings: a dim track plus a rounded-cap arc that sweeps
 * clockwise from the top. A null [percent] draws only the track, which is the "no data" state.
 */
class RingView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    var percent: Double? = null
        set(value) {
            field = value
            invalidate()
        }

    var ringColor: Int = 0xFF7C8CFF.toInt()
        set(value) {
            field = value
            barPaint.color = value
            invalidate()
        }

    private val stroke = 5f * resources.displayMetrics.density

    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = stroke
        color = 0x14FFFFFF
    }

    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = stroke
        strokeCap = Paint.Cap.ROUND
        color = ringColor
    }

    private val rect = RectF()

    override fun onDraw(canvas: Canvas) {
        val size = min(width, height).toFloat()
        val pad = stroke / 2f
        rect.set(
            (width - size) / 2f + pad,
            (height - size) / 2f + pad,
            (width + size) / 2f - pad,
            (height + size) / 2f - pad,
        )
        canvas.drawArc(rect, 0f, 360f, false, trackPaint)
        val p = percent ?: return
        canvas.drawArc(rect, -90f, (p.coerceIn(0.0, 100.0) * 3.6).toFloat(), false, barPaint)
    }
}
