package io.github.vlukyanets.lemonflow.domain.schedule

import io.github.vlukyanets.lemonflow.domain.model.PlannedItemId
import java.time.Duration
import java.time.Instant

/**
 * Lays out a day's unfinished timed items until the day closes (spec: Live schedule,
 * Fixed-time items). Pure and deterministic: all time comes from [ScheduleInput.now].
 *
 * Rules:
 * - The running item goes first, from now. An item paused by an interruption (running or
 *   ended, not resumed since) goes first too. Then come fixed items that are late or already
 *   started, by their time (FIX-5, FIX-6). Flexible items keep the owner's order.
 * - A fixed item not started yet waits for its time (FIX-2). A flexible item that does not fit
 *   before it is split around it (FIX-3); one that has no room before it at all waits until after it.
 * - The gap between two items is max(after-buffer of the previous, before-buffer of the
 *   next), never the sum. Unplanned work and interruptions have no buffers.
 * - No gap before the first item of the day, nor when resuming the item that was last worked
 *   on or that an interruption paused.
 * - While nothing has been tracked that day, flexible items start at max(now, day start) at the
 *   earliest; afterwards from now (idle time absorbs buffers).
 * - The first item ending after close, and every item after it, overflow in order.
 */
object ScheduleEngine {

    /** An item still to lay out; [remaining] shrinks as parts of it are placed. */
    private class Pending(val item: SchedulableItem) {
        var remaining: Duration = item.remaining
        var placed: Boolean = false
        var fitted: Duration = Duration.ZERO
    }

    fun build(input: ScheduleInput): Schedule {
        val now = input.now
        val focus = input.focus
        val ids = input.items.mapTo(HashSet()) { it.id }

        val running = (focus as? FocusState.RunningItem)?.item?.takeIf { it in ids }
        val paused = when (focus) {
            is FocusState.RunningOther -> focus.paused
            is FocusState.Stopped -> focus.paused
            else -> null
        }?.takeIf { it in ids }
        val first = running ?: paused

        val usedUp = input.items.filter { it.id != running && it.remaining.isZero }.map { it.id }
        val open = input.items.filter { it.id == running || !it.remaining.isZero }

        // FIX-2: a fixed item nobody has touched yet waits for its time.
        fun waitsForItsTime(item: SchedulableItem): Boolean =
            item.fixedStart != null && item.fixedStart > now && item.id != first && item.tracked.isZero
        val fixed = ArrayDeque(open.filter(::waitsForItsTime).sortedBy { it.fixedStart }.map(::Pending))
        val waiting = fixed.mapTo(HashSet()) { it.item.id }
        val queue = ArrayDeque(
            (
                open.filter { it.id == first } +
                    open.filter { it.fixedStart != null && it.id != first && it.id !in waiting }.sortedBy { it.fixedStart } +
                    open.filter { it.fixedStart == null && it.id != first }
                ).map(::Pending),
        )

        // Flexible items never start before this.
        val floor = if (focus == FocusState.NotStarted) maxOf(now, input.dayStart) else now

        // The end of "the previous thing" the next gap is measured from; null before the first one.
        var cursor: Instant?
        var previousAfter: Duration
        var noGapFor: Set<PlannedItemId>
        when (focus) {
            FocusState.NotStarted, is FocusState.RunningItem -> {
                cursor = null
                previousAfter = Duration.ZERO
                noGapFor = emptySet()
            }
            is FocusState.RunningOther -> {
                cursor = focus.until?.let { maxOf(it, now) } ?: now
                previousAfter = Duration.ZERO
                noGapFor = setOfNotNull(focus.paused)
            }
            is FocusState.Stopped -> {
                cursor = focus.end
                previousAfter = focus.bufferAfter
                noGapFor = setOfNotNull(focus.lastItem, focus.paused)
            }
        }

        fun gapBefore(item: SchedulableItem): Duration =
            if (item.id in noGapFor) Duration.ZERO else maxOf(previousAfter, item.bufferBefore)

        fun flexibleStart(item: SchedulableItem): Instant = cursor?.let { maxOf(floor, it + gapBefore(item)) } ?: floor

        fun fixedStart(item: SchedulableItem): Instant {
            val time = maxOf(checkNotNull(item.fixedStart), now)
            return cursor?.let { maxOf(time, it + gapBefore(item)) } ?: time
        }

        val slots = mutableListOf<Slot>()
        val overflow = LinkedHashMap<PlannedItemId, OverflowEntry>()
        var overflowing = false
        var lastEnd: Instant? = null
        // Time from the floor on that no item and no buffer takes: waiting for a fixed item.
        var idle = Duration.ZERO

        fun place(pending: Pending, start: Instant, length: Duration, isRunning: Boolean) {
            val item = pending.item
            val end = start + length
            if (!overflowing && end <= input.close) {
                // The gap the item needs before it is busy time; anything beyond it, from the floor on, is free.
                val busyUntil = maxOf(floor, cursor?.let { it + gapBefore(item) } ?: floor)
                idle += Duration.between(busyUntil, start).coerceAtLeast(Duration.ZERO)
                val overBy = if (isRunning) (item.tracked - item.planned).coerceAtLeast(Duration.ZERO) else Duration.ZERO
                // FIX-5/6: only a fixed item nobody has started yet can be late.
                val lateBy = item.fixedStart?.takeIf { !pending.placed && !isRunning && item.tracked.isZero }
                    ?.let { Duration.between(it, start).coerceAtLeast(Duration.ZERO) } ?: Duration.ZERO
                slots += Slot(item.id, start, end, isRunning, overBy, lateBy)
                pending.fitted += length
            } else {
                val fits = if (overflowing) Duration.ZERO else Duration.between(start, input.close).coerceIn(Duration.ZERO, length)
                overflowing = true
                overflow.getOrPut(item.id) { OverflowEntry(item.id, item.remaining, pending.fitted + fits) }
            }
            pending.placed = true
            pending.remaining -= length
            cursor = end
            previousAfter = item.bufferAfter
            noGapFor = emptySet()
            lastEnd = end
        }

        while (queue.isNotEmpty() || fixed.isNotEmpty()) {
            val head = queue.firstOrNull()
            val next = fixed.firstOrNull()
            if (head == null) {
                val item = fixed.removeFirst()
                place(item, fixedStart(item.item), item.remaining, isRunning = false)
                continue
            }
            val isRunning = head.item.id == running && !head.placed
            val start = if (isRunning) now else flexibleStart(head.item)
            if (next == null) {
                queue.removeFirst()
                place(head, start, head.remaining, isRunning)
                continue
            }
            // The flexible item has to stop by the gap before the fixed one.
            val fixedAt = fixedStart(next.item)
            val stopBy = fixedAt - maxOf(head.item.bufferAfter, next.item.bufferBefore)
            when {
                start + head.remaining <= stopBy -> {
                    queue.removeFirst()
                    place(head, start, head.remaining, isRunning)
                }
                // FIX-3: the part that fits now; the rest continues after the fixed item. Past close
                // nothing is split any more, so an overflowing item is listed once.
                // A running item always gets its slot from now, if only an empty one.
                !overflowing && (start < stopBy || isRunning) -> {
                    place(head, start, Duration.between(start, maxOf(start, stopBy)), isRunning)
                    if (head.remaining.isZero) queue.removeFirst()
                }
                else -> {
                    fixed.removeFirst()
                    place(next, fixedAt, next.remaining, isRunning = false)
                }
            }
        }

        val overflowAmount = if (overflowing) Duration.between(input.close, lastEnd) else Duration.ZERO
        val endsAt = slots.lastOrNull()?.end.takeIf { !overflowing }
        val freeTime = if (overflowing) {
            Duration.ZERO
        } else {
            idle + Duration.between(maxOf(floor, endsAt ?: floor), input.close).coerceAtLeast(Duration.ZERO)
        }

        return Schedule(slots, overflow.values.toList(), usedUp, overflowAmount, freeTime, endsAt)
    }
}
