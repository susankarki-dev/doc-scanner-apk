package com.local.docscanner.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import com.local.docscanner.DocScannerApp
import com.local.docscanner.data.DocumentEntity
import com.local.docscanner.data.PageEntity
import com.local.docscanner.databinding.ActivityDocumentDetailBinding
import com.local.docscanner.export.DeviceSaveHelper
import com.local.docscanner.export.OcrEngine
import com.local.docscanner.export.PdfExporter
import com.local.docscanner.export.PdfPageSize
import com.local.docscanner.export.PdfQuality
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class DocumentDetailActivity : AppCompatActivity() {

    private lateinit var binding: ActivityDocumentDetailBinding
    private val app by lazy { application as DocScannerApp }
    private val dao by lazy { app.database.scanDao() }

    private var docId: Long = -1L
    private var currentDoc: DocumentEntity? = null
    private var currentPages: List<PageEntity> = emptyList()

    private val adapter = PagesAdapter(
        onPageClick = { page -> showFullPageDialog(page) },
        onPageMore = { page, anchor -> showPageMenu(page, anchor) }
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityDocumentDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)

        docId = intent.getLongExtra(EXTRA_DOC_ID, -1L)
        if (docId <= 0) {
            finish()
            return
        }

        binding.rvPages.layoutManager = GridLayoutManager(this, 2)
        binding.rvPages.adapter = adapter

        binding.btnBack.setOnClickListener { finish() }
        binding.tvDocTitle.setOnClickListener { currentDoc?.let { promptRename(it) } }
        binding.btnEditDoc.setOnClickListener { launchWholeDocumentEdit() }
        binding.btnOcr.setOnClickListener { runOcrAndShow() }
        binding.btnPdf.setOnClickListener { showPdfExportDialog() }

        binding.fabAddPage.setOnClickListener {
            startActivity(
                Intent(this, CameraActivity::class.java)
                    .putExtra(CameraActivity.EXTRA_DOC_ID, docId)
            )
        }

        lifecycleScope.launch {
            dao.observeDocument(docId).collect { doc ->
                currentDoc = doc
                binding.tvDocTitle.text = doc?.title ?: "Document"
            }
        }

        lifecycleScope.launch {
            dao.observePages(docId).collect { pages ->
                currentPages = pages
                adapter.submitList(pages)
            }
        }
    }

    private fun launchWholeDocumentEdit() {
        if (currentPages.isEmpty()) return
        startActivity(
            Intent(this, EditorActivity::class.java)
                .putExtra(EditorActivity.EXTRA_EDIT_DOC_ID, docId)
        )
    }

    private fun promptRename(doc: DocumentEntity) {
        val input = EditText(this).apply { setText(doc.title) }
        AlertDialog.Builder(this)
            .setTitle("Rename Document")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val title = input.text.toString().trim()
                if (title.isNotEmpty()) {
                    lifecycleScope.launch(Dispatchers.IO) {
                        dao.updateDocument(doc.copy(title = title, updatedAt = System.currentTimeMillis()))
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showFullPageDialog(page: PageEntity) {
        val iv = ImageView(this).apply {
            adjustViewBounds = true
            setPadding(16, 16, 16, 16)
        }
        lifecycleScope.launch {
            val bmp = withContext(Dispatchers.IO) {
                app.storage.decodeSampledBitmap(page.processedPath, 1600)
            }
            iv.setImageBitmap(bmp)
        }
        AlertDialog.Builder(this)
            .setView(iv)
            .setPositiveButton("Re-crop Page") { _, _ -> launchPageEdit(page) }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showPageMenu(page: PageEntity, anchor: View) {
        val idx = currentPages.indexOfFirst { it.id == page.id }
        PopupMenu(this, anchor).apply {
            menu.add(0, 1, 0, "Re-crop / Edit Page")
            if (idx > 0) menu.add(0, 2, 1, "Move Left")
            if (idx in 0 until currentPages.lastIndex) menu.add(0, 3, 2, "Move Right")
            menu.add(0, 4, 3, "Save JPG to Downloads")
            menu.add(0, 5, 4, "Share JPG")
            menu.add(0, 6, 5, "Delete Page")
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    1 -> launchPageEdit(page)
                    2 -> swapPages(idx, idx - 1)
                    3 -> swapPages(idx, idx + 1)
                    4 -> saveSingleJpg(page, idx + 1)
                    5 -> shareSingleJpg(page)
                    6 -> deletePage(page)
                }
                true
            }
            show()
        }
    }

    private fun launchPageEdit(page: PageEntity) {
        startActivity(
            Intent(this, CropActivity::class.java).apply {
                putStringArrayListExtra(CropActivity.EXTRA_IMAGE_PATHS, arrayListOf(page.originalPath))
                putStringArrayListExtra(CropActivity.EXTRA_QUADS_CSV, arrayListOf(page.cornersCsv))
                putExtra(CropActivity.EXTRA_ROTATIONS, intArrayOf(page.rotationDeg))
                putExtra(CameraActivity.EXTRA_DOC_ID, docId)
                putExtra(CropActivity.EXTRA_EDIT_PAGE_ID, page.id)
            }
        )
    }

    private fun swapPages(i: Int, j: Int) {
        if (i !in currentPages.indices || j !in currentPages.indices) return
        val a = currentPages[i]
        val b = currentPages[j]
        lifecycleScope.launch(Dispatchers.IO) {
            dao.updatePage(a.copy(pageIndex = b.pageIndex))
            dao.updatePage(b.copy(pageIndex = a.pageIndex))
            val updated = dao.getPages(docId)
            dao.getDocument(docId)?.let { doc ->
                dao.updateDocument(
                    doc.copy(
                        coverThumbPath = updated.firstOrNull()?.thumbPath,
                        updatedAt = System.currentTimeMillis()
                    )
                )
            }
        }
    }

    private fun deletePage(page: PageEntity) {
        lifecycleScope.launch(Dispatchers.IO) {
            dao.deletePage(page.id)
            app.storage.deletePageFiles(page)
            val remaining = dao.getPages(docId)
            dao.getDocument(docId)?.let { doc ->
                dao.updateDocument(
                    doc.copy(
                        pageCount = remaining.size,
                        coverThumbPath = remaining.firstOrNull()?.thumbPath,
                        updatedAt = System.currentTimeMillis()
                    )
                )
            }
        }
    }

    private fun saveSingleJpg(page: PageEntity, pageNumber: Int) {
        val file = File(page.processedPath)
        if (!file.exists()) return
        val safeName = (currentDoc?.title ?: "scan").replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val displayName = "${safeName}_p${pageNumber}.jpg"
        lifecycleScope.launch {
            val uri = withContext(Dispatchers.IO) {
                DeviceSaveHelper.saveToDownloads(this@DocumentDetailActivity, file, displayName, "image/jpeg")
            }
            Toast.makeText(
                this@DocumentDetailActivity,
                if (uri != null) "Saved to Downloads/DocScanner/$displayName" else "Save failed",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun shareSingleJpg(page: PageEntity) {
        val file = File(page.processedPath)
        if (!file.exists()) return
        val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
        startActivity(
            Intent.createChooser(
                Intent(Intent.ACTION_SEND).apply {
                    type = "image/jpeg"
                    putExtra(Intent.EXTRA_STREAM, uri)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                },
                "Share Page Image"
            )
        )
    }

    private fun runOcrAndShow() {
        if (currentPages.isEmpty()) return
        Toast.makeText(this, "Running on-device OCR…", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val combinedText = withContext(Dispatchers.Default) {
                val sb = StringBuilder()
                currentPages.forEachIndexed { idx, page ->
                    val text = if (!page.ocrText.isNullOrBlank()) {
                        page.ocrText
                    } else {
                        val bmp = app.storage.decodeSampledBitmap(page.processedPath, 2000)
                        if (bmp != null) {
                            try {
                                val res = OcrEngine.recognize(bmp)
                                dao.updatePageOcr(page.id, res.fullText, res.toBoxesJson())
                                res.fullText
                            } finally {
                                bmp.recycle()
                            }
                        } else ""
                    }
                    if (text.isNotBlank()) {
                        if (sb.isNotEmpty()) sb.append("\n\n--- Page ${idx + 1} ---\n\n")
                        sb.append(text)
                    }
                }
                sb.toString()
            }

            val tv = TextView(this@DocumentDetailActivity).apply {
                text = combinedText.ifBlank { "No text detected." }
                setPadding(48, 32, 48, 16)
                setTextIsSelectable(true)
            }
            AlertDialog.Builder(this@DocumentDetailActivity)
                .setTitle("Extracted Text (OCR)")
                .setView(tv)
                .setPositiveButton("Copy All") { _, _ ->
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    cm.setPrimaryClip(ClipData.newPlainText("OCR", combinedText))
                    Toast.makeText(this@DocumentDetailActivity, "Copied", Toast.LENGTH_SHORT).show()
                }
                .setNeutralButton("Share .txt") { _, _ ->
                    val safeName = (currentDoc?.title ?: "scan").replace(Regex("[^a-zA-Z0-9._-]"), "_")
                    val txtFile = File(app.storage.exportsDir, "${safeName}.txt")
                    txtFile.writeText(combinedText)
                    val uri = FileProvider.getUriForFile(this@DocumentDetailActivity, "${packageName}.fileprovider", txtFile)
                    startActivity(
                        Intent.createChooser(
                            Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_STREAM, uri)
                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            },
                            "Share Text"
                        )
                    )
                }
                .setNegativeButton("Close", null)
                .show()
        }
    }

    private fun showPdfExportDialog() {
        if (currentPages.isEmpty()) return

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
        }

        val sizeGroup = RadioGroup(this)
        PdfPageSize.entries.forEachIndexed { idx, sz ->
            sizeGroup.addView(RadioButton(this).apply {
                id = 100 + idx
                text = sz.label
                isChecked = sz == PdfPageSize.A4
            })
        }
        container.addView(TextView(this).apply { text = "Page Size"; textSize = 13f })
        container.addView(sizeGroup)

        val qualGroup = RadioGroup(this)
        PdfQuality.entries.forEachIndexed { idx, q ->
            qualGroup.addView(RadioButton(this).apply {
                id = 200 + idx
                text = q.label
                isChecked = q == PdfQuality.HIGH
            })
        }
        container.addView(TextView(this).apply {
            text = "Quality"
            textSize = 13f
            setPadding(0, 20, 0, 0)
        })
        container.addView(qualGroup)

        fun selectedOptions(): Pair<PdfPageSize, PdfQuality> {
            val sizeIdx = (sizeGroup.checkedRadioButtonId - 100).coerceIn(0, PdfPageSize.entries.lastIndex)
            val qualIdx = (qualGroup.checkedRadioButtonId - 200).coerceIn(0, PdfQuality.entries.lastIndex)
            return PdfPageSize.entries[sizeIdx] to PdfQuality.entries[qualIdx]
        }

        AlertDialog.Builder(this)
            .setTitle("Export PDF")
            .setView(container)
            .setPositiveButton("Save to Device") { _, _ ->
                val (sz, q) = selectedOptions()
                exportPdf(sz, q, saveToDevice = true)
            }
            .setNeutralButton("Share") { _, _ ->
                val (sz, q) = selectedOptions()
                exportPdf(sz, q, saveToDevice = false)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun exportPdf(size: PdfPageSize, quality: PdfQuality, saveToDevice: Boolean) {
        Toast.makeText(this, "Generating PDF…", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val safeName = (currentDoc?.title ?: "scan").replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val outFile = withContext(Dispatchers.IO) {
                val target = File(app.storage.exportsDir, "${safeName}.pdf")
                PdfExporter.exportPdf(currentPages, app.storage, target, size, quality)
            }
            if (saveToDevice) {
                val savedUri = withContext(Dispatchers.IO) {
                    DeviceSaveHelper.saveToDownloads(
                        this@DocumentDetailActivity,
                        outFile,
                        "${safeName}.pdf",
                        "application/pdf"
                    )
                }
                if (savedUri != null) {
                    AlertDialog.Builder(this@DocumentDetailActivity)
                        .setTitle("PDF Saved")
                        .setMessage("Saved to Downloads/DocScanner/${safeName}.pdf")
                        .setPositiveButton("Open") { _, _ ->
                            val openUri = FileProvider.getUriForFile(
                                this@DocumentDetailActivity,
                                "${packageName}.fileprovider",
                                outFile
                            )
                            startActivity(
                                Intent(Intent.ACTION_VIEW).apply {
                                    setDataAndType(openUri, "application/pdf")
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                            )
                        }
                        .setNegativeButton("Done", null)
                        .show()
                } else {
                    Toast.makeText(this@DocumentDetailActivity, "Save failed", Toast.LENGTH_SHORT).show()
                }
            } else {
                val uri = FileProvider.getUriForFile(this@DocumentDetailActivity, "${packageName}.fileprovider", outFile)
                startActivity(
                    Intent.createChooser(
                        Intent(Intent.ACTION_SEND).apply {
                            type = "application/pdf"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        },
                        "Share PDF"
                    )
                )
            }
        }
    }

    companion object {
        const val EXTRA_DOC_ID = "extra_doc_id"
    }
}
