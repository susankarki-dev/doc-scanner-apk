package com.local.docscanner.ui

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Bundle
import android.view.View
import android.widget.SeekBar
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.chip.Chip
import com.local.docscanner.DocScannerApp
import com.local.docscanner.data.DocumentEntity
import com.local.docscanner.data.PageEntity
import com.local.docscanner.databinding.ActivityEditorBinding
import com.local.docscanner.vision.NormalizedQuad
import com.local.docscanner.vision.ScanFilter
import com.local.docscanner.vision.ScanMode
import com.local.docscanner.vision.VisionEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalCoroutinesApi::class)
class EditorActivity : AppCompatActivity() {

    private lateinit var binding: ActivityEditorBinding
    private val app by lazy { application as DocScannerApp }
    private val dao by lazy { app.database.scanDao() }
    private val visionDispatcher = Dispatchers.Default.limitedParallelism(2)

    private var imagePaths: ArrayList<String> = arrayListOf()
    private var quads: MutableList<NormalizedQuad> = mutableListOf()
    private var rotations: IntArray = intArrayOf()
    private var filters: Array<ScanFilter> = emptyArray()
    private var brightnessValues: IntArray = intArrayOf()
    private var contrastValues: FloatArray = floatArrayOf()
    private var existingPages: List<PageEntity> = emptyList()

    private var scanMode: ScanMode = ScanMode.SINGLE
    private var docId: Long = -1L
    private var editPageId: Long = -1L
    private var editDocId: Long = -1L

    private var currentIndex = 0
    private var warpedProxyBitmap: Bitmap? = null
    private var displayedBitmap: Bitmap? = null
    private var previewJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityEditorBinding.inflate(layoutInflater)
        setContentView(binding.root)

        editDocId = intent.getLongExtra(EXTRA_EDIT_DOC_ID, -1L)
        docId = intent.getLongExtra(CameraActivity.EXTRA_DOC_ID, -1L)
        editPageId = intent.getLongExtra(CropActivity.EXTRA_EDIT_PAGE_ID, -1L)

        binding.btnBack.setOnClickListener { finish() }

        binding.btnPrevPage.setOnClickListener {
            if (currentIndex > 0) {
                currentIndex--
                loadWarpedProxyAndPreview()
            }
        }
        binding.btnNextPage.setOnClickListener {
            if (currentIndex + 1 < imagePaths.size) {
                currentIndex++
                loadWarpedProxyAndPreview()
            }
        }
        binding.btnApplyAll.setOnClickListener {
            if (filters.isEmpty()) return@setOnClickListener
            val f = filters[currentIndex]
            val b = brightnessValues[currentIndex]
            val c = contrastValues[currentIndex]
            for (i in imagePaths.indices) {
                filters[i] = f
                brightnessValues[i] = b
                contrastValues[i] = c
            }
            Toast.makeText(this, "Applied to all ${imagePaths.size} pages", Toast.LENGTH_SHORT).show()
        }

        binding.btnToggleAdjust.setOnClickListener {
            val showing = binding.adjustPanel.visibility == View.VISIBLE
            binding.adjustPanel.visibility = if (showing) View.GONE else View.VISIBLE
            binding.btnToggleAdjust.setTextColor(
                if (showing) Color.parseColor("#CBD5E1") else Color.parseColor("#14B8A6")
            )
        }

        binding.btnRotateLeft.setOnClickListener {
            if (rotations.isEmpty()) return@setOnClickListener
            rotations[currentIndex] = (rotations[currentIndex] + 270) % 360
            loadWarpedProxyAndPreview()
        }

        binding.btnRotateRight.setOnClickListener {
            if (rotations.isEmpty()) return@setOnClickListener
            rotations[currentIndex] = (rotations[currentIndex] + 90) % 360
            loadWarpedProxyAndPreview()
        }

        setupFilterChips()
        setupSliders()
        binding.btnSave.setOnClickListener { saveAllAndFinish() }

        if (editDocId > 0) {
            loadSavedDocumentForEdit(editDocId)
        } else {
            initFromIntentExtras()
        }
    }

    private fun initFromIntentExtras() {
        imagePaths = intent.getStringArrayListExtra(CropActivity.EXTRA_IMAGE_PATHS) ?: arrayListOf()
        if (imagePaths.isEmpty()) {
            finish()
            return
        }
        val quadCsvs = intent.getStringArrayListExtra(CropActivity.EXTRA_QUADS_CSV) ?: arrayListOf()
        quads = imagePaths.indices.map { idx ->
            NormalizedQuad.fromCsv(quadCsvs.getOrNull(idx).orEmpty())
        }.toMutableList()
        rotations = intent.getIntArrayExtra(CropActivity.EXTRA_ROTATIONS) ?: IntArray(imagePaths.size)
        scanMode = intent.getStringExtra(CropActivity.EXTRA_SCAN_MODE)?.let {
            runCatching { ScanMode.valueOf(it) }.getOrNull()
        } ?: ScanMode.SINGLE

        filters = Array(imagePaths.size) { ScanFilter.MAGIC_COLOR }
        brightnessValues = IntArray(imagePaths.size) { 0 }
        contrastValues = FloatArray(imagePaths.size) { 1.0f }

        if (imagePaths.size > 1) {
            binding.pageNavBar.visibility = View.VISIBLE
            binding.btnApplyAll.visibility = View.VISIBLE
        }
        loadWarpedProxyAndPreview()
    }

    private fun loadSavedDocumentForEdit(targetDocId: Long) {
        binding.progressBar.visibility = View.VISIBLE
        lifecycleScope.launch {
            val pages = withContext(Dispatchers.IO) { dao.getPages(targetDocId) }
            if (pages.isEmpty()) {
                finish()
                return@launch
            }
            existingPages = pages
            imagePaths = ArrayList(pages.map { it.originalPath })
            quads = pages.map { NormalizedQuad.fromCsv(it.cornersCsv) }.toMutableList()
            rotations = pages.map { it.rotationDeg }.toIntArray()
            filters = pages.map {
                runCatching { ScanFilter.valueOf(it.filterName) }.getOrDefault(ScanFilter.MAGIC_COLOR)
            }.toTypedArray()
            brightnessValues = pages.map { it.brightness }.toIntArray()
            contrastValues = pages.map { it.contrast }.toFloatArray()

            binding.tvEditorTitle.text = "Edit Document"
            if (pages.size > 1) {
                binding.pageNavBar.visibility = View.VISIBLE
                binding.btnApplyAll.visibility = View.VISIBLE
            }
            loadWarpedProxyAndPreview()
        }
    }

    private fun setupFilterChips() {
        val group = binding.chipGroupFilters
        ScanFilter.entries.forEach { filter ->
            val chip = Chip(this).apply {
                text = filter.label
                isCheckable = true
                isChecked = filter == ScanFilter.MAGIC_COLOR
                setOnClickListener {
                    if (this@EditorActivity.filters.isNotEmpty()) {
                        this@EditorActivity.filters[currentIndex] = filter
                        renderFilterPreview()
                    }
                }
            }
            group.addView(chip)
        }
    }

    private fun syncControlsToCurrentPage() {
        if (filters.isEmpty()) return
        val f = filters[currentIndex]
        for (i in 0 until binding.chipGroupFilters.childCount) {
            val chip = binding.chipGroupFilters.getChildAt(i) as? Chip
            chip?.isChecked = chip?.text == f.label
        }
        binding.seekBrightness.progress = (brightnessValues[currentIndex] + 50).coerceIn(0, 100)
        binding.seekContrast.progress = ((contrastValues[currentIndex] - 0.5f) * 100f).toInt().coerceIn(0, 100)
        binding.tvPageCounter.text = "${currentIndex + 1} / ${imagePaths.size}"
    }

    private fun setupSliders() {
        val listener = object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser || brightnessValues.isEmpty()) return
                brightnessValues[currentIndex] = binding.seekBrightness.progress - 50
                contrastValues[currentIndex] = 0.5f + binding.seekContrast.progress / 100f
                renderFilterPreview()
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        }
        binding.seekBrightness.setOnSeekBarChangeListener(listener)
        binding.seekContrast.setOnSeekBarChangeListener(listener)
    }

    private fun loadWarpedProxyAndPreview() {
        syncControlsToCurrentPage()
        binding.progressBar.visibility = View.VISIBLE
        val idx = currentIndex
        lifecycleScope.launch {
            val proxy = withContext(visionDispatcher) {
                val raw = app.storage.decodeSampledBitmap(imagePaths[idx], 1500) ?: return@withContext null
                try {
                    VisionEngine.warpPerspective(raw, quads[idx], rotations[idx])
                } finally {
                    raw.recycle()
                }
            }
            warpedProxyBitmap?.recycle()
            warpedProxyBitmap = proxy
            renderFilterPreview()
        }
    }

    private fun renderFilterPreview() {
        val proxy = warpedProxyBitmap ?: return
        val filter = filters[currentIndex]
        val b = brightnessValues[currentIndex]
        val c = contrastValues[currentIndex]

        previewJob?.cancel()
        previewJob = lifecycleScope.launch {
            binding.progressBar.visibility = View.VISIBLE
            val filtered = withContext(visionDispatcher) {
                VisionEngine.applyFilter(proxy, filter, b, c)
            }
            displayedBitmap?.recycle()
            displayedBitmap = filtered
            binding.ivPreview.setImageBitmap(filtered)
            binding.progressBar.visibility = View.GONE
        }
    }

    private fun saveAllAndFinish() {
        binding.btnSave.isEnabled = false
        binding.progressBar.visibility = View.VISIBLE

        lifecycleScope.launch {
            val targetDocId = withContext(visionDispatcher) {
                if (editDocId > 0 && existingPages.isNotEmpty()) {
                    existingPages.forEachIndexed { idx, existing ->
                        val procBmp = processFullPage(idx) ?: return@forEachIndexed
                        try {
                            app.storage.saveJpeg(procBmp, File(existing.processedPath), 92)
                            app.storage.saveThumbnail(procBmp, File(existing.thumbPath))
                            dao.updatePage(
                                existing.copy(
                                    cornersCsv = quads[idx].toCsv(),
                                    filterName = filters[idx].name,
                                    rotationDeg = rotations[idx],
                                    brightness = brightnessValues[idx],
                                    contrast = contrastValues[idx],
                                    ocrText = null,
                                    ocrBoxesJson = null,
                                    updatedAt = System.currentTimeMillis()
                                )
                            )
                        } finally {
                            procBmp.recycle()
                        }
                    }
                    dao.getDocument(editDocId)?.let { doc ->
                        dao.updateDocument(doc.copy(updatedAt = System.currentTimeMillis()))
                    }
                    return@withContext editDocId
                }

                if (editPageId > 0) {
                    saveEditedPage(editPageId)
                    return@withContext docId
                }

                val now = System.currentTimeMillis()
                val actualDocId = if (docId > 0) {
                    docId
                } else {
                    val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.getDefault()).format(Date(now))
                    dao.insertDocument(
                        DocumentEntity(
                            title = "Scan_$stamp",
                            createdAt = now,
                            updatedAt = now
                        )
                    )
                }

                val existingList = dao.getPages(actualDocId)
                var nextIndex = (existingList.maxOfOrNull { it.pageIndex } ?: -1) + 1
                val docDir = app.storage.docDir(actualDocId)

                if (scanMode == ScanMode.ID_CARD && imagePaths.size == 2) {
                    val front = processFullPage(0)
                    val back = processFullPage(1)
                    if (front != null && back != null) {
                        val combined = VisionEngine.composeIdCardPage(front, back)
                        front.recycle()
                        back.recycle()
                        saveNewPageFiles(actualDocId, nextIndex++, combined, combined, 0, docDir)
                        combined.recycle()
                    }
                } else {
                    for (i in imagePaths.indices) {
                        val rawFull = app.storage.decodeFullBitmap(imagePaths[i]) ?: continue
                        val warped = VisionEngine.warpPerspective(rawFull, quads[i], rotations[i])
                        val processed = VisionEngine.applyFilter(
                            warped,
                            filters[i],
                            brightnessValues[i],
                            contrastValues[i]
                        )

                        if (scanMode == ScanMode.BOOK) {
                            val (leftOrig, rightOrig) = VisionEngine.splitBookSpread(warped)
                            val (leftProc, rightProc) = VisionEngine.splitBookSpread(processed)
                            saveNewPageFiles(actualDocId, nextIndex++, leftOrig, leftProc, i, docDir)
                            saveNewPageFiles(actualDocId, nextIndex++, rightOrig, rightProc, i, docDir)
                            leftOrig.recycle()
                            rightOrig.recycle()
                            leftProc.recycle()
                            rightProc.recycle()
                        } else {
                            saveNewPageFiles(actualDocId, nextIndex++, rawFull, processed, i, docDir)
                        }

                        rawFull.recycle()
                        warped.recycle()
                        processed.recycle()
                    }
                }

                val allPages = dao.getPages(actualDocId)
                dao.getDocument(actualDocId)?.let { doc ->
                    dao.updateDocument(
                        doc.copy(
                            pageCount = allPages.size,
                            coverThumbPath = allPages.firstOrNull()?.thumbPath,
                            updatedAt = System.currentTimeMillis()
                        )
                    )
                }
                actualDocId
            }

            if (editDocId <= 0 && editPageId <= 0 && docId <= 0 && targetDocId > 0) {
                startActivity(
                    Intent(this@EditorActivity, DocumentDetailActivity::class.java)
                        .putExtra(DocumentDetailActivity.EXTRA_DOC_ID, targetDocId)
                )
            }
            finish()
        }
    }

    private fun processFullPage(index: Int): Bitmap? {
        val raw = app.storage.decodeFullBitmap(imagePaths[index]) ?: return null
        val warped = VisionEngine.warpPerspective(raw, quads[index], rotations[index])
        raw.recycle()
        val processed = VisionEngine.applyFilter(
            warped,
            filters[index],
            brightnessValues[index],
            contrastValues[index]
        )
        warped.recycle()
        return processed
    }

    private suspend fun saveNewPageFiles(
        docId: Long,
        pageIndex: Int,
        origBmp: Bitmap,
        procBmp: Bitmap,
        sourceIndex: Int,
        docDir: File
    ) {
        val stamp = System.nanoTime()
        val origFile = File(docDir, "orig_${pageIndex}_$stamp.jpg")
        val procFile = File(docDir, "proc_${pageIndex}_$stamp.jpg")
        val thumbFile = File(docDir, "thumb_${pageIndex}_$stamp.jpg")

        app.storage.saveJpeg(origBmp, origFile, 92)
        app.storage.saveJpeg(procBmp, procFile, 92)
        app.storage.saveThumbnail(procBmp, thumbFile)

        dao.insertPage(
            PageEntity(
                documentId = docId,
                pageIndex = pageIndex,
                originalPath = origFile.absolutePath,
                processedPath = procFile.absolutePath,
                thumbPath = thumbFile.absolutePath,
                cornersCsv = quads[sourceIndex].toCsv(),
                filterName = filters[sourceIndex].name,
                rotationDeg = rotations[sourceIndex],
                brightness = brightnessValues[sourceIndex],
                contrast = contrastValues[sourceIndex]
            )
        )
    }

    private suspend fun saveEditedPage(pageId: Long) {
        val existing = dao.getPage(pageId) ?: return
        val procBmp = processFullPage(0) ?: return
        try {
            app.storage.saveJpeg(procBmp, File(existing.processedPath), 92)
            app.storage.saveThumbnail(procBmp, File(existing.thumbPath))
            dao.updatePage(
                existing.copy(
                    cornersCsv = quads[0].toCsv(),
                    filterName = filters[0].name,
                    rotationDeg = rotations[0],
                    brightness = brightnessValues[0],
                    contrast = contrastValues[0],
                    ocrText = null,
                    ocrBoxesJson = null,
                    updatedAt = System.currentTimeMillis()
                )
            )
            dao.getDocument(existing.documentId)?.let { doc ->
                dao.updateDocument(doc.copy(updatedAt = System.currentTimeMillis()))
            }
        } finally {
            procBmp.recycle()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        warpedProxyBitmap?.recycle()
        displayedBitmap?.recycle()
    }

    companion object {
        const val EXTRA_EDIT_DOC_ID = "extra_edit_doc_id"
    }
}
