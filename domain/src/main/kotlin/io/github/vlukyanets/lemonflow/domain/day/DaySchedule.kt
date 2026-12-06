package io.github.vlukyanets.lemonflow.domain.day

import io.github.vlukyanets.lemonflow.domain.model.Attention
import io.github.vlukyanets.lemonflow.domain.model.Measure
import io.github.vlukyanets.lemonflow.domain.model.PlannedItemId
import io.github.vlukyanets.lemonflow.domain.model.PlannedStatus
import io.github.vlukyanets.lemonflow.domain.schedule.SchedulableItem
import io.github.vlukyanets.lemonflow.domain.schedule.Schedule
import io.github.vlukyanets.lemonflow.domain.schedule.ScheduleEngine
import io.github.vlukyanets.lemonflow.domain.schedule.ScheduleInput
import io.github.vlukyanets.lemonflow.domain.tracking.FocusStates
import io.github.vlukyanets.lemonflow.domain.tracking.TimeEntry
import io.github.vlukyanets.lemonflow.domain.tracking.trackedByItem
import java.time.Duration
import java.time.Instant

/** One planned item of a day, in the owner's order, as the day screen holds it. */
data class PlanRow(
    val id: PlannedItemId,
    val measure: Measure,
    val attention: Attention,
    val status: PlannedStatus,
    /** Null for CHECK items and for timed items planned without an estimate. */
    val plannedMinutes: Int?,
    val bufferBeforeMinutes: Int,
    val bufferAfterMinutes: Int,
    /** FIX-1: the fixed start time, already placed on the day; null for a flexible item. */
    val fixedStart: Instant? = null,
    /**
     * FIX-7: the "to" time, placed on the day. With [fixedStart] it only closes the window the
     * planned minutes come from; alone it is the time the item should be done by.
     */
    val fixedEnd: Instant? = null,
    /** REM-6: the item rings an alarm at [fixedStart] in place of its reminder. */
    val alarm: Boolean = false,
) {
    /** In the timed list: timed focus items, whatever their status. */
    val isTimed: Boolean get() = measure == Measure.DURATION && attention == Attention.FOCUS

    /** Laid out by the engine: timed, focus, still open (spec: Live schedule, Inputs). */
    val isSchedulable: Boolean get() = isTimed && status == PlannedStatus.PLANNED
}

/**
 * Builds the live schedule of one day from its rows and focus entries (spec: Live schedule,
 * PLAN-7). Works for today and tomorrow alike: tomorrow has no entries yet, so its layout
 * starts at its day start.
 */
object DaySchedule {

    fun input(
        rows: List<PlanRow>,
        entries: List<TimeEntry>,
        now: Instant,
        dayStart: Instant,
        close: Instant,
    ): ScheduleInput {
        val tracked = trackedByItem(entries, now)
        val afterBuffers = rows.associate { it.id to minutes(it.bufferAfterMinutes) }
        return ScheduleInput(
            now = now,
            dayStart = dayStart,
            close = close,
            items = rows.filter { it.isSchedulable }.map { row ->
                SchedulableItem(
                    id = row.id,
                    planned = minutes(row.plannedMinutes ?: 0),
                    tracked = tracked[row.id] ?: Duration.ZERO,
                    bufferBefore = minutes(row.bufferBeforeMinutes),
                    bufferAfter = minutes(row.bufferAfterMinutes),
                    fixedStart = row.fixedStart,
                )
            },
            focus = FocusStates.of(entries) { afterBuffers[it] ?: Duration.ZERO },
        )
    }

    fun build(
        rows: List<PlanRow>,
        entries: List<TimeEntry>,
        now: Instant,
        dayStart: Instant,
        close: Instant,
    ): Schedule = ScheduleEngine.build(input(rows, entries, now, dayStart, close))

    /**
     * FIX-4: the order of the day's timed list. Flexible items keep the owner's order; each
     * fixed item goes before the first flexible item that starts after it (or overflows), so the
     * times read top to bottom. A fixed item is placed by its first slot, or by its fixed time
     * once it has none (done); items with no time at all (done, estimate used up) are passed over.
     */
    fun listOrder(rows: List<PlanRow>, schedule: Schedule): List<PlannedItemId> {
        val firstStart = HashMap<PlannedItemId, Instant>()
        schedule.slots.forEach { firstStart.putIfAbsent(it.item, it.start) }
        schedule.overflow.forEach { firstStart.putIfAbsent(it.item, Instant.MAX) }

        val timed = rows.filter { it.isTimed }
        val result = timed.filter { it.fixedStart == null }.mapTo(mutableListOf()) { it.id }
        val fixed = timed.filter { it.fixedStart != null }
            .map { it.id to (firstStart[it.id] ?: checkNotNull(it.fixedStart)) }
            .sortedBy { it.second }
        var from = 0
        for ((id, time) in fixed) {
            val index = (from until result.size).firstOrNull { i -> firstStart[result[i]]?.let { it > time } == true } ?: result.size
            result.add(index, id)
            from = index + 1
        }
        return result
    }

    /**
     * FIX-7: items with only a "to" time that the schedule ends after it, and by how much. An
     * item crossing close is counted as ending when its remaining time would, past close.
     */
    fun deadlineMisses(rows: List<PlanRow>, schedule: Schedule, close: Instant): Map<PlannedItemId, Duration> {
        val ends = HashMap<PlannedItemId, Instant>()
        schedule.slots.forEach { slot -> ends.merge(slot.item, slot.end, ::maxOf) }
        schedule.overflow.forEach { ends[it.item] = close + (it.remaining - it.fits) }
        return rows
            .filter { it.isSchedulable && it.fixedStart == null && it.fixedEnd != null }
            .mapNotNull { row ->
                val end = ends[row.id] ?: return@mapNotNull null
                val late = Duration.between(checkNotNull(row.fixedEnd), end)
                if (late > Duration.ZERO) row.id to late else null
            }
            .toMap()
    }

    private fun minutes(value: Int): Duration = Duration.ofMinutes(value.toLong())
}
