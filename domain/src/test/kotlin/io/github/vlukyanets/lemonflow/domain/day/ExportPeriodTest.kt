package io.github.vlukyanets.lemonflow.domain.day

import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ExportPeriodTest {
    private val today = LocalDate.of(2026, 3, 5)

    @Test
    fun `all has no range`() {
        assertNull(ExportPeriod.ALL.range(today))
    }

    @Test
    fun `last days include today`() {
        assertEquals(DateRange(LocalDate.of(2026, 2, 27), today), ExportPeriod.LAST_7_DAYS.range(today))
        assertEquals(DateRange(LocalDate.of(2026, 2, 4), today), ExportPeriod.LAST_30_DAYS.range(today))
    }

    @Test
    fun `this month runs to today`() {
        assertEquals(DateRange(LocalDate.of(2026, 3, 1), today), ExportPeriod.THIS_MONTH.range(today))
    }

    @Test
    fun `last month is the whole calendar month before`() {
        assertEquals(DateRange(LocalDate.of(2026, 2, 1), LocalDate.of(2026, 2, 28)), ExportPeriod.LAST_MONTH.range(today))
        assertEquals(
            DateRange(LocalDate.of(2025, 12, 1), LocalDate.of(2025, 12, 31)),
            ExportPeriod.LAST_MONTH.range(LocalDate.of(2026, 1, 31)),
        )
    }

    @Test
    fun `a range holds both ends`() {
        val range = DateRange(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 3))
        assertTrue(LocalDate.of(2026, 1, 1) in range)
        assertTrue(LocalDate.of(2026, 1, 3) in range)
        assertFalse(LocalDate.of(2026, 1, 4) in range)
        assertFailsWith<IllegalArgumentException> { DateRange(LocalDate.of(2026, 1, 3), LocalDate.of(2026, 1, 1)) }
    }
}
