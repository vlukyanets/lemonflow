package io.github.vlukyanets.lemonflow.data.db

import androidx.room.Dao
import androidx.room.Query

/**
 * Every row of every table, read the way Room reads them for the app (enums by name, types as
 * declared). Used once, by a restore, before it commits: a value the app couldn't read fails the
 * restore there instead of every start after it.
 */
@Dao
interface ProbeDao {
    @Query("SELECT * FROM area")
    suspend fun areas(): List<AreaEntity>

    @Query("SELECT * FROM project")
    suspend fun projects(): List<ProjectEntity>

    @Query("SELECT * FROM item")
    suspend fun items(): List<ItemEntity>

    @Query("SELECT * FROM day_plan")
    suspend fun dayPlans(): List<DayPlanEntity>

    @Query("SELECT * FROM planned_item")
    suspend fun plannedItems(): List<PlannedItemEntity>

    @Query("SELECT * FROM time_entry")
    suspend fun timeEntries(): List<TimeEntryEntity>

    @Query("SELECT * FROM background_run")
    suspend fun backgroundRuns(): List<BackgroundRunEntity>

    @Query("SELECT * FROM settings")
    suspend fun settings(): List<SettingsEntity>

    @Query("SELECT * FROM attachment")
    suspend fun attachments(): List<AttachmentEntity>

    @Query("SELECT * FROM attachment_thumbnail")
    suspend fun thumbnails(): List<AttachmentThumbnailEntity>

    @Query("SELECT * FROM item_attachment")
    suspend fun itemLinks(): List<ItemAttachmentEntity>

    @Query("SELECT * FROM project_attachment")
    suspend fun projectLinks(): List<ProjectAttachmentEntity>

    @Query("SELECT * FROM day_template")
    suspend fun templates(): List<DayTemplateEntity>

    @Query("SELECT * FROM day_template_item")
    suspend fun templateItems(): List<DayTemplateItemEntity>
}
