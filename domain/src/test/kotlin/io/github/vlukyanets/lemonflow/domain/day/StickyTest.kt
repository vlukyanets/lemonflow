package io.github.vlukyanets.lemonflow.domain.day

import io.github.vlukyanets.lemonflow.domain.at
import io.github.vlukyanets.lemonflow.domain.entryId
import io.github.vlukyanets.lemonflow.domain.min
import io.github.vlukyanets.lemonflow.domain.model.Attention
import io.github.vlukyanets.lemonflow.domain.model.EntryKind
import io.github.vlukyanets.lemonflow.domain.model.Measure
import io.github.vlukyanets.lemonflow.domain.model.PlannedItemId
import io.github.vlukyanets.lemonflow.domain.model.PlannedStatus
import io.github.vlukyanets.lemonflow.domain.plannedId
import io.github.vlukyanets.lemonflow.domain.runId
import io.github.vlukyanets.lemonflow.domain.tracking.BackgroundRun
import io.github.vlukyanets.lemonflow.domain.tracking.TimeEntry
import java.time.Duration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class StickyTest {

    private val a = plannedId("A")
    private val b = plannedId("B")
    private val close = at("+1 03:00")

    private fun row(id: PlannedItemId, minutes: Int, status: PlannedStatus = PlannedStatus.PLANNED) =
        PlanRow(id, Measure.DURATION, Attention.FOCUS, status, minutes, 5, 5)

    private fun sticky(rows: List<PlanRow>, entries: List<TimeEntry>, now: String, runs: List<BackgroundRun> = emptyList()) =
        Sticky.of(rows, entries, at(now), at("09:00"), close, runs)

    @Test
    fun `running item counts its tracked time and names the next item`() {
        val entries = listOf(
            TimeEntry(entryId("1"), EntryKind.PLANNED, at("09:00"), at("09:13"), plannedItemId = a),
            TimeEntry(entryId("2"), EntryKind.PLANNED, at("09:20"), null, plannedItemId = a),
        )

        val state = sticky(listOf(row(a, 60), row(b, 30)), entries, "09:30")

        val content = state.content as StickyContent.RunningItem
        assertEquals(a, content.item)
        assertEquals(min(23), content.tracked)
        assertEquals(at("09:07"), content.chronometerBase)
        // A has 37 min left: ends 10:07, B starts after a 5 min gap.
        assertEquals(NextUp(b, at("10:12")), content.next)
        // The next boundary is A's slot end.
        assertEquals(at("10:07"), state.nextUpdate)
    }

    @Test
    fun `within its estimate the running item is not over and its text changes when the estimate runs out`() {
        val entries = listOf(TimeEntry(entryId("1"), EntryKind.PLANNED, at("09:00"), null, plannedItemId = a))

        val state = sticky(listOf(row(a, 30)), entries, "09:20")

        assertNull((state.content as StickyContent.RunningItem).over)
        assertEquals(at("09:30"), state.nextUpdate)
    }

    @Test
    fun `at the end of its estimate the running item is over by zero`() {
        val entries = listOf(TimeEntry(entryId("1"), EntryKind.PLANNED, at("09:00"), null, plannedItemId = a))

        val state = sticky(listOf(row(a, 30), row(b, 30)), entries, "09:30")

        assertEquals(Duration.ZERO, (state.content as StickyContent.RunningItem).over)
        assertEquals(at("09:31"), state.nextUpdate)
    }

    @Test
    fun `past its estimate the running item refreshes on each whole minute over, not a minute from now`() {
        val entries = listOf(TimeEntry(entryId("1"), EntryKind.PLANNED, at("09:00"), null, plannedItemId = a))
        val now = at("09:42") + Duration.ofSeconds(20)

        val state = Sticky.of(listOf(row(a, 30), row(b, 30)), entries, now, at("09:00"), close)

        assertEquals(min(12) + Duration.ofSeconds(20), (state.content as StickyContent.RunningItem).over)
        assertEquals(at("09:43"), state.nextUpdate)
    }

    @Test
    fun `interruption shows the paused item`() {
        val planned = TimeEntry(entryId("1"), EntryKind.PLANNED, at("09:00"), at("09:10"), plannedItemId = a)
        val interruption = TimeEntry(entryId("2"), EntryKind.INTERRUPTION, at("09:10"), null, title = "Call", interruptedEntryId = planned.id)

        val content = sticky(listOf(row(a, 60)), listOf(planned, interruption), "09:15").content

        assertEquals(StickyContent.Interruption(at("09:10"), "Call", a), content)
    }

    @Test
    fun `idle day offers the next item, what is left and the item to resume`() {
        val entries = listOf(TimeEntry(entryId("1"), EntryKind.PLANNED, at("09:00"), at("09:10"), plannedItemId = a))

        val content = sticky(listOf(row(a, 30), row(b, 30)), entries, "09:20").content as StickyContent.Idle

        assertEquals(NextUp(a, at("09:20")), content.next)
        assertEquals(2, content.left)
        assertEquals(a, content.resume)
    }

    @Test
    fun `what is left does not count an item whose estimate is used up`() {
        val entries = listOf(TimeEntry(entryId("1"), EntryKind.PLANNED, at("09:00"), at("09:30"), plannedItemId = a))

        val state = sticky(listOf(row(a, 30), row(b, 30)), entries, "09:40")

        val content = state.content as StickyContent.Idle
        assertEquals(NextUp(b, at("09:40")), content.next)
        assertEquals(1, content.left)
        assertEquals(state.upcoming.size, content.left)
    }

    @Test
    fun `a day with nothing open is planned out and refreshes at close`() {
        val state = sticky(listOf(row(a, 30, status = PlannedStatus.DONE)), emptyList(), "15:00")

        assertEquals(StickyContent.PlannedOut(close), state.content)
        assertEquals(close, state.nextUpdate)
    }

    @Test
    fun `an item that no longer fits is still named as next, without a time`() {
        val content = sticky(listOf(row(a, 120)), emptyList(), "+1 02:00").content as StickyContent.Idle

        assertEquals(NextUp(a, null), content.next)
        assertEquals(min(60), content.overflow)
    }

    @Test
    fun `next is the fixed item, not the running item's own part after it`() {
        val entries = listOf(TimeEntry(entryId("1"), EntryKind.PLANNED, at("13:30"), null, plannedItemId = a))
        val rows = listOf(row(a, 60), row(b, 60).copy(fixedStart = at("14:00")))

        val content = sticky(rows, entries, "13:40").content as StickyContent.RunningItem

        assertEquals(NextUp(b, at("14:00")), content.next)
    }

    @Test
    fun `upcoming lists each item ahead once, then the overflowing ones, without the running item`() {
        val c = plannedId("C")
        val d = plannedId("D")
        val entries = listOf(TimeEntry(entryId("1"), EntryKind.PLANNED, at("13:30"), null, plannedItemId = a))
        // A runs 13:40-13:55 and goes on 15:05-15:40 after meeting B; C follows; D does not fit before close.
        val rows = listOf(row(a, 60), row(b, 60).copy(fixedStart = at("14:00")), row(c, 30), row(d, 900))

        val state = sticky(rows, entries, "13:40")

        assertEquals(listOf(NextUp(b, at("14:00")), NextUp(c, at("15:45")), NextUp(d, null)), state.upcoming)
    }

    @Test
    fun `the soonest-ending background run counts down and its end refreshes the text`() {
        val laundry = BackgroundRun(runId("L"), plannedId("laundry"), at("09:00"), at("10:30"))
        val build = BackgroundRun(runId("B"), plannedId("build"), at("09:10"), at("09:50"))
        val finished = BackgroundRun(runId("F"), plannedId("old"), at("08:00"), at("08:10"), end = at("08:20"))

        val state = sticky(listOf(row(a, 240)), emptyList(), "09:20", listOf(laundry, build, finished))

        assertEquals(BackgroundUp(plannedId("build"), at("09:50"), ready = false), state.background)
        assertEquals(at("09:50"), state.nextUpdate)
    }

    @Test
    fun `a ready run does not hide another run's countdown`() {
        val laundry = BackgroundRun(runId("L"), plannedId("laundry"), at("09:00"), at("10:30"))
        val build = BackgroundRun(runId("B"), plannedId("build"), at("09:10"), at("09:50"))

        assertEquals(BackgroundUp(plannedId("laundry"), at("10:30"), ready = false), sticky(listOf(row(a, 240)), emptyList(), "10:00", listOf(laundry, build)).background)
        assertEquals(BackgroundUp(plannedId("build"), at("09:50"), ready = true), sticky(listOf(row(a, 240)), emptyList(), "10:40", listOf(laundry, build)).background)
    }

    @Test
    fun `no running background run shows nothing`() {
        assertNull(sticky(listOf(row(a, 30)), emptyList(), "09:20").background)
    }

    @Test
    fun `the next update is never sooner than a minute`() {
        val state = sticky(listOf(row(a, 30)), emptyList(), "+1 02:59:30")

        assertEquals(at("+1 03:00:30"), state.nextUpdate)
    }
}
