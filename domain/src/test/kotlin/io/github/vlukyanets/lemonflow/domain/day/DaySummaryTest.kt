package io.github.vlukyanets.lemonflow.domain.day

import io.github.vlukyanets.lemonflow.domain.at
import io.github.vlukyanets.lemonflow.domain.entryId
import io.github.vlukyanets.lemonflow.domain.min
import io.github.vlukyanets.lemonflow.domain.model.EntryKind
import io.github.vlukyanets.lemonflow.domain.model.PlannedStatus
import io.github.vlukyanets.lemonflow.domain.plannedId
import io.github.vlukyanets.lemonflow.domain.tracking.TimeEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DaySummaryTest {

    @Test
    fun `counts the items done and returned and sums every entry`() {
        val summary = DaySummary.of(
            statuses = listOf(PlannedStatus.DONE, PlannedStatus.DONE, PlannedStatus.RETURNED, PlannedStatus.PLANNED),
            entries = listOf(
                TimeEntry(entryId("work"), EntryKind.PLANNED, at("09:00"), at("10:30"), plannedItemId = plannedId("work")),
                TimeEntry(entryId("call"), EntryKind.INTERRUPTION, at("10:30"), at("10:45")),
                TimeEntry(entryId("extra"), EntryKind.UNPLANNED, at("11:00"), at("11:20")),
            ),
            now = at("12:00"),
        )
        assertEquals(DaySummary(items = 4, done = 2, returned = 1, tracked = min(125)), summary)
    }

    @Test
    fun `a running entry counts up to now`() {
        val running = TimeEntry(entryId("work"), EntryKind.PLANNED, at("09:00"), null, plannedItemId = plannedId("work"))
        val summary = DaySummary.of(emptyList(), listOf(running), now = at("09:40"))
        assertEquals(min(40), summary.tracked)
    }

    @Test
    fun `a day with nothing planned or tracked is empty`() {
        assertTrue(DaySummary.of(emptyList(), emptyList(), at("12:00")).isEmpty)
        assertFalse(DaySummary.of(listOf(PlannedStatus.RETURNED), emptyList(), at("12:00")).isEmpty)
    }
}
