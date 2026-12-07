package io.github.vlukyanets.lemonflow.data

import androidx.room.withTransaction
import io.github.vlukyanets.lemonflow.data.db.AppFont
import io.github.vlukyanets.lemonflow.data.db.AttachmentStorage
import io.github.vlukyanets.lemonflow.data.db.CatalogFilter
import io.github.vlukyanets.lemonflow.data.db.LemonFlowDatabase
import io.github.vlukyanets.lemonflow.data.db.SettingsEntity
import io.github.vlukyanets.lemonflow.data.db.StickyDetail
import io.github.vlukyanets.lemonflow.data.db.StickyMode
import io.github.vlukyanets.lemonflow.data.db.ThemeMode
import io.github.vlukyanets.lemonflow.domain.time.DayBoundaries
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import java.time.LocalTime
import java.time.ZoneId

/** The owner's settings (spec: CAT-4, DAY-1, Day start). */
data class Settings(
    val dayStart: LocalTime = LocalTime.of(7, 0),
    val closeTime: LocalTime = LocalTime.of(1, 0),
    val bufferBeforeMinutes: Int = 5,
    val bufferAfterMinutes: Int = 5,
    val stickyMode: StickyMode = StickyMode.PERSISTENT,
    val stickyDetail: StickyDetail = StickyDetail.COUNT,
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val font: AppFont = AppFont.SYSTEM,
    val hideInRecents: Boolean = false,
    val reminders: Boolean = true,
    val reminderLeadMinutes: Int = 5,
    val daySummary: Boolean = true,
    val unsortedProjectId: String? = null,
    val appLock: Boolean = false,
    val appLockTimeoutSeconds: Int = LOCK_TIMEOUTS.first(),
    val attachmentStorage: AttachmentStorage = AttachmentStorage.ASK,
    val catalogFilter: CatalogFilter = CatalogFilter.ACTIVE,
    /** REM-7: a ringtone URI; null for the phone's default alarm sound. */
    val alarmSound: String? = null,
    /** REM-7: one of [ALARM_RAMPS]; 0 is full volume at once. */
    val alarmRampSeconds: Int = 0,
    /** PLAN-14: when the evening "plan tomorrow" notification comes; null when off. */
    val planNudgeTime: LocalTime? = null,
) {
    companion object {
        /** REM-7: how long an alarm takes to reach full volume, in seconds; the first is the default. */
        val ALARM_RAMPS = listOf(0, 30, 60, 120)

        /** PLAN-14: the time offered when the evening notification is switched on. */
        val DEFAULT_PLAN_NUDGE: LocalTime = LocalTime.of(21, 0)

        /**
         * Spec, App lock: how long the app may be out of sight before it locks again, in seconds;
         * the first is the default. Nothing shorter: the file picker (backup, attachments) takes
         * the app out of sight too, and a check after each pick would be a nuisance.
         */
        val LOCK_TIMEOUTS = listOf(30, 60, 300, 900)
    }

    /** Boundaries a plan created now would get: these times in the device's current zone. */
    fun boundariesForNewPlan(zone: ZoneId = ZoneId.systemDefault()): DayBoundaries =
        DayBoundaries(zone, dayStart, closeTime)
}

class SettingsRepository(private val db: suspend () -> LemonFlowDatabase) {

    fun observe(): Flow<Settings> = flow {
        emitAll(db().settingsDao().observe().map { it?.toSettings() ?: Settings() })
    }.retryReads()

    suspend fun get(): Settings = db().settingsDao().get()?.toSettings() ?: Settings()

    /**
     * Applies [change] to the settings as stored now, in one transaction: two writers (a settings
     * field and a quick add making "Unsorted") can't undo each other's change.
     */
    suspend fun update(change: (Settings) -> Settings) {
        val database = db()
        database.withTransaction { update(change(get())) }
    }

    /** Writes the whole row; [update] with a change is the safe way to change one setting. */
    suspend fun update(settings: Settings) {
        db().settingsDao().upsert(
            SettingsEntity(
                dayStart = settings.dayStart.toString(),
                closeTime = settings.closeTime.toString(),
                bufferBeforeMinutes = settings.bufferBeforeMinutes,
                bufferAfterMinutes = settings.bufferAfterMinutes,
                stickyMode = settings.stickyMode,
                stickyDetail = settings.stickyDetail,
                theme = settings.theme,
                font = settings.font,
                hideInRecents = settings.hideInRecents,
                reminders = settings.reminders,
                reminderLeadMinutes = settings.reminderLeadMinutes.coerceIn(0, 60),
                daySummary = settings.daySummary,
                unsortedProjectId = settings.unsortedProjectId,
                appLock = settings.appLock,
                appLockTimeoutSeconds = settings.appLockTimeoutSeconds.takeIf { it in Settings.LOCK_TIMEOUTS } ?: Settings.LOCK_TIMEOUTS.first(),
                attachmentStorage = settings.attachmentStorage,
                catalogFilter = settings.catalogFilter,
                alarmSound = settings.alarmSound,
                alarmRampSeconds = settings.alarmRampSeconds.takeIf { it in Settings.ALARM_RAMPS } ?: Settings.ALARM_RAMPS.first(),
                planNudgeTime = settings.planNudgeTime?.toString(),
            ),
        )
    }

    private fun SettingsEntity.toSettings() = Settings(
        dayStart = LocalTime.parse(dayStart),
        closeTime = LocalTime.parse(closeTime),
        bufferBeforeMinutes = bufferBeforeMinutes,
        bufferAfterMinutes = bufferAfterMinutes,
        stickyMode = stickyMode,
        stickyDetail = stickyDetail,
        theme = theme,
        font = font,
        hideInRecents = hideInRecents,
        reminders = reminders,
        reminderLeadMinutes = reminderLeadMinutes,
        daySummary = daySummary,
        unsortedProjectId = unsortedProjectId,
        appLock = appLock,
        appLockTimeoutSeconds = appLockTimeoutSeconds,
        attachmentStorage = attachmentStorage,
        catalogFilter = catalogFilter,
        alarmSound = alarmSound,
        alarmRampSeconds = alarmRampSeconds,
        planNudgeTime = planNudgeTime?.let(LocalTime::parse),
    )
}
