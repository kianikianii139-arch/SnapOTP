package com.snapotp.app.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator

class ViewfinderOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val density = resources.displayMetrics.density
    private val cornerRadius = 20f * density
    private val cornerLength = 34f * density

    private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#99020617")
    }

    private val clearPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
    }

    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * density
        color = Color.parseColor("#55FFFFFF")
    }

    private val cornerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4f * density
        strokeCap = Paint.Cap.ROUND
        color = Color.parseColor("#2DD4BF")
    }

    private val scanLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * density
        strokeCap = Paint.Cap.ROUND
        color = Color.parseColor("#CC5EEAD4")
    }

    private val frameRect = RectF()
    private var scanProgress = 0f
    private var locked = false

    private val scanAnimator = ValueAnimator.ofFloat(0.08f, 0.92f).apply {
        duration = 1600L
        repeatMode = ValueAnimator.REVERSE
        repeatCount = ValueAnimator.INFINITE
        interpolator = LinearInterpolator()
        addUpdateListener {
            scanProgress = it.animatedValue as Float
            invalidate()
        }
    }

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (!scanAnimator.isRunning) scanAnimator.start()
    }

    override fun onDetachedFromWindow() {
        scanAnimator.cancel()
        super.onDetachedFromWindow()
    }

    fun setLocked(isLocked: Boolean) {
        locked = isLocked
        cornerPaint.color = if (isLocked) Color.parseColor("#34D399") else Color.parseColor("#2DD4BF")
        if (isLocked) {
            scanAnimator.pause()
        } else if (isAttachedToWindow) {
            if (scanAnimator.isPaused) scanAnimator.resume() else scanAnimator.start()
        }
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        val boxWidth = (w * 0.86f).coerceAtMost(420f * density)
        val boxHeight = (boxWidth * 0.56f).coerceAtMost(h * 0.34f)
        val left = (w - boxWidth) / 2f
        val top = (h - boxHeight) * 0.40f
        frameRect.set(left, top, left + boxWidth, top + boxHeight)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (frameRect.isEmpty) return

        // Dim outside the viewfinder
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), scrimPaint)

        // Transparent cutout
        canvas.drawRoundRect(frameRect, cornerRadius, cornerRadius, clearPaint)
        canvas.drawRoundRect(frameRect, cornerRadius, cornerRadius, borderPaint)

        // Animated horizontal scan line
        if (!locked) {
            val y = frameRect.top + frameRect.height() * scanProgress
            canvas.drawLine(
                frameRect.left + 16f * density,
                y,
                frameRect.right - 16f * density,
                y,
                scanLinePaint
            )
        }

        // Crisp glowing corner brackets
        val l = frameRect.left
        val t = frameRect.top
        val r = frameRect.right
        val b = frameRect.bottom
        val cl = cornerLength

        // Top-left
        canvas.drawLine(l, t + cl, l, t + cornerRadius, cornerPaint)
        canvas.drawArc(l, t, l + cornerRadius * 2, t + cornerRadius * 2, 180f, 90f, false, cornerPaint)
        canvas.drawLine(l + cornerRadius, t, l + cl, t, cornerPaint)

        // Top-right
        canvas.drawLine(r - cl, t, r - cornerRadius, t, cornerPaint)
        canvas.drawArc(r - cornerRadius * 2, t, r, t + cornerRadius * 2, 270f, 90f, false, cornerPaint)
        canvas.drawLine(r, t + cornerRadius, r, t + cl, cornerPaint)

        // Bottom-right
        canvas.drawLine(r, b - cl, r, b - cornerRadius, cornerPaint)
        canvas.drawArc(r - cornerRadius * 2, b - cornerRadius * 2, r, b, 0f, 90f, false, cornerPaint)
        canvas.drawLine(r - cornerRadius, b, r - cl, b, cornerPaint)

        // Bottom-left
        canvas.drawLine(l + cl, b, l + cornerRadius, b, cornerPaint)
        canvas.drawArc(l, b - cornerRadius * 2, l + cornerRadius * 2, b, 90f, 90f, false, cornerPaint)
        canvas.drawLine(l, b - cornerRadius, l, b - cl, cornerPaint)
    }
}
