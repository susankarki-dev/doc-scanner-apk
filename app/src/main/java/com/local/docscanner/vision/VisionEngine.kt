package com.local.docscanner.vision

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.RectF
import org.opencv.android.Utils
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.MatOfPoint
import org.opencv.core.MatOfPoint2f
import org.opencv.core.Point
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt

enum class ScanMode {
    SINGLE,
    BATCH,
    ID_CARD,
    BOOK,
    QR
}

enum class ScanFilter(val label: String) {
    ORIGINAL("Original"),
    LIGHTEN("Lighten"),
    MAGIC_COLOR("Magic Color"),
    GRAYSCALE("Grayscale"),
    BW("B&W")
}

data class Point2D(val x: Float, val y: Float)

data class NormalizedQuad(
    val tl: Point2D,
    val tr: Point2D,
    val br: Point2D,
    val bl: Point2D
) {
    fun toCsv(): String = listOf(
        tl.x, tl.y, tr.x, tr.y, br.x, br.y, bl.x, bl.y
    ).joinToString(",")

    fun points(): List<Point2D> = listOf(tl, tr, br, bl)

    fun isFullFrame(): Boolean {
        val eps = 0.02f
        return tl.x < eps && tl.y < eps &&
            tr.x > 1f - eps && tr.y < eps &&
            br.x > 1f - eps && br.y > 1f - eps &&
            bl.x < eps && bl.y > 1f - eps
    }

    fun maxCornerDelta(other: NormalizedQuad): Float {
        return maxOf(
            hypot(tl.x - other.tl.x, tl.y - other.tl.y),
            hypot(tr.x - other.tr.x, tr.y - other.tr.y),
            hypot(br.x - other.br.x, br.y - other.br.y),
            hypot(bl.x - other.bl.x, bl.y - other.bl.y)
        )
    }

    companion object {
        val FULL = NormalizedQuad(
            Point2D(0f, 0f),
            Point2D(1f, 0f),
            Point2D(1f, 1f),
            Point2D(0f, 1f)
        )

        val DEFAULT_INSET = NormalizedQuad(
            Point2D(0.08f, 0.08f),
            Point2D(0.92f, 0.08f),
            Point2D(0.92f, 0.92f),
            Point2D(0.08f, 0.92f)
        )

        fun fromCsv(csv: String): NormalizedQuad {
            val parts = csv.split(",").mapNotNull { it.toFloatOrNull() }
            if (parts.size != 8) return FULL
            return NormalizedQuad(
                Point2D(parts[0].coerceIn(0f, 1f), parts[1].coerceIn(0f, 1f)),
                Point2D(parts[2].coerceIn(0f, 1f), parts[3].coerceIn(0f, 1f)),
                Point2D(parts[4].coerceIn(0f, 1f), parts[5].coerceIn(0f, 1f)),
                Point2D(parts[6].coerceIn(0f, 1f), parts[7].coerceIn(0f, 1f))
            )
        }

        fun orderPoints(pts: List<Point2D>): NormalizedQuad {
            require(pts.size == 4)
            val sortedBySum = pts.sortedBy { it.x + it.y }
            val tl = sortedBySum.first()
            val br = sortedBySum.last()
            val remaining = pts.filter { it !== tl && it !== br }
            val tr = remaining.maxByOrNull { it.x - it.y } ?: remaining[0]
            val bl = remaining.minByOrNull { it.x - it.y } ?: remaining[1]
            return NormalizedQuad(tl, tr, br, bl)
        }
    }
}

object VisionEngine {

    private inline fun <T> withMat(mat: Mat = Mat(), block: (Mat) -> T): T {
        return try {
            block(mat)
        } finally {
            mat.release()
        }
    }

    fun detectQuadFromLuma(
        yBytes: ByteArray,
        width: Int,
        height: Int,
        rotationDeg: Int
    ): NormalizedQuad? {
        if (width <= 0 || height <= 0 || yBytes.size < width * height) return null
        val yMat = Mat(height, width, CvType.CV_8UC1)
        val rotated = Mat()
        try {
            yMat.put(0, 0, yBytes)
            when ((rotationDeg % 360 + 360) % 360) {
                90 -> Core.rotate(yMat, rotated, Core.ROTATE_90_CLOCKWISE)
                180 -> Core.rotate(yMat, rotated, Core.ROTATE_180)
                270 -> Core.rotate(yMat, rotated, Core.ROTATE_90_COUNTERCLOCKWISE)
                else -> yMat.copyTo(rotated)
            }
            return detectQuadFromGrayMat(rotated)
        } finally {
            yMat.release()
            rotated.release()
        }
    }

    fun detectQuadFromBitmap(bitmap: Bitmap): NormalizedQuad? {
        return withMat { rgba ->
            Utils.bitmapToMat(bitmap, rgba)
            withMat { gray ->
                Imgproc.cvtColor(rgba, gray, Imgproc.COLOR_RGBA2GRAY)
                detectQuadFromGrayMat(gray)
            }
        }
    }

    private fun detectQuadFromGrayMat(gray: Mat): NormalizedQuad? {
        val targetMax = 480.0
        val scale = minOf(targetMax / gray.cols(), targetMax / gray.rows(), 1.0)
        val resized = Mat()
        val blurred = Mat()
        val edges = Mat()
        val dilated = Mat()
        val hierarchy = Mat()
        val contours = ArrayList<MatOfPoint>()
        try {
            if (scale < 1.0) {
                Imgproc.resize(
                    gray,
                    resized,
                    Size((gray.cols() * scale).roundToInt().toDouble(), (gray.rows() * scale).roundToInt().toDouble()),
                    0.0,
                    0.0,
                    Imgproc.INTER_AREA
                )
            } else {
                gray.copyTo(resized)
            }

            Imgproc.GaussianBlur(resized, blurred, Size(5.0, 5.0), 0.0)
            Imgproc.Canny(blurred, edges, 50.0, 150.0)
            val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(5.0, 5.0))
            try {
                Imgproc.dilate(edges, dilated, kernel)
            } finally {
                kernel.release()
            }

            Imgproc.findContours(
                dilated,
                contours,
                hierarchy,
                Imgproc.RETR_EXTERNAL,
                Imgproc.CHAIN_APPROX_SIMPLE
            )

            val imgArea = resized.cols().toDouble() * resized.rows().toDouble()
            val minArea = imgArea * 0.12

            var bestQuad: List<Point2D>? = null
            var bestArea = 0.0

            for (c in contours) {
                val area = Imgproc.contourArea(c)
                if (area < minArea || area <= bestArea) continue

                val c2f = MatOfPoint2f(*c.toArray())
                val approx = MatOfPoint2f()
                try {
                    val peri = Imgproc.arcLength(c2f, true)
                    Imgproc.approxPolyDP(c2f, approx, 0.025 * peri, true)
                    val pts = approx.toArray()
                    if (pts.size == 4) {
                        val poly = MatOfPoint(*pts)
                        val isConvex = try {
                            Imgproc.isContourConvex(poly)
                        } finally {
                            poly.release()
                        }
                        if (isConvex) {
                            bestArea = area
                            bestQuad = pts.map {
                                Point2D(
                                    (it.x / resized.cols()).toFloat().coerceIn(0f, 1f),
                                    (it.y / resized.rows()).toFloat().coerceIn(0f, 1f)
                                )
                            }
                        }
                    }
                } finally {
                    c2f.release()
                    approx.release()
                }
            }

            return bestQuad?.let { NormalizedQuad.orderPoints(it) }
        } finally {
            resized.release()
            blurred.release()
            edges.release()
            dilated.release()
            hierarchy.release()
            contours.forEach { it.release() }
        }
    }

    fun warpPerspective(bitmap: Bitmap, quad: NormalizedQuad, rotationDeg: Int = 0): Bitmap {
        val w = bitmap.width.toDouble()
        val h = bitmap.height.toDouble()

        val warped = if (quad.isFullFrame()) {
            bitmap.copy(Bitmap.Config.ARGB_8888, false)
        } else {
            val tl = Point(quad.tl.x * w, quad.tl.y * h)
            val tr = Point(quad.tr.x * w, quad.tr.y * h)
            val br = Point(quad.br.x * w, quad.br.y * h)
            val bl = Point(quad.bl.x * w, quad.bl.y * h)

            val widthTop = hypot(tr.x - tl.x, tr.y - tl.y)
            val widthBottom = hypot(br.x - bl.x, br.y - bl.y)
            val outW = max(widthTop, widthBottom).roundToInt().coerceAtLeast(64)

            val heightLeft = hypot(bl.x - tl.x, bl.y - tl.y)
            val heightRight = hypot(br.x - tr.x, br.y - tr.y)
            val outH = max(heightLeft, heightRight).roundToInt().coerceAtLeast(64)

            val srcMat = Mat()
            val dstMat = Mat()
            val srcPts = MatOfPoint2f(tl, tr, br, bl)
            val dstPts = MatOfPoint2f(
                Point(0.0, 0.0),
                Point((outW - 1).toDouble(), 0.0),
                Point((outW - 1).toDouble(), (outH - 1).toDouble()),
                Point(0.0, (outH - 1).toDouble())
            )
            val transform = Imgproc.getPerspectiveTransform(srcPts, dstPts)
            try {
                Utils.bitmapToMat(bitmap, srcMat)
                Imgproc.warpPerspective(
                    srcMat,
                    dstMat,
                    transform,
                    Size(outW.toDouble(), outH.toDouble()),
                    Imgproc.INTER_CUBIC
                )
                Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888).also {
                    Utils.matToBitmap(dstMat, it)
                }
            } finally {
                srcMat.release()
                dstMat.release()
                srcPts.release()
                dstPts.release()
                transform.release()
            }
        }

        val normRot = (rotationDeg % 360 + 360) % 360
        if (normRot == 0) return warped
        val matrix = Matrix().apply { postRotate(normRot.toFloat()) }
        val rotated = Bitmap.createBitmap(warped, 0, 0, warped.width, warped.height, matrix, true)
        if (rotated !== warped) warped.recycle()
        return rotated
    }

    fun applyFilter(
        source: Bitmap,
        filter: ScanFilter,
        brightness: Int = 0,
        contrast: Float = 1.0f
    ): Bitmap {
        val srcRgba = Mat()
        val srcRgb = Mat()
        val processedRgb = Mat()
        val finalRgba = Mat()
        try {
            Utils.bitmapToMat(source, srcRgba)
            Imgproc.cvtColor(srcRgba, srcRgb, Imgproc.COLOR_RGBA2RGB)

            when (filter) {
                ScanFilter.ORIGINAL -> srcRgb.copyTo(processedRgb)
                ScanFilter.LIGHTEN -> applyLighten(srcRgb, processedRgb)
                ScanFilter.MAGIC_COLOR -> applyMagicColor(srcRgb, processedRgb)
                ScanFilter.GRAYSCALE -> {
                    withMat { gray ->
                        removeShadows(srcRgb, gray)
                        Imgproc.cvtColor(gray, processedRgb, Imgproc.COLOR_GRAY2RGB)
                    }
                }
                ScanFilter.BW -> {
                    withMat { gray ->
                        withMat { bw ->
                            removeShadows(srcRgb, gray)
                            Imgproc.adaptiveThreshold(
                                gray,
                                bw,
                                255.0,
                                Imgproc.ADAPTIVE_THRESH_GAUSSIAN_C,
                                Imgproc.THRESH_BINARY,
                                21,
                                10.0
                            )
                            Imgproc.cvtColor(bw, processedRgb, Imgproc.COLOR_GRAY2RGB)
                        }
                    }
                }
            }

            if (brightness != 0 || abs(contrast - 1.0f) > 0.01f) {
                processedRgb.convertTo(processedRgb, -1, contrast.toDouble(), brightness.toDouble())
            }

            Imgproc.cvtColor(processedRgb, finalRgba, Imgproc.COLOR_RGB2RGBA)
            return Bitmap.createBitmap(finalRgba.cols(), finalRgba.rows(), Bitmap.Config.ARGB_8888).also {
                Utils.matToBitmap(finalRgba, it)
            }
        } finally {
            srcRgba.release()
            srcRgb.release()
            processedRgb.release()
            finalRgba.release()
        }
    }

    private fun removeShadows(srcRgb: Mat, outGray: Mat) {
        val gray = Mat()
        val dilated = Mat()
        val bgSmooth = Mat()
        val diff = Mat()
        val kernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, Size(15.0, 15.0))
        try {
            Imgproc.cvtColor(srcRgb, gray, Imgproc.COLOR_RGB2GRAY)
            Imgproc.dilate(gray, dilated, kernel)
            Imgproc.medianBlur(dilated, bgSmooth, 21)
            Core.absdiff(gray, bgSmooth, diff)
            Core.bitwise_not(diff, outGray)
            Core.normalize(outGray, outGray, 0.0, 255.0, Core.NORM_MINMAX, CvType.CV_8UC1)
        } finally {
            gray.release()
            dilated.release()
            bgSmooth.release()
            diff.release()
            kernel.release()
        }
    }

    private fun applyLighten(srcRgb: Mat, outRgb: Mat) {
        val ycrcb = Mat()
        val channels = ArrayList<Mat>(3)
        try {
            Imgproc.cvtColor(srcRgb, ycrcb, Imgproc.COLOR_RGB2YCrCb)
            Core.split(ycrcb, channels)
            channels[0].convertTo(channels[0], -1, 1.15, 22.0)
            Core.merge(channels, ycrcb)
            Imgproc.cvtColor(ycrcb, outRgb, Imgproc.COLOR_YCrCb2RGB)
        } finally {
            ycrcb.release()
            channels.forEach { it.release() }
        }
    }

    private fun applyMagicColor(srcRgb: Mat, outRgb: Mat) {
        val ycrcb = Mat()
        val channels = ArrayList<Mat>(3)
        val merged = Mat()
        val clahe = Imgproc.createCLAHE(2.2, Size(8.0, 8.0))
        try {
            Imgproc.cvtColor(srcRgb, ycrcb, Imgproc.COLOR_RGB2YCrCb)
            Core.split(ycrcb, channels)
            clahe.apply(channels[0], channels[0])
            channels[0].convertTo(channels[0], -1, 1.08, 6.0)
            Core.merge(channels, ycrcb)
            Imgproc.cvtColor(ycrcb, merged, Imgproc.COLOR_YCrCb2RGB)
            Imgproc.bilateralFilter(merged, outRgb, 7, 55.0, 55.0)
        } finally {
            ycrcb.release()
            channels.forEach { it.release() }
            merged.release()
        }
    }

    fun splitBookSpread(spread: Bitmap, splitRatio: Float = 0.5f): Pair<Bitmap, Bitmap> {
        val splitX = (spread.width * splitRatio.coerceIn(0.25f, 0.75f)).roundToInt()
        val left = Bitmap.createBitmap(spread, 0, 0, splitX, spread.height)
        val right = Bitmap.createBitmap(spread, splitX, 0, spread.width - splitX, spread.height)
        return left to right
    }

    fun composeIdCardPage(front: Bitmap, back: Bitmap): Bitmap {
        val pageW = 1654
        val pageH = 2339
        val out = Bitmap.createBitmap(pageW, pageH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)

        val maxCardW = pageW * 0.72f
        val maxCardH = pageH * 0.34f
        val gap = 100f

        fun fitRect(bmp: Bitmap, centerY: Float): RectF {
            val scale = minOf(maxCardW / bmp.width, maxCardH / bmp.height)
            val w = bmp.width * scale
            val h = bmp.height * scale
            val left = (pageW - w) / 2f
            val top = centerY - h / 2f
            return RectF(left, top, left + w, top + h)
        }

        val topCenter = pageH / 2f - maxCardH / 2f - gap / 2f
        val bottomCenter = pageH / 2f + maxCardH / 2f + gap / 2f

        canvas.drawBitmap(front, null, fitRect(front, topCenter), null)
        canvas.drawBitmap(back, null, fitRect(back, bottomCenter), null)
        return out
    }
}
