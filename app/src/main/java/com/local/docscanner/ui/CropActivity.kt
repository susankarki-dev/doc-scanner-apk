package com.local.docscanner.ui

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.local.docscanner.DocScannerApp
import com.local.docscanner.databinding.ActivityCropBinding
import com.local.docscanner.vision.NormalizedQuad
import com.local.docscanner.vision.ScanMode
import com.local.docscanner.vision.VisionEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class CropActivity : AppCompatActivity() {

    private lateinit var binding: ActivityCropBinding
    private val app by lazy { application as DocScannerApp }

    private lateinit var imagePaths: ArrayList<String>
    private lateinit var quads: ArrayList<NormalizedQuad>
    private lateinit var rotations: IntArray
    private var currentIndex = 0
    private var currentBitmap: Bitmap? = null

    private var scanMode: ScanMode = ScanMode.SINGLE
    private var docId: Long = -1L
    private var editPageId: Long = -1L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityCropBinding.inflate(layoutInflater)
        setContentView(binding.root)

        imagePaths = intent.getStringArrayListExtra(EXTRA_IMAGE_PATHS) ?: arrayListOf()
        if (imagePaths.isEmpty()) {
            finish()
            return
        }
        scanMode = intent.getStringExtra(EXTRA_SCAN_MODE)?.let {
            runCatching { ScanMode.valueOf(it) }.getOrNull()
        } ?: ScanMode.SINGLE
        docId = intent.getLongExtra(CameraActivity.EXTRA_DOC_ID, -1L)
        editPageId = intent.getLongExtra(EXTRA_EDIT_PAGE_ID, -1L)

        val rawQuads = intent.getStringArrayListExtra(EXTRA_QUADS_CSV) ?: arrayListOf()
        quads = ArrayList(imagePaths.indices.map { idx ->
            val csv = rawQuads.getOrNull(idx).orEmpty()
            if (csv.isNotBlank()) NormalizedQuad.fromCsv(csv) else NormalizedQuad.DEFAULT_INSET
        })
        rotations = intent.getIntArrayExtra(EXTRA_ROTATIONS) ?: IntArray(imagePaths.size)

        binding.btnBack.setOnClickListener { finish() }

        binding.btnRotateLeft.setOnClickListener {
            rotations[currentIndex] = (rotations[currentIndex] + 270) % 360
            loadCurrentImage(autoDetect = false)
        }

        binding.btnRotateRight.setOnClickListener {
            rotations[currentIndex] = (rotations[currentIndex] + 90) % 360
            loadCurrentImage(autoDetect = false)
        }

        binding.btnAutoQuad.setOnClickListener {
            val bmp = currentBitmap ?: return@setOnClickListener
            lifecycleScope.launch {
                val detected = withContext(Dispatchers.Default) {
                    VisionEngine.detectQuadFromBitmap(bmp)
                }
                binding.cropOverlay.setQuad(detected ?: NormalizedQuad.DEFAULT_INSET)
            }
        }

        binding.btnFullQuad.setOnClickListener {
            binding.cropOverlay.setQuad(NormalizedQuad.FULL)
        }

        binding.btnConfirmCrop.setOnClickListener {
            quads[currentIndex] = binding.cropOverlay.getQuad()
            if (currentIndex + 1 < imagePaths.size) {
                currentIndex++
                loadCurrentImage(autoDetect = true)
            } else {
                proceedToEditor()
            }
        }

        loadCurrentImage(autoDetect = rawQuads.isEmpty())
    }

    private fun loadCurrentImage(autoDetect: Boolean) {
        val total = imagePaths.size
        binding.tvCropTitle.text = if (total > 1) {
            "Crop Page ${currentIndex + 1} / $total"
        } else {
            "Crop Document"
        }
        binding.btnConfirmCrop.text = if (currentIndex + 1 < total) "Next" else "Continue"

        val path = imagePaths[currentIndex]
        val rot = rotations[currentIndex]

        lifecycleScope.launch {
            val bmp = withContext(Dispatchers.IO) {
                val decoded = app.storage.decodeSampledBitmap(path, 1600) ?: return@withContext null
                if (rot == 0) decoded else {
                    val m = Matrix().apply { postRotate(rot.toFloat()) }
                    Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, m, true).also {
                        if (it !== decoded) decoded.recycle()
                    }
                }
            } ?: return@launch

            currentBitmap?.recycle()
            currentBitmap = bmp

            var quad = quads[currentIndex]
            if (autoDetect && quad == NormalizedQuad.DEFAULT_INSET) {
                val detected = withContext(Dispatchers.Default) {
                    VisionEngine.detectQuadFromBitmap(bmp)
                }
                if (detected != null) {
                    quad = detected
                    quads[currentIndex] = detected
                }
            }
            binding.cropOverlay.setImageAndQuad(bmp, quad)
        }
    }

    private fun proceedToEditor() {
        startActivity(
            Intent(this, EditorActivity::class.java).apply {
                putStringArrayListExtra(EXTRA_IMAGE_PATHS, imagePaths)
                putStringArrayListExtra(EXTRA_QUADS_CSV, ArrayList(quads.map { it.toCsv() }))
                putExtra(EXTRA_ROTATIONS, rotations)
                putExtra(EXTRA_SCAN_MODE, scanMode.name)
                if (docId > 0) putExtra(CameraActivity.EXTRA_DOC_ID, docId)
                if (editPageId > 0) putExtra(EXTRA_EDIT_PAGE_ID, editPageId)
            }
        )
        finish()
    }

    override fun onDestroy() {
        super.onDestroy()
        currentBitmap?.recycle()
        currentBitmap = null
    }

    companion object {
        const val EXTRA_IMAGE_PATHS = "extra_image_paths"
        const val EXTRA_QUADS_CSV = "extra_quads_csv"
        const val EXTRA_ROTATIONS = "extra_rotations"
        const val EXTRA_SCAN_MODE = "extra_scan_mode"
        const val EXTRA_EDIT_PAGE_ID = "extra_edit_page_id"
    }
}
