package com.local.docscanner.data

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface ScanDao {

    // Folders
    @Query("SELECT * FROM folders ORDER BY name COLLATE NOCASE ASC")
    fun observeFolders(): Flow<List<FolderEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertFolder(folder: FolderEntity): Long

    @Query("UPDATE folders SET name = :name WHERE id = :folderId")
    suspend fun renameFolder(folderId: Long, name: String)

    @Query("DELETE FROM folders WHERE id = :folderId")
    suspend fun deleteFolder(folderId: Long)

    // Documents
    @Query(
        """
        SELECT DISTINCT d.* FROM documents d
        LEFT JOIN pages p ON p.documentId = d.id
        WHERE (:folderId IS NULL OR (:folderId = -1 AND d.folderId IS NULL) OR d.folderId = :folderId)
          AND (:query = '' OR d.title LIKE '%' || :query || '%' OR p.ocrText LIKE '%' || :query || '%')
        ORDER BY d.updatedAt DESC
        """
    )
    fun observeDocuments(folderId: Long?, query: String): Flow<List<DocumentEntity>>

    @Query("SELECT * FROM documents WHERE id = :docId")
    suspend fun getDocument(docId: Long): DocumentEntity?

    @Query("SELECT * FROM documents WHERE id = :docId")
    fun observeDocument(docId: Long): Flow<DocumentEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertDocument(doc: DocumentEntity): Long

    @Update
    suspend fun updateDocument(doc: DocumentEntity)

    @Delete
    suspend fun deleteDocument(doc: DocumentEntity)

    // Pages
    @Query("SELECT * FROM pages WHERE documentId = :docId ORDER BY pageIndex ASC")
    fun observePages(docId: Long): Flow<List<PageEntity>>

    @Query("SELECT * FROM pages WHERE documentId = :docId ORDER BY pageIndex ASC")
    suspend fun getPages(docId: Long): List<PageEntity>

    @Query("SELECT * FROM pages WHERE id = :pageId")
    suspend fun getPage(pageId: Long): PageEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertPage(page: PageEntity): Long

    @Update
    suspend fun updatePage(page: PageEntity)

    @Query("DELETE FROM pages WHERE id = :pageId")
    suspend fun deletePage(pageId: Long)

    @Query("UPDATE pages SET ocrText = :text, ocrBoxesJson = :boxesJson WHERE id = :pageId")
    suspend fun updatePageOcr(pageId: Long, text: String, boxesJson: String)
}
