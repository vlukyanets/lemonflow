package io.github.vlukyanets.lemonflow.domain.catalog

import io.github.vlukyanets.lemonflow.domain.model.ItemKind
import io.github.vlukyanets.lemonflow.domain.model.ItemState
import java.time.DayOfWeek
import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DueTest {

    private val tuesday = LocalDate.of(2026, 12, 8)

    @Test
    fun `a recurring item is due by its recurrence`() {
        val recurrence = Recurrence.Weekdays(setOf(DayOfWeek.TUESDAY))
        assertTrue(Due.isDue(ItemKind.RECURRING, ItemState.BACKLOG, recurrence, null, tuesday))
        assertFalse(Due.isDue(ItemKind.RECURRING, ItemState.BACKLOG, recurrence, null, tuesday.plusDays(1)))
    }

    @Test
    fun `a dated one-off item is due from its date on while in the backlog`() {
        assertFalse(Due.isDue(ItemKind.ONE_OFF, ItemState.BACKLOG, null, tuesday, tuesday.minusDays(1)))
        assertTrue(Due.isDue(ItemKind.ONE_OFF, ItemState.BACKLOG, null, tuesday, tuesday))
        // Missed: still suggested later.
        assertTrue(Due.isDue(ItemKind.ONE_OFF, ItemState.BACKLOG, null, tuesday, tuesday.plusDays(3)))
    }

    @Test
    fun `a one-off item that is planned, done or has no date is not due`() {
        assertFalse(Due.isDue(ItemKind.ONE_OFF, ItemState.PLANNED, null, tuesday, tuesday))
        assertFalse(Due.isDue(ItemKind.ONE_OFF, ItemState.DONE, null, tuesday, tuesday))
        assertFalse(Due.isDue(ItemKind.ONE_OFF, ItemState.BACKLOG, null, null, tuesday))
        assertFalse(Due.isDue(ItemKind.TIME_BOX, ItemState.BACKLOG, null, tuesday, tuesday))
    }

    @Test
    fun `upcoming is a waiting one-off item dated from tomorrow on`() {
        // Tomorrow's is upcoming and suggested on Tomorrow too.
        assertTrue(Due.isUpcoming(ItemKind.ONE_OFF, ItemState.BACKLOG, tuesday.plusDays(1), tuesday))
        assertTrue(Due.isUpcoming(ItemKind.ONE_OFF, ItemState.BACKLOG, tuesday.plusDays(2), tuesday))
        assertTrue(Due.isUpcoming(ItemKind.ONE_OFF, ItemState.BACKLOG, tuesday.plusDays(40), tuesday))
        // Today's and missed dates are suggested on Today instead.
        assertFalse(Due.isUpcoming(ItemKind.ONE_OFF, ItemState.BACKLOG, tuesday, tuesday))
        assertFalse(Due.isUpcoming(ItemKind.ONE_OFF, ItemState.BACKLOG, tuesday.minusDays(1), tuesday))
    }

    @Test
    fun `a planned, done, undated or other-kind item is not upcoming`() {
        val later = tuesday.plusDays(5)
        assertFalse(Due.isUpcoming(ItemKind.ONE_OFF, ItemState.PLANNED, later, tuesday))
        assertFalse(Due.isUpcoming(ItemKind.ONE_OFF, ItemState.DONE, later, tuesday))
        assertFalse(Due.isUpcoming(ItemKind.ONE_OFF, ItemState.BACKLOG, null, tuesday))
        assertFalse(Due.isUpcoming(ItemKind.RECURRING, ItemState.BACKLOG, later, tuesday))
        assertFalse(Due.isUpcoming(ItemKind.TIME_BOX, ItemState.BACKLOG, later, tuesday))
    }
}
