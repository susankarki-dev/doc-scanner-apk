package com.local.docscanner.export

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import com.local.docscanner.data.PageEntity
import com.local.docscanner.data.ScanDao
import com.local.docscanner.data.ScanStorage
import java.io.File
import java.io.FileOutputStream

enum class PdfPageSize(val label: String, val widthPt: Int, val heightPt: Int) {
    FIT("Fit to Page", 0, 0),
    A4("A4", 595, 842),
    LETTER("Letter", 612, 792)
}

enum class PdfQuality(val label: String, val maxLongEdge: Int) {
    HIGH("High (Original)", 2600),
    MEDIUM("Medium (Balanced)", 1650),
    COMPACT("Compact (Small File)", 1100)
}

object PdfExporter {

    suspend fun exportPdf(
        pages: List<PageEntity>,
        storage: ScanStorage,
        dao: ScanDao,
        outputFile: File,
        pageSize: PdfPageSize = PdfPageSize.A4,
        quality: PdfQuality = PdfQuality.HIGH,
        searchable: Boolean = false
    ): File {
        val pdfDocument = PdfDocument()
        val textPaint = Paint().apply {
            color = Color.TRANSPARENT
            isAntiAlias = true
        }

        try {
            pages.forEachIndexed { index, page ->
                val bmp = storage.decodeSampledBitmap(page.processedPath, quality.maxLongEdge)
                    ?: return@forEachIndexed

                var ocrLines: List<OcrLineBox> = emptyList()
                if (searchable) {
                    ocrLines = if (!page.ocrBoxesJson.isNullOrBlank()) {
                        OcrPageResult.fromBoxesJson(page.ocrBoxesJson)
                    } else {
                        val res = OcrEngine.recognize(bmp)
                        dao.updatePageOcr(page.id, res.fullText, res.toBoxesJson())
                        res.lines
                    }
                }

                try {
                    val (pw, ph) = if (pageSize == PdfPageSize.FIT) {
                        bmp.width to bmp.height
                    } else {
                        pageSize.widthPt to pageSize.heightPt
                    }

                    val pageInfo = PdfDocument.PageInfo.Builder(pw, ph, index + 1).create()
                    val pdfPage = pdfDocument.startPage(pageInfo)
                    val canvas = pdfPage.canvas
                    canvas.drawColor(Color.WHITE)

                    val destRect = computeFitRect(bmp.width, bmp.height, pw, ph)
                    canvas.drawBitmap(bmp, null, destRect, null)

                    if (searchable && ocrLines.isNotEmpty()) {
                        for (line in ocrLines) {
                            val left = destRect.left + line.left * destRect.width()
                            val bottom = destRect.top + line.bottom * destRect.height()
                            val boxH = (line.bottom - line.top) * destRect.height()
                            textPaint.textSize = boxH.coerceAtLeast(4f)
                            canvas.drawText(line.text, left, bottom, textPaint)
                        }
                    }

                    pdfDocument.finishPage(pdfPage)
                } finally {
                    bmp.recycle()
                }
            }

            outputFile.parentFile?.mkdirs()
            FileOutputStream(outputFile).use { fos ->
                pdfDocument.writeTo(fos)
            }
        } finally {
            pdfDocument.close()
        }
        return outputFile
    }

    private fun computeFitRect(bmpW: Int, bmpH: Int, pageW: Int, pageH: Int): RectF {
        val margin = if (pageW == bmpW && pageH == bmpH) 0f else 16f
        val availW = (pageW - margin * 2f).coerceAtLeast(1f)
        val availH = (pageH - margin * 2f).coerceAtLeast(1f)
        val scale = minOf(availW / bmpW, availH / bmpH)
        val w = bmpW * scale
        val h = bmpH * scale
        val left = (pageW - w) / 2f
        val top = (pageH - h) / 2f
        return RectF(left, top, left + w, top + h)
    }
}
