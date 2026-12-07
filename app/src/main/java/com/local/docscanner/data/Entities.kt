package com.local.docscanner.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "folders")
data class FolderEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val createdAt: Long = System.currentTimeMillis()
)

@Entity(
    tableName = "documents",
    foreignKeys = [
        ForeignKey(
            entity = FolderEntity::class,
            parentColumns = ["id"],
            childColumns = ["folderId"],
            onDelete = ForeignKey.SET_NULL
        )
    ],
    indices = [Index("folderId"), Index("updatedAt")]
)
data class DocumentEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val folderId: Long? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
    val coverThumbPath: String? = null,
    val pageCount: Int = 0
)

@Entity(
    tableName = "pages",
    foreignKeys = [
        ForeignKey(
            entity = DocumentEntity::class,
            parentColumns = ["id"],
            childColumns = ["documentId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("documentId")]
)
data class PageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val documentId: Long,
    val pageIndex: Int,
    val originalPath: String,
    val processedPath: String,
    val thumbPath: String,
    /** Normalized [0..1] 8-float array: tlX,tlY,trX,trY,brX,brY,blX,blY */
    val cornersCsv: String = "0,0,1,0,1,1,0,1",
    val filterName: String = "MAGIC_COLOR",
    val rotationDeg: Int = 0,
    val brightness: Int = 0,
    val contrast: Float = 1.0f,
    val ocrText: String? = null,
    val ocrBoxesJson: String? = null,
    val updatedAt: Long = System.currentTimeMillis()
)
