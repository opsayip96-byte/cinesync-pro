package com.cinesync.pro

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import kotlin.math.sin

class AvengersHudView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var primaryColor = Color.parseColor("#10B981")
    private var secondaryColor = Color.parseColor("#FBBF24")
    private var tick = 0f

    private val canopyGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rootGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val auraStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val midStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val coreStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val pulsePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private data class Branch(
        val path: Path,
        val xs: FloatArray,
        val ys: FloatArray,
        val weight: Float,
        val goldTint: Boolean
    )

    private val branches = ArrayList<Branch>(32)
    private val pulseBranch = IntArray(22)
    private val pulsePos = FloatArray(22) { (it * 0.173f) % 1f }
    private val pulseSpeed = FloatArray(22) { 0.0045f + (it % 5) * 0.0014f }

    private val starX = FloatArray(24) { ((it * 47 + 13) % 100) / 100f }
    private val starY = FloatArray(24) { ((it * 31 + 7) % 100) / 100f }
    private val starSpd = FloatArray(24) { 0.0007f + (it % 4) * 0.00035f }

    fun setThemeColors(primary: Int, secondary: Int) {
        primaryColor = primary
        secondaryColor = secondary
        rebuildGlows(width, height)
        if (isShown) invalidate()
    }

    private fun rebuildGlows(w: Int, h: Int) {
        if (w <= 0 || h <= 0) return
        val pR = Color.red(primaryColor); val pG = Color.green(primaryColor); val pB = Color.blue(primaryColor)
        val sR = Color.red(secondaryColor); val sG = Color.green(secondaryColor); val sB = Color.blue(secondaryColor)

        canopyGlowPaint.shader = RadialGradient(
            w * 0.5f, h * 0.22f, (w * 0.92f).coerceAtLeast(1f),
            intArrayOf(
                Color.argb(82, pR, pG, pB),
                Color.argb(30, sR, sG, sB),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP
        )
        rootGlowPaint.shader = RadialGradient(
            w * 0.5f, h * 0.88f, (w * 0.65f).coerceAtLeast(1f),
            intArrayOf(Color.argb(56, pR, pG, pB), Color.TRANSPARENT),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildGlows(w, h)
        rebuildTreeGeometry(w.toFloat(), h.toFloat())
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (isShown && windowVisibility == VISIBLE) invalidate()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE && isShown) invalidate()
    }

    private fun addCurve(
        w: Float, h: Float,
        x0: Float, y0: Float,
        cx1: Float, cy1: Float,
        cx2: Float, cy2: Float,
        x1: Float, y1: Float,
        weight: Float,
        goldTint: Boolean
    ) {
        val path = Path().apply {
            moveTo(x0 * w, y0 * h)
            cubicTo(cx1 * w, cy1 * h, cx2 * w, cy2 * h, x1 * w, y1 * h)
        }
        val samples = 36
        val xs = FloatArray(samples)
        val ys = FloatArray(samples)
        val pm = PathMeasure(path, false)
        val len = pm.length
        val buf = FloatArray(2)
        for (i in 0 until samples) {
            pm.getPosTan(len * (i.toFloat() / (samples - 1)), buf, null)
            xs[i] = buf[0]
            ys[i] = buf[1]
        }
        branches.add(Branch(path, xs, ys, weight, goldTint))
    }

    private fun rebuildTreeGeometry(w: Float, h: Float) {
        branches.clear()
        if (w <= 0f || h <= 0f) return

        // 1. Braided Luminous Yggdrasil Trunk (intertwined timeline strands)
        addCurve(w, h, 0.50f, 1.02f, 0.46f, 0.78f, 0.54f, 0.58f, 0.50f, 0.34f, 2.2f, false)
        addCurve(w, h, 0.47f, 1.02f, 0.54f, 0.80f, 0.45f, 0.60f, 0.49f, 0.36f, 1.7f, true)
        addCurve(w, h, 0.53f, 1.02f, 0.45f, 0.76f, 0.55f, 0.56f, 0.51f, 0.36f, 1.7f, false)
        addCurve(w, h, 0.49f, 0.96f, 0.48f, 0.72f, 0.52f, 0.52f, 0.50f, 0.24f, 1.4f, true)

        // 2. Grounding Timeline Roots (bottom sweep)
        addCurve(w, h, 0.49f, 0.78f, 0.42f, 0.86f, 0.26f, 0.93f, 0.08f, 1.02f, 1.3f, false)
        addCurve(w, h, 0.51f, 0.78f, 0.58f, 0.86f, 0.74f, 0.93f, 0.92f, 1.02f, 1.3f, false)
        addCurve(w, h, 0.48f, 0.84f, 0.38f, 0.92f, 0.28f, 0.97f, 0.20f, 1.03f, 1.0f, true)
        addCurve(w, h, 0.52f, 0.84f, 0.62f, 0.92f, 0.72f, 0.97f, 0.80f, 1.03f, 1.0f, true)

        // 3. Sweeping Left & Right Canopy Timeline Branches
        val leftCanopy = arrayOf(
            floatArrayOf(0.49f, 0.48f, 0.36f, 0.44f, 0.18f, 0.40f, 0.01f, 0.33f, 1.5f),
            floatArrayOf(0.49f, 0.43f, 0.34f, 0.35f, 0.16f, 0.29f, 0.02f, 0.19f, 1.6f),
            floatArrayOf(0.50f, 0.38f, 0.37f, 0.26f, 0.22f, 0.17f, 0.08f, 0.08f, 1.5f),
            floatArrayOf(0.50f, 0.34f, 0.41f, 0.22f, 0.31f, 0.12f, 0.20f, 0.02f, 1.4f),
            floatArrayOf(0.50f, 0.30f, 0.46f, 0.19f, 0.41f, 0.10f, 0.35f, 0.01f, 1.2f),
            // Secondary offshoot forks
            floatArrayOf(0.32f, 0.36f, 0.24f, 0.32f, 0.14f, 0.34f, 0.04f, 0.27f, 0.95f),
            floatArrayOf(0.28f, 0.24f, 0.22f, 0.16f, 0.16f, 0.11f, 0.12f, 0.03f, 0.95f),
            floatArrayOf(0.38f, 0.20f, 0.33f, 0.14f, 0.29f, 0.08f, 0.27f, 0.01f, 0.9f),
            floatArrayOf(0.48f, 0.56f, 0.35f, 0.53f, 0.20f, 0.52f, 0.03f, 0.47f, 1.0f)
        )

        for (i in leftCanopy.indices) {
            val c = leftCanopy[i]
            val gold = (i % 3 == 1)
            // Left branch
            addCurve(w, h, c[0], c[1], c[2], c[3], c[4], c[5], c[6], c[7], c[8], gold)
            // Mirrored right branch with subtle organic height offset
            val dy = if (i % 2 == 0) -0.015f else 0.014f
            addCurve(
                w, h,
                1f - c[0], c[1] + dy,
                1f - c[2], c[3] + dy,
                1f - c[4], c[5] - dy * 0.5f,
                1f - c[6], c[7] + dy,
                c[8], !gold
            )
        }

        // Crown spire (top center)
        addCurve(w, h, 0.50f, 0.30f, 0.49f, 0.18f, 0.51f, 0.09f, 0.50f, 0.00f, 1.4f, true)

        for (i in pulseBranch.indices) {
            pulseBranch[i] = i % branches.size
        }
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // Deep cosmic obsidian base + canopy/root glows
        canvas.drawColor(Color.parseColor("#030506"))
        canvas.drawRect(0f, 0f, w, h, canopyGlowPaint)
        canvas.drawRect(0f, 0f, w, h, rootGlowPaint)

        val pR = Color.red(primaryColor); val pG = Color.green(primaryColor); val pB = Color.blue(primaryColor)
        val sR = Color.red(secondaryColor); val sG = Color.green(secondaryColor); val sB = Color.blue(secondaryColor)
        val d = resources.displayMetrics.density
        val breathe = 0.88f + 0.12f * sin(tick * 1.4f)

        // Subtle drifting cosmic stardust
        for (i in starX.indices) {
            starY[i] -= starSpd[i]
            if (starY[i] < -0.02f) starY[i] = 1.02f
            val sx = starX[i] * w + sin(tick + i).toFloat() * 4f * d
            val sy = starY[i] * h
            val useGold = (i % 2 == 0)
            val a = ((38 + (i % 4) * 16) * breathe).toInt().coerceIn(0, 255)
            pulsePaint.color = if (useGold) Color.argb(a, sR, sG, sB) else Color.argb(a, pR, pG, pB)
            canvas.drawCircle(sx, sy, (1.1f + (i % 3) * 0.55f) * d, pulsePaint)
        }

        // Draw Yggdrasil Timeline Branches (3-layer hardware-accelerated glow)
        for (i in branches.indices) {
            val b = branches[i]
            val r = if (b.goldTint) sR else pR
            val g = if (b.goldTint) sG else pG
            val bl = if (b.goldTint) sB else pB

            auraStrokePaint.strokeWidth = b.weight * 5.2f * d
            auraStrokePaint.color = Color.argb((26 * breathe).toInt().coerceIn(0, 255), r, g, bl)
            canvas.drawPath(b.path, auraStrokePaint)

            midStrokePaint.strokeWidth = b.weight * 2.1f * d
            midStrokePaint.color = Color.argb((68 * breathe).toInt().coerceIn(0, 255), r, g, bl)
            canvas.drawPath(b.path, midStrokePaint)

            coreStrokePaint.strokeWidth = b.weight * 0.75f * d
            coreStrokePaint.color = Color.argb(
                (148 * breathe).toInt().coerceIn(0, 255),
                (r + 255) / 2, (g + 255) / 2, (bl + 255) / 2
            )
            canvas.drawPath(b.path, coreStrokePaint)
        }

        // Living Temporal Energy Pulses gliding along the branches
        if (branches.isNotEmpty()) {
            for (i in pulseBranch.indices) {
                pulsePos[i] = (pulsePos[i] + pulseSpeed[i]) % 1f
                val b = branches[pulseBranch[i]]
                val maxIdx = b.xs.size - 1
                val fIdx = pulsePos[i] * maxIdx
                val i0 = fIdx.toInt().coerceIn(0, maxIdx - 1)
                val frac = fIdx - i0
                val px = b.xs[i0] + (b.xs[i0 + 1] - b.xs[i0]) * frac
                val py = b.ys[i0] + (b.ys[i0 + 1] - b.ys[i0]) * frac

                val fade = sin(pulsePos[i] * Math.PI).toFloat().coerceIn(0f, 1f)
                val useGold = (i % 2 == 0)
                val r = if (useGold) sR else pR
                val g = if (useGold) sG else pG
                val bl = if (useGold) sB else pB

                pulsePaint.color = Color.argb((70 * fade).toInt().coerceIn(0, 255), r, g, bl)
                canvas.drawCircle(px, py, 5.2f * d, pulsePaint)
                pulsePaint.color = Color.argb((210 * fade).toInt().coerceIn(0, 255), (r + 255) / 2, (g + 255) / 2, (bl + 255) / 2)
                canvas.drawCircle(px, py, 1.9f * d, pulsePaint)
            }
        }

        if (isShown && windowVisibility == VISIBLE) {
            tick += 0.04f
            postInvalidateDelayed(40L)
        }
    }
}
