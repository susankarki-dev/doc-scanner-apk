package com.local.docscanner.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

class ScanStorage(private val context: Context) {

    private val scansRoot: File by lazy {
        File(context.filesDir, "scans").apply { mkdirs() }
    }

    val exportsDir: File by lazy {
        File(context.cacheDir, "exports").apply { mkdirs() }
    }

    fun docDir(docId: Long): File = File(scansRoot, docId.toString()).apply { mkdirs() }

    fun newTempImageFile(prefix: String = "cap"): File {
        val dir = File(context.cacheDir, "temp_captures").apply { mkdirs() }
        return File(dir, "${prefix}_${UUID.randomUUID()}.jpg")
    }

    fun saveJpeg(bitmap: Bitmap, target: File, quality: Int = 92) {
        target.parentFile?.mkdirs()
        FileOutputStream(target).use { fos ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, quality, fos)
        }
    }

    fun saveThumbnail(bitmap: Bitmap, target: File, maxDim: Int = 320) {
        val scale = minOf(maxDim.toFloat() / bitmap.width, maxDim.toFloat() / bitmap.height, 1f)
        val w = (bitmap.width * scale).toInt().coerceAtLeast(1)
        val h = (bitmap.height * scale).toInt().coerceAtLeast(1)
        val thumb = Bitmap.createScaledBitmap(bitmap, w, h, true)
        try {
            saveJpeg(thumb, target, 82)
        } finally {
            if (thumb !== bitmap) thumb.recycle()
        }
    }

    fun decodeSampledBitmap(path: String, maxLongEdge: Int): Bitmap? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, opts)
        if (opts.outWidth <= 0 || opts.outHeight <= 0) return null

        val longEdge = maxOf(opts.outWidth, opts.outHeight)
        var sampleSize = 1
        while (longEdge / sampleSize > maxLongEdge * 2) {
            sampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val raw = BitmapFactory.decodeFile(path, decodeOpts) ?: return null
        val rotated = applyExifOrientation(raw, path)
        if (rotated !== raw) raw.recycle()
        return rotated
    }

    fun decodeFullBitmap(path: String): Bitmap? {
        val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
        val raw = BitmapFactory.decodeFile(path, opts) ?: return null
        val rotated = applyExifOrientation(raw, path)
        if (rotated !== raw) raw.recycle()
        return rotated
    }

    private fun applyExifOrientation(bitmap: Bitmap, path: String): Bitmap {
        val exif = try {
            ExifInterface(path)
        } catch (_: Exception) {
            return bitmap
        }
        val orientation = exif.getAttributeInt(
            ExifInterface.TAG_ORIENTATION,
            ExifInterface.ORIENTATION_NORMAL
        )
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            else -> return bitmap
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    fun deleteDocFiles(docId: Long) {
        File(scansRoot, docId.toString()).deleteRecursively()
    }

    fun deletePageFiles(page: PageEntity) {
        File(page.originalPath).delete()
        File(page.processedPath).delete()
        File(page.thumbPath).delete()
    }
}
