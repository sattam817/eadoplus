package com.custom.eado.cockpit

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.sin

/**
 * Full-bleed 3D perspective emerald lane tracks matching the approved cockpit concept.
 * Features angled 3D perspective road lanes, moving road flow pulses, and subtle ambient horizon glow.
 */
class LaneTrackCanvasView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#080B0C")
        style = Paint.Style.FILL
    }

    private val ambientGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val laneOuterGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 24f
        strokeCap = Paint.Cap.ROUND
    }

    private val laneCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 5.5f
        strokeCap = Paint.Cap.ROUND
    }

    private val flowPulsePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4.5f
        strokeCap = Paint.Cap.ROUND
    }

    private var flowPhase = 0f
    private var breathPhase = 0f
    private var speedFactor = 0.85f
    private var steeringOffset = 0f

    var onCarMotionTick: ((Float, Float) -> Unit)? = null

    private val animator = ValueAnimator.ofFloat(0f, 1000f).apply {
        duration = 6000L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            val raw = it.animatedValue as Float
            flowPhase = (raw * 0.45f * speedFactor) % 160f
            breathPhase = raw * 0.025f
            val bobY = sin(breathPhase) * (2.5f + speedFactor * 1.5f)
            val swayX = sin(breathPhase * 0.5f) * 2.0f + steeringOffset * 0.35f
            onCarMotionTick?.invoke(swayX, bobY)
            invalidate()
        }
    }

    init {
        animator.start()
    }

    fun updateSpeed(kmh: Int) {
        speedFactor = when {
            kmh <= 2 -> 0.55f // Gentle idle cruise animation so lanes always feel alive
            kmh < 40 -> 1.1f
            kmh < 90 -> 1.7f
            else -> 2.4f
        }
    }

    fun setTiltOffset(tilt: Float) {
        steeringOffset = tilt.coerceIn(-18f, 18f)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        // 1. Deep charcoal base
        canvas.drawRect(0f, 0f, w, h, bgPaint)

        // 2. Subtle emerald horizon atmosphere behind the car (no glare on car paint)
        ambientGlowPaint.shader = RadialGradient(
            w * 0.48f, h * 0.56f, w * 0.65f,
            intArrayOf(
                Color.parseColor("#24165B53"),
                Color.parseColor("#0D0F1816"),
                Color.parseColor("#00080B0C")
            ),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, h * 0.35f, w, h, ambientGlowPaint)

        // 3. 3D Perspective Angled Lane Geometry (Aligned with rear-3/4 angle of Eado Plus)
        val horizonY = h * 0.42f
        val bottomY = h * 0.99f
        val steerShift = steeringOffset * 3.0f

        // Left outer lane rail
        val lStartX = -w * 0.04f
        val lStartY = h * 0.80f
        val lEndX = w * 0.96f + steerShift
        val lEndY = horizonY

        // Right double-rail lane (matching the iconic double green lines on the right)
        val r1StartX = w * 0.16f
        val r1StartY = bottomY
        val r1EndX = w * 1.06f + steerShift
        val r1EndY = horizonY + h * 0.08f

        val r2StartX = w * 0.25f
        val r2StartY = bottomY
        val r2EndX = w * 1.12f + steerShift
        val r2EndY = horizonY + h * 0.10f

        draw3DLaneRail(canvas, lStartX, lStartY, lEndX, lEndY, isPrimary = true)
        draw3DLaneRail(canvas, r1StartX, r1StartY, r1EndX, r1EndY, isPrimary = true)
        draw3DLaneRail(canvas, r2StartX, r2StartY, r2EndX, r2EndY, isPrimary = false)

        // 4. Moving 3D Perspective Road Pulses along the lane center
        val cStartX = w * 0.06f
        val cStartY = h * 0.92f
        val cEndX = w * 1.02f + steerShift
        val cEndY = horizonY + h * 0.04f

        flowPulsePaint.shader = LinearGradient(
            cStartX, cStartY, cEndX, cEndY,
            intArrayOf(
                Color.parseColor("#00299D8F"),
                Color.parseColor("#55299D8F"),
                Color.parseColor("#221E756B"),
                Color.parseColor("#00080B0C")
            ),
            floatArrayOf(0f, 0.35f, 0.75f, 1f),
            Shader.TileMode.CLAMP
        )
        flowPulsePaint.pathEffect = DashPathEffect(floatArrayOf(36f, 124f), -flowPhase)
        canvas.drawLine(cStartX, cStartY, cEndX, cEndY, flowPulsePaint)
    }

    private fun draw3DLaneRail(
        canvas: Canvas,
        startX: Float,
        startY: Float,
        endX: Float,
        endY: Float,
        isPrimary: Boolean
    ) {
        val shader = LinearGradient(
            startX, startY, endX, endY,
            intArrayOf(
                Color.parseColor("#11165B53"),
                if (isPrimary) Color.parseColor("#268B7E") else Color.parseColor("#1A5E55"),
                if (isPrimary) Color.parseColor("#1E756B") else Color.parseColor("#144A43"),
                Color.parseColor("#00080B0C")
            ),
            floatArrayOf(0f, 0.25f, 0.72f, 1f),
            Shader.TileMode.CLAMP
        )
        laneOuterGlowPaint.shader = shader
        laneCorePaint.shader = shader
        laneCorePaint.strokeWidth = if (isPrimary) 5.5f else 3.2f

        if (isPrimary) {
            canvas.drawLine(startX, startY, endX, endY, laneOuterGlowPaint)
        }
        canvas.drawLine(startX, startY, endX, endY, laneCorePaint)
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }
}
