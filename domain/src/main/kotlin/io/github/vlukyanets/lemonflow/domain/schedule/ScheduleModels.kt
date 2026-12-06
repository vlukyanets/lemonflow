package io.github.vlukyanets.lemonflow.domain.schedule

import io.github.vlukyanets.lemonflow.domain.model.PlannedItemId
import java.time.Duration
import java.time.Instant

/** A timed focus item with status PLANNED, as the engine sees it. */
data class SchedulableItem(
    val id: PlannedItemId,
    val planned: Duration,
    val tracked: Duration,
    val bufferBefore: Duration,
    val bufferAfter: Duration,
    /** FIX-1: when the item is meant to start; null for a flexible item. */
    val fixedStart: Instant? = null,
) {
    val remaining: Duration get() = (planned - tracked).coerceAtLeast(Duration.ZERO)
}

/** What the owner's focus is doing right now, derived from the day's time entries. */
sealed interface FocusState {
    /** No focus entry has been recorded on this day yet. */
    data object NotStarted : FocusState

    /** A planned item's timer is running. */
    data class RunningItem(val item: PlannedItemId) : FocusState

    /**
     * Unplanned work or an interruption is running; [paused] is the item it interrupted, [until]
     * when the work is meant to end (TRK-7): nothing is laid out before it.
     */
    data class RunningOther(val paused: PlannedItemId?, val until: Instant? = null) : FocusState

    /**
     * Nothing is running; the last focus entry ended at [end].
     * [lastItem] is that entry's planned item (null for unplanned work or an interruption),
     * [bufferAfter] its after-buffer (zero when [lastItem] is null), and [paused] the item an
     * interruption paused and that was not resumed since.
     */
    data class Stopped(
        val end: Instant,
        val lastItem: PlannedItemId?,
        val bufferAfter: Duration,
        val paused: PlannedItemId?,
    ) : FocusState
}

data class ScheduleInput(
    val now: Instant,
    /** The day's day-start instant; used only while nothing has been tracked that day. */
    val dayStart: Instant,
    /** The day's close instant: the horizon. */
    val close: Instant,
    /** Timed focus items with status PLANNED, in the owner's order (fixed items' places in it don't matter). */
    val items: List<SchedulableItem>,
    val focus: FocusState,
)

/**
 * A stretch of time given to one item. An item split around a fixed one (FIX-3) has several
 * slots, in time order; only its first can be [running].
 */
data class Slot(
    val item: PlannedItemId,
    val start: Instant,
    val end: Instant,
    val running: Boolean,
    /** Tracked time beyond the estimate; non-zero only for a running item over its estimate. */
    val overBy: Duration,
    /** How far after its fixed time the item starts (FIX-5); zero for flexible items and later parts. */
    val lateBy: Duration = Duration.ZERO,
)

data class OverflowEntry(
    val item: PlannedItemId,
    val remaining: Duration,
    /**
     * How much of [remaining] still fits before close, counting parts laid out before a fixed
     * item; non-zero only for the item crossing close.
     */
    val fits: Duration,
)

data class Schedule(
    val slots: List<Slot>,
    val overflow: List<OverflowEntry>,
    /** Items that are not running and have used up their estimate: no time, no buffers. */
    val estimateUsedUp: List<PlannedItemId>,
    /** Where the last item would end without the limit, minus close; zero when all fits. */
    val overflowAmount: Duration,
    /**
     * Every stretch from the floor (now, or the day start before anything is tracked) to close
     * that no item and no buffer takes: the wait before a fixed item and what is left after the
     * last one. Zero when something overflows.
     */
    val freeTime: Duration,
    /** When the last slot ends; null with nothing laid out or when something overflows. */
    val endsAt: Instant?,
)
