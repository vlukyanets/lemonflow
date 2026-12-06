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
import io.github.vlukyanets.lemonflow.domain.schedule.FocusState
import io.github.vlukyanets.lemonflow.domain.tracking.TimeEntry
import kotlin.test.Test
import kotlin.test.assertEquals

class DayScheduleTest {

    private val a = plannedId("A")
    private val b = plannedId("B")
    private val c = plannedId("C")

    private fun row(
        id: PlannedItemId,
        minutes: Int?,
        measure: Measure = Measure.DURATION,
        attention: Attention = Attention.FOCUS,
        status: PlannedStatus = PlannedStatus.PLANNED,
        before: Int = 5,
        after: Int = 5,
    ) = PlanRow(id, measure, attention, status, minutes, before, after)

    @Test
    fun `only open timed focus items are laid out, in the owner's order`() {
        val rows = listOf(
            row(a, 30),
            row(plannedId("check"), null, measure = Measure.CHECK),
            row(plannedId("laundry"), 90, attention = Attention.BACKGROUND),
            row(plannedId("done"), 20, status = PlannedStatus.DONE),
            row(b, 45),
        )

        val input = DaySchedule.input(rows, emptyList(), at("10:00"), at("09:00"), at("+1 03:00"))

        assertEquals(listOf(a, b), input.items.map { it.id })
        assertEquals(FocusState.NotStarted, input.focus)
    }

    @Test
    fun `tracked time and the last entry's after-buffer come from the entries`() {
        val rows = listOf(row(a, 60, after = 10), row(b, 30, before = 5))
        val entries = listOf(TimeEntry(entryId("1"), EntryKind.PLANNED, at("09:00"), at("09:40"), plannedItemId = a))

        val schedule = DaySchedule.build(rows, entries, at("09:45"), at("09:00"), at("+1 03:00"))

        // A has 20 min left; resuming the item last worked on has no gap, so it starts now.
        assertEquals(at("09:45") to at("10:05"), schedule.slots[0].start to schedule.slots[0].end)
        // B follows after max(10, 5).
        assertEquals(at("10:15") to at("10:45"), schedule.slots[1].start to schedule.slots[1].end)
    }

    @Test
    fun `a timed item without an estimate has used it up`() {
        val schedule = DaySchedule.build(listOf(row(c, null)), emptyList(), at("10:00"), at("09:00"), at("+1 03:00"))

        assertEquals(listOf(c), schedule.estimateUsedUp)
        assertEquals(emptyList(), schedule.slots)
    }

    @Test
    fun `tomorrow is laid out from its day start`() {
        val tomorrowStart = at("+1 09:00")
        val schedule = DaySchedule.build(listOf(row(a, 60)), emptyList(), at("22:00"), tomorrowStart, at("+1 19:00"))

        assertEquals(tomorrowStart to tomorrowStart.plus(min(60)), schedule.slots.single().start to schedule.slots.single().end)
    }

    // FIX-4: list order.

    private fun order(rows: List<PlanRow>, now: String = "09:00") =
        DaySchedule.listOrder(rows, DaySchedule.build(rows, emptyList(), at(now), at("09:00"), at("+1 03:00")))

    @Test
    fun `a fixed item sits where its time falls, wherever the owner put it`() {
        val meeting = plannedId("meeting")
        // A 09:00-10:00, B 10:05-11:05, meeting 14:00, C 11:10-12:10.
        val rows = listOf(row(meeting, 60).copy(fixedStart = at("14:00")), row(a, 60), row(b, 60), row(c, 60))

        assertEquals(listOf(a, b, c, meeting), order(rows))
    }

    @Test
    fun `an item split around a fixed one stays above it`() {
        val meeting = plannedId("meeting")
        // A 09:00-09:55, meeting 10:00-11:00, A 11:05-11:30, B after.
        val rows = listOf(row(a, 80), row(b, 30), row(meeting, 60).copy(fixedStart = at("10:00")))

        assertEquals(listOf(a, meeting, b), order(rows))
    }

    @Test
    fun `a done fixed item goes by its time and done flexible items are passed over`() {
        val meeting = plannedId("meeting")
        val rows = listOf(
            row(a, 30, status = PlannedStatus.DONE),
            row(meeting, 60, status = PlannedStatus.DONE).copy(fixedStart = at("08:00")),
            row(b, 30),
            row(plannedId("check"), null, measure = Measure.CHECK),
        )

        // The meeting (08:00) goes before B (09:00); done A has no time, so it keeps its place on top.
        assertEquals(listOf(a, meeting, b), order(rows))
    }

    @Test
    fun `an item with only a to time is flagged when the schedule ends it later`() {
        val rows = listOf(
            row(a, 60, before = 0, after = 0),
            row(b, 60, before = 0, after = 0).copy(fixedEnd = at("11:30")),
            row(c, 30, before = 0, after = 0).copy(fixedEnd = at("12:00")),
        )

        val schedule = DaySchedule.build(rows, emptyList(), at("10:00"), at("09:00"), at("+1 03:00"))

        // A 10:00-11:00, B 11:00-12:00 (30 min past 11:30), C 12:00-12:30 (30 min past 12:00).
        assertEquals(mapOf(b to min(30), c to min(30)), DaySchedule.deadlineMisses(rows, schedule, at("+1 03:00")))
    }

    @Test
    fun `a to time that is met, or that only closes a window, is no miss`() {
        val rows = listOf(
            row(a, 30, before = 0, after = 0).copy(fixedEnd = at("16:00")),
            row(b, 60, before = 0, after = 0).copy(fixedStart = at("13:00"), fixedEnd = at("14:00")),
        )

        val schedule = DaySchedule.build(rows, emptyList(), at("13:30"), at("09:00"), at("+1 03:00"))

        // B is late for its window (FIX-5) and runs 13:30-14:30, past its to time: that is lateness,
        // not a miss. A follows, 14:30-15:00, well before 16:00.
        assertEquals(emptyMap(), DaySchedule.deadlineMisses(rows, schedule, at("+1 03:00")))
    }

    @Test
    fun `an item crossing close misses its to time by what is left past close`() {
        val rows = listOf(row(a, 120, before = 0, after = 0).copy(fixedEnd = at("23:30")))

        val schedule = DaySchedule.build(rows, emptyList(), at("22:30"), at("09:00"), at("23:00"))

        assertEquals(mapOf(a to min(60)), DaySchedule.deadlineMisses(rows, schedule, at("23:00")))
    }
}
