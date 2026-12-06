package io.github.vlukyanets.lemonflow.domain.day

import io.github.vlukyanets.lemonflow.domain.model.EntryKind
import io.github.vlukyanets.lemonflow.domain.model.PlannedItemId
import io.github.vlukyanets.lemonflow.domain.schedule.FocusState
import io.github.vlukyanets.lemonflow.domain.schedule.ScheduleEngine
import io.github.vlukyanets.lemonflow.domain.tracking.BackgroundRun
import io.github.vlukyanets.lemonflow.domain.tracking.TimeEntry
import io.github.vlukyanets.lemonflow.domain.tracking.trackedByItem
import java.time.Duration
import java.time.Instant

/** The next item of the schedule; [start] is null when it no longer fits before close. */
data class NextUp(val item: PlannedItemId, val start: Instant?)

/** What the sticky notification shows (spec: Sticky notification, Content). Wording is the app's. */
sealed interface StickyContent {

    /**
     * Title: the item, with a chronometer counting its tracked time from [chronometerBase].
     * [over] is how far the tracked time is past the planned minutes, null while within them
     * (spec: Sticky notification, Over the estimate).
     */
    data class RunningItem(
        val item: PlannedItemId,
        val chronometerBase: Instant,
        val tracked: Duration,
        val plannedMinutes: Int?,
        val next: NextUp?,
        val overflow: Duration,
        val over: Duration? = null,
    ) : StickyContent

    data class Interruption(val since: Instant, val title: String?, val paused: PlannedItemId?) : StickyContent

    data class Unplanned(val since: Instant, val title: String?) : StickyContent

    /** Nothing runs and items are left; [resume] is offered for one-tap resume (TRK-2, TRK-6). */
    data class Idle(
        val next: NextUp,
        val left: Int,
        val free: Duration,
        val overflow: Duration,
        val resume: PlannedItemId?,
    ) : StickyContent

    /** No open timed item is left today. */
    data class PlannedOut(val close: Instant) : StickyContent
}

/** BG-7: the background run to show; [ready] once its expected end has passed (BG-6). */
data class BackgroundUp(val item: PlannedItemId, val end: Instant, val ready: Boolean)

/**
 * The content, the background run to show beside it, the items still ahead (for the "List"
 * setting: each once, by its first start, then the overflowing ones without a time), and when
 * the text next changes without any data change.
 */
data class StickyState(
    val content: StickyContent,
    val background: BackgroundUp?,
    val upcoming: List<NextUp>,
    val nextUpdate: Instant,
)

object Sticky {

    /**
     * Builds today's notification from the same inputs as the live schedule. [nextUpdate] is the
     * next slot boundary or the day close, whichever comes first, and never earlier than a minute
     * from [now], so an inexact alarm can refresh the text there (spec: Sticky notification, DAY-5).
     * A background run's expected end is such a point too: its countdown turns into "should be ready".
     */
    fun of(
        rows: List<PlanRow>,
        entries: List<TimeEntry>,
        now: Instant,
        dayStart: Instant,
        close: Instant,
        runs: List<BackgroundRun> = emptyList(),
    ): StickyState {
        val input = DaySchedule.input(rows, entries, now, dayStart, close)
        val schedule = ScheduleEngine.build(input)
        val running = entries.firstOrNull { it.isRunning }
        val focus = input.focus

        // The running item's own later parts (split around a fixed item, FIX-3) are not "next".
        val runningItem = (focus as? FocusState.RunningItem)?.item
        val next = schedule.slots.firstOrNull { it.item != runningItem }?.let { NextUp(it.item, it.start) }
            ?: schedule.overflow.firstOrNull { it.item != runningItem }?.let { NextUp(it.item, null) }

        val slotted = schedule.slots.filter { it.item != runningItem }.distinctBy { it.item }.map { NextUp(it.item, it.start) }
        val slottedIds = slotted.mapTo(HashSet()) { it.item }
        val upcoming = slotted + schedule.overflow.filter { it.item != runningItem && it.item !in slottedIds }.map { NextUp(it.item, null) }

        // Points where the running item's text changes with no data change: its estimate running
        // out, and each whole minute over it ("over by N min").
        val estimatePoints = mutableListOf<Instant>()
        val content = when {
            focus is FocusState.RunningItem && running != null -> {
                val tracked = trackedByItem(entries, now)[focus.item] ?: Duration.ZERO
                val planned = rows.firstOrNull { it.id == focus.item }?.plannedMinutes
                val left = planned?.let { Duration.ofMinutes(it.toLong()) - tracked }
                val over = left?.takeIf { it <= Duration.ZERO }?.negated()
                when {
                    over != null -> estimatePoints += now + MINUTE - Duration.ofMillis(over.toMillis() % MINUTE.toMillis())
                    left != null -> estimatePoints += now + left
                }
                StickyContent.RunningItem(
                    item = focus.item,
                    chronometerBase = now - tracked,
                    tracked = tracked,
                    plannedMinutes = planned,
                    next = next,
                    overflow = schedule.overflowAmount,
                    over = over,
                )
            }
            focus is FocusState.RunningOther && running != null ->
                if (running.kind == EntryKind.INTERRUPTION) StickyContent.Interruption(running.start, running.title, focus.paused)
                else StickyContent.Unplanned(running.start, running.title)
            next == null -> StickyContent.PlannedOut(close)
            else -> {
                val open = rows.filter { it.isSchedulable }.mapTo(HashSet()) { it.id }
                val resume = (focus as? FocusState.Stopped)?.let { it.paused ?: it.lastItem }?.takeIf { it in open }
                // "N left": the items still ahead, as the List setting shows them; an item whose
                // estimate is used up has nothing left to lay out and is not counted.
                StickyContent.Idle(next, upcoming.size, schedule.freeTime, schedule.overflowAmount, resume)
            }
        }

        val openRuns = runs.filter { it.isRunning }
        val boundaries = schedule.slots.flatMap { listOf(it.start, it.end) } + openRuns.map { it.expectedEnd } + close
        val nextUpdate = maxOf(boundaries.filter { it > now }.minOrNull() ?: close, now + MINUTE)
        // The estimate's points skip the one-minute floor, so "over by N min" turns over on the
        // minute; once one is reached the next is a minute later, so the refresh never loops.
        val estimateUpdate = estimatePoints.filter { it > now }.minOrNull()
        return StickyState(content, background(openRuns, now), upcoming, estimateUpdate?.let { minOf(it, nextUpdate) } ?: nextUpdate)
    }

    private val MINUTE: Duration = Duration.ofMinutes(1)

    /**
     * The run still counting down that ends soonest; only when every run is past its end, the
     * one that ended first. A forgotten ready run thus never hides another run's countdown.
     */
    private fun background(openRuns: List<BackgroundRun>, now: Instant): BackgroundUp? {
        val (ready, counting) = openRuns.partition { it.shouldBeReady(now) }
        val run = counting.minByOrNull { it.expectedEnd } ?: ready.minByOrNull { it.expectedEnd } ?: return null
        return BackgroundUp(run.plannedItemId, run.expectedEnd, run.shouldBeReady(now))
    }
}
