package io.github.vlukyanets.lemonflow.domain.day

import io.github.vlukyanets.lemonflow.domain.model.PlannedStatus
import java.time.Duration
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class WorkHistoryTest {
    private val d1 = LocalDate.of(2026, 3, 1)
    private val d2 = LocalDate.of(2026, 3, 2)
    private val d3 = LocalDate.of(2026, 3, 3)

    private fun entry(date: LocalDate, minutes: Long, item: String? = null, project: String? = null, title: String? = null) =
        WorkEntry(date, item, project, title, Duration.ofMinutes(minutes))

    @Test
    fun `an item sums its entries per day, newest first`() {
        val entries = listOf(
            entry(d1, 30, item = "a", project = "p"),
            entry(d1, 15, item = "a", project = "p"),
            entry(d2, 20, item = "b", project = "p"),
            entry(d3, 10, item = "a", project = "p"),
        )
        val totals = WorkHistory.of(WorkSubject.Item("a"), entries, emptyList())
        assertEquals(listOf(d3, d1), totals.days.map { it.date })
        assertEquals(Duration.ofMinutes(45), totals.days.last().tracked)
        assertEquals(Duration.ofMinutes(55), totals.total)
    }

    @Test
    fun `an item's planned days count without time and carry their status`() {
        val planned = listOf(
            PlannedDay(d1, "a", PlannedStatus.DONE),
            PlannedDay(d2, "a", PlannedStatus.RETURNED),
            PlannedDay(d2, "b", PlannedStatus.DONE),
        )
        val totals = WorkHistory.of(WorkSubject.Item("a"), listOf(entry(d2, 5, item = "a")), planned)
        assertEquals(listOf(WorkDay(d2, Duration.ofMinutes(5), PlannedStatus.RETURNED), WorkDay(d1, Duration.ZERO, PlannedStatus.DONE)), totals.days)
    }

    @Test
    fun `an item on a day twice takes the best status of its copies`() {
        val planned = listOf(
            PlannedDay(d1, "a", PlannedStatus.RETURNED),
            PlannedDay(d1, "a", PlannedStatus.DONE),
            PlannedDay(d1, "a", PlannedStatus.RETURNED),
            PlannedDay(d2, "a", PlannedStatus.PLANNED),
            PlannedDay(d2, "a", PlannedStatus.RETURNED),
        )
        val totals = WorkHistory.of(WorkSubject.Item("a"), emptyList(), planned)
        assertEquals(listOf(PlannedStatus.RETURNED, PlannedStatus.DONE), totals.days.map { it.status })
    }

    @Test
    fun `an open day counts only once time is tracked on it`() {
        val planned = listOf(PlannedDay(d2, "a", PlannedStatus.PLANNED), PlannedDay(d3, "a", PlannedStatus.PLANNED))
        val totals = WorkHistory.of(WorkSubject.Item("a"), listOf(entry(d2, 5, item = "a")), planned)
        assertEquals(listOf(WorkDay(d2, Duration.ofMinutes(5), PlannedStatus.PLANNED)), totals.days)
    }

    @Test
    fun `a project counts planned and unplanned work in its subtree`() {
        val entries = listOf(
            entry(d1, 30, item = "a", project = "p"),
            entry(d1, 10, project = "child", title = "Call"),
            entry(d2, 20, item = "b", project = "other"),
        )
        val totals = WorkHistory.of(WorkSubject.Projects(setOf("p", "child")), entries, listOf(PlannedDay(d3, "a", PlannedStatus.RETURNED)))
        assertEquals(listOf(WorkDay(d1, Duration.ofMinutes(40), null)), totals.days)
    }

    @Test
    fun `a title gathers unplanned work written alike`() {
        val entries = listOf(
            entry(d1, 10, title = "Call  with Bob"),
            entry(d2, 5, title = " call with bob"),
            entry(d2, 50, item = "a", title = "Call with Bob"),
        )
        val totals = WorkHistory.of(WorkSubject.Title("Call with Bob"), entries, emptyList())
        assertEquals(Duration.ofMinutes(15), totals.total)
        assertEquals(2, totals.days.size)
    }

    @Test
    fun `titles are found once, as last written, newest first`() {
        val entries = listOf(
            entry(d1, 10, title = "call with bob"),
            entry(d3, 10, title = "Call with Bob "),
            entry(d2, 10, title = "Bob's review"),
            entry(d2, 10, item = "a", title = "Bob item"),
            entry(d2, 10, title = "Lunch"),
        )
        assertEquals(listOf("Call with Bob", "Bob's review"), WorkHistory.titles(entries, listOf("bob")))
    }

    @Test
    fun `nothing found is empty`() {
        assertTrue(WorkHistory.of(WorkSubject.Item("x"), listOf(entry(d1, 10, item = "a")), emptyList()).isEmpty)
    }
}
