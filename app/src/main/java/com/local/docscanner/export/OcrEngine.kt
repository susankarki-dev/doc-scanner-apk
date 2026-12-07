package com.local.docscanner.export

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.tasks.await
import org.json.JSONArray
import org.json.JSONObject

data class OcrLineBox(
    val text: String,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
)

data class OcrPageResult(
    val fullText: String,
    val lines: List<OcrLineBox>
) {
    fun toBoxesJson(): String {
        val arr = JSONArray()
        for (line in lines) {
            arr.put(
                JSONObject().apply {
                    put("t", line.text)
                    put("l", line.left.toDouble())
                    put("top", line.top.toDouble())
                    put("r", line.right.toDouble())
                    put("b", line.bottom.toDouble())
                }
            )
        }
        return arr.toString()
    }

    companion object {
        fun fromBoxesJson(json: String?): List<OcrLineBox> {
            if (json.isNullOrBlank()) return emptyList()
            val arr = JSONArray(json)
            val list = ArrayList<OcrLineBox>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                list.add(
                    OcrLineBox(
                        text = obj.getString("t"),
                        left = obj.getDouble("l").toFloat(),
                        top = obj.getDouble("top").toFloat(),
                        right = obj.getDouble("r").toFloat(),
                        bottom = obj.getDouble("b").toFloat()
                    )
                )
            }
            return list
        }
    }
}

object OcrEngine {

    private val recognizer by lazy {
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    suspend fun recognize(bitmap: Bitmap): OcrPageResult {
        val image = InputImage.fromBitmap(bitmap, 0)
        val result = recognizer.process(image).await()
        val w = bitmap.width.toFloat().coerceAtLeast(1f)
        val h = bitmap.height.toFloat().coerceAtLeast(1f)

        val lines = mutableListOf<OcrLineBox>()
        for (block in result.textBlocks) {
            for (line in block.lines) {
                val box = line.boundingBox ?: continue
                lines.add(
                    OcrLineBox(
                        text = line.text,
                        left = (box.left / w).coerceIn(0f, 1f),
                        top = (box.top / h).coerceIn(0f, 1f),
                        right = (box.right / w).coerceIn(0f, 1f),
                        bottom = (box.bottom / h).coerceIn(0f, 1f)
                    )
                )
            }
        }
        return OcrPageResult(fullText = result.text, lines = lines)
    }
}
