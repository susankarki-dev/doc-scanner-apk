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
import com.local.docscanner.data.PageEntity
import java.io.File

class PagesAdapter(
    private val onPageClick: (PageEntity) -> Unit,
    private val onPageMore: (PageEntity, View) -> Unit
) : ListAdapter<PageEntity, PagesAdapter.PageVH>(DIFF) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PageVH {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_page_grid, parent, false)
        return PageVH(view)
    }

    override fun onBindViewHolder(holder: PageVH, position: Int) {
        holder.bind(getItem(position), position)
    }

    inner class PageVH(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val ivThumb: ImageView = itemView.findViewById(R.id.ivPageThumb)
        private val tvPageNum: TextView = itemView.findViewById(R.id.tvPageNum)
        private val btnMore: ImageButton = itemView.findViewById(R.id.btnPageMore)

        fun bind(page: PageEntity, position: Int) {
            tvPageNum.text = "Page ${position + 1}"
            val file = File(page.thumbPath)
            if (file.exists()) {
                ivThumb.setImageBitmap(BitmapFactory.decodeFile(file.absolutePath))
            } else {
                ivThumb.setImageResource(android.R.drawable.ic_menu_report_image)
            }
            itemView.setOnClickListener { onPageClick(page) }
            btnMore.setOnClickListener { onPageMore(page, it) }
        }
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<PageEntity>() {
            override fun areItemsTheSame(a: PageEntity, b: PageEntity) = a.id == b.id
            override fun areContentsTheSame(a: PageEntity, b: PageEntity) = a == b
        }
    }
}
