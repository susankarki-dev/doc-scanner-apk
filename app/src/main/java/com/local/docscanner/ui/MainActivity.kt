package com.local.docscanner.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.widget.EditText
import android.widget.PopupMenu
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.chip.Chip
import com.local.docscanner.DocScannerApp
import com.local.docscanner.R
import com.local.docscanner.data.DocumentEntity
import com.local.docscanner.data.FolderEntity
import com.local.docscanner.databinding.ActivityMainBinding
import com.local.docscanner.export.DeviceSaveHelper
import com.local.docscanner.export.PdfExporter
import com.local.docscanner.vision.ScanMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

enum class DocSortOrder {
    NEWEST,
    NAME_ASC,
    MOST_PAGES
}

@OptIn(ExperimentalCoroutinesApi::class)
class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val app by lazy { application as DocScannerApp }
    private val dao by lazy { app.database.scanDao() }

    private val selectedFolderId = MutableStateFlow<Long?>(null)
    private val searchQuery = MutableStateFlow("")
    private val sortOrder = MutableStateFlow(DocSortOrder.NEWEST)
    private var foldersCache: List<FolderEntity> = emptyList()

    private val adapter = DocumentsAdapter(
        onClick = { doc ->
            startActivity(
                Intent(this, DocumentDetailActivity::class.java)
                    .putExtra(DocumentDetailActivity.EXTRA_DOC_ID, doc.id)
            )
        },
        onMoreClick = { doc, anchor -> showDocMenu(doc, anchor) }
    )

    private val pickMedia = registerForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(20)
    ) { uris ->
        if (uris.isNotEmpty()) {
            importGalleryUris(uris)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.rvDocuments.layoutManager = LinearLayoutManager(this)
        binding.rvDocuments.adapter = adapter

        binding.btnToggleView.setOnClickListener { showViewAndSortMenu(it) }
        binding.btnNewFolder.setOnClickListener { promptNewFolder() }

        binding.fabScan.setOnClickListener { launchCamera(ScanMode.SINGLE) }
        binding.btnQuickBatch.setOnClickListener { launchCamera(ScanMode.BATCH) }
        binding.btnQuickId.setOnClickListener { launchCamera(ScanMode.ID_CARD) }
        binding.btnQuickBook.setOnClickListener { launchCamera(ScanMode.BOOK) }
        binding.btnQuickQr.setOnClickListener { launchCamera(ScanMode.QR) }

        binding.fabGallery.setOnClickListener {
            pickMedia.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }

        binding.etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                searchQuery.value = s?.toString()?.trim().orEmpty()
            }
        })

        lifecycleScope.launch {
            dao.observeFolders().collect { folders ->
                foldersCache = folders
                rebuildFolderChips(folders)
            }
        }

        lifecycleScope.launch {
            combine(selectedFolderId, searchQuery, sortOrder) { fId, q, sort ->
                Triple(fId, q, sort)
            }.flatMapLatest { (fId, q, sort) ->
                dao.observeDocuments(fId, q).combine(MutableStateFlow(sort)) { docs, s ->
                    when (s) {
                        DocSortOrder.NEWEST -> docs.sortedByDescending { it.updatedAt }
                        DocSortOrder.NAME_ASC -> docs.sortedBy { it.title.lowercase() }
                        DocSortOrder.MOST_PAGES -> docs.sortedByDescending { it.pageCount }
                    }
                }
            }.collect { docs ->
                adapter.submitList(docs)
                updateEmptyState(docs.isEmpty())
            }
        }
    }

    private fun launchCamera(mode: ScanMode) {
        startActivity(
            Intent(this, CameraActivity::class.java)
                .putExtra(CameraActivity.EXTRA_INITIAL_MODE, mode.name)
        )
    }

    private fun updateEmptyState(isEmpty: Boolean) {
        if (!isEmpty) {
            binding.emptyState.visibility = View.GONE
            return
        }
        binding.emptyState.visibility = View.VISIBLE
        val fId = selectedFolderId.value
        val folderName = foldersCache.firstOrNull { it.id == fId }?.name
        if (folderName != null) {
            binding.tvEmptyTitle.text = "No documents in \"$folderName\""
            binding.tvEmptySubtitle.text = "Move documents here from All Docs or scan a new one."
        } else {
            binding.tvEmptyTitle.text = getString(R.string.no_docs_title)
            binding.tvEmptySubtitle.text = getString(R.string.no_docs_subtitle)
        }
    }

    private fun showViewAndSortMenu(anchor: View) {
        PopupMenu(this, anchor).apply {
            menu.add(0, 1, 0, if (adapter.isGrid) "Switch to List View" else "Switch to Grid View")
            menu.add(0, 2, 1, "Sort: Newest")
            menu.add(0, 3, 2, "Sort: Name (A–Z)")
            menu.add(0, 4, 3, "Sort: Most Pages")
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    1 -> {
                        val toGrid = !adapter.isGrid
                        adapter.isGrid = toGrid
                        binding.rvDocuments.layoutManager = if (toGrid) {
                            GridLayoutManager(this@MainActivity, 2)
                        } else {
                            LinearLayoutManager(this@MainActivity)
                        }
                        Toast.makeText(
                            this@MainActivity,
                            if (toGrid) "Grid view" else "List view",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                    2 -> sortOrder.value = DocSortOrder.NEWEST
                    3 -> sortOrder.value = DocSortOrder.NAME_ASC
                    4 -> sortOrder.value = DocSortOrder.MOST_PAGES
                }
                true
            }
            show()
        }
    }

    private fun rebuildFolderChips(folders: List<FolderEntity>) {
        val group = binding.chipGroupFolders
        group.removeAllViews()

        fun addChip(label: String, folderId: Long?, customFolder: FolderEntity? = null) {
            val chip = Chip(this).apply {
                text = label
                isCheckable = true
                isChecked = selectedFolderId.value == folderId
                setOnClickListener {
                    selectedFolderId.value = folderId
                    updateEmptyState(adapter.currentList.isEmpty())
                }
                if (customFolder != null) {
                    setOnLongClickListener {
                        showFolderMenu(customFolder)
                        true
                    }
                }
            }
            group.addView(chip)
        }

        addChip(getString(R.string.all_docs), null)
        addChip(getString(R.string.uncategorized), -1L)
        folders.forEach { folder -> addChip(folder.name, folder.id, folder) }
    }

    private fun showFolderMenu(folder: FolderEntity) {
        AlertDialog.Builder(this)
            .setTitle(folder.name)
            .setItems(arrayOf("Rename Folder", "Delete Folder")) { _, which ->
                when (which) {
                    0 -> promptRenameFolder(folder)
                    1 -> {
                        lifecycleScope.launch(Dispatchers.IO) {
                            dao.deleteFolder(folder.id)
                            withContext(Dispatchers.Main) {
                                if (selectedFolderId.value == folder.id) {
                                    selectedFolderId.value = null
                                }
                                Toast.makeText(this@MainActivity, "Folder deleted", Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
            }
            .show()
    }

    private fun promptRenameFolder(folder: FolderEntity) {
        val input = EditText(this).apply { setText(folder.name) }
        AlertDialog.Builder(this)
            .setTitle("Rename Folder")
            .setView(input)
            .setPositiveButton("Save") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) {
                    lifecycleScope.launch(Dispatchers.IO) {
                        dao.renameFolder(folder.id, name)
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun promptNewFolder() {
        val input = EditText(this).apply { hint = "Folder name" }
        AlertDialog.Builder(this)
            .setTitle("Create Folder")
            .setView(input)
            .setPositiveButton("Create") { _, _ ->
                val name = input.text.toString().trim()
                if (name.isNotEmpty()) {
                    lifecycleScope.launch(Dispatchers.IO) {
                        val newId = dao.insertFolder(FolderEntity(name = name))
                        withContext(Dispatchers.Main) {
                            selectedFolderId.value = newId
                            Toast.makeText(this@MainActivity, "Folder \"$name\" created", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showDocMenu(doc: DocumentEntity, anchor: View) {
        PopupMenu(this, anchor).apply {
            menu.add(0, 1, 0, "Rename")
            menu.add(0, 2, 1, "Move to Folder")
            menu.add(0, 3, 2, "Save PDF to Downloads")
            menu.add(0, 4, 3, "Share PDF")
            menu.add(0, 5, 4, "Delete")
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    1 -> promptRename(doc)
                    2 -> promptMoveFolder(doc)
                    3 -> quickExportPdf(doc, saveToDevice = true)
                    4 -> quickExportPdf(doc, saveToDevice = false)
                    5 -> confirmDelete(doc)
                }
                true
            }
            show()
        }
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

    private fun promptMoveFolder(doc: DocumentEntity) {
        val labels = mutableListOf(getString(R.string.uncategorized))
        val ids = mutableListOf<Long?>(null)
        foldersCache.forEach {
            labels.add(it.name)
            ids.add(it.id)
        }
        AlertDialog.Builder(this)
            .setTitle("Move to Folder")
            .setItems(labels.toTypedArray()) { _, which ->
                lifecycleScope.launch(Dispatchers.IO) {
                    dao.updateDocument(doc.copy(folderId = ids[which], updatedAt = System.currentTimeMillis()))
                }
            }
            .show()
    }

    private fun quickExportPdf(doc: DocumentEntity, saveToDevice: Boolean) {
        lifecycleScope.launch {
            val safeName = doc.title.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val outFile = withContext(Dispatchers.IO) {
                val pages = dao.getPages(doc.id)
                if (pages.isEmpty()) return@withContext null
                val target = File(app.storage.exportsDir, "${safeName}.pdf")
                PdfExporter.exportPdf(pages, app.storage, target)
            }
            if (outFile == null) {
                Toast.makeText(this@MainActivity, "No pages to export", Toast.LENGTH_SHORT).show()
                return@launch
            }
            if (saveToDevice) {
                val savedUri = withContext(Dispatchers.IO) {
                    DeviceSaveHelper.saveToDownloads(
                        this@MainActivity,
                        outFile,
                        "${safeName}.pdf",
                        "application/pdf"
                    )
                }
                if (savedUri != null) {
                    Toast.makeText(
                        this@MainActivity,
                        "Saved to Downloads/DocScanner/${safeName}.pdf",
                        Toast.LENGTH_LONG
                    ).show()
                } else {
                    Toast.makeText(this@MainActivity, "Save failed", Toast.LENGTH_SHORT).show()
                }
            } else {
                val uri = FileProvider.getUriForFile(this@MainActivity, "${packageName}.fileprovider", outFile)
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

    private fun confirmDelete(doc: DocumentEntity) {
        AlertDialog.Builder(this)
            .setTitle("Delete \"${doc.title}\"?")
            .setMessage("This permanently removes all scanned pages.")
            .setPositiveButton("Delete") { _, _ ->
                lifecycleScope.launch(Dispatchers.IO) {
                    dao.deleteDocument(doc)
                    app.storage.deleteDocFiles(doc.id)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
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
                Intent(this@MainActivity, CropActivity::class.java).apply {
                    putStringArrayListExtra(CropActivity.EXTRA_IMAGE_PATHS, ArrayList(paths))
                    putExtra(CropActivity.EXTRA_SCAN_MODE, ScanMode.BATCH.name)
                }
            )
        }
    }
}
