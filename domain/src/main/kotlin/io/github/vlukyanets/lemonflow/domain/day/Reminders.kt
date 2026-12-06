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

/**
 * A ping [lead] before a fixed-time item starts (REM-1): due [at], the item starts at [start].
 * An [alarm] (REM-6) is due at the start itself and rings until stopped.
 */
data class Reminder(
    val item: PlannedItemId,
    val at: Instant,
    val start: Instant,
    val kind: ReminderKind = ReminderKind.FOCUS,
    val alarm: Boolean = false,
)

/**
 * Reminders before fixed-time items (spec: Reminders). Pure: the app keeps one alarm at [next]
 * and, on every recompute, posts what is [due] and not posted yet.
 */
object Reminders {

    /** A reminder that comes this late, after its item should have started, is dropped. */
    val GRACE: Duration = Duration.ofMinutes(1)

    /** REM-7: an alarm Android delivers later than this after its start is dropped; it also stops ringing then. */
    val ALARM_GRACE: Duration = Duration.ofMinutes(10)

    /**
     * REM-1: one reminder per open fixed-time item nobody has started yet: a focus item with no
     * time entry, a background item with no run, a checklist item not ticked (FIX-1). An item
     * with an alarm (REM-6) gets the alarm at its start in place of the reminder, and gets it
     * even with [reminders] switched off.
     */
    fun of(
        rows: List<PlanRow>,
        entries: List<TimeEntry>,
        lead: Duration,
        runs: List<BackgroundRun> = emptyList(),
        reminders: Boolean = true,
    ): List<Reminder> {
        val started = entries.mapNotNullTo(HashSet()) { it.plannedItemId } + runs.map { it.plannedItemId }
        return rows
            .filter { it.status == PlannedStatus.PLANNED && it.fixedStart != null && it.id !in started && (reminders || it.alarm) }
            .map { row ->
                val start = checkNotNull(row.fixedStart)
                val at = if (row.alarm) start else start - lead.coerceAtLeast(Duration.ZERO)
                Reminder(row.id, at, start, kindOf(row), row.alarm)
            }
            .sortedBy { it.at }
    }

    /** How long after its start a reminder still comes: an alarm rings later than a ping is useful. */
    fun graceOf(reminder: Reminder): Duration = if (reminder.alarm) ALARM_GRACE else GRACE

    private fun kindOf(row: PlanRow): ReminderKind = when {
        row.measure == Measure.CHECK -> ReminderKind.CHECK
        row.attention == Attention.BACKGROUND -> ReminderKind.BACKGROUND
        else -> ReminderKind.FOCUS
    }

    /**
     * The reminders to post now (REM-4: each once): due by [now], their item not started by
     * [now] (give or take [graceOf]), and not yet [posted] for this start. [posted] maps an item
     * to the start time its reminder was posted for, so a moved start reminds again; keep an
     * entry for [ALARM_GRACE] after its start, the longest grace. One due before [since] is left
     * out: when the app came up after a reboot or an update, nothing from before is replayed.
     */
    fun due(reminders: List<Reminder>, posted: Map<PlannedItemId, Instant>, since: Instant, now: Instant): List<Reminder> =
        reminders.filter { it.at > since && it.at <= now && now < it.start + graceOf(it) && posted[it.item] != it.start }

    /** When the next reminder falls due, if any. */
    fun next(reminders: List<Reminder>, now: Instant): Instant? = reminders.map { it.at }.filter { it > now }.minOrNull()

    /** REM-5: how long "Later" puts a reminder off. */
    val SNOOZE: Duration = Duration.ofMinutes(5)

    /**
     * REM-5: the reminder to post again once a snooze ends: still there ([reminders] are the
     * open, unstarted ones) and for the same start; a moved start has its own reminder.
     */
    fun afterSnooze(reminders: List<Reminder>, item: PlannedItemId, start: Instant): Reminder? =
        reminders.firstOrNull { it.item == item && it.start == start }
}
