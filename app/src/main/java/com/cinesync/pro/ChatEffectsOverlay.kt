package com.cinesync.pro

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/**
 * Lightweight 60fps Canvas particle overlay for chat box celebrations.
 * Runs at 0% CPU when idle and never intercepts touch events.
 */
class ChatEffectsOverlay @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    enum class EffectType(val badge: String) {
        FIREWORKS("🎆 KOLLAM!"),
        HEARTS("💖 NANNIYUNDE!"),
        CONFETTI("🎉 HAHA!"),
        STARBURST("✨ MASS SCENE!"),
        WELCOME("")
    }

    private data class Particle(
        var x: Float,
        var y: Float,
        var vx: Float,
        var vy: Float,
        var size: Float,
        var color: Int,
        var alpha: Float,
        var life: Float,
        var maxLife: Float,
        var gravity: Float,
        var drag: Float,
        var shape: Int, // 0=spark, 1=heart, 2=confetti, 3=star, 4=rocket
        var rot: Float = 0f,
        var vrot: Float = 0f,
        var phase: Float = 0f
    )

    private val particles = ArrayList<Particle>(160)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#CC0F172A") }
    private val badgeStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.parseColor("#6638BDF8")
    }
    private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }
    private val badgeRect = RectF()

    private var activeBadge = ""
    private var badgeEndMs = 0L
    private var lastFrameNs = 0L
    private var animating = false

    private val fireColors = intArrayOf(
        Color.parseColor("#FF6B00"), Color.parseColor("#FFD166"),
        Color.parseColor("#FF2E63"), Color.parseColor("#38BDF8"),
        Color.parseColor("#34D399"), Color.parseColor("#C084FC")
    )
    private val heartColors = intArrayOf(
        Color.parseColor("#FB7185"), Color.parseColor("#F43F5E"),
        Color.parseColor("#F472B6"), Color.parseColor("#FBBF24")
    )

    init {
        isClickable = false
        isFocusable = false
    }

    fun trigger(type: EffectType) {
        if (width <= 0 || height <= 0) {
            post { trigger(type) }
            return
        }
        val d = resources.displayMetrics.density
        if (type.badge.isNotEmpty()) {
            activeBadge = type.badge
            badgeEndMs = System.currentTimeMillis() + 1700L
        }
        when (type) {
            EffectType.FIREWORKS -> {
                spawnRocket(width * 0.24f, d)
                spawnRocket(width * 0.52f, d)
                spawnRocket(width * 0.78f, d)
                postDelayed({ if (width > 0) spawnBurst(width * 0.38f, height * 0.34f, d, 34) }, 280L)
                postDelayed({ if (width > 0) spawnBurst(width * 0.66f, height * 0.28f, d, 34) }, 520L)
            }
            EffectType.HEARTS -> {
                repeat(24) {
                    particles.add(
                        Particle(
                            x = width * (0.12f + Random.nextFloat() * 0.76f),
                            y = height * (0.72f + Random.nextFloat() * 0.25f),
                            vx = (Random.nextFloat() - 0.5f) * 35f * d,
                            vy = -(90f + Random.nextFloat() * 95f) * d,
                            size = (11f + Random.nextFloat() * 9f) * d,
                            color = heartColors[Random.nextInt(heartColors.size)],
                            alpha = 1f,
                            life = 0f,
                            maxLife = 1.6f + Random.nextFloat() * 0.9f,
                            gravity = -12f * d,
                            drag = 0.99f,
                            shape = 1,
                            phase = Random.nextFloat() * 6.28f
                        )
                    )
                }
            }
            EffectType.CONFETTI -> {
                repeat(48) { i ->
                    val left = i % 2 == 0
                    val sx = if (left) width * 0.08f else width * 0.92f
                    val dir = if (left) 1f else -1f
                    particles.add(
                        Particle(
                            x = sx,
                            y = height * 0.88f,
                            vx = dir * (80f + Random.nextFloat() * 210f) * d,
                            vy = -(220f + Random.nextFloat() * 190f) * d,
                            size = (5f + Random.nextFloat() * 5f) * d,
                            color = fireColors[Random.nextInt(fireColors.size)],
                            alpha = 1f,
                            life = 0f,
                            maxLife = 1.7f + Random.nextFloat() * 0.8f,
                            gravity = 280f * d,
                            drag = 0.985f,
                            shape = 2,
                            rot = Random.nextFloat() * 360f,
                            vrot = (Random.nextFloat() - 0.5f) * 420f
                        )
                    )
                }
            }
            EffectType.STARBURST -> {
                val cx = width * 0.5f
                val cy = height * 0.42f
                repeat(40) {
                    val ang = Random.nextFloat() * 6.283f
                    val spd = (65f + Random.nextFloat() * 190f) * d
                    particles.add(
                        Particle(
                            x = cx, y = cy,
                            vx = cos(ang) * spd, vy = sin(ang) * spd,
                            size = (4.5f + Random.nextFloat() * 5.5f) * d,
                            color = if (it % 2 == 0) Color.parseColor("#38BDF8") else Color.parseColor("#FDE047"),
                            alpha = 1f, life = 0f, maxLife = 1.15f + Random.nextFloat() * 0.55f,
                            gravity = 40f * d, drag = 0.95f, shape = 3
                        )
                    )
                }
            }
            EffectType.WELCOME -> {
                repeat(16) {
                    particles.add(
                        Particle(
                            x = width * (0.2f + Random.nextFloat() * 0.6f),
                            y = height * 0.82f,
                            vx = (Random.nextFloat() - 0.5f) * 55f * d,
                            vy = -(65f + Random.nextFloat() * 70f) * d,
                            size = (3.5f + Random.nextFloat() * 3.5f) * d,
                            color = if (it % 2 == 0) Color.parseColor("#34D399") else Color.parseColor("#38BDF8"),
                            alpha = 1f, life = 0f, maxLife = 1.1f + Random.nextFloat() * 0.5f,
                            gravity = 15f * d, drag = 0.98f, shape = 3
                        )
                    )
                }
            }
        }
        while (particles.size > 150) particles.removeAt(0)
        startLoop()
    }

    private fun spawnRocket(x: Float, d: Float) {
        particles.add(
            Particle(
                x = x, y = height * 0.95f,
                vx = (Random.nextFloat() - 0.5f) * 32f * d,
                vy = -(280f + Random.nextFloat() * 110f) * d,
                size = 3.5f * d,
                color = Color.parseColor("#FFE082"),
                alpha = 1f, life = 0f, maxLife = 0.42f + Random.nextFloat() * 0.16f,
                gravity = 120f * d, drag = 0.99f, shape = 4
            )
        )
    }

    private fun spawnBurst(cx: Float, cy: Float, d: Float, count: Int) {
        val baseColor = fireColors[Random.nextInt(fireColors.size)]
        val accentColor = fireColors[Random.nextInt(fireColors.size)]
        repeat(count) { i ->
            val ang = (i.toFloat() / count) * 6.283f + (Random.nextFloat() - 0.5f) * 0.25f
            val spd = (75f + Random.nextFloat() * 165f) * d
            particles.add(
                Particle(
                    x = cx, y = cy,
                    vx = cos(ang) * spd, vy = sin(ang) * spd,
                    size = (2.8f + Random.nextFloat() * 3.2f) * d,
                    color = if (i % 3 == 0) Color.WHITE else if (i % 2 == 0) baseColor else accentColor,
                    alpha = 1f, life = 0f, maxLife = 0.95f + Random.nextFloat() * 0.55f,
                    gravity = 195f * d, drag = 0.945f, shape = 0
                )
            )
        }
        startLoop()
    }

    private fun startLoop() {
        if (animating) return
        animating = true
        lastFrameNs = System.nanoTime()
        postInvalidateOnAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val nowMs = System.currentTimeMillis()
        val hasBadge = activeBadge.isNotEmpty() && nowMs < badgeEndMs
        if (particles.isEmpty() && !hasBadge) {
            animating = false
            return
        }

        val nowNs = System.nanoTime()
        val dt = ((nowNs - lastFrameNs) / 1_000_000_000f).coerceIn(0.004f, 0.05f)
        lastFrameNs = nowNs
        val d = resources.displayMetrics.density

        val toExplode = ArrayList<Pair<Float, Float>>(4)
        var i = particles.size - 1
        while (i >= 0) {
            val pt = particles[i]
            pt.life += dt
            if (pt.life >= pt.maxLife) {
                if (pt.shape == 4) toExplode.add(pt.x to pt.y)
                particles.removeAt(i)
                i--
                continue
            }
            pt.vx *= pt.drag
            pt.vy = pt.vy * pt.drag + pt.gravity * dt
            pt.x += pt.vx * dt
            if (pt.shape == 1) pt.x += sin(pt.life * 5f + pt.phase) * 28f * d * dt
            pt.y += pt.vy * dt
            pt.rot += pt.vrot * dt

            val progress = pt.life / pt.maxLife
            val alphaInt = ((1f - progress * progress) * 255f).toInt().coerceIn(0, 255)
            paint.color = pt.color
            paint.alpha = alphaInt

            when (pt.shape) {
                0, 4 -> {
                    paint.strokeWidth = pt.size * 0.7f
                    canvas.drawLine(pt.x, pt.y, pt.x - pt.vx * 0.045f, pt.y - pt.vy * 0.045f, paint)
                    canvas.drawCircle(pt.x, pt.y, pt.size * (1f - progress * 0.4f), paint)
                }
                1 -> {
                    paint.textSize = pt.size * (1.15f - progress * 0.25f)
                    canvas.drawText("❤", pt.x, pt.y, paint)
                }
                2 -> {
                    canvas.save()
                    canvas.translate(pt.x, pt.y)
                    canvas.rotate(pt.rot)
                    canvas.drawRect(-pt.size, -pt.size * 0.45f, pt.size, pt.size * 0.45f, paint)
                    canvas.restore()
                }
                3 -> {
                    val r = pt.size * (1f - progress * 0.35f)
                    paint.strokeWidth = 1.8f * d
                    canvas.drawLine(pt.x - r, pt.y, pt.x + r, pt.y, paint)
                    canvas.drawLine(pt.x, pt.y - r, pt.x, pt.y + r, paint)
                    canvas.drawCircle(pt.x, pt.y, r * 0.35f, paint)
                }
            }
            i--
        }

        for ((ex, ey) in toExplode) {
            spawnBurst(ex, ey, d, 30)
        }

        if (hasBadge) {
            val rem = (badgeEndMs - nowMs).coerceAtLeast(0L)
            val fade = (rem / 450f).coerceIn(0f, 1f)
            badgeTextPaint.textSize = 13f * d
            badgeTextPaint.alpha = (fade * 255).toInt()
            badgeBgPaint.alpha = (fade * 215).toInt()
            badgeStrokePaint.strokeWidth = 1f * d
            badgeStrokePaint.alpha = (fade * 140).toInt()

            val tw = badgeTextPaint.measureText(activeBadge)
            val pw = tw + 28f * d
            val ph = 28f * d
            val cx = width * 0.5f
            val top = 12f * d
            badgeRect.set(cx - pw / 2f, top, cx + pw / 2f, top + ph)
            canvas.drawRoundRect(badgeRect, ph / 2f, ph / 2f, badgeBgPaint)
            canvas.drawRoundRect(badgeRect, ph / 2f, ph / 2f, badgeStrokePaint)
            canvas.drawText(activeBadge, cx, top + ph * 0.68f, badgeTextPaint)
        }

        if (particles.isNotEmpty() || hasBadge) {
            postInvalidateOnAnimation()
        } else {
            animating = false
        }
    }

    companion object {
        fun detectEffect(rawText: String): EffectType? {
            val t = rawText.lowercase(Locale.US).trim()
            if (t.isEmpty()) return null
            return when {
                t.contains("kollam") || t.contains("pwoli") || t.contains("poli") ||
                    t.contains("adipoli") || t.contains("kidilan") || t.contains("mass") ||
                    t.contains("fire") || t.contains("boom") || t.contains("🎆") || t.contains("🔥") -> EffectType.FIREWORKS
                t.contains("nanniyunde") || t.contains("nanni") || t.contains("thanks") ||
                    t.contains("thank you") || t.contains("love") || t.contains("ishtam") ||
                    t.contains("uyir") || t.contains("❤") || t.contains("💖") -> EffectType.HEARTS
                t.contains("haha") || t.contains("hehe") || t.contains("lol") ||
                    t.contains("lmao") || t.contains("chirichu") || t.contains("😂") ||
                    t.contains("🤣") || t.contains("🎉") -> EffectType.CONFETTI
                t.contains("goosebumps") || t.contains("vere level") || t.contains("cinema") ||
                    t.contains("peak") || t.contains("wow") || t.contains("omg") ||
                    t.contains("scene") || t.contains("🤯") -> EffectType.STARBURST
                else -> null
            }
        }
    }
}
