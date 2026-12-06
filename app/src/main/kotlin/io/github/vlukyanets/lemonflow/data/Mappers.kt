package io.github.vlukyanets.lemonflow.data

import io.github.vlukyanets.lemonflow.data.db.BackgroundRunEntity
import io.github.vlukyanets.lemonflow.data.db.DayPlanEntity
import io.github.vlukyanets.lemonflow.data.db.ItemEntity
import io.github.vlukyanets.lemonflow.data.db.PlannedItemWithItem
import io.github.vlukyanets.lemonflow.data.db.RecurrenceType
import io.github.vlukyanets.lemonflow.data.db.TimeEntryEntity
import io.github.vlukyanets.lemonflow.domain.catalog.Recurrence
import io.github.vlukyanets.lemonflow.domain.day.PlanRow
import io.github.vlukyanets.lemonflow.domain.model.BackgroundRunId
import io.github.vlukyanets.lemonflow.domain.model.ItemId
import io.github.vlukyanets.lemonflow.domain.model.Measure
import io.github.vlukyanets.lemonflow.domain.model.PlannedItemId
import io.github.vlukyanets.lemonflow.domain.model.ProjectId
import io.github.vlukyanets.lemonflow.domain.model.TimeEntryId
import io.github.vlukyanets.lemonflow.domain.time.DayBoundaries
import io.github.vlukyanets.lemonflow.domain.tracking.BackgroundRun
import io.github.vlukyanets.lemonflow.domain.tracking.TimeEntry
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID

/* Conversions between Room rows (strings, epoch millis) and domain types. */

fun uuid(value: String): UUID = UUID.fromString(value)

fun PlannedItemId.key(): String = value.toString()
fun ItemId.key(): String = value.toString()
fun ProjectId.key(): String = value.toString()
fun TimeEntryId.key(): String = value.toString()
fun BackgroundRunId.key(): String = value.toString()

fun plannedItemId(key: String) = PlannedItemId(uuid(key))
fun itemId(key: String) = ItemId(uuid(key))
fun projectId(key: String) = ProjectId(uuid(key))

private fun Long.toInstant(): Instant = Instant.ofEpochMilli(this)

fun DayPlanEntity.date(): LocalDate = LocalDate.parse(logicalDate)

fun DayPlanEntity.boundaries(): DayBoundaries =
    DayBoundaries(ZoneId.of(zoneId), LocalTime.parse(dayStart), LocalTime.parse(closeTime))

fun TimeEntryEntity.toDomain(): TimeEntry = TimeEntry(
    id = TimeEntryId(uuid(id)),
    kind = kind,
    start = startMillis.toInstant(),
    end = endMillis?.toInstant(),
    plannedItemId = plannedItemId?.let(::plannedItemId),
    title = title,
    projectId = projectId?.let(::projectId),
    interruptedEntryId = interruptedEntryId?.let { TimeEntryId(uuid(it)) },
    plannedEnd = plannedEndMillis?.toInstant()?.takeIf { endMillis == null },
)

fun TimeEntry.toEntity(logicalDate: LocalDate): TimeEntryEntity = TimeEntryEntity(
    id = id.key(),
    kind = kind,
    plannedItemId = plannedItemId?.key(),
    title = title,
    projectId = projectId?.key(),
    interruptedEntryId = interruptedEntryId?.key(),
    logicalDate = logicalDate.toString(),
    startMillis = start.toEpochMilli(),
    endMillis = end?.toEpochMilli(),
    plannedEndMillis = plannedEnd?.toEpochMilli()?.takeIf { end == null },
)

fun BackgroundRunEntity.toDomain(): BackgroundRun = BackgroundRun(
    id = BackgroundRunId(uuid(id)),
    plannedItemId = plannedItemId(plannedItemId),
    start = startMillis.toInstant(),
    expectedEnd = expectedEndMillis.toInstant(),
    end = endMillis?.toInstant(),
)

fun BackgroundRun.toEntity(): BackgroundRunEntity = BackgroundRunEntity(
    id = id.key(),
    plannedItemId = plannedItemId.key(),
    startMillis = start.toEpochMilli(),
    expectedEndMillis = expectedEnd.toEpochMilli(),
    endMillis = end?.toEpochMilli(),
)

fun PlannedItemWithItem.toRow(date: LocalDate, boundaries: DayBoundaries): PlanRow = PlanRow(
    id = plannedItemId(planned.id),
    measure = item.measure,
    attention = item.attention,
    status = planned.status,
    plannedMinutes = planned.plannedMinutes,
    bufferBeforeMinutes = planned.bufferBeforeMinutes,
    bufferAfterMinutes = planned.bufferAfterMinutes,
    fixedStart = fixedTime()?.let { boundaries.instantAt(date, it) },
    // An end time equal to the close is the close, not the day's open.
    fixedEnd = fixedEndTime()?.let { boundaries.instantAt(date, it, atClose = true) },
    alarm = item.alarm,
)

/** FIX-1: the planned item's fixed time, any kind of item. */
fun PlannedItemWithItem.fixedTime(): LocalTime? = planned.fixedTime?.let(LocalTime::parse)

/** FIX-7: the planned item's "to" time; timed items only. */
fun PlannedItemWithItem.fixedEndTime(): LocalTime? = planned.fixedEndTime?.takeIf { item.measure == Measure.DURATION }?.let(LocalTime::parse)

/** The day's rows as the schedule sees them. */
fun DayData.planRows(): List<PlanRow> = rows.map { it.toRow(date, boundaries) }

/** Weekday bitmask: bit 0 = Monday ... bit 6 = Sunday. */
fun Set<DayOfWeek>.toMask(): Int = fold(0) { mask, day -> mask or (1 shl (day.value - 1)) }

fun weekdaysOf(mask: Int): Set<DayOfWeek> = DayOfWeek.entries.filterTo(LinkedHashSet()) { mask and (1 shl (it.value - 1)) != 0 }

fun ItemEntity.recurrence(): Recurrence? = when (recurrenceType) {
    null -> null
    RecurrenceType.DAILY -> Recurrence.Daily
    RecurrenceType.WEEKDAYS -> weekdaysOf(recurrenceWeekdays ?: 0).takeIf { it.isNotEmpty() }?.let(Recurrence::Weekdays)
    RecurrenceType.EVERY_N_DAYS -> Recurrence.EveryNDays(
        interval = (recurrenceIntervalDays ?: 1).coerceAtLeast(1),
        anchor = recurrenceAnchorDate?.let(LocalDate::parse) ?: LocalDate.MIN,
    )
}
