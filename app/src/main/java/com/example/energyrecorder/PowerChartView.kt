package com.example.energyrecorder

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View
import kotlin.math.ceil

class PowerChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var values: List<Float> = emptyList()

    private val density = resources.displayMetrics.density
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#10B981")
        strokeWidth = 2.5f * density
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#1A10B981")
        style = Paint.Style.FILL
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#E5E7EB")
        strokeWidth = 1f * density
        style = Paint.Style.STROKE
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#6B7280")
        textSize = 10f * resources.displayMetrics.scaledDensity
    }

    fun setData(newValues: List<Float>) {
        values = newValues.toList()
        invalidate()
    }

    fun clear() {
        values = emptyList()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val width = width.toFloat()
        val height = height.toFloat()
        if (width <= 0f || height <= 0f) return

        val left = 38f * density
        val right = width - 10f * density
        val top = 10f * density
        val bottom = height - 20f * density
        val plotW = right - left
        val plotH = bottom - top
        if (plotW <= 0f || plotH <= 0f) return

        var maxValue = values.maxOrNull() ?: 0f
        if (maxValue <= 0f) maxValue = 1f
        val niceMax = ceil(maxValue * 1.15f * 10f) / 10f

        // horizontal grid + labels
        for (i in 0..4) {
            val y = top + plotH * i / 4f
            canvas.drawLine(left, y, right, y, gridPaint)
            val value = niceMax * (4 - i) / 4f
            val label = if (i == 0 || i == 4) {
                String.format(java.util.Locale.US, "%.1fW", value)
            } else {
                String.format(java.util.Locale.US, "%.1f", value)
            }
            canvas.drawText(label, 2f * density, y + 3f * density, textPaint)
        }
        canvas.drawLine(left, bottom, right, bottom, gridPaint)

        if (values.size < 2) {
            val hint = if (values.isEmpty()) "等待功率采样…" else "采样中…"
            canvas.drawText(hint, left + 8f * density, top + plotH / 2f, textPaint)
            return
        }

        val path = Path()
        val fillPath = Path()
        values.forEachIndexed { index, value ->
            val x = if (values.size == 1) left else left + plotW * index / (values.size - 1)
            val clamped = value.coerceIn(0f, niceMax)
            val y = bottom - plotH * (clamped / niceMax)
            if (index == 0) {
                path.moveTo(x, y)
                fillPath.moveTo(x, bottom)
                fillPath.lineTo(x, y)
            } else {
                path.lineTo(x, y)
                fillPath.lineTo(x, y)
            }
        }
        fillPath.lineTo(right, bottom)
        fillPath.close()
        canvas.drawPath(fillPath, fillPaint)
        canvas.drawPath(path, linePaint)

        // last value label
        val last = values.last().coerceIn(0f, niceMax)
        canvas.drawText(
            String.format(java.util.Locale.US, "%.2f W", last),
            right - 50f * density,
            top + 12f * density,
            textPaint
        )
    }
}