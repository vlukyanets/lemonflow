package io.github.vlukyanets.lemonflow.domain.day

import io.github.vlukyanets.lemonflow.domain.model.Attention
import io.github.vlukyanets.lemonflow.domain.model.Measure
import io.github.vlukyanets.lemonflow.domain.model.PlannedItemId
import io.github.vlukyanets.lemonflow.domain.model.PlannedStatus
import io.github.vlukyanets.lemonflow.domain.tracking.BackgroundRun
import io.github.vlukyanets.lemonflow.domain.tracking.TimeEntry
import java.time.Duration
import java.time.Instant

/** What a reminder's button does: start a focus timer, start a background run, or tick a checklist item. */
enum class ReminderKind { FOCUS, BACKGROUND, CHECK }

/** A ping [lead] before a fixed-time item starts (REM-1): due [at], the item starts at [start]. */
data class Reminder(val item: PlannedItemId, val at: Instant, val start: Instant, val kind: ReminderKind = ReminderKind.FOCUS)

/**
 * Reminders before fixed-time items (spec: Reminders). Pure: the app keeps one alarm at [next]
 * and, on every recompute, posts what is [due] and not posted yet.
 */
object Reminders {

    /** A reminder that comes this late, after its item should have started, is dropped. */
    val GRACE: Duration = Duration.ofMinutes(1)

    /**
     * REM-1: one reminder per open fixed-time item nobody has started yet: a focus item with no
     * time entry, a background item with no run, a checklist item not ticked (FIX-1).
     */
    fun of(rows: List<PlanRow>, entries: List<TimeEntry>, lead: Duration, runs: List<BackgroundRun> = emptyList()): List<Reminder> {
        val started = entries.mapNotNullTo(HashSet()) { it.plannedItemId } + runs.map { it.plannedItemId }
        return rows
            .filter { it.status == PlannedStatus.PLANNED && it.fixedStart != null && it.id !in started }
            .map { row ->
                val start = checkNotNull(row.fixedStart)
                Reminder(row.id, start - lead.coerceAtLeast(Duration.ZERO), start, kindOf(row))
            }
            .sortedBy { it.at }
    }

    private fun kindOf(row: PlanRow): ReminderKind = when {
        row.measure == Measure.CHECK -> ReminderKind.CHECK
        row.attention == Attention.BACKGROUND -> ReminderKind.BACKGROUND
        else -> ReminderKind.FOCUS
    }

    /**
     * The reminders to post now (REM-4: each once): due by [now], their item not started by
     * [now] (give or take [GRACE]), and not yet [posted] for this start. [posted] maps an item
     * to the start time its reminder was posted for, so a moved start reminds again. One due
     * before [since] is left out: when the app came up after a reboot or an update, nothing
     * from before is replayed.
     */
    fun due(reminders: List<Reminder>, posted: Map<PlannedItemId, Instant>, since: Instant, now: Instant): List<Reminder> =
        reminders.filter { it.at > since && it.at <= now && now < it.start + GRACE && posted[it.item] != it.start }

    /** When the next reminder falls due, if any. */
    fun next(reminders: List<Reminder>, now: Instant): Instant? = reminders.map { it.at }.filter { it > now }.minOrNull()
}
