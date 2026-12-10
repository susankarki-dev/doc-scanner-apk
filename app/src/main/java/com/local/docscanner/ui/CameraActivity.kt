package com.local.docscanner.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.media.MediaActionSound
import android.net.Uri
import android.os.Bundle
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.common.InputImage
import com.local.docscanner.DocScannerApp
import com.local.docscanner.databinding.ActivityCameraBinding
import com.local.docscanner.vision.NormalizedQuad
import com.local.docscanner.vision.ScanMode
import com.local.docscanner.vision.VisionEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.FileOutputStream
import java.util.concurrent.Executors

class CameraActivity : AppCompatActivity() {

    private lateinit var binding: ActivityCameraBinding
    private val app by lazy { application as DocScannerApp }

    private var docId: Long = -1L
    private var scanMode: ScanMode = ScanMode.SINGLE
    private var flashEnabled: Boolean = false
    private var gridEnabled: Boolean = false
    private var autoCaptureEnabled: Boolean = false

    private var camera: Camera? = null
    private var imageCapture: ImageCapture? = null
    private val analysisExecutor = Executors.newSingleThreadExecutor()
    private val shutterSound by lazy { MediaActionSound().apply { load(MediaActionSound.SHUTTER_CLICK) } }

    private val capturedPaths = ArrayList<String>()
    private val capturedQuads = ArrayList<String>()

    private var lastStableQuad: NormalizedQuad? = null
    private var stableFrames = 0
    private var lastCaptureMs = 0L
    private var isCapturing = false
    private var qrDialogShowing = false
    private val barcodeScanner by lazy { BarcodeScanning.getClient() }

    private val requestCameraPerm = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) startCamera() else {
            Toast.makeText(this, "Camera permission is required to scan", Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    private val pickMedia = registerForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(20)
    ) { uris ->
        if (uris.isNotEmpty()) importGalleryUris(uris)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityCameraBinding.inflate(layoutInflater)
        setContentView(binding.root)

        docId = intent.getLongExtra(EXTRA_DOC_ID, -1L)
        scanMode = intent.getStringExtra(EXTRA_INITIAL_MODE)?.let {
            runCatching { ScanMode.valueOf(it) }.getOrNull()
        } ?: ScanMode.SINGLE

        binding.btnClose.setOnClickListener { finish() }

        binding.btnFlash.setOnClickListener {
            flashEnabled = !flashEnabled
            imageCapture?.flashMode = if (flashEnabled) ImageCapture.FLASH_MODE_ON else ImageCapture.FLASH_MODE_OFF
            camera?.cameraControl?.enableTorch(flashEnabled)
            binding.btnFlash.text = if (flashEnabled) "Flash: ON" else "Flash: OFF"
        }

        binding.btnGrid.setOnClickListener {
            gridEnabled = !gridEnabled
            binding.quadOverlay.setShowGrid(gridEnabled)
        }

        binding.btnAutoCapture.setOnClickListener {
            autoCaptureEnabled = !autoCaptureEnabled
            stableFrames = 0
            binding.btnAutoCapture.text = if (autoCaptureEnabled) "Auto: ON" else "Auto: OFF"
        }

        binding.btnShutter.setOnClickListener { capturePhoto() }
        binding.btnBatchDone.setOnClickListener { launchCropFlow() }
        binding.ivLastCapture.setOnClickListener {
            if (capturedPaths.isNotEmpty()) launchCropFlow()
        }
        binding.btnImportGallery.setOnClickListener {
            pickMedia.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }

        setupModeTabs()

        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else {
            requestCameraPerm.launch(Manifest.permission.CAMERA)
        }
    }

    private fun setupModeTabs() {
        val tabs = listOf(
            binding.tabSingle to ScanMode.SINGLE,
            binding.tabBatch to ScanMode.BATCH,
            binding.tabIdCard to ScanMode.ID_CARD,
            binding.tabBook to ScanMode.BOOK,
            binding.tabQr to ScanMode.QR
        )
        fun updateTabsUI() {
            tabs.forEach { (tv, mode) ->
                val active = mode == scanMode
                tv.setTextColor(if (active) Color.parseColor("#14B8A6") else Color.parseColor("#94A3B8"))
                tv.setTypeface(null, if (active) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            }
            binding.quadOverlay.setScanMode(scanMode)
            capturedPaths.clear()
            capturedQuads.clear()
            binding.ivLastCapture.setImageDrawable(null)
            updateModeBannerAndBatchButton()
        }

        tabs.forEach { (tv, mode) ->
            tv.setOnClickListener {
                if (scanMode != mode) {
                    scanMode = mode
                    updateTabsUI()
                }
            }
        }
        updateTabsUI()
    }

    private fun updateModeBannerAndBatchButton() {
        when (scanMode) {
            ScanMode.ID_CARD -> {
                binding.tvModeBanner.visibility = View.VISIBLE
                binding.tvModeBanner.text = if (capturedPaths.isEmpty()) {
                    "Step 1/2: Scan Front of ID Card"
                } else {
                    "Step 2/2: Scan Back of ID Card"
                }
                binding.batchActionGroup.visibility = if (capturedPaths.isNotEmpty()) View.VISIBLE else View.INVISIBLE
                binding.btnBatchDone.visibility = View.GONE
            }
            ScanMode.BOOK -> {
                binding.tvModeBanner.visibility = View.VISIBLE
                binding.tvModeBanner.text = "Align open book spine with center line"
                binding.batchActionGroup.visibility = View.INVISIBLE
            }
            ScanMode.BATCH -> {
                binding.tvModeBanner.visibility = View.GONE
                binding.batchActionGroup.visibility = if (capturedPaths.isNotEmpty()) View.VISIBLE else View.INVISIBLE
                binding.btnBatchDone.visibility = View.VISIBLE
                binding.btnBatchDone.text = "Next (${capturedPaths.size})"
            }
            ScanMode.QR -> {
                binding.tvModeBanner.visibility = View.VISIBLE
                binding.tvModeBanner.text = "Point camera at a QR code"
                binding.batchActionGroup.visibility = View.INVISIBLE
            }
            ScanMode.SINGLE -> {
                binding.tvModeBanner.visibility = View.GONE
                binding.batchActionGroup.visibility = View.INVISIBLE
            }
        }
    }

    private fun playCaptureFeedback() {
        binding.btnShutter.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        runCatching { shutterSound.play(MediaActionSound.SHUTTER_CLICK) }
        binding.flashOverlay.animate().cancel()
        binding.flashOverlay.alpha = 0.75f
        binding.flashOverlay.animate()
            .alpha(0f)
            .setDuration(150L)
            .start()
        binding.btnShutter.animate()
            .scaleX(0.88f)
            .scaleY(0.88f)
            .setDuration(75L)
            .withEndAction {
                binding.btnShutter.animate().scaleX(1f).scaleY(1f).setDuration(90L).start()
            }
            .start()
    }

    private fun updateLastCaptureThumb(path: String) {
        lifecycleScope.launch {
            val thumb = withContext(Dispatchers.IO) {
                app.storage.decodeSampledBitmap(path, 160)
            }
            if (thumb != null) {
                binding.ivLastCapture.setImageBitmap(thumb)
            }
        }
    }

    private fun startCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            val preview = Preview.Builder().build().also {
                it.surfaceProvider = binding.previewView.surfaceProvider
            }

            imageCapture = ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
                .setFlashMode(if (flashEnabled) ImageCapture.FLASH_MODE_ON else ImageCapture.FLASH_MODE_OFF)
                .build()

            val analysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
                .also { ia ->
                    ia.setAnalyzer(analysisExecutor) { proxy -> analyzeFrame(proxy) }
                }

            provider.unbindAll()
            camera = provider.bindToLifecycle(
                this,
                CameraSelector.DEFAULT_BACK_CAMERA,
                preview,
                imageCapture,
                analysis
            )
        }, ContextCompat.getMainExecutor(this))
    }

    @androidx.annotation.OptIn(androidx.camera.core.ExperimentalGetImage::class)
    private fun analyzeFrame(proxy: ImageProxy) {
        try {
            if (scanMode == ScanMode.QR) {
                val mediaImage = proxy.image
                if (mediaImage != null && !qrDialogShowing) {
                    val input = InputImage.fromMediaImage(mediaImage, proxy.imageInfo.rotationDegrees)
                    barcodeScanner.process(input)
                        .addOnSuccessListener { barcodes ->
                            val value = barcodes.firstOrNull()?.rawValue
                            if (!value.isNullOrBlank() && !qrDialogShowing) {
                                qrDialogShowing = true
                                runOnUiThread { showQrResult(value) }
                            }
                        }
                        .addOnCompleteListener { proxy.close() }
                    return
                }
                proxy.close()
                return
            }

            val yPlane = proxy.planes[0]
            val buffer = yPlane.buffer
            val rowStride = yPlane.rowStride
            val w = proxy.width
            val h = proxy.height
            val yBytes = ByteArray(w * h)

            if (rowStride == w) {
                buffer.get(yBytes)
            } else {
                val row = ByteArray(rowStride)
                for (r in 0 until h) {
                    buffer.get(row, 0, minOf(rowStride, buffer.remaining()))
                    System.arraycopy(row, 0, yBytes, r * w, w)
                }
            }

            val quad = VisionEngine.detectQuadFromLuma(yBytes, w, h, proxy.imageInfo.rotationDegrees)
            binding.quadOverlay.setQuad(quad)

            if (autoCaptureEnabled && quad != null && !isCapturing) {
                val prev = lastStableQuad
                if (prev != null && quad.maxCornerDelta(prev) < 0.03f) {
                    stableFrames++
                    val now = System.currentTimeMillis()
                    if (stableFrames >= 8 && now - lastCaptureMs > 1800L) {
                        lastCaptureMs = now
                        stableFrames = 0
                        runOnUiThread { capturePhoto() }
                    }
                } else {
                    stableFrames = 0
                }
                lastStableQuad = quad
            }
            proxy.close()
        } catch (_: Exception) {
            proxy.close()
        }
    }

    private fun capturePhoto() {
        val ic = imageCapture ?: return
        if (scanMode == ScanMode.QR || isCapturing) return
        isCapturing = true
        playCaptureFeedback()

        val outFile = app.storage.newTempImageFile("cam")
        val outputOpts = ImageCapture.OutputFileOptions.Builder(outFile).build()
        ic.takePicture(
            outputOpts,
            ContextCompat.getMainExecutor(this),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(outputFileResults: ImageCapture.OutputFileResults) {
                    isCapturing = false
                    capturedPaths.add(outFile.absolutePath)
                    val quadCsv = lastStableQuad?.toCsv() ?: ""
                    capturedQuads.add(quadCsv)

                    when (scanMode) {
                        ScanMode.SINGLE, ScanMode.BOOK -> launchCropFlow()
                        ScanMode.ID_CARD -> {
                            updateLastCaptureThumb(outFile.absolutePath)
                            if (capturedPaths.size >= 2) {
                                launchCropFlow()
                            } else {
                                Toast.makeText(this@CameraActivity, "Front captured — now scan back", Toast.LENGTH_SHORT).show()
                                updateModeBannerAndBatchButton()
                            }
                        }
                        ScanMode.BATCH -> {
                            updateLastCaptureThumb(outFile.absolutePath)
                            Toast.makeText(this@CameraActivity, "Page ${capturedPaths.size} captured", Toast.LENGTH_SHORT).show()
                            updateModeBannerAndBatchButton()
                        }
                        ScanMode.QR -> Unit
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    isCapturing = false
                    Toast.makeText(this@CameraActivity, "Capture failed: ${exception.message}", Toast.LENGTH_SHORT).show()
                }
            }
        )
    }

    private fun launchCropFlow() {
        if (capturedPaths.isEmpty()) return
        startActivity(
            Intent(this, CropActivity::class.java).apply {
                putStringArrayListExtra(CropActivity.EXTRA_IMAGE_PATHS, ArrayList(capturedPaths))
                putStringArrayListExtra(CropActivity.EXTRA_QUADS_CSV, ArrayList(capturedQuads))
                putExtra(CropActivity.EXTRA_SCAN_MODE, scanMode.name)
                if (docId > 0) putExtra(EXTRA_DOC_ID, docId)
            }
        )
        finish()
    }

    private fun importGalleryUris(uris: List<Uri>) {
        lifecycleScope.launch {
            val paths = withContext(Dispatchers.IO) {
                uris.mapNotNull { uri ->
                    val temp = app.storage.newTempImageFile("imp")
                    contentResolver.openInputStream(uri)?.use { input ->
                        FileOutputStream(temp).use { output -> input.copyTo(output) }
                    }
                    if (temp.exists() && temp.length() > 0) temp.absolutePath else null
                }
            }
            if (paths.isEmpty()) return@launch
            startActivity(
                Intent(this@CameraActivity, CropActivity::class.java).apply {
                    putStringArrayListExtra(CropActivity.EXTRA_IMAGE_PATHS, ArrayList(paths))
                    putExtra(CropActivity.EXTRA_SCAN_MODE, ScanMode.BATCH.name)
                    if (docId > 0) putExtra(EXTRA_DOC_ID, docId)
                }
            )
            finish()
        }
    }

    private fun showQrResult(text: String) {
        val tv = TextView(this).apply {
            this.text = text
            setPadding(48, 32, 48, 16)
            setTextIsSelectable(true)
        }
        AlertDialog.Builder(this)
            .setTitle("QR Code Detected")
            .setView(tv)
            .setPositiveButton("Copy") { _, _ ->
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("QR", text))
                Toast.makeText(this, "Copied to clipboard", Toast.LENGTH_SHORT).show()
                qrDialogShowing = false
            }
            .setNeutralButton("Open") { _, _ ->
                if (text.startsWith("http://") || text.startsWith("https://")) {
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(text)))
                }
                qrDialogShowing = false
            }
            .setNegativeButton("Close") { _, _ -> qrDialogShowing = false }
            .setOnDismissListener { qrDialogShowing = false }
            .show()
    }

    override fun onDestroy() {
        super.onDestroy()
        analysisExecutor.shutdown()
        barcodeScanner.close()
        shutterSound.release()
    }

    companion object {
        const val EXTRA_DOC_ID = "extra_doc_id"
        const val EXTRA_INITIAL_MODE = "extra_initial_mode"
    }
}
