package io.github.vlukyanets.lemonflow.data.db

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import io.github.vlukyanets.lemonflow.domain.attach.AttachmentKind
import io.github.vlukyanets.lemonflow.domain.model.Attention
import io.github.vlukyanets.lemonflow.domain.model.EntryKind
import io.github.vlukyanets.lemonflow.domain.model.ItemKind
import io.github.vlukyanets.lemonflow.domain.model.ItemState
import io.github.vlukyanets.lemonflow.domain.model.Measure
import io.github.vlukyanets.lemonflow.domain.model.PlannedStatus

/*
 * Storage conventions (spec: Constraints):
 * - ids are UUID strings;
 * - instants are UTC epoch milliseconds (`...Millis`);
 * - logical dates are ISO `yyyy-MM-dd`, local times are ISO `HH:mm`, zones are IANA ids;
 * - durations are whole minutes.
 */

/** Decorative grouping only; no logic depends on it. */
@Entity(tableName = "area")
data class AreaEntity(
    @PrimaryKey val id: String,
    val name: String,
    val color: Int,
    val sortOrder: Int,
    val archived: Boolean,
)

/** [areaId] is set on top-level projects only; nested projects take their root's area. */
@Entity(
    tableName = "project",
    foreignKeys = [
        ForeignKey(entity = AreaEntity::class, parentColumns = ["id"], childColumns = ["areaId"]),
        ForeignKey(entity = ProjectEntity::class, parentColumns = ["id"], childColumns = ["parentProjectId"]),
    ],
    indices = [Index("areaId"), Index("parentProjectId")],
)
data class ProjectEntity(
    @PrimaryKey val id: String,
    val areaId: String?,
    val parentProjectId: String?,
    val name: String,
    val sortOrder: Int,
    val archived: Boolean,
)

enum class RecurrenceType { DAILY, WEEKDAYS, EVERY_N_DAYS }

/** Light, dark, or whatever the system uses (spec: Constraints, Theme). */
enum class ThemeMode { SYSTEM, LIGHT, DARK }

/** What the catalog tree shows (CAT-8); kept, so the catalog opens as it was left. */
enum class CatalogFilter {
    /** Live things only: no archived item, project or area, no done one-off item. The default. */
    ACTIVE,

    /** Archived items, projects and areas and done one-off items, under the live projects and areas they sit in. */
    ARCHIVED,

    /** Everything, archived and done included. */
    ALL,
}

/** The UI's typeface: the system's, or OpenDyslexic, bundled for readers with dyslexia (spec: Constraints, Font). */
enum class AppFont { SYSTEM, OPEN_DYSLEXIC }

/**
 * Whether the sticky notification is shown: always (posted again when swiped away), until
 * swiped away (back the next time the app is opened), or never.
 */
enum class StickyMode { PERSISTENT, DISMISSIBLE, OFF }

/** What the expanded sticky notification says about the items ahead: "3 left", or the items themselves. */
enum class StickyDetail { COUNT, LIST }

/** ATT-3: how a picked file is attached: asked each time, or always the same way. */
enum class AttachmentStorage {
    ASK,

    /** The file stays where it is on the phone; the app keeps access to it. */
    LINK,

    /** The app keeps a copy of its own. */
    COPY,
}

/**
 * Catalog item. Recurrence columns are used only for [ItemKind.RECURRING]:
 * [recurrenceWeekdays] is a bitmask with bit 0 = Monday ... bit 6 = Sunday.
 */
@Entity(
    tableName = "item",
    foreignKeys = [
        ForeignKey(entity = ProjectEntity::class, parentColumns = ["id"], childColumns = ["projectId"]),
    ],
    indices = [Index("projectId")],
)
data class ItemEntity(
    @PrimaryKey val id: String,
    val projectId: String,
    val title: String,
    val kind: ItemKind,
    val measure: Measure,
    val attention: Attention,
    val defaultMinutes: Int?,
    val bufferBeforeMinutes: Int,
    val bufferAfterMinutes: Int,
    val recurrenceType: RecurrenceType?,
    val recurrenceWeekdays: Int?,
    val recurrenceIntervalDays: Int?,
    val recurrenceAnchorDate: String?,
    val state: ItemState,
    val notes: String?,
    /** FIX-1: default fixed start, local "HH:mm"; null for a flexible item. */
    val fixedTime: String? = null,
    /** FIX-7: default "to" time of a timed item, local "HH:mm"; with [fixedTime] [defaultMinutes] is the window's length. */
    val fixedEndTime: String? = null,
    /** CAT-10: the day a one-off item is meant for, ISO "yyyy-MM-dd"; suggested from then on (PLAN-8). */
    val scheduledDate: String? = null,
    /** REM-6: rings an alarm at the fixed start, in place of the reminder; only with [fixedTime]. */
    val alarm: Boolean = false,
)

/** Zone, day start and close time are fixed when the plan is created (DAY-1). */
@Entity(
    tableName = "day_plan",
    indices = [Index(value = ["logicalDate"], unique = true)],
)
data class DayPlanEntity(
    @PrimaryKey val id: String,
    val logicalDate: String,
    val zoneId: String,
    val dayStart: String,
    val closeTime: String,
    val closedAtMillis: Long?,
)

@Entity(
    tableName = "planned_item",
    foreignKeys = [
        ForeignKey(entity = DayPlanEntity::class, parentColumns = ["id"], childColumns = ["dayPlanId"]),
        ForeignKey(entity = ItemEntity::class, parentColumns = ["id"], childColumns = ["itemId"]),
    ],
    // PLAN-4: a recurring or occasional item may be on a day more than once.
    indices = [Index("dayPlanId"), Index("itemId")],
)
data class PlannedItemEntity(
    @PrimaryKey val id: String,
    val dayPlanId: String,
    val itemId: String,
    val sortOrder: Int,
    val plannedMinutes: Int?,
    val bufferBeforeMinutes: Int,
    val bufferAfterMinutes: Int,
    val status: PlannedStatus,
    /** FIX-1: this day's fixed start, local "HH:mm", copied from the item and editable (PLAN-3). */
    val fixedTime: String? = null,
    /** FIX-7: this day's "to" time, local "HH:mm", copied from the item and editable (PLAN-3). */
    val fixedEndTime: String? = null,
)

/** A focus entry. [logicalDate] is the logical day the entry starts in (TRK-11). */
@Entity(
    tableName = "time_entry",
    foreignKeys = [
        ForeignKey(entity = PlannedItemEntity::class, parentColumns = ["id"], childColumns = ["plannedItemId"]),
        ForeignKey(entity = ProjectEntity::class, parentColumns = ["id"], childColumns = ["projectId"]),
        ForeignKey(entity = TimeEntryEntity::class, parentColumns = ["id"], childColumns = ["interruptedEntryId"]),
    ],
    indices = [Index("plannedItemId"), Index("projectId"), Index("interruptedEntryId"), Index("logicalDate")],
)
data class TimeEntryEntity(
    @PrimaryKey val id: String,
    val kind: EntryKind,
    val plannedItemId: String?,
    val title: String?,
    val projectId: String?,
    val interruptedEntryId: String?,
    val logicalDate: String,
    val startMillis: Long,
    val endMillis: Long?,
    /** TRK-7: while unplanned work runs, when it is meant to end. */
    val plannedEndMillis: Long? = null,
)

/**
 * The owner's settings: a single row with [id] = [SINGLETON_ID]. Kept in the encrypted
 * database like all user data. Day start and close apply to plans created afterwards (DAY-1).
 */
@Entity(tableName = "settings")
data class SettingsEntity(
    @PrimaryKey val id: Int = SINGLETON_ID,
    val dayStart: String,
    val closeTime: String,
    val bufferBeforeMinutes: Int,
    val bufferAfterMinutes: Int,
    val stickyMode: StickyMode = StickyMode.PERSISTENT,
    val stickyDetail: StickyDetail = StickyDetail.COUNT,
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val font: AppFont = AppFont.SYSTEM,
    /** Recent apps show a blank card instead of the app's screen. */
    val hideInRecents: Boolean = false,
    /** REM-1: reminders before fixed-time items, and how many minutes before. */
    val reminders: Boolean = true,
    val reminderLeadMinutes: Int = 5,
    /** DAY-9: a quiet notification summing a day up when it closes. */
    val daySummary: Boolean = true,
    /** CAT-11: the project quick-added items go to; null until the first one. */
    val unsortedProjectId: String? = null,
    /** Spec, App lock: the system's biometric or screen lock check before the app's screens show. */
    val appLock: Boolean = false,
    /** How long the app may be out of sight before App lock asks again; one of Settings.LOCK_TIMEOUTS. */
    val appLockTimeoutSeconds: Int = 30,
    val attachmentStorage: AttachmentStorage = AttachmentStorage.ASK,
    val catalogFilter: CatalogFilter = CatalogFilter.ACTIVE,
    /** REM-7: the alarm's sound, a ringtone URI; null for the phone's default alarm sound. */
    val alarmSound: String? = null,
    /** REM-7: seconds the alarm takes to rise from quiet to full volume; 0 rings at full volume at once. */
    val alarmRampSeconds: Int = 0,
    /** PLAN-14: the evening "plan tomorrow" notification's time, local "HH:mm"; null when off. */
    val planNudgeTime: String? = null,
) {
    companion object {
        const val SINGLETON_ID = 1
    }
}

/**
 * An attachment (spec: Attachments): a file, a text or a link, kept once and attached to any
 * number of items and projects. A file is either linked, staying where it is on the phone with a
 * read permission that lasts, or [stored]: copied into the app's private storage (AttachmentRepository
 * names the place). Either way [uri] is where it was picked from, so the same file picked again is
 * the same attachment.
 */
@Entity(tableName = "attachment", indices = [Index(value = ["uri"], unique = true)])
data class AttachmentEntity(
    @PrimaryKey val id: String,
    val kind: AttachmentKind,
    /** The file's name, or the title of a text or link. */
    val name: String,
    /** The text, or the link's address; null for a file. */
    val text: String?,
    val mime: String?,
    /** The file's size in bytes (-1 unknown); 0 for a text or link. */
    val size: Long,
    /** The content URI the file was picked from; null for a text or link. */
    val uri: String?,
    val createdMillis: Long,
    /** A file the app keeps a copy of, read from that copy rather than from [uri]. */
    val stored: Boolean = false,
) {
    val isFile: Boolean get() = uri != null
}

/** A small JPEG preview of a picture, video or PDF; kept apart so lists load it lazily. */
@Entity(
    tableName = "attachment_thumbnail",
    foreignKeys = [ForeignKey(entity = AttachmentEntity::class, parentColumns = ["id"], childColumns = ["attachmentId"], onDelete = ForeignKey.CASCADE)],
)
class AttachmentThumbnailEntity(
    @PrimaryKey val attachmentId: String,
    val jpeg: ByteArray,
)

@Entity(
    tableName = "item_attachment",
    primaryKeys = ["itemId", "attachmentId"],
    foreignKeys = [
        ForeignKey(entity = ItemEntity::class, parentColumns = ["id"], childColumns = ["itemId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = AttachmentEntity::class, parentColumns = ["id"], childColumns = ["attachmentId"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index("attachmentId")],
)
data class ItemAttachmentEntity(
    val itemId: String,
    val attachmentId: String,
    val sortOrder: Int,
)

@Entity(
    tableName = "project_attachment",
    primaryKeys = ["projectId", "attachmentId"],
    foreignKeys = [
        ForeignKey(entity = ProjectEntity::class, parentColumns = ["id"], childColumns = ["projectId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = AttachmentEntity::class, parentColumns = ["id"], childColumns = ["attachmentId"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index("attachmentId")],
)
data class ProjectAttachmentEntity(
    val projectId: String,
    val attachmentId: String,
    val sortOrder: Int,
)

/** A background item's run; kept apart from focus entries (BG-3). */
@Entity(
    tableName = "background_run",
    foreignKeys = [
        ForeignKey(entity = PlannedItemEntity::class, parentColumns = ["id"], childColumns = ["plannedItemId"]),
    ],
    indices = [Index("plannedItemId")],
)
data class BackgroundRunEntity(
    @PrimaryKey val id: String,
    val plannedItemId: String,
    val startMillis: Long,
    val expectedEndMillis: Long,
    val endMillis: Long?,
)

/** PLAN-13: a day's plan kept under a name, to plan another day like it in one go. */
@Entity(tableName = "day_template")
data class DayTemplateEntity(
    @PrimaryKey val id: String,
    val name: String,
    val createdAtMillis: Long,
)

/**
 * One item of a template, in the plan's order and with the day's own settings it had (PLAN-3).
 * An item deleted from the catalog leaves every template with it. Keyed by its place, since an
 * item may be in a template more than once (PLAN-4).
 */
@Entity(
    tableName = "day_template_item",
    primaryKeys = ["templateId", "sortOrder"],
    foreignKeys = [
        ForeignKey(entity = DayTemplateEntity::class, parentColumns = ["id"], childColumns = ["templateId"], onDelete = ForeignKey.CASCADE),
        ForeignKey(entity = ItemEntity::class, parentColumns = ["id"], childColumns = ["itemId"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index("itemId")],
)
data class DayTemplateItemEntity(
    val templateId: String,
    val itemId: String,
    val sortOrder: Int,
    val plannedMinutes: Int?,
    val bufferBeforeMinutes: Int,
    val bufferAfterMinutes: Int,
    /** Local "HH:mm", as on [PlannedItemEntity]. */
    val fixedTime: String?,
    val fixedEndTime: String?,
)
