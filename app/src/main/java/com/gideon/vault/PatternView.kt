package com.gideon.vault

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot
import kotlin.math.min

/** 3 by 3 pattern pad. Dots are numbered 0 to 8, left to right, top to bottom. */
class PatternView(ctx: Context) : View(ctx) {
    var onDone: (List<Int>) -> Unit = {}
    var hidePath = false
    private val picked = mutableListOf<Int>()
    private var fingerX = -1f
    private var fingerY = -1f
    private var error = false
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }

    private fun cell() = min(width, height) / 3f
    private fun cx(i: Int) = (width - cell() * 3) / 2 + cell() * (i % 3 + 0.5f)
    private fun cy(i: Int) = (height - cell() * 3) / 2 + cell() * (i / 3 + 0.5f)

    override fun onMeasure(w: Int, h: Int) {
        val size = MeasureSpec.getSize(w)
        setMeasuredDimension(size, size)
    }

    fun showError() { error = true; invalidate(); postDelayed({ clear() }, 900) }

    fun clear() { picked.clear(); error = false; fingerX = -1f; invalidate() }

    private fun hit(x: Float, y: Float): Int? {
        for (i in 0..8) if (hypot(x - cx(i), y - cy(i)) < cell() * 0.3f) return i
        return null
    }

    private fun add(i: Int) {
        if (i in picked) return
        // a straight move over a middle dot picks it too, like the Android lock screen
        picked.lastOrNull()?.let { last ->
            val r1 = last / 3; val c1 = last % 3; val r2 = i / 3; val c2 = i % 3
            if ((r1 + r2) % 2 == 0 && (c1 + c2) % 2 == 0) {
                val mid = (r1 + r2) / 2 * 3 + (c1 + c2) / 2
                if (mid !in picked) picked += mid
            }
        }
        picked += i
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!isEnabled) return false
        when (e.action) {
            MotionEvent.ACTION_DOWN -> { clear(); hit(e.x, e.y)?.let { add(it) }; fingerX = e.x; fingerY = e.y }
            MotionEvent.ACTION_MOVE -> { hit(e.x, e.y)?.let { add(it) }; fingerX = e.x; fingerY = e.y }
            MotionEvent.ACTION_UP -> {
                fingerX = -1f
                if (picked.isNotEmpty()) onDone(picked.toList())
            }
            MotionEvent.ACTION_CANCEL -> clear()
        }
        invalidate()
        return true
    }

    override fun onDraw(c: Canvas) {
        val color = if (error) Ui.DANGER else Ui.ACCENT
        val showPath = !hidePath || error
        line.color = color
        line.strokeWidth = cell() * 0.06f
        if (showPath && picked.isNotEmpty()) {
            for (k in 1 until picked.size) c.drawLine(cx(picked[k - 1]), cy(picked[k - 1]), cx(picked[k]), cy(picked[k]), line)
            if (fingerX >= 0) c.drawLine(cx(picked.last()), cy(picked.last()), fingerX, fingerY, line)
        }
        for (i in 0..8) {
            val on = showPath && i in picked
            dot.color = if (on) color else Ui.DIM
            c.drawCircle(cx(i), cy(i), cell() * if (on) 0.09f else 0.06f, dot)
        }
    }
}
