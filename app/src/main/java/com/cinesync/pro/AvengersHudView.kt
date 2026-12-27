package com.cinesync.pro

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

class AvengersHudView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var primaryColor = Color.parseColor("#EF4444")
    private var secondaryColor = Color.parseColor("#F59E0B")
    private var angle = 0f
    private var tick = 0f

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#0DFFFFFF")
        strokeWidth = 1f
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
    }
    private val dashRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3f
        pathEffect = DashPathEffect(floatArrayOf(22f, 14f, 6f, 14f), 0f)
    }
    private val bracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f
        strokeCap = Paint.Cap.ROUND
    }
    private val emberPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val px = FloatArray(18) { ((it * 53 + 17) % 100) / 100f }
    private val py = FloatArray(18) { ((it * 37 + 11) % 100) / 100f }
    private val ps = FloatArray(18) { 0.0012f + (it % 4) * 0.0005f }

    fun setThemeColors(primary: Int, secondary: Int) {
        primaryColor = primary
        secondaryColor = secondary
        rebuildGlow(width, height)
        if (isShown) invalidate()
    }

    private fun rebuildGlow(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        val cGlow = Color.argb(68, Color.red(primaryColor), Color.green(primaryColor), Color.blue(primaryColor))
        val cMid = Color.argb(24, Color.red(secondaryColor), Color.green(secondaryColor), Color.blue(secondaryColor))
        bgPaint.shader = RadialGradient(
            w * 0.5f, h * 0.14f, w * 0.85f,
            intArrayOf(cGlow, cMid, Color.TRANSPARENT),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildGlow(w, h)
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (isShown) invalidate()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE && isShown) invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // Deep obsidian base + dynamic hero spotlight
        canvas.drawColor(Color.parseColor("#050508"))
        canvas.drawRect(0f, 0f, w, h, bgPaint)

        // Subtle Stark tactical grid
        val step = (w / 9f).coerceAtLeast(64f)
        var gx = step
        while (gx < w) { canvas.drawLine(gx, 0f, gx, h, gridPaint); gx += step }
        var gy = step
        while (gy < h) { canvas.drawLine(0f, gy, w, gy, gridPaint); gy += step }

        // Rotating Arc / Multiverse HUD rings near top focal point
        val cx = w * 0.5f
        val cy = h * 0.16f
        val baseR = min(w, h) * 0.28f

        ringPaint.color = Color.argb(46, Color.red(primaryColor), Color.green(primaryColor), Color.blue(primaryColor))
        canvas.drawCircle(cx, cy, baseR, ringPaint)

        dashRingPaint.color = Color.argb(72, Color.red(secondaryColor), Color.green(secondaryColor), Color.blue(secondaryColor))
        canvas.save()
        canvas.rotate(angle, cx, cy)
        canvas.drawCircle(cx, cy, baseR * 1.18f, dashRingPaint)
        canvas.restore()

        canvas.save()
        canvas.rotate(-angle * 0.65f, cx, cy)
        ringPaint.color = Color.argb(34, Color.red(secondaryColor), Color.green(secondaryColor), Color.blue(secondaryColor))
        canvas.drawCircle(cx, cy, baseR * 0.72f, ringPaint)
        val dotX = cx + cos(Math.toRadians(30.0)).toFloat() * baseR * 0.72f
        val dotY = cy + sin(Math.toRadians(30.0)).toFloat() * baseR * 0.72f
        emberPaint.color = Color.argb(150, Color.red(secondaryColor), Color.green(secondaryColor), Color.blue(secondaryColor))
        canvas.drawCircle(dotX, dotY, 4.5f, emberPaint)
        canvas.restore()

        // Corner Stark helmet HUD brackets
        val m = 22f
        val len = 26f
        bracketPaint.color = Color.argb(85, Color.red(primaryColor), Color.green(primaryColor), Color.blue(primaryColor))
        canvas.drawLine(m, m, m + len, m, bracketPaint)
        canvas.drawLine(m, m, m, m + len, bracketPaint)
        canvas.drawLine(w - m, m, w - m - len, m, bracketPaint)
        canvas.drawLine(w - m, m, w - m, m + len, bracketPaint)

        // Drifting energy embers
        for (i in px.indices) {
            py[i] -= ps[i]
            if (py[i] < -0.02f) py[i] = 1.02f
            val x = px[i] * w + sin((tick + i) * 0.6f).toFloat() * 6f
            val y = py[i] * h
            val useSec = (i % 2 == 0)
            val c = if (useSec) secondaryColor else primaryColor
            emberPaint.color = Color.argb(55 + (i % 4) * 20, Color.red(c), Color.green(c), Color.blue(c))
            canvas.drawCircle(x, y, 2.2f + (i % 3) * 1.1f, emberPaint)
        }

        if (isShown) {
            angle = (angle + 0.35f) % 360f
            tick += 0.04f
            postInvalidateDelayed(33L)
        }
    }
}
