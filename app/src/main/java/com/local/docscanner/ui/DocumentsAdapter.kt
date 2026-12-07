package com.local.docscanner.ui

import android.graphics.BitmapFactory
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.local.docscanner.R
import com.local.docscanner.data.DocumentEntity
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class DocumentsAdapter(
    private val onClick: (DocumentEntity) -> Unit,
    private val onMoreClick: (DocumentEntity, View) -> Unit
) : ListAdapter<DocumentEntity, DocumentsAdapter.DocVH>(DIFF) {

    var isGrid: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                notifyDataSetChanged()
            }
        }

    override fun getItemViewType(position: Int): Int = if (isGrid) 1 else 0

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): DocVH {
        val layout = if (viewType == 1) R.layout.item_document_grid else R.layout.item_document_list
        val view = LayoutInflater.from(parent.context).inflate(layout, parent, false)
        return DocVH(view)
    }

    override fun onBindViewHolder(holder: DocVH, position: Int) {
        holder.bind(getItem(position))
    }

    inner class DocVH(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val ivThumb: ImageView = itemView.findViewById(R.id.ivThumb)
        private val tvTitle: TextView = itemView.findViewById(R.id.tvTitle)
        private val tvMeta: TextView = itemView.findViewById(R.id.tvMeta)
        private val btnMore: ImageButton = itemView.findViewById(R.id.btnMore)

        fun bind(doc: DocumentEntity) {
            tvTitle.text = doc.title
            val dateStr = DATE_FMT.format(Date(doc.updatedAt))
            val pagesLabel = if (doc.pageCount == 1) "1 page" else "${doc.pageCount} pages"
            tvMeta.text = "$pagesLabel • $dateStr"

            val thumbFile = doc.coverThumbPath?.let { File(it) }
            if (thumbFile != null && thumbFile.exists()) {
                ivThumb.setImageBitmap(BitmapFactory.decodeFile(thumbFile.absolutePath))
            } else {
                ivThumb.setImageResource(android.R.drawable.ic_menu_report_image)
            }

            itemView.setOnClickListener { onClick(doc) }
            btnMore.setOnClickListener { onMoreClick(doc, it) }
        }
    }

    companion object {
        private val DATE_FMT = SimpleDateFormat("MMM d, yyyy", Locale.getDefault())

        private val DIFF = object : DiffUtil.ItemCallback<DocumentEntity>() {
            override fun areItemsTheSame(a: DocumentEntity, b: DocumentEntity) = a.id == b.id
            override fun areContentsTheSame(a: DocumentEntity, b: DocumentEntity) = a == b
        }
    }
}
