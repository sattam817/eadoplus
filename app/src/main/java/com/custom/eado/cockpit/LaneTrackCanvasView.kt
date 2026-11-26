package com.custom.eado.cockpit

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator

/**
 * Full-bleed seamless charcoal canvas with animated Emerald-Turquoise lane assist tracks.
 * Zero borders or hard dividing lines so the upper map blends naturally into the car scene.
 *
 * Performance notes (the host is a low-power head unit):
 *  - shaders are built only when the size / tilt changes, never inside onDraw;
 *  - the centre dashes are drawn manually, so no PathEffect is allocated per frame;
 *  - the dash phase is accumulated per frame time, so it is continuous (no jump when the
 *    loop restarts or when the speed factor changes);
 *  - the animator only runs while the window is visible.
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

    private val laneGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 22f
        strokeCap = Paint.Cap.ROUND
    }

    private val laneCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 5f
        strokeCap = Paint.Cap.ROUND
    }

    private val dashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#55299D8F")
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }

    private val gradientColors = intArrayOf(
        Color.parseColor("#00165B53"),
        Color.parseColor("#1E756B"),
        Color.parseColor("#299D8F"),
        Color.parseColor("#00080B0C")
    )
    private val gradientStops = floatArrayOf(0f, 0.25f, 0.72f, 1f)

    // Geometry (rebuilt by rebuildGeometry)
    private var leftStartX = 0f
    private var leftStartY = 0f
    private var leftEndX = 0f
    private var leftEndY = 0f
    private var rightStartX = 0f
    private var rightEndX = 0f
    private var centerStartX = 0f
    private var centerStartY = 0f
    private var centerEndX = 0f
    private var centerEndY = 0f
    private var leftShader: Shader? = null
    private var rightShader: Shader? = null

    private var dashPhase = 0f
    private var speedFactor = 0.15f
    private var targetSpeedFactor = 0.15f
    private var carTiltAngle = 0f
    private var lastFrameNanos = 0L

    private val animator = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 1000L
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            val now = System.nanoTime()
            val dt = if (lastFrameNanos == 0L) 0f else ((now - lastFrameNanos) / 1_000_000_000f).coerceAtMost(0.1f)
            lastFrameNanos = now
            // Ease toward the target so changing speed never makes the dashes jump.
            speedFactor += (targetSpeedFactor - speedFactor) * (dt * 4f).coerceAtMost(1f)
            dashPhase = (dashPhase + dt * BASE_DASH_SPEED_PX * speedFactor) % DASH_PERIOD
            invalidate()
        }
    }

    fun updateSpeed(kmh: Int) {
        targetSpeedFactor = when {
            kmh <= 2 -> 0.15f
            kmh < 40 -> 0.8f
            kmh < 90 -> 1.4f
            else -> 2.1f
        }
    }

    fun setTiltOffset(tilt: Float) {
        val clamped = tilt.coerceIn(-12f, 12f)
        if (clamped == carTiltAngle) return
        carTiltAngle = clamped
        rebuildGeometry()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        rebuildGeometry()
    }

    private fun rebuildGeometry() {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val horizonY = h * 0.04f
        val bottomY = h * 0.96f
        val centerOffset = carTiltAngle * 3.5f

        leftStartX = w * 0.08f
        leftStartY = bottomY
        leftEndX = w * 0.34f + centerOffset
        leftEndY = horizonY

        rightStartX = w * 0.92f
        rightEndX = w * 0.66f + centerOffset

        centerStartX = w * 0.50f
        centerStartY = bottomY
        centerEndX = w * 0.50f + centerOffset
        centerEndY = horizonY + 30f

        leftShader = LinearGradient(
            leftStartX, leftStartY, leftEndX, leftEndY,
            gradientColors, gradientStops, Shader.TileMode.CLAMP
        )
        rightShader = LinearGradient(
            rightStartX, leftStartY, rightEndX, leftEndY,
            gradientColors, gradientStops, Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        canvas.drawRect(0f, 0f, w, h, bgPaint)

        drawTrack(canvas, leftShader, leftStartX, leftStartY, leftEndX, leftEndY)
        drawTrack(canvas, rightShader, rightStartX, leftStartY, rightEndX, leftEndY)
        drawCenterDashes(canvas)
    }

    private fun drawTrack(canvas: Canvas, shader: Shader?, sx: Float, sy: Float, ex: Float, ey: Float) {
        laneGlowPaint.shader = shader
        laneCorePaint.shader = shader
        canvas.drawLine(sx, sy, ex, ey, laneGlowPaint)
        canvas.drawLine(sx, sy, ex, ey, laneCorePaint)
    }

    /** Dashes travel from the horizon toward the viewer (decreasing distance from the bottom). */
    private fun drawCenterDashes(canvas: Canvas) {
        val dx = centerEndX - centerStartX
        val dy = centerEndY - centerStartY
        val length = kotlin.math.sqrt(dx * dx + dy * dy)
        if (length <= 0f) return
        val ux = dx / length
        val uy = dy / length

        var start = -dashPhase
        while (start < length) {
            val s = start.coerceAtLeast(0f)
            val e = (start + DASH_ON).coerceAtMost(length)
            if (e > s) {
                canvas.drawLine(
                    centerStartX + ux * s, centerStartY + uy * s,
                    centerStartX + ux * e, centerStartY + uy * e,
                    dashPaint
                )
            }
            start += DASH_PERIOD
        }
    }

    // ---- Animator lifecycle: run only while visible --------------------------------------------

    private fun startOrResume() {
        if (!isAttachedToWindow || windowVisibility != VISIBLE) return
        if (!animator.isStarted) {
            lastFrameNanos = 0L
            animator.start()
        } else if (animator.isPaused) {
            lastFrameNanos = 0L
            animator.resume()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        startOrResume()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) {
            startOrResume()
        } else if (animator.isRunning) {
            animator.pause()
        }
    }

    override fun onDetachedFromWindow() {
        animator.cancel()
        super.onDetachedFromWindow()
    }

    private companion object {
        const val DASH_ON = 28f
        const val DASH_OFF = 42f
        const val DASH_PERIOD = DASH_ON + DASH_OFF
        const val BASE_DASH_SPEED_PX = 85f // px / second at speedFactor = 1
    }
}
