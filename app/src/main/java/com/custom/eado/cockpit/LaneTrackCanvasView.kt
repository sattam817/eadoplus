package com.custom.eado.cockpit

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator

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
        strokeWidth = 22f
        strokeCap = Paint.Cap.ROUND
    }

    private val laneCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 5f
        strokeCap = Paint.Cap.ROUND
    }

    private val flowPulsePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4.5f
        strokeCap = Paint.Cap.ROUND
    }

    private var flowPhase = 0f
    private var speedFactor = 0.9f
    private var roadSteeringShift = 0f

    private val animator = ValueAnimator.ofFloat(0f, 160f).apply {
        duration = 1500L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            flowPhase = (it.animatedValue as Float) * speedFactor
            invalidate()
        }
    }

    init {
        animator.start()
    }

    fun updateSpeed(kmh: Int) {
        speedFactor = when {
            kmh <= 2 -> 0.65f
            kmh < 40 -> 1.2f
            kmh < 90 -> 1.85f
            else -> 2.5f
        }
    }

    fun setRoadSteeringShift(shiftPx: Float) {
        roadSteeringShift = shiftPx.coerceIn(-90f, 90f)
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        canvas.drawRect(0f, 0f, w, h, bgPaint)

        ambientGlowPaint.shader = RadialGradient(
            w * 0.52f + roadSteeringShift * 0.35f, h * 0.54f, w * 0.68f,
            intArrayOf(
                Color.parseColor("#20165B53"),
                Color.parseColor("#0B0F1816"),
                Color.parseColor("#00080B0C")
            ),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, h * 0.36f, w, h, ambientGlowPaint)

        val horizonY = h * 0.42f
        val bottomY = h * 0.99f
        val shift = roadSteeringShift

        val lStartX = -w * 0.04f + shift * 0.65f
        val lStartY = h * 0.80f
        val lEndX = w * 0.96f + shift
        val lEndY = horizonY

        val r1StartX = w * 0.16f + shift * 0.65f
        val r1StartY = bottomY
        val r1EndX = w * 1.06f + shift
        val r1EndY = horizonY + h * 0.08f

        val r2StartX = w * 0.25f + shift * 0.65f
        val r2StartY = bottomY
        val r2EndX = w * 1.12f + shift
        val r2EndY = horizonY + h * 0.10f

        draw3DLaneRail(canvas, lStartX, lStartY, lEndX, lEndY, isPrimary = true)
        draw3DLaneRail(canvas, r1StartX, r1StartY, r1EndX, r1EndY, isPrimary = true)
        draw3DLaneRail(canvas, r2StartX, r2StartY, r2EndX, r2EndY, isPrimary = false)

        val frontX = w * 1.02f + shift
        val frontY = horizonY + h * 0.04f
        val backX = w * 0.06f + shift * 0.65f
        val backY = h * 0.92f

        flowPulsePaint.shader = LinearGradient(
            frontX, frontY, backX, backY,
            intArrayOf(
                Color.parseColor("#00299D8F"),
                Color.parseColor("#281E756B"),
                Color.parseColor("#66299D8F"),
                Color.parseColor("#00080B0C")
            ),
            floatArrayOf(0f, 0.3f, 0.78f, 1f),
            Shader.TileMode.CLAMP
        )
        flowPulsePaint.pathEffect = DashPathEffect(floatArrayOf(34f, 126f), flowPhase)
        canvas.drawLine(frontX, frontY, backX, backY, flowPulsePaint)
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
        laneCorePaint.strokeWidth = if (isPrimary) 5.2f else 3.0f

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
