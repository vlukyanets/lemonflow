package io.github.vlukyanets.lemonflow.data.db

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/** An attachment with how many items and projects it is attached to. */
data class AttachmentUse(
    @Embedded val attachment: AttachmentEntity,
    val uses: Int,
)

@Dao
interface AttachmentDao {
    @Query("SELECT * FROM attachment WHERE id = :id")
    suspend fun get(id: String): AttachmentEntity?

    @Query("SELECT * FROM attachment WHERE id = :id")
    fun observe(id: String): Flow<AttachmentEntity?>

    @Query("SELECT * FROM attachment WHERE uri = :uri")
    suspend fun byUri(uri: String): AttachmentEntity?

    @Query("SELECT * FROM attachment WHERE id IN (:ids)")
    fun observeByIds(ids: List<String>): Flow<List<AttachmentEntity>>

    @Query("SELECT a.* FROM attachment a JOIN item_attachment l ON l.attachmentId = a.id WHERE l.itemId = :itemId ORDER BY l.sortOrder")
    fun observeOfItem(itemId: String): Flow<List<AttachmentEntity>>

    @Query("SELECT a.* FROM attachment a JOIN project_attachment l ON l.attachmentId = a.id WHERE l.projectId = :projectId ORDER BY l.sortOrder")
    fun observeOfProject(projectId: String): Flow<List<AttachmentEntity>>

    @Query(
        "SELECT a.*, " +
            "(SELECT COUNT(*) FROM item_attachment WHERE attachmentId = a.id) + " +
            "(SELECT COUNT(*) FROM project_attachment WHERE attachmentId = a.id) AS uses " +
            "FROM attachment a ORDER BY a.createdMillis DESC",
    )
    fun observeLibrary(): Flow<List<AttachmentUse>>

    /** CAT-9: texts and links, the attachments search looks into (files are left out). */
    @Query("SELECT * FROM attachment WHERE uri IS NULL ORDER BY createdMillis DESC")
    fun observeTexts(): Flow<List<AttachmentEntity>>

    @Query("SELECT * FROM item_attachment")
    fun observeItemLinks(): Flow<List<ItemAttachmentEntity>>

    @Query("SELECT * FROM project_attachment")
    fun observeProjectLinks(): Flow<List<ProjectAttachmentEntity>>

    /** Items and projects that have attachments, for the paperclip marks. */
    @Query("SELECT DISTINCT itemId FROM item_attachment")
    fun observeItemsWithAttachments(): Flow<List<String>>

    @Query("SELECT DISTINCT projectId FROM project_attachment")
    fun observeProjectsWithAttachments(): Flow<List<String>>

    /**
     * ATT-2: projects below a project that has attachments, at any depth, and the items in those
     * or in such a project itself: they see those attachments, read-only, on their own screens.
     * Returned as "p:<id>" and "i:<id>".
     */
    @Query(
        """
        WITH RECURSIVE covered(id) AS (
            SELECT p.id FROM project p JOIN project_attachment pa ON pa.projectId = p.parentProjectId
            UNION SELECT p.id FROM project p JOIN covered c ON p.parentProjectId = c.id
        ), holding(id) AS (
            SELECT projectId FROM project_attachment UNION SELECT id FROM covered
        )
        SELECT 'p:' || id FROM covered
        UNION ALL SELECT 'i:' || i.id FROM item i WHERE i.projectId IN (SELECT id FROM holding)
        """,
    )
    fun observeInheritingAttachments(): Flow<List<String>>

    @Query("SELECT jpeg FROM attachment_thumbnail WHERE attachmentId = :id")
    suspend fun thumbnail(id: String): ByteArray?

    /** The files read where they are on the phone: the ones the app needs access to. */
    @Query("SELECT uri FROM attachment WHERE uri IS NOT NULL AND stored = 0")
    suspend fun linkedUris(): List<String>

    @Query("SELECT id FROM attachment WHERE stored = 1")
    suspend fun storedIds(): List<String>

    @Query(
        "SELECT * FROM attachment a WHERE NOT EXISTS (SELECT 1 FROM item_attachment WHERE attachmentId = a.id) " +
            "AND NOT EXISTS (SELECT 1 FROM project_attachment WHERE attachmentId = a.id)",
    )
    suspend fun unused(): List<AttachmentEntity>

    @Query("SELECT * FROM attachment")
    suspend fun all(): List<AttachmentEntity>

    @Query("SELECT id FROM attachment WHERE id IN (:ids)")
    suspend fun existingIds(ids: List<String>): List<String>

    @Insert
    suspend fun insert(attachment: AttachmentEntity)

    @Update
    suspend fun update(attachment: AttachmentEntity)

    @Upsert
    suspend fun upsertThumbnail(thumbnail: AttachmentThumbnailEntity)

    /** Links and thumbnails go with them (cascade). */
    @Query("DELETE FROM attachment WHERE id IN (:ids)")
    suspend fun delete(ids: List<String>)

    @Query("SELECT attachmentId FROM item_attachment WHERE itemId = :itemId ORDER BY sortOrder")
    suspend fun itemLinks(itemId: String): List<String>

    @Query("SELECT attachmentId FROM project_attachment WHERE projectId = :projectId ORDER BY sortOrder")
    suspend fun projectLinks(projectId: String): List<String>

    @Query("DELETE FROM item_attachment WHERE itemId = :itemId")
    suspend fun clearItemLinks(itemId: String)

    @Query("DELETE FROM project_attachment WHERE projectId = :projectId")
    suspend fun clearProjectLinks(projectId: String)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertItemLinks(links: List<ItemAttachmentEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertProjectLinks(links: List<ProjectAttachmentEntity>)
}
