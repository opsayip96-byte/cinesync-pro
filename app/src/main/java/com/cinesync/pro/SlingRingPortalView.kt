package com.cinesync.pro

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.BlendMode
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Region
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

class SlingRingPortalView(context: Context) : View(context) {

    private val d = resources.displayMetrics.density
    private var progress = 0f
    private var elapsedSec = 0f
    private var lastFrameNs = 0L
    private var portalOpened = false
    private var flyHapticFired = false
    private var finished = false
    private var animator: ValueAnimator? = null
    private var onPortalOpenCb: (() -> Unit)? = null
    private var onCompleteCb: (() -> Unit)? = null

    private val holePath = Path()
    private val flamePath = Path()
    private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val shaderPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fallbackFlamePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val sparkGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val sparkCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val emberPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rimSpillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    // 460 zero-allocation ballistic sparks (0=tangential whip, 1=vortex hugger, 2=bokeh ember)
    private val maxSparks = 460
    private val px = FloatArray(maxSparks)
    private val py = FloatArray(maxSparks)
    private val prevX = FloatArray(maxSparks)
    private val prevY = FloatArray(maxSparks)
    private val vx = FloatArray(maxSparks)
    private val vy = FloatArray(maxSparks)
    private val life = FloatArray(maxSparks)
    private val maxLife = FloatArray(maxSparks)
    private val sparkW = FloatArray(maxSparks)
    private val sparkKind = IntArray(maxSparks)
    private val sparkPhase = FloatArray(maxSparks)

    private var fireShader: Any? = null

    init {
        isClickable = true
        isFocusable = true
        elevation = 140f * d

        // Hardware additive light blending so overlapping molten sparks bloom blinding white-gold
        val additivePaints = arrayOf(shaderPaint, fallbackFlamePaint, sparkGlowPaint, sparkCorePaint, emberPaint, rimSpillPaint)
        for (pt in additivePaints) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                pt.blendMode = BlendMode.PLUS
            } else {
                pt.xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD)
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            fireShader = try {
                RuntimeShader(PORTAL_AGSL)
            } catch (_: Throwable) {
                null
            }
        }
    }

    private fun spawnSpark(
        i: Int,
        cx: Float,
        cy: Float,
        ringR: Float,
        forcedAngle: Float?,
        spinBoost: Float,
        burstSpread: Float
    ) {
        val a = forcedAngle ?: (Random.nextFloat() * (2f * PI.toFloat()))
        val rJitter = (Random.nextFloat() - 0.5f) * 9f * d
        val r = (ringR + rJitter).coerceAtLeast(4f * d)
        val sx = cx + cos(a) * r
        val sy = cy + sin(a) * r

        // Clockwise tangent in Android screen space (+Y down)
        val tx = -sin(a)
        val ty = cos(a)
        val rx = cos(a)
        val ry = sin(a)

        val roll = Random.nextFloat()
        val kind = when {
            roll < 0.72f -> 0 // Blazing tangential whip streak
            roll < 0.87f -> 1 // High-speed vortex ring hugger
            else -> 2         // Slower glowing golden bokeh ember
        }
        sparkKind[i] = kind
        sparkPhase[i] = Random.nextFloat() * 18f

        val tangSpd = when (kind) {
            0 -> (210f + Random.nextFloat() * 360f) * d * spinBoost
            1 -> (320f + Random.nextFloat() * 260f) * d * spinBoost
            else -> (70f + Random.nextFloat() * 140f) * d
        }
        val outSpd = when (kind) {
            0 -> (35f + Random.nextFloat() * 155f) * d * burstSpread
            1 -> (-12f + Random.nextFloat() * 48f) * d
            else -> (40f + Random.nextFloat() * 130f) * d * burstSpread
        }

        px[i] = sx
        py[i] = sy
        val tail = if (kind == 1) 7f * d else 5f * d
        prevX[i] = sx - tx * tail
        prevY[i] = sy - ty * tail
        vx[i] = tx * tangSpd + rx * outSpd
        vy[i] = ty * tangSpd + ry * outSpd

        val l = when (kind) {
            0 -> 0.34f + Random.nextFloat() * 0.56f
            1 -> 0.18f + Random.nextFloat() * 0.28f
            else -> 0.55f + Random.nextFloat() * 0.65f
        }
        life[i] = l
        maxLife[i] = l
        sparkW[i] = when (kind) {
            0 -> (1.0f + Random.nextFloat() * 1.9f) * d
            1 -> (1.2f + Random.nextFloat() * 1.5f) * d
            else -> (1.8f + Random.nextFloat() * 2.4f) * d
        }
    }

    private fun stepSparks(
        dt: Float,
        cx: Float,
        cy: Float,
        ringR: Float,
        emitQuota: Int,
        headAngle: Float?,
        spinBoost: Float,
        burstSpread: Float
    ) {
        var emitted = 0
        for (i in 0 until maxSparks) {
            if (life[i] > 0f) {
                prevX[i] = px[i]
                prevY[i] = py[i]
                px[i] += vx[i] * dt
                py[i] += vy[i] * dt
                val drag = when (sparkKind[i]) {
                    1 -> 0.945f
                    2 -> 0.978f
                    else -> 0.958f
                }
                val grav = if (sparkKind[i] == 2) 85f * d else 235f * d
                vx[i] *= drag
                vy[i] = vy[i] * drag + grav * dt
                life[i] -= dt * 1.42f
            } else if (emitted < emitQuota) {
                val forced = if (headAngle != null) {
                    headAngle - Random.nextFloat() * 0.42f
                } else {
                    null
                }
                spawnSpark(i, cx, cy, ringR, forced, spinBoost, burstSpread)
                emitted++
            }
        }
    }

    private fun drawFallbackTurbulentRing(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        ringR: Float,
        ringWidth: Float,
        intensity: Float,
        igniteT: Float,
        headAngle: Float
    ) {
        val segs = 72
        val maxSpan = if (igniteT < 0.99f) (1.2f + igniteT * (2f * PI.toFloat() - 1.2f)) else (2f * PI.toFloat())
        val startA = headAngle - maxSpan

        for (layer in 0 until 3) {
            flamePath.reset()
            val freq1 = if (layer == 0) 7f else if (layer == 1) 11f else 15f
            val freq2 = if (layer == 0) 13f else if (layer == 1) 19f else 23f
            val amp = ringWidth * (if (layer == 0) 0.48f else if (layer == 1) 0.30f else 0.16f)
            val spin = elapsedSec * (if (layer == 0) 5.5f else if (layer == 1) -8.2f else 11.4f)

            for (s in 0..segs) {
                val frac = s.toFloat() / segs
                val a = startA + frac * maxSpan
                val turb = sin(a * freq1 + spin) * amp * 0.65f + cos(a * freq2 - spin * 1.3f) * amp * 0.35f
                val r = (ringR + turb).coerceAtLeast(3f * d)
                val x = cx + cos(a) * r
                val y = cy + sin(a) * r
                if (s == 0) flamePath.moveTo(x, y) else flamePath.lineTo(x, y)
            }
            if (igniteT >= 0.99f) flamePath.close()

            when (layer) {
                0 -> {
                    fallbackFlamePaint.strokeWidth = ringWidth * 1.45f
                    fallbackFlamePaint.color = Color.argb((110 * intensity).toInt().coerceIn(0, 255), 234, 72, 8)
                }
                1 -> {
                    fallbackFlamePaint.strokeWidth = ringWidth * 0.65f
                    fallbackFlamePaint.color = Color.argb((185 * intensity).toInt().coerceIn(0, 255), 251, 165, 22)
                }
                else -> {
                    fallbackFlamePaint.strokeWidth = ringWidth * 0.24f
                    fallbackFlamePaint.color = Color.argb((235 * intensity).toInt().coerceIn(0, 255), 255, 248, 214)
                }
            }
            canvas.drawPath(flamePath, fallbackFlamePaint)
        }
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val nowNs = System.nanoTime()
        val dt = if (lastFrameNs == 0L) 0.016f else ((nowNs - lastFrameNs) / 1_000_000_000f).coerceIn(0.004f, 0.033f)
        lastFrameNs = nowNs
        elapsedSec += dt

        val cx = w * 0.5f
        val cy = h * 0.48f
        val maxDiag = hypot(cx, cy.coerceAtLeast(h - cy)) * 1.24f
        val heroR = min(w, h) * 0.37f

        // Phase 1 (0.00..0.24): Sling-ring comet whips into a blazing circle on pitch-black
        // Phase 2 (0.24..0.44): Dimensional tear opens, framing the live Cinema Room inside fire
        // Phase 3 (0.44..0.88): Camera surges straight through the expanding fiery portal
        // Phase 4 (0.88..1.00): Residual embers cool & vanish cleanly
        val igniteT = (progress / 0.24f).coerceIn(0f, 1f)
        val igniteEase = 1f - (1f - igniteT) * (1f - igniteT)
        val holdT = ((progress - 0.24f) / 0.20f).coerceIn(0f, 1f)
        val expandT = ((progress - 0.44f) / 0.44f).coerceIn(0f, 1f)
        val expandAccel = expandT * expandT * (0.35f + 0.65f * expandT)
        val endFade = if (progress > 0.86f) ((1f - progress) / 0.14f).coerceIn(0f, 1f) else 1f

        val ringR = when {
            progress < 0.24f -> (14f * d) + (heroR * 0.88f - 14f * d) * igniteEase
            progress < 0.44f -> heroR * (0.88f + 0.12f * holdT)
            else -> heroR + (maxDiag - heroR) * expandAccel
        }

        // Dimensional aperture snaps open right after the full fiery loop completes
        val tearT = ((progress - 0.24f) / 0.11f).coerceIn(0f, 1f)
        val tearSmooth = tearT * tearT * (3f - 2f * tearT)
        val holeR = if (progress > 0.24f) (ringR - 4f * d).coerceAtLeast(0f) * tearSmooth else 0f

        val headAngle = -1.5707964f + igniteT * (2f * PI.toFloat() * 1.45f) + elapsedSec * 5.2f
        val tearFlash = if (progress in 0.24f..0.40f) {
            sin(((progress - 0.24f) / 0.16f) * PI.toFloat()).coerceIn(0f, 1f)
        } else {
            0f
        }

        // 1. Pitch-black #000000 veil with circular dimensional cutout revealing the Cinema Room
        val scrimAlpha = (255f * (progress / 0.08f).coerceIn(0f, 1f) * endFade).toInt().coerceIn(0, 255)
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

        // 2. Real-time GPU AGSL turbulent fire ring (or procedural multi-harmonic fallback)
        val ringWidth = (15f + 14f * expandT) * d
        val ringIntensity = ((0.35f + 0.65f * igniteT) * endFade).coerceIn(0f, 1f)
        if (ringR < maxDiag * 1.18f && ringIntensity > 0.01f) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && fireShader is RuntimeShader) {
                val sh = fireShader as RuntimeShader
                sh.setFloatUniform("iCenter", cx, cy)
                sh.setFloatUniform("iTime", elapsedSec)
                sh.setFloatUniform("iRadius", ringR)
                sh.setFloatUniform("iRingWidth", ringWidth)
                sh.setFloatUniform("iIntensity", ringIntensity)
                sh.setFloatUniform("iIgnite", igniteT)
                sh.setFloatUniform("iHeadAngle", headAngle)
                sh.setFloatUniform("iTear", tearFlash)
                shaderPaint.shader = sh
                canvas.drawRect(0f, 0f, w, h, shaderPaint)
            } else {
                drawFallbackTurbulentRing(canvas, cx, cy, ringR, ringWidth, ringIntensity, igniteT, headAngle)
            }

            // Subtle warm amber bounce light spilling just inside the open Cinema Room edge
            if (holeR > 24f * d) {
                rimSpillPaint.strokeWidth = 22f * d
                rimSpillPaint.color = Color.argb((42 * ringIntensity).toInt().coerceIn(0, 255), 255, 130, 24)
                canvas.drawCircle(cx, cy, (holeR - 6f * d).coerceAtLeast(1f), rimSpillPaint)
            }
        }

        // 3. 460+ Physics-driven additive molten sparks & glowing bokeh embers
        val emitQuota = when {
            progress < 0.24f -> 26
            progress < 0.84f -> 36
            else -> 0
        }
        val spinBoost = if (progress < 0.24f) 1.35f else (1.15f - 0.30f * expandT)
        val burstSpread = 0.9f + 0.9f * expandT
        stepSparks(
            dt = dt,
            cx = cx,
            cy = cy,
            ringR = ringR,
            emitQuota = emitQuota,
            headAngle = if (progress < 0.23f) headAngle else null,
            spinBoost = spinBoost,
            burstSpread = burstSpread
        )

        for (i in 0 until maxSparks) {
            val l = life[i]
            if (l <= 0f) continue
            val norm = (l / maxLife[i]).coerceIn(0f, 1f)
            val flicker = 0.72f + 0.28f * sin(elapsedSec * 38f + sparkPhase[i])
            val intensity = (norm * flicker * endFade).coerceIn(0f, 1f)
            if (intensity <= 0.02f) continue

            if (sparkKind[i] == 2) {
                // Soft glowing bokeh ember drifting outward
                val rad = sparkW[i] * (0.55f + 0.65f * norm)
                emberPaint.color = Color.argb((120 * intensity).toInt().coerceIn(0, 255), 245, 118, 12)
                canvas.drawCircle(px[i], py[i], rad * 2.1f, emberPaint)
                emberPaint.color = Color.argb((225 * intensity).toInt().coerceIn(0, 255), 255, 240, 185)
                canvas.drawCircle(px[i], py[i], rad * 0.65f, emberPaint)
            } else {
                // Two-pass additive molten spark streak (fiery orange sheath + white-hot filament)
                val sw = sparkW[i] * (0.40f + 0.65f * norm)
                sparkGlowPaint.strokeWidth = sw * 2.6f
                sparkGlowPaint.color = Color.argb((145 * intensity).toInt().coerceIn(0, 255), 240, 82, 8)
                canvas.drawLine(prevX[i], prevY[i], px[i], py[i], sparkGlowPaint)

                sparkCorePaint.strokeWidth = sw * 0.90f
                val coreCol = when {
                    norm > 0.62f -> Color.argb((245 * intensity).toInt().coerceIn(0, 255), 255, 252, 232)
                    norm > 0.30f -> Color.argb((230 * intensity).toInt().coerceIn(0, 255), 255, 198, 52)
                    else -> Color.argb((205 * intensity).toInt().coerceIn(0, 255), 234, 88, 12)
                }
                sparkCorePaint.color = coreCol
                canvas.drawLine(prevX[i], prevY[i], px[i], py[i], sparkCorePaint)
            }
        }

        // Blazing comet spark head during Phase 1 Sling-Ring whip
        if (progress < 0.26f) {
            val headFade = (1f - ((progress - 0.18f) / 0.08f).coerceIn(0f, 1f))
            val hx = cx + cos(headAngle) * ringR
            val hy = cy + sin(headAngle) * ringR
            emberPaint.shader = RadialGradient(
                hx, hy, 26f * d,
                intArrayOf(
                    Color.argb((255 * headFade).toInt().coerceIn(0, 255), 255, 254, 240),
                    Color.argb((200 * headFade).toInt().coerceIn(0, 255), 255, 168, 24),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.38f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(hx, hy, 26f * d, emberPaint)
            emberPaint.shader = null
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
            duration = 2150L
            interpolator = LinearInterpolator()
            addUpdateListener { va ->
                progress = va.animatedValue as Float
                if (!portalOpened && progress >= 0.23f) {
                    portalOpened = true
                    performHapticFeedback(HapticFeedbackConstants.KEYBOARD_TAP)
                    onPortalOpenCb?.invoke()
                }
                if (!flyHapticFired && progress >= 0.45f) {
                    flyHapticFired = true
                    performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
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
        private const val PORTAL_AGSL = """
            uniform float2 iCenter;
            uniform float iTime;
            uniform float iRadius;
            uniform float iRingWidth;
            uniform float iIntensity;
            uniform float iIgnite;
            uniform float iHeadAngle;
            uniform float iTear;

            float hash(float2 p) {
                return fract(sin(dot(p, float2(127.1, 311.7))) * 43758.5453123);
            }

            float noise(float2 p) {
                float2 i = floor(p);
                float2 f = fract(p);
                float2 u = f * f * (3.0 - 2.0 * f);
                float a = hash(i);
                float b = hash(i + float2(1.0, 0.0));
                float c = hash(i + float2(0.0, 1.0));
                float d = hash(i + float2(1.0, 1.0));
                return mix(mix(a, b, u.x), mix(c, d, u.x), u.y);
            }

            float fbm(float2 p) {
                float v = 0.0;
                float a = 0.52;
                for (int i = 0; i < 4; i++) {
                    v += a * noise(p);
                    p = p * 2.07 + float2(13.4, 7.9);
                    a *= 0.50;
                }
                return v;
            }

            float wrap2Pi(float a) {
                return a - 6.2831853 * floor(a / 6.2831853);
            }

            half4 main(float2 fragCoord) {
                float2 p = fragCoord - iCenter;
                float dist = length(p);

                // Early exit far outside the fire halo for ultra-low GPU cost
                float maxBand = iRingWidth * 4.2 + 24.0;
                if (abs(dist - iRadius) > maxBand && iTear <= 0.005) {
                    return half4(0.0);
                }

                float2 dir = p / max(dist, 0.001);
                float ang = atan(p.y, p.x);

                // Seamless counter-rotating polar coordinates (zero 360-degree seam)
                float s1 = iTime * 2.85;
                float c1 = cos(s1);
                float sn1 = sin(s1);
                float2 rDir1 = float2(dir.x * c1 - dir.y * sn1, dir.x * sn1 + dir.y * c1);

                float s2 = -iTime * 4.9;
                float c2 = cos(s2);
                float sn2 = sin(s2);
                float2 rDir2 = float2(dir.x * c2 - dir.y * sn2, dir.x * sn2 + dir.y * c2);

                float n1 = fbm(rDir1 * 3.8 + float2(dist * 0.008 - iTime * 1.4, iTime * 0.55));
                float n2 = fbm(rDir2 * 7.6 + float2(-iTime * 0.85, dist * 0.011 + iTime * 0.9));

                // Turbulent jagged ring displacement & licking tangential fire wisps
                float jitter = (n1 - 0.5) * iRingWidth * 1.25 + (n2 - 0.5) * iRingWidth * 0.58;
                float dRing = abs(dist - (iRadius + jitter));

                float core = exp(-dRing / max(iRingWidth * 0.14, 1.0)) * (0.68 + 0.95 * n2);
                float flames = exp(-dRing / max(iRingWidth * 0.54, 1.0)) * (0.48 + 1.20 * n1);
                float halo = exp(-dRing / max(iRingWidth * 2.15, 1.0)) * 0.52;

                float outerBias = smoothstep(-iRingWidth * 0.3, iRingWidth * 2.2, dist - iRadius);
                float wispD = abs(dist - (iRadius + iRingWidth * 0.55 + (n1 - 0.5) * iRingWidth * 1.4));
                float wisps = exp(-wispD / max(iRingWidth * 0.90, 1.0)) * pow(max(n1 * n2 * 2.25, 0.0), 1.55) * (0.45 + 0.75 * outerBias);

                // Phase 1 sling-ring comet arc mask transitioning seamlessly to full 360 ring
                float behind = wrap2Pi(iHeadAngle - ang);
                float trailSpan = mix(1.35, 6.2831853, iIgnite);
                float arcMask = 1.0 - smoothstep(0.0, trailSpan, behind);
                arcMask = mix(arcMask, 1.0, smoothstep(0.76, 1.0, iIgnite));
                float headBoost = exp(-behind * 6.5) * (1.0 - smoothstep(0.80, 1.0, iIgnite)) * 2.0;

                float energy = (core * 1.35 + flames * 0.98 + halo + wisps * 1.45 + headBoost * core) * arcMask * iIntensity;

                // Physical blackbody molten fire ramp (deep crimson -> tangerine -> gold -> white-hot)
                float3 col = float3(0.0);
                col += float3(0.92, 0.18, 0.01) * smoothstep(0.02, 0.55, energy) * 1.15;
                col += float3(1.00, 0.56, 0.06) * smoothstep(0.24, 0.88, energy) * 1.30;
                col += float3(1.00, 0.95, 0.76) * smoothstep(0.68, 1.45, energy) * 1.55;

                // Brief golden dimensional flare as the aperture tears open
                if (iTear > 0.005 && dist < iRadius * 1.15) {
                    float tearGlow = exp(-dist / max(iRadius * 0.68, 1.0)) * iTear * 0.58;
                    col += float3(1.0, 0.68, 0.22) * tearGlow;
                }

                col = clamp(col, 0.0, 1.0);
                float a = clamp(max(col.r, max(col.g, col.b)), 0.0, 1.0);
                return half4(col, a);
            }
        """

        fun play(hostRoot: ViewGroup, onPortalOpen: () -> Unit, onComplete: () -> Unit = {}) {
            SlingRingPortalView(hostRoot.context).startPortal(hostRoot, onPortalOpen, onComplete)
        }
    }
}
