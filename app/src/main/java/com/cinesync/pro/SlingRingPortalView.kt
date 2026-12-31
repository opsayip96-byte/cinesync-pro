package com.cinesync.pro

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Region
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random

class SlingRingPortalView(context: Context) : View(context) {

    private val d = resources.displayMetrics.density
    private var progress = 0f
    private var lastFrameNs = 0L
    private var spinAngle = 0f
    private var portalOpened = false
    private var finished = false
    private var animator: ValueAnimator? = null
    private var onPortalOpenCb: (() -> Unit)? = null
    private var onCompleteCb: (() -> Unit)? = null

    private val holePath = Path()
    private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val runePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val sparkPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val emberDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private val maxSparks = 190
    private val px = FloatArray(maxSparks)
    private val py = FloatArray(maxSparks)
    private val prevX = FloatArray(maxSparks)
    private val prevY = FloatArray(maxSparks)
    private val vx = FloatArray(maxSparks)
    private val vy = FloatArray(maxSparks)
    private val life = FloatArray(maxSparks)
    private val maxLife = FloatArray(maxSparks)
    private val sparkW = FloatArray(maxSparks)

    init {
        isClickable = true
        isFocusable = true
        elevation = 120f * d
    }

    private fun spawnSpark(i: Int, cx: Float, cy: Float, ringR: Float, spinBoost: Float) {
        val a = Random.nextFloat() * (2f * PI.toFloat())
        val jitter = (Random.nextFloat() - 0.5f) * 7f * d
        val r = (ringR + jitter).coerceAtLeast(3f * d)
        val sx = cx + cos(a) * r
        val sy = cy + sin(a) * r

        // Clockwise tangent + outward sling-ring fling
        val tx = -sin(a)
        val ty = cos(a)
        val rx = cos(a)
        val ry = sin(a)
        val tangSpd = (170f + Random.nextFloat() * 270f) * d * spinBoost
        val outSpd = (25f + Random.nextFloat() * 95f) * d

        px[i] = sx
        py[i] = sy
        prevX[i] = sx - tx * 4f * d
        prevY[i] = sy - ty * 4f * d
        vx[i] = tx * tangSpd + rx * outSpd
        vy[i] = ty * tangSpd + ry * outSpd
        val l = 0.42f + Random.nextFloat() * 0.58f
        life[i] = l
        maxLife[i] = l
        sparkW[i] = (1.1f + Random.nextFloat() * 2.1f) * d
    }

    private fun stepSparks(dt: Float, cx: Float, cy: Float, ringR: Float, emitQuota: Int, spinBoost: Float) {
        var emitted = 0
        for (i in 0 until maxSparks) {
            if (life[i] > 0f) {
                prevX[i] = px[i]
                prevY[i] = py[i]
                px[i] += vx[i] * dt
                py[i] += vy[i] * dt
                vx[i] *= 0.962f
                vy[i] = vy[i] * 0.962f + 175f * d * dt
                life[i] -= dt * 1.48f
            } else if (emitted < emitQuota) {
                spawnSpark(i, cx, cy, ringR, spinBoost)
                emitted++
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val nowNs = System.nanoTime()
        val dt = if (lastFrameNs == 0L) 0.016f else ((nowNs - lastFrameNs) / 1_000_000_000f).coerceIn(0.004f, 0.033f)
        lastFrameNs = nowNs

        val cx = w * 0.5f
        val cy = h * 0.48f
        val maxDiag = hypot(cx, cy.coerceAtLeast(h - cy)) * 1.22f

        // Phase 1 (0..0.22): ignite spinning fiery ring on #000000 pitch black
        // Phase 2 (0.22..0.88): expand sling-ring portal aperture to reveal the room inside
        // Phase 3 (0.88..1.00): cool embers & dissolve cleanly
        val igniteT = (progress / 0.22f).coerceIn(0f, 1f)
        val openT = ((progress - 0.22f) / 0.66f).coerceIn(0f, 1f)
        val smoothOpen = openT * openT * (3f - 2f * openT)
        val endFade = if (progress > 0.86f) ((1f - progress) / 0.14f).coerceIn(0f, 1f) else 1f

        val baseRingR = (10f + 36f * igniteT) * d
        val ringR = baseRingR + (maxDiag - baseRingR) * (smoothOpen * smoothOpen * 0.55f + smoothOpen * 0.45f)
        val holeR = if (progress > 0.22f) (ringR - 4f * d).coerceAtLeast(0f) else 0f

        spinAngle += dt * (420f + 260f * igniteT)

        // 1. Pitch-black #000000 veil with live circular cutout revealing the Cinema Room underneath
        val scrimAlpha = (255f * (progress / 0.10f).coerceIn(0f, 1f) * endFade).toInt().coerceIn(0, 255)
        if (scrimAlpha > 0 && holeR < maxDiag) {
            canvas.save()
            if (holeR > 1f) {
                holePath.reset()
                holePath.addCircle(cx, cy, holeR, Path.Direction.CW)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    canvas.clipOutPath(holePath)
                } else {
                    @Suppress("DEPRECATION")
                    canvas.clipPath(holePath, Region.Op.DIFFERENCE)
                }
            }
            scrimPaint.color = Color.argb(scrimAlpha, 0, 0, 0)
            canvas.drawRect(0f, 0f, w, h, scrimPaint)
            canvas.restore()
        }

        // 2. Layered molten Doctor Strange fiery ring halo + white-hot core + eldritch arc ticks
        val ringFade = (igniteT * endFade).coerceIn(0f, 1f)
        if (ringR < maxDiag * 1.15f && ringFade > 0.01f) {
            // Outer fiery amber plasma bloom
            glowPaint.strokeWidth = 22f * d
            glowPaint.color = Color.argb((75 * ringFade).toInt().coerceIn(0, 255), 234, 88, 12)
            canvas.drawCircle(cx, cy, ringR, glowPaint)

            // Mid molten sling-ring gold
            glowPaint.strokeWidth = 10f * d
            glowPaint.color = Color.argb((175 * ringFade).toInt().coerceIn(0, 255), 245, 158, 11)
            canvas.drawCircle(cx, cy, ringR, glowPaint)

            // Flickering white-hot inner plasma filament
            glowPaint.strokeWidth = 3.2f * d
            glowPaint.color = Color.argb((235 * ringFade).toInt().coerceIn(0, 255), 254, 243, 199)
            canvas.drawCircle(cx, cy, ringR, glowPaint)

            // Rotating eldritch mandala arcs hugging the portal perimeter
            runePaint.strokeWidth = 2.0f * d
            runePaint.color = Color.argb((165 * ringFade).toInt().coerceIn(0, 255), 251, 191, 36)
            val arcR = ringR + 6f * d
            for (k in 0 until 8) {
                val startDeg = spinAngle + k * 45f
                canvas.drawArc(
                    cx - arcR, cy - arcR, cx + arcR, cy + arcR,
                    startDeg, 22f, false, runePaint
                )
            }
            runePaint.strokeWidth = 1.4f * d
            runePaint.color = Color.argb((140 * ringFade).toInt().coerceIn(0, 255), 253, 224, 71)
            val innerArcR = (ringR - 6f * d).coerceAtLeast(2f * d)
            for (k in 0 until 6) {
                val startDeg = -spinAngle * 1.35f + k * 60f
                canvas.drawArc(
                    cx - innerArcR, cy - innerArcR, cx + innerArcR, cy + innerArcR,
                    startDeg, 26f, false, runePaint
                )
            }
        }

        // 3. Tangential fiery spark streaks whipping off the spinning ring
        val emitQuota = if (progress < 0.84f) 18 else 0
        val spinBoost = 0.85f + 0.55f * (1f - openT)
        stepSparks(dt, cx, cy, ringR, emitQuota, spinBoost)

        for (i in 0 until maxSparks) {
            val l = life[i]
            if (l <= 0f) continue
            val norm = (l / maxLife[i]).coerceIn(0f, 1f)
            val a = (255f * norm * endFade).toInt().coerceIn(0, 255)
            val col = when {
                norm > 0.72f -> Color.argb(a, 255, 251, 235) // White-hot core
                norm > 0.42f -> Color.argb(a, 251, 191, 36)  // Sling-ring gold
                else -> Color.argb(a, 234, 88, 12)           // Fiery ember orange
            }
            sparkPaint.strokeWidth = sparkW[i] * (0.45f + 0.55f * norm)
            sparkPaint.color = col
            canvas.drawLine(prevX[i], prevY[i], px[i], py[i], sparkPaint)

            if (norm > 0.55f) {
                emberDotPaint.color = Color.argb(a, 255, 255, 255)
                canvas.drawCircle(px[i], py[i], sparkW[i] * 0.48f, emberDotPaint)
            }
        }
    }

    private fun startPortal(hostRoot: ViewGroup, onPortalOpen: () -> Unit, onComplete: () -> Unit) {
        onPortalOpenCb = onPortalOpen
        onCompleteCb = onComplete
        hostRoot.addView(
            this,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)

        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1650L
            interpolator = LinearInterpolator()
            addUpdateListener { va ->
                progress = va.animatedValue as Float
                if (!portalOpened && progress >= 0.21f) {
                    portalOpened = true
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    onPortalOpenCb?.invoke()
                }
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    finishAndDetach(hostRoot)
                }
                override fun onAnimationCancel(animation: Animator) {
                    finishAndDetach(hostRoot)
                }
            })
            start()
        }
    }

    private fun finishAndDetach(hostRoot: ViewGroup) {
        if (finished) return
        finished = true
        if (!portalOpened) {
            portalOpened = true
            onPortalOpenCb?.invoke()
        }
        hostRoot.removeView(this)
        onCompleteCb?.invoke()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        animator?.cancel()
        animator = null
    }

    companion object {
        fun play(hostRoot: ViewGroup, onPortalOpen: () -> Unit, onComplete: () -> Unit = {}) {
            SlingRingPortalView(hostRoot.context).startPortal(hostRoot, onPortalOpen, onComplete)
        }
    }
}
