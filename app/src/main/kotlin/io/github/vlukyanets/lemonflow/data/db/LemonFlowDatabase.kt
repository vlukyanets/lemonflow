package io.github.vlukyanets.lemonflow.data.db

import androidx.room.Database
import androidx.room.RoomDatabase

@Database(
    entities = [
        AreaEntity::class,
        ProjectEntity::class,
        ItemEntity::class,
        DayPlanEntity::class,
        PlannedItemEntity::class,
        TimeEntryEntity::class,
        BackgroundRunEntity::class,
        SettingsEntity::class,
        AttachmentEntity::class,
        AttachmentThumbnailEntity::class,
        ItemAttachmentEntity::class,
        ProjectAttachmentEntity::class,
        DayTemplateEntity::class,
        DayTemplateItemEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class LemonFlowDatabase : RoomDatabase() {
    abstract fun settingsDao(): SettingsDao
    abstract fun catalogDao(): CatalogDao
    abstract fun dayDao(): DayDao
    abstract fun attachmentDao(): AttachmentDao
    abstract fun templateDao(): TemplateDao

    /** For a restore's check only (BAK-4). */
    abstract fun probeDao(): ProbeDao
}
