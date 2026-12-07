package com.local.docscanner.ui.views

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.local.docscanner.vision.NormalizedQuad
import com.local.docscanner.vision.Point2D
import kotlin.math.hypot

class CropOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var bitmap: Bitmap? = null
    private val imageRect = RectF()
    private val corners = Array(4) { PointF() } // TL, TR, BR, BL in normalized [0..1]
    private var activeIndex = -1
    private var shader: BitmapShader? = null
    private val loupeMatrix = Matrix()

    private val dimPaint = Paint().apply {
        color = Color.parseColor("#88000000")
        style = Paint.Style.FILL
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#14B8A6")
        style = Paint.Style.STROKE
        strokeWidth = 5f
    }
    private val handleFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.FILL
    }
    private val handleStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#0F766E")
        style = Paint.Style.STROKE
        strokeWidth = 5f
    }
    private val loupePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val loupeBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 4f
    }
    private val loupeCrossPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#14B8A6")
        strokeWidth = 2.5f
    }

    private val clipPath = Path()
    private val polyPath = Path()

    fun setImageAndQuad(bmp: Bitmap, quad: NormalizedQuad) {
        bitmap = bmp
        shader = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        loupePaint.shader = shader
        setQuad(quad)
        computeImageRect()
        invalidate()
    }

    fun setQuad(quad: NormalizedQuad) {
        corners[0].set(quad.tl.x, quad.tl.y)
        corners[1].set(quad.tr.x, quad.tr.y)
        corners[2].set(quad.br.x, quad.br.y)
        corners[3].set(quad.bl.x, quad.bl.y)
        invalidate()
    }

    fun getQuad(): NormalizedQuad = NormalizedQuad(
        Point2D(corners[0].x, corners[0].y),
        Point2D(corners[1].x, corners[1].y),
        Point2D(corners[2].x, corners[2].y),
        Point2D(corners[3].x, corners[3].y)
    )

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        computeImageRect()
    }

    private fun computeImageRect() {
        val bmp = bitmap ?: return
        val vw = width.toFloat()
        val vh = height.toFloat()
        if (vw <= 0f || vh <= 0f) return

        val pad = 36f
        val availW = (vw - pad * 2).coerceAtLeast(1f)
        val availH = (vh - pad * 2).coerceAtLeast(1f)
        val scale = minOf(availW / bmp.width, availH / bmp.height)
        val dw = bmp.width * scale
        val dh = bmp.height * scale
        val left = (vw - dw) / 2f
        val top = (vh - dh) / 2f
        imageRect.set(left, top, left + dw, top + dh)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bmp = bitmap ?: return
        if (imageRect.isEmpty) computeImageRect()

        canvas.drawBitmap(bmp, null, imageRect, null)

        val pts = corners.map {
            PointF(
                imageRect.left + it.x * imageRect.width(),
                imageRect.top + it.y * imageRect.height()
            )
        }

        polyPath.reset()
        polyPath.moveTo(pts[0].x, pts[0].y)
        polyPath.lineTo(pts[1].x, pts[1].y)
        polyPath.lineTo(pts[2].x, pts[2].y)
        polyPath.lineTo(pts[3].x, pts[3].y)
        polyPath.close()

        canvas.save()
        clipPath.reset()
        clipPath.addRect(imageRect, Path.Direction.CW)
        clipPath.op(polyPath, Path.Op.DIFFERENCE)
        canvas.drawPath(clipPath, dimPaint)
        canvas.restore()

        canvas.drawPath(polyPath, linePaint)

        for (i in 0 until 4) {
            val r = if (i == activeIndex) 24f else 18f
            canvas.drawCircle(pts[i].x, pts[i].y, r, handleFillPaint)
            canvas.drawCircle(pts[i].x, pts[i].y, r, handleStrokePaint)
        }

        if (activeIndex in 0..3 && shader != null) {
            val loupeRadius = 92f
            val cx = if (pts[activeIndex].x < width / 2f) width - loupeRadius - 28f else loupeRadius + 28f
            val cy = loupeRadius + 28f

            val bmpX = corners[activeIndex].x * bmp.width
            val bmpY = corners[activeIndex].y * bmp.height
            val zoom = 2.4f * (imageRect.width() / bmp.width.coerceAtLeast(1))

            loupeMatrix.reset()
            loupeMatrix.postTranslate(-bmpX, -bmpY)
            loupeMatrix.postScale(zoom, zoom)
            loupeMatrix.postTranslate(cx, cy)
            shader?.setLocalMatrix(loupeMatrix)

            canvas.drawCircle(cx, cy, loupeRadius, loupePaint)
            canvas.drawCircle(cx, cy, loupeRadius, loupeBorderPaint)
            canvas.drawLine(cx - 18f, cy, cx + 18f, cy, loupeCrossPaint)
            canvas.drawLine(cx, cy - 18f, cx, cy + 18f, loupeCrossPaint)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (imageRect.isEmpty) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                var bestIdx = -1
                var bestDist = 80f
                for (i in 0 until 4) {
                    val px = imageRect.left + corners[i].x * imageRect.width()
                    val py = imageRect.top + corners[i].y * imageRect.height()
                    val d = hypot(event.x - px, event.y - py)
                    if (d < bestDist) {
                        bestDist = d
                        bestIdx = i
                    }
                }
                activeIndex = bestIdx
                if (activeIndex >= 0) {
                    invalidate()
                    return true
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (activeIndex in 0..3) {
                    val nx = ((event.x - imageRect.left) / imageRect.width()).coerceIn(0f, 1f)
                    val ny = ((event.y - imageRect.top) / imageRect.height()).coerceIn(0f, 1f)
                    corners[activeIndex].set(nx, ny)
                    invalidate()
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (activeIndex >= 0) {
                    activeIndex = -1
                    invalidate()
                    return true
                }
            }
        }
        return super.onTouchEvent(event)
    }
}
