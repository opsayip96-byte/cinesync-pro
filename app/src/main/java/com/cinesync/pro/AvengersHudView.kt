package com.cinesync.pro

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

class AvengersHudView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var tick = 0f
    private var cachedTree: Bitmap? = null
    private var cachedW = 0
    private var cachedH = 0

    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val destRect = RectF()

    // Pre-allocated live animation paints (zero allocations in onDraw)
    private val trunkPulsePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val heartPulsePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val violetLeftPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val violetRightPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sparkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private data class EnergyStrand(val xs: FloatArray, val ys: FloatArray)
    private val trunkStrands = ArrayList<EnergyStrand>(10)
    private val pulseT = FloatArray(10) { (it * 0.19f) % 1f }
    private val pulseSpd = FloatArray(10) { 0.0085f + (it % 4) * 0.0022f }

    private val moteX = FloatArray(28) { ((it * 37 + 13) % 82 + 9) / 100f }
    private val moteY = FloatArray(28) { ((it * 29 + 19) % 72 + 12) / 100f }
    private val moteSpd = FloatArray(28) { 0.0007f + (it % 5) * 0.0003f }
    private val moteKind = IntArray(28) { it % 3 } // 0=emerald, 1=cyan, 2=violet

    fun setThemeColors(primary: Int, secondary: Int) {
        if (isShown && windowVisibility == VISIBLE) invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        destRect.set(0f, 0f, w.toFloat(), h.toFloat())
        rebuildTreeReplica(w, h)
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (isShown && windowVisibility == VISIBLE) invalidate()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE && isShown) invalidate()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        cachedTree?.recycle()
        cachedTree = null
        cachedW = 0
        cachedH = 0
    }

    private fun setupLiveShaders(w: Float, h: Float) {
        trunkPulsePaint.shader = RadialGradient(
            w * 0.50f, h * 0.62f, (w * 0.30f).coerceAtLeast(1f),
            intArrayOf(
                Color.argb(145, 134, 239, 172),
                Color.argb(72, 34, 197, 94),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP
        )
        heartPulsePaint.shader = RadialGradient(
            w * 0.50f, h * 0.40f, (w * 0.34f).coerceAtLeast(1f),
            intArrayOf(
                Color.argb(95, 165, 243, 252),
                Color.argb(40, 56, 189, 248),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 0.52f, 1f),
            Shader.TileMode.CLAMP
        )
        violetLeftPaint.shader = RadialGradient(
            w * 0.24f, h * 0.37f, (w * 0.32f).coerceAtLeast(1f),
            intArrayOf(Color.argb(75, 168, 85, 247), Color.TRANSPARENT),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        violetRightPaint.shader = RadialGradient(
            w * 0.77f, h * 0.38f, (w * 0.32f).coerceAtLeast(1f),
            intArrayOf(Color.argb(75, 129, 140, 248), Color.TRANSPARENT),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    private fun rebuildTreeReplica(viewW: Int, viewH: Int) {
        if (viewW <= 0 || viewH <= 0) return
        cachedTree?.recycle()
        cachedTree = null

        val tw = min(viewW, 720).coerceAtLeast(1)
        val th = ((viewH.toFloat() / viewW.toFloat()) * tw).toInt().coerceAtLeast(1)
        val bmp = Bitmap.createBitmap(tw, th, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val w = tw.toFloat()
        val h = th.toFloat()
        val s = w / 360f

        // Pure #000000 OLED pitch-black base
        c.drawColor(Color.BLACK)

        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        fun puff(cx: Float, cy: Float, rFrac: Float, hex: String, alpha: Int) {
            val col = Color.parseColor(hex)
            val rad = (rFrac * w).coerceAtLeast(1f)
            p.style = Paint.Style.FILL
            p.shader = RadialGradient(
                cx * w, cy * h, rad,
                intArrayOf(
                    Color.argb(alpha, Color.red(col), Color.green(col), Color.blue(col)),
                    Color.argb((alpha * 0.38f).toInt(), Color.red(col), Color.green(col), Color.blue(col)),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.52f, 1f),
                Shader.TileMode.CLAMP
            )
            c.drawCircle(cx * w, cy * h, rad, p)
            p.shader = null
        }

        // 1. Deep cosmic teal/emerald atmospheric mist behind trunk & crown
        puff(0.50f, 0.37f, 0.58f, "#072A3D", 170)
        puff(0.50f, 0.63f, 0.52f, "#064E3B", 165)
        puff(0.22f, 0.62f, 0.34f, "#043F34", 115)
        puff(0.78f, 0.62f, 0.34f, "#043F34", 115)

        // Floating upper-left violet/blue cosmic nebula crown wisp
        puff(0.39f, 0.11f, 0.21f, "#4338CA", 105)
        puff(0.41f, 0.10f, 0.14f, "#818CF8", 85)
        puff(0.45f, 0.14f, 0.16f, "#0284C7", 80)

        // 2. Billowing Cobalt, Electric Cyan & Lavender-Violet Nebula Canopy
        val canopyClouds = arrayOf(
            // Deep royal blue & cobalt foundation
            Triple(floatArrayOf(0.50f, 0.35f, 0.44f), "#1D4ED8", 135),
            Triple(floatArrayOf(0.26f, 0.38f, 0.32f), "#1E40AF", 145),
            Triple(floatArrayOf(0.74f, 0.39f, 0.32f), "#1E40AF", 145),
            Triple(floatArrayOf(0.36f, 0.25f, 0.28f), "#0369A1", 145),
            Triple(floatArrayOf(0.64f, 0.26f, 0.28f), "#1D4ED8", 140),
            // Electric sky-cyan mid clouds
            Triple(floatArrayOf(0.22f, 0.43f, 0.24f), "#0EA5E9", 135),
            Triple(floatArrayOf(0.78f, 0.44f, 0.24f), "#0284C7", 130),
            Triple(floatArrayOf(0.32f, 0.33f, 0.24f), "#38BDF8", 125),
            Triple(floatArrayOf(0.68f, 0.33f, 0.24f), "#38BDF8", 120),
            Triple(floatArrayOf(0.50f, 0.23f, 0.25f), "#38BDF8", 125),
            // Periwinkle, violet & glowing lavender blossom clusters
            Triple(floatArrayOf(0.16f, 0.37f, 0.19f), "#7C3AED", 135),
            Triple(floatArrayOf(0.84f, 0.39f, 0.20f), "#7C3AED", 130),
            Triple(floatArrayOf(0.24f, 0.28f, 0.18f), "#8B5CF6", 130),
            Triple(floatArrayOf(0.75f, 0.29f, 0.18f), "#8B5CF6", 130),
            Triple(floatArrayOf(0.41f, 0.21f, 0.17f), "#A78BFA", 115),
            Triple(floatArrayOf(0.60f, 0.22f, 0.17f), "#A78BFA", 120),
            Triple(floatArrayOf(0.19f, 0.45f, 0.16f), "#C084FC", 105),
            Triple(floatArrayOf(0.81f, 0.45f, 0.16f), "#A855F7", 100),
            Triple(floatArrayOf(0.34f, 0.25f, 0.13f), "#DDD6FE", 85),
            Triple(floatArrayOf(0.67f, 0.26f, 0.13f), "#E9D5FF", 85)
        )
        for (cl in canopyClouds) {
            puff(cl.first[0], cl.first[1], cl.first[2], cl.second, cl.third)
        }

        // 3. Radiant Backlit Cyan-White Heart shining behind upper branches
        puff(0.50f, 0.39f, 0.26f, "#38BDF8", 165)
        puff(0.50f, 0.38f, 0.17f, "#A5F3FC", 185)
        puff(0.49f, 0.41f, 0.10f, "#ECFEFF", 170)

        // 4. Organic Dark Silhouetted Boughs & Recursive Twigs against the bright heart
        p.style = Paint.Style.STROKE
        p.strokeCap = Paint.Cap.ROUND
        p.strokeJoin = Paint.Join.ROUND

        fun drawBough(x: Float, y: Float, len: Float, angleDeg: Float, thickness: Float, depth: Int, seed: Int) {
            if (depth <= 0 || len < 6f * s) return
            val rad = angleDeg * (PI.toFloat() / 180f)
            val curveDir = if (seed % 2 == 0) 1f else -1f
            val ex = x + cos(rad) * len
            val ey = y + sin(rad) * len
            val mx = (x + ex) * 0.5f + sin(rad) * len * 0.16f * curveDir
            val my = (y + ey) * 0.5f - cos(rad) * len * 0.16f * curveDir

            val path = Path().apply {
                moveTo(x, y)
                quadTo(mx, my, ex, ey)
            }
            // Subtle cyan rim backlight behind silhouette
            p.color = Color.argb(65, 56, 189, 248)
            p.strokeWidth = thickness + 2.2f * s
            c.drawPath(path, p)
            // Deep silhouetted cosmic bark
            p.color = Color.argb(232, 3, 14, 24)
            p.strokeWidth = thickness
            c.drawPath(path, p)

            val spread = 20f + (seed % 11) * 1.4f
            drawBough(ex, ey, len * 0.72f, angleDeg - spread, thickness * 0.66f, depth - 1, seed * 3 + 1)
            drawBough(ex, ey, len * 0.68f, angleDeg + spread * 0.92f, thickness * 0.64f, depth - 1, seed * 5 + 2)
            if (depth >= 3) {
                drawBough(mx, my, len * 0.54f, angleDeg + curveDir * 30f, thickness * 0.52f, depth - 2, seed * 7 + 3)
            }
        }

        // Major fanning boughs rising out of the trunk crown (y=0.525)
        drawBough(w * 0.49f, h * 0.53f, h * 0.115f, -138f, 7.2f * s, 4, 1)
        drawBough(w * 0.51f, h * 0.53f, h * 0.115f, -42f, 7.2f * s, 4, 2)
        drawBough(w * 0.48f, h * 0.52f, h * 0.105f, -112f, 6.2f * s, 4, 3)
        drawBough(w * 0.52f, h * 0.52f, h * 0.105f, -68f, 6.2f * s, 4, 4)
        drawBough(w * 0.50f, h * 0.52f, h * 0.095f, -92f, 5.2f * s, 3, 5)
        drawBough(w * 0.47f, h * 0.54f, h * 0.095f, -160f, 5.0f * s, 3, 6)
        drawBough(w * 0.53f, h * 0.54f, h * 0.095f, -20f, 5.0f * s, 3, 7)

        // 5. Foreground Translucent Nebula Wisps & Lavender Blossoms weaving over outer twigs
        val fgWisps = arrayOf(
            Triple(floatArrayOf(0.18f, 0.40f, 0.15f), "#7DD3FC", 72),
            Triple(floatArrayOf(0.82f, 0.41f, 0.15f), "#818CF8", 72),
            Triple(floatArrayOf(0.28f, 0.30f, 0.12f), "#E9D5FF", 78),
            Triple(floatArrayOf(0.70f, 0.28f, 0.12f), "#D8B4FE", 78),
            Triple(floatArrayOf(0.54f, 0.25f, 0.12f), "#BAE6FD", 72),
            Triple(floatArrayOf(0.39f, 0.44f, 0.11f), "#C4B5FD", 68),
            Triple(floatArrayOf(0.63f, 0.45f, 0.11f), "#7DD3FC", 68)
        )
        for (fg in fgWisps) {
            puff(fg.first[0], fg.first[1], fg.first[2], fg.second, fg.third)
        }

        // 6. Luminous Braided Emerald-Green Yggdrasil Trunk (y=0.51..0.73)
        puff(0.50f, 0.63f, 0.34f, "#16A34A", 185)
        puff(0.50f, 0.62f, 0.20f, "#4ADE80", 195)
        puff(0.50f, 0.63f, 0.11f, "#DCFCE7", 175)

        // Hourglass glowing trunk core fill
        val trunkBody = Path().apply {
            moveTo(w * 0.44f, h * 0.515f)
            cubicTo(w * 0.47f, h * 0.58f, w * 0.46f, h * 0.66f, w * 0.37f, h * 0.74f)
            lineTo(w * 0.63f, h * 0.74f)
            cubicTo(w * 0.54f, h * 0.66f, w * 0.53f, h * 0.58f, w * 0.56f, h * 0.515f)
            close()
        }
        p.style = Paint.Style.FILL
        p.shader = LinearGradient(
            w * 0.38f, h * 0.63f, w * 0.62f, h * 0.63f,
            intArrayOf(
                Color.argb(145, 5, 150, 105),
                Color.argb(235, 34, 197, 94),
                Color.argb(245, 187, 247, 208),
                Color.argb(235, 34, 197, 94),
                Color.argb(145, 5, 150, 105)
            ),
            floatArrayOf(0f, 0.28f, 0.50f, 0.72f, 1f),
            Shader.TileMode.CLAMP
        )
        c.drawPath(trunkBody, p)
        p.shader = null

        // Intertwined braided neon-emerald & white-hot trunk fibers + pre-sample for live animation
        trunkStrands.clear()
        p.style = Paint.Style.STROKE
        p.strokeCap = Paint.Cap.ROUND
        val strandSpecs = arrayOf(
            floatArrayOf(0.42f, 0.74f, 0.48f, 0.67f, 0.52f, 0.59f, 0.46f, 0.515f, 3.6f),
            floatArrayOf(0.58f, 0.74f, 0.52f, 0.67f, 0.48f, 0.59f, 0.54f, 0.515f, 3.6f),
            floatArrayOf(0.46f, 0.75f, 0.53f, 0.66f, 0.47f, 0.58f, 0.50f, 0.510f, 3.2f),
            floatArrayOf(0.54f, 0.75f, 0.47f, 0.66f, 0.53f, 0.58f, 0.50f, 0.510f, 3.2f),
            floatArrayOf(0.49f, 0.75f, 0.46f, 0.65f, 0.53f, 0.58f, 0.48f, 0.512f, 2.6f),
            floatArrayOf(0.51f, 0.75f, 0.54f, 0.65f, 0.47f, 0.58f, 0.52f, 0.512f, 2.6f),
            floatArrayOf(0.40f, 0.74f, 0.45f, 0.68f, 0.47f, 0.60f, 0.44f, 0.520f, 2.2f),
            floatArrayOf(0.60f, 0.74f, 0.55f, 0.68f, 0.53f, 0.60f, 0.56f, 0.520f, 2.2f),
            floatArrayOf(0.48f, 0.73f, 0.51f, 0.64f, 0.49f, 0.57f, 0.50f, 0.508f, 2.4f),
            floatArrayOf(0.52f, 0.73f, 0.49f, 0.64f, 0.51f, 0.57f, 0.50f, 0.508f, 2.4f)
        )
        val viewWf = viewW.toFloat()
        val viewHf = viewH.toFloat()
        for (idx in strandSpecs.indices) {
            val st = strandSpecs[idx]
            val path = Path().apply {
                moveTo(st[0] * w, st[1] * h)
                cubicTo(st[2] * w, st[3] * h, st[4] * w, st[5] * h, st[6] * w, st[7] * h)
            }
            p.strokeWidth = st[8] * 2.4f * s; p.color = Color.argb(95, 34, 197, 94); c.drawPath(path, p)
            p.strokeWidth = st[8] * 1.0f * s; p.color = Color.argb(200, 134, 239, 172); c.drawPath(path, p)
            p.strokeWidth = st[8] * 0.42f * s; p.color = Color.argb(235, 240, 253, 244); c.drawPath(path, p)

            // Sample screen-space coordinates once for zero-alloc rising energy pulses
            val spPath = Path().apply {
                moveTo(st[0] * viewWf, st[1] * viewHf)
                cubicTo(st[2] * viewWf, st[3] * viewHf, st[4] * viewWf, st[5] * viewHf, st[6] * viewWf, st[7] * viewHf)
            }
            val pm = PathMeasure(spPath, false)
            val plen = pm.length
            val samples = 28
            val xs = FloatArray(samples)
            val ys = FloatArray(samples)
            val pos = FloatArray(2)
            for (k in 0 until samples) {
                pm.getPosTan(plen * (k.toFloat() / (samples - 1)), pos, null)
                xs[k] = pos[0]; ys[k] = pos[1]
            }
            trunkStrands.add(EnergyStrand(xs, ys))
        }

        // 7. Sprawling Dark Silhouetted Gnarled Roots Backlit by Emerald Glow
        puff(0.38f, 0.75f, 0.22f, "#10B981", 120)
        puff(0.62f, 0.75f, 0.22f, "#10B981", 120)
        puff(0.50f, 0.75f, 0.18f, "#4ADE80", 130)

        p.style = Paint.Style.STROKE
        p.strokeCap = Paint.Cap.ROUND
        val rootSpecs = arrayOf(
            // Left gnarled roots
            floatArrayOf(0.46f, 0.71f, 0.36f, 0.73f, 0.24f, 0.70f, 0.08f, 0.74f, 7.0f),
            floatArrayOf(0.45f, 0.73f, 0.34f, 0.77f, 0.22f, 0.75f, 0.09f, 0.79f, 6.2f),
            floatArrayOf(0.47f, 0.74f, 0.39f, 0.79f, 0.30f, 0.78f, 0.18f, 0.83f, 5.4f),
            floatArrayOf(0.49f, 0.75f, 0.44f, 0.80f, 0.36f, 0.82f, 0.28f, 0.85f, 4.8f),
            floatArrayOf(0.34f, 0.73f, 0.28f, 0.69f, 0.21f, 0.71f, 0.14f, 0.68f, 3.6f),
            floatArrayOf(0.28f, 0.76f, 0.23f, 0.80f, 0.17f, 0.78f, 0.11f, 0.82f, 3.4f),
            // Right gnarled roots
            floatArrayOf(0.54f, 0.71f, 0.64f, 0.73f, 0.76f, 0.70f, 0.92f, 0.74f, 7.0f),
            floatArrayOf(0.55f, 0.73f, 0.66f, 0.77f, 0.78f, 0.75f, 0.91f, 0.79f, 6.2f),
            floatArrayOf(0.53f, 0.74f, 0.61f, 0.79f, 0.70f, 0.78f, 0.82f, 0.83f, 5.4f),
            floatArrayOf(0.51f, 0.75f, 0.56f, 0.80f, 0.64f, 0.82f, 0.72f, 0.85f, 4.8f),
            floatArrayOf(0.66f, 0.73f, 0.72f, 0.69f, 0.79f, 0.71f, 0.86f, 0.68f, 3.6f),
            floatArrayOf(0.72f, 0.76f, 0.77f, 0.80f, 0.83f, 0.78f, 0.89f, 0.82f, 3.4f),
            // Center knotted root bridge
            floatArrayOf(0.45f, 0.75f, 0.49f, 0.78f, 0.52f, 0.76f, 0.57f, 0.79f, 5.2f)
        )
        for (rt in rootSpecs) {
            val path = Path().apply {
                moveTo(rt[0] * w, rt[1] * h)
                cubicTo(rt[2] * w, rt[3] * h, rt[4] * w, rt[5] * h, rt[6] * w, rt[7] * h)
            }
            // Subtle emerald backlight rim on roots
            p.strokeWidth = rt[8] * s + 2.2f * s
            p.color = Color.argb(85, 34, 197, 94)
            c.drawPath(path, p)
            // Deep black silhouetted root core
            p.strokeWidth = rt[8] * s
            p.color = Color.argb(242, 2, 9, 8)
            c.drawPath(path, p)
        }

        // 8. Pure #000000 OLED outer vignette & top/bottom fades
        p.style = Paint.Style.FILL
        p.shader = RadialGradient(
            w * 0.50f, h * 0.49f, h * 0.54f,
            intArrayOf(Color.TRANSPARENT, Color.TRANSPARENT, Color.argb(180, 0, 0, 0), Color.BLACK),
            floatArrayOf(0f, 0.56f, 0.86f, 1f),
            Shader.TileMode.CLAMP
        )
        c.drawRect(0f, 0f, w, h, p)

        p.shader = LinearGradient(0f, 0f, 0f, h * 0.14f, Color.BLACK, Color.TRANSPARENT, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, h * 0.14f, p)

        p.shader = LinearGradient(0f, h * 0.82f, 0f, h, Color.TRANSPARENT, Color.BLACK, Shader.TileMode.CLAMP)
        c.drawRect(0f, h * 0.82f, w, h, p)
        p.shader = null

        cachedTree = bmp
        cachedW = viewW
        cachedH = viewH
        setupLiveShaders(viewWf, viewHf)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return

        if (cachedTree == null || cachedW != w || cachedH != h) {
            destRect.set(0f, 0f, w.toFloat(), h.toFloat())
            rebuildTreeReplica(w, h)
        }

        val bmp = cachedTree
        if (bmp != null) {
            canvas.drawBitmap(bmp, null, destRect, bmpPaint)
        } else {
            canvas.drawColor(Color.BLACK)
        }

        val fw = w.toFloat()
        val fh = h.toFloat()
        val d = resources.displayMetrics.density

        // 1. Living breathing emerald trunk glow
        trunkPulsePaint.alpha = (65 + 115 * (0.5f + 0.5f * sin(tick * 1.5f))).toInt().coerceIn(0, 255)
        canvas.drawCircle(fw * 0.50f, fh * 0.62f, fw * 0.30f, trunkPulsePaint)

        // 2. Living breathing cyan heart & staggered violet nebula canopy shimmer
        heartPulsePaint.alpha = (45 + 85 * (0.5f + 0.5f * sin(tick * 1.05f + 1.1f))).toInt().coerceIn(0, 255)
        canvas.drawCircle(fw * 0.50f, fh * 0.40f, fw * 0.34f, heartPulsePaint)

        violetLeftPaint.alpha = (30 + 65 * (0.5f + 0.5f * sin(tick * 0.85f + 2.4f))).toInt().coerceIn(0, 255)
        canvas.drawCircle(fw * 0.24f, fh * 0.37f, fw * 0.32f, violetLeftPaint)

        violetRightPaint.alpha = (30 + 65 * (0.5f + 0.5f * sin(tick * 0.85f + 4.1f))).toInt().coerceIn(0, 255)
        canvas.drawCircle(fw * 0.77f, fh * 0.38f, fw * 0.32f, violetRightPaint)

        // 3. Surging neon-emerald timeline pulses gliding upward along the braided trunk
        for (i in trunkStrands.indices) {
            pulseT[i] = (pulseT[i] + pulseSpd[i]) % 1f
            val st = trunkStrands[i]
            val maxIdx = st.xs.size - 1
            val fIdx = pulseT[i] * maxIdx
            val i0 = fIdx.toInt().coerceIn(0, maxIdx - 1)
            val frac = fIdx - i0
            val px = st.xs[i0] + (st.xs[i0 + 1] - st.xs[i0]) * frac
            val py = st.ys[i0] + (st.ys[i0 + 1] - st.ys[i0]) * frac
            val fade = sin(pulseT[i] * PI.toFloat()).coerceIn(0f, 1f)

            sparkPaint.color = Color.argb((115 * fade).toInt().coerceIn(0, 255), 74, 222, 128)
            canvas.drawCircle(px, py, 4.8f * d, sparkPaint)
            sparkPaint.color = Color.argb((230 * fade).toInt().coerceIn(0, 255), 240, 253, 244)
            canvas.drawCircle(px, py, 1.8f * d, sparkPaint)
        }

        // 4. Drifting cosmic emerald, cyan & lavender glowing motes
        for (i in moteX.indices) {
            moteY[i] -= moteSpd[i]
            if (moteY[i] < 0.10f) moteY[i] = 0.80f
            val mx = moteX[i] * fw + sin(tick + i * 0.85f) * 5.5f * d
            val my = moteY[i] * fh
            val fade = sin(((moteY[i] - 0.10f) / 0.70f).coerceIn(0f, 1f) * PI.toFloat()).coerceIn(0f, 1f)
            val a = (175 * fade).toInt().coerceIn(0, 255)
            val r = (1.1f + (i % 3) * 0.55f) * d

            sparkPaint.color = when (moteKind[i]) {
                0 -> Color.argb(a, 74, 222, 128)    // Emerald
                1 -> Color.argb(a, 56, 189, 248)    // Electric Cyan
                else -> Color.argb(a, 192, 132, 252) // Nebula Violet
            }
            canvas.drawCircle(mx, my, r, sparkPaint)
        }

        if (isShown && windowVisibility == VISIBLE) {
            tick += 0.042f
            postInvalidateDelayed(40L)
        }
    }
}
