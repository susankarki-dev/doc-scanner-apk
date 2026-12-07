package com.local.docscanner.ui.views

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import com.local.docscanner.vision.NormalizedQuad
import com.local.docscanner.vision.ScanMode

class QuadOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var quad: NormalizedQuad? = null
    private var showGrid: Boolean = false
    private var mode: ScanMode = ScanMode.SINGLE

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#14B8A6")
        style = Paint.Style.STROKE
        strokeWidth = 5f
        strokeJoin = Paint.Join.ROUND
    }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#2614B8A6")
        style = Paint.Style.FILL
    }

    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#55FFFFFF")
        style = Paint.Style.STROKE
        strokeWidth = 1.5f
    }

    private val guidePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#CCFFFFFF")
        style = Paint.Style.STROKE
        strokeWidth = 3f
        pathEffect = DashPathEffect(floatArrayOf(18f, 12f), 0f)
    }

    private val path = Path()

    fun setQuad(newQuad: NormalizedQuad?) {
        quad = newQuad
        postInvalidateOnAnimation()
    }

    fun setShowGrid(enabled: Boolean) {
        showGrid = enabled
        invalidate()
    }

    fun setScanMode(scanMode: ScanMode) {
        mode = scanMode
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        if (showGrid) {
            canvas.drawLine(w / 3f, 0f, w / 3f, h, gridPaint)
            canvas.drawLine(2f * w / 3f, 0f, 2f * w / 3f, h, gridPaint)
            canvas.drawLine(0f, h / 3f, w, h / 3f, gridPaint)
            canvas.drawLine(0f, 2f * h / 3f, w, 2f * h / 3f, gridPaint)
        }

        when (mode) {
            ScanMode.ID_CARD -> {
                val cardW = w * 0.84f
                val cardH = cardW / 1.586f
                val left = (w - cardW) / 2f
                val top = (h - cardH) / 2f
                canvas.drawRoundRect(RectF(left, top, left + cardW, top + cardH), 18f, 18f, guidePaint)
            }
            ScanMode.BOOK -> {
                canvas.drawLine(w / 2f, h * 0.08f, w / 2f, h * 0.92f, guidePaint)
            }
            ScanMode.QR -> {
                val boxSize = minOf(w, h) * 0.62f
                val left = (w - boxSize) / 2f
                val top = (h - boxSize) / 2f
                canvas.drawRoundRect(RectF(left, top, left + boxSize, top + boxSize), 20f, 20f, guidePaint)
            }
            else -> Unit
        }

        val q = quad ?: return
        if (mode == ScanMode.QR) return

        path.reset()
        path.moveTo(q.tl.x * w, q.tl.y * h)
        path.lineTo(q.tr.x * w, q.tr.y * h)
        path.lineTo(q.br.x * w, q.br.y * h)
        path.lineTo(q.bl.x * w, q.bl.y * h)
        path.close()

        canvas.drawPath(path, fillPaint)
        canvas.drawPath(path, strokePaint)
    }
}
