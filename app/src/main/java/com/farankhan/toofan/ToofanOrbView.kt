package com.farankhan.toofan

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

class ToofanOrbView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var orbState: OrbState = OrbState.IDLE
    private var phase: Float = 0f
    private var audioEnergy: Float = 0f
    private var smoothedEnergy: Float = 0f

    private val corePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint1 = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val ringPaint2 = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val dashedRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        pathEffect = DashPathEffect(floatArrayOf(12f, 10f), 0f)
    }
    private val particlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val wavePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val arcRect1 = RectF()
    private val arcRect2 = RectF()

    private val particleCount = 24
    private val particleSpeeds = FloatArray(particleCount) { i -> 0.45f + (i % 5) * 0.18f }
    private val particleRadii = FloatArray(particleCount) { i -> 0.54f + (i % 4) * 0.095f }

    fun setOrbState(state: OrbState) {
        orbState = state
        invalidate()
    }

    fun setAudioLevel(rmsdB: Float) {
        val norm = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
        audioEnergy = norm
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width * 0.5f
        val cy = height * 0.5f
        val maxR = min(width, height) * 0.48f
        if (maxR <= 0f) return

        val speed = when (orbState) {
            OrbState.IDLE -> 0.018f
            OrbState.LISTENING -> 0.045f
            OrbState.THINKING -> 0.075f
            OrbState.SPEAKING -> 0.052f
        }
        phase += speed
        if (phase > 10000f) phase = 0f

        val targetEnergy = when (orbState) {
            OrbState.LISTENING -> audioEnergy
            OrbState.SPEAKING -> 0.35f + 0.45f * ((sin(phase * 4.5f) + 1f) * 0.5f)
            OrbState.THINKING -> 0.30f + 0.20f * ((sin(phase * 3f) + 1f) * 0.5f)
            OrbState.IDLE -> 0.08f + 0.08f * ((sin(phase * 1.4f) + 1f) * 0.5f)
        }
        smoothedEnergy += (targetEnergy - smoothedEnergy) * 0.22f

        val (primaryColor, accentColor, glowColor) = when (orbState) {
            OrbState.IDLE -> Triple(Color.parseColor("#FFB703"), Color.parseColor("#D97706"), Color.parseColor("#55FFB703"))
            OrbState.LISTENING -> Triple(Color.parseColor("#00E5FF"), Color.parseColor("#38BDF8"), Color.parseColor("#6600E5FF"))
            OrbState.THINKING -> Triple(Color.parseColor("#C084FC"), Color.parseColor("#FFB703"), Color.parseColor("#66A855F7"))
            OrbState.SPEAKING -> Triple(Color.parseColor("#FF9F1C"), Color.parseColor("#FFD166"), Color.parseColor("#77FF9F1C"))
        }

        // 1. Ambient Holographic Glow Aura
        val auraRadius = maxR * (0.72f + smoothedEnergy * 0.26f)
        corePaint.shader = RadialGradient(
            cx, cy, auraRadius,
            intArrayOf(glowColor, Color.TRANSPARENT),
            floatArrayOf(0.15f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, auraRadius, corePaint)

        // 2. Outer Dashed Telemetry Ring
        dashedRingPaint.color = primaryColor
        dashedRingPaint.alpha = 110
        dashedRingPaint.strokeWidth = 2.2f
        canvas.save()
        canvas.rotate(phase * 22f, cx, cy)
        canvas.drawCircle(cx, cy, maxR * 0.88f, dashedRingPaint)
        canvas.restore()

        // 3. Dual Counter-Rotating Gyroscopic Arcs
        val r1 = maxR * 0.76f
        arcRect1.set(cx - r1, cy - r1, cx + r1, cy + r1)
        ringPaint1.color = primaryColor
        ringPaint1.strokeWidth = 4.2f
        ringPaint1.alpha = 215
        val deg1 = (phase * 58f) % 360f
        canvas.drawArc(arcRect1, deg1, 110f, false, ringPaint1)
        canvas.drawArc(arcRect1, deg1 + 180f, 95f, false, ringPaint1)

        val r2 = maxR * 0.63f
        arcRect2.set(cx - r2, cy - r2, cx + r2, cy + r2)
        ringPaint2.color = accentColor
        ringPaint2.strokeWidth = 3.2f
        ringPaint2.alpha = 190
        val deg2 = (-phase * 76f) % 360f
        canvas.drawArc(arcRect2, deg2, 130f, false, ringPaint2)
        canvas.drawArc(arcRect2, deg2 + 195f, 70f, false, ringPaint2)

        // 4. Radial Audio-Reactive Equalizer Bars
        val bars = 32
        val baseBarR = maxR * 0.44f
        wavePaint.color = primaryColor
        wavePaint.strokeWidth = 3.4f
        wavePaint.alpha = 200
        for (i in 0 until bars) {
            val angle = (2.0 * PI * i / bars) + phase * 0.6
            val harmonic = (sin(angle * 3 + phase * 5.0) * 0.5 + 0.5).toFloat()
            val barLen = maxR * (0.04f + smoothedEnergy * 0.22f * harmonic)
            val x1 = cx + (baseBarR * cos(angle)).toFloat()
            val y1 = cy + (baseBarR * sin(angle)).toFloat()
            val x2 = cx + ((baseBarR + barLen) * cos(angle)).toFloat()
            val y2 = cy + ((baseBarR + barLen) * sin(angle)).toFloat()
            canvas.drawLine(x1, y1, x2, y2, wavePaint)
        }

        // 5. Orbiting Neural Energy Particles
        for (i in 0 until particleCount) {
            val ang = phase * particleSpeeds[i] * 2.1f + (i * 2f * PI.toFloat() / particleCount)
            val rad = maxR * (particleRadii[i] + smoothedEnergy * 0.08f)
            val px = cx + rad * cos(ang)
            val py = cy + rad * sin(ang)
            particlePaint.color = if (i % 3 == 0) accentColor else primaryColor
            particlePaint.alpha = (120 + 130 * ((sin(ang * 2f) + 1f) * 0.5f)).toInt()
            canvas.drawCircle(px, py, if (i % 4 == 0) 4.2f else 2.6f, particlePaint)
        }

        // 6. Luminous Plasma Core Sphere
        val coreR = maxR * (0.36f + smoothedEnergy * 0.07f)
        corePaint.shader = RadialGradient(
            cx - coreR * 0.2f, cy - coreR * 0.2f, coreR * 1.15f,
            intArrayOf(Color.WHITE, primaryColor, Color.parseColor("#16101E")),
            floatArrayOf(0.05f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(cx, cy, coreR, corePaint)

        postInvalidateOnAnimation()
    }
}
