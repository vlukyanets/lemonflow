package io.github.vlukyanets.lemonflow.domain.time

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DayBoundariesTest {

    private val utc = DayBoundaries(ZoneOffset.UTC, dayStart = LocalTime.of(9, 0), closeTime = LocalTime.of(3, 0))
    private val berlin = ZoneId.of("Europe/Berlin")

    private fun utc(dateTime: String): Instant = Instant.parse("${dateTime}Z")

    @Test
    fun `clock time on a logical day maps into that day`() {
        val date = LocalDate.of(2026, 11, 27)
        assertEquals(utc("2026-11-27T14:00:00"), utc.instantAt(date, LocalTime.of(14, 0)))
        assertEquals(utc("2026-11-28T01:30:00"), utc.instantAt(date, LocalTime.of(1, 30)))
        assertEquals(utc.openOf(date), utc.instantAt(date, LocalTime.of(3, 0)))
        assertEquals(utc.closeOf(date), utc.instantAt(date, LocalTime.of(3, 0), atClose = true))
        for (time in listOf(LocalTime.of(3, 0), LocalTime.NOON, LocalTime.of(2, 59))) {
            assertEquals(date, utc.dateOf(utc.instantAt(date, time)))
        }
    }

    @Test
    fun `clock time with close at midnight stays on the calendar date`() {
        val midnight = utc.copy(closeTime = LocalTime.MIDNIGHT)
        val date = LocalDate.of(2026, 11, 27)
        assertEquals(utc("2026-11-27T00:00:00"), midnight.instantAt(date, LocalTime.MIDNIGHT))
        assertEquals(utc("2026-11-27T23:30:00"), midnight.instantAt(date, LocalTime.of(23, 30)))
        assertEquals(midnight.closeOf(date), midnight.instantAt(date, LocalTime.MIDNIGHT, atClose = true))
    }

    @Test
    fun `clock time after a DST change uses that date's offset`() {
        val day = DayBoundaries(berlin, LocalTime.of(9, 0), LocalTime.of(3, 0))
        // 29 Mar 2026: clocks go 02:00 -> 03:00 in Berlin; 01:30 on the next calendar date is still CET.
        assertEquals(Instant.parse("2026-03-29T00:30:00Z"), day.instantAt(LocalDate.of(2026, 3, 28), LocalTime.of(1, 30)))
        assertEquals(Instant.parse("2026-03-29T12:00:00Z"), day.instantAt(LocalDate.of(2026, 3, 29), LocalTime.of(14, 0)))
    }

    @Test
    fun `instant before close belongs to the previous logical day`() {
        assertEquals(LocalDate.of(2026, 11, 27), utc.dateOf(utc("2026-11-28T02:30:00")))
        assertEquals(LocalDate.of(2026, 11, 28), utc.dateOf(utc("2026-11-28T03:00:00")))
        assertEquals(LocalDate.of(2026, 11, 28), utc.dateOf(utc("2026-11-28T23:59:00")))
    }

    @Test
    fun `open and close of a logical day`() {
        val date = LocalDate.of(2026, 11, 27)
        assertEquals(utc("2026-11-27T03:00:00"), utc.openOf(date))
        assertEquals(utc("2026-11-28T03:00:00"), utc.closeOf(date))
    }

    @Test
    fun `close at midnight makes logical days calendar days`() {
        val midnight = utc.copy(closeTime = LocalTime.MIDNIGHT)
        assertEquals(LocalDate.of(2026, 11, 28), midnight.dateOf(utc("2026-11-28T00:00:00")))
        assertEquals(LocalDate.of(2026, 11, 27), midnight.dateOf(utc("2026-11-27T23:59:59")))
    }

    @Test
    fun `the day start is on the logical day's own date`() {
        val date = LocalDate.of(2026, 11, 27)
        assertEquals(utc("2026-11-27T09:00:00"), utc.dayStartOf(date))
        assertEquals(utc("2026-11-27T02:00:00"), utc.copy(dayStart = LocalTime.of(2, 0)).dayStartOf(date))
    }

    @Test
    fun `an evening close names the day by the date its day start is on`() {
        val evening = DayBoundaries(ZoneOffset.UTC, dayStart = LocalTime.of(8, 0), closeTime = LocalTime.of(22, 0))
        val date = LocalDate.of(2026, 12, 5)
        assertEquals(utc("2026-12-04T22:00:00"), evening.openOf(date))
        assertEquals(utc("2026-12-05T22:00:00"), evening.closeOf(date))
        assertEquals(utc("2026-12-05T08:00:00"), evening.dayStartOf(date))
        // Saturday morning is Saturday, the evening before its close too; the close opens Sunday.
        assertEquals(date, evening.dateOf(utc("2026-12-05T10:00:00")))
        assertEquals(date, evening.dateOf(utc("2026-12-04T22:00:00")))
        assertEquals(date, evening.dateOf(utc("2026-12-05T21:59:00")))
        assertEquals(date.plusDays(1), evening.dateOf(utc("2026-12-05T22:00:00")))
        // Clock times: before the close on the day's own date, after it on the evening before.
        assertEquals(utc("2026-12-05T14:00:00"), evening.instantAt(date, LocalTime.of(14, 0)))
        assertEquals(utc("2026-12-04T23:00:00"), evening.instantAt(date, LocalTime.of(23, 0)))
        assertEquals(evening.openOf(date), evening.instantAt(date, LocalTime.of(22, 0)))
        assertEquals(evening.closeOf(date), evening.instantAt(date, LocalTime.of(22, 0), atClose = true))
        for (minute in 0 until 24 * 60 step 7) {
            val time = LocalTime.MIDNIGHT.plusMinutes(minute.toLong())
            assertEquals(date, evening.dateOf(evening.instantAt(date, time)))
        }
    }

    @Test
    fun `a close at the day start makes the day run from one start to the next`() {
        val same = DayBoundaries(ZoneOffset.UTC, dayStart = LocalTime.of(7, 0), closeTime = LocalTime.of(7, 0))
        val date = LocalDate.of(2026, 12, 5)
        assertEquals(utc("2026-12-05T07:00:00"), same.openOf(date))
        assertEquals(utc("2026-12-06T07:00:00"), same.closeOf(date))
        assertEquals(date, same.dateOf(utc("2026-12-06T06:59:00")))
    }

    @Test
    fun `DST spring forward makes the logical day 23 hours`() {
        val days = DayBoundaries(berlin, LocalTime.of(9, 0), LocalTime.of(5, 0))
        val date = LocalDate.of(2026, 3, 28) // clocks go 02:00 -> 03:00 on 29 March
        assertEquals(Duration.ofHours(23), Duration.between(days.openOf(date), days.closeOf(date)))
    }

    @Test
    fun `DST fall back makes the logical day 25 hours`() {
        val days = DayBoundaries(berlin, LocalTime.of(9, 0), LocalTime.of(5, 0))
        val date = LocalDate.of(2026, 10, 24) // clocks go 03:00 -> 02:00 on 25 October
        assertEquals(Duration.ofHours(25), Duration.between(days.openOf(date), days.closeOf(date)))
    }

    @Test
    fun `close time inside a DST gap stays consistent between dateOf and closeOf`() {
        // 02:30 does not exist on 29 March in Berlin; java.time shifts it to 03:30 CEST (01:30Z).
        val days = DayBoundaries(berlin, LocalTime.of(9, 0), LocalTime.of(2, 30))
        val date = LocalDate.of(2026, 3, 28)
        val close = days.closeOf(date)

        assertEquals(utc("2026-03-29T01:30:00"), close)
        // 03:10 CEST on the clock is already past 02:30, but the day has not closed yet.
        assertEquals(date, days.dateOf(utc("2026-03-29T01:10:00")))
        assertEquals(date, days.dateOf(close.minusNanos(1)))
        assertEquals(date.plusDays(1), days.dateOf(close))
    }

    @Test
    fun `clock time inside a DST gap just before close stays on the day`() {
        // Close 03:00; 02:30 does not exist on 29 March in Berlin and would shift to 03:30, past the close.
        val days = DayBoundaries(berlin, LocalTime.of(9, 0), LocalTime.of(3, 0))
        val date = LocalDate.of(2026, 3, 28)
        val close = days.closeOf(date)

        val start = days.instantAt(date, LocalTime.of(2, 30))
        assertEquals(close.minus(Duration.ofMinutes(1)), start)
        assertEquals(date, days.dateOf(start))
        assertEquals(close, days.instantAt(date, LocalTime.of(2, 30), atClose = true))
        // A time before the gap is untouched: 01:30 CET.
        assertEquals(utc("2026-03-29T00:30:00"), days.instantAt(date, LocalTime.of(1, 30)))
    }

    @Test
    fun `a clock time between a close in a DST gap and the late open is the open`() {
        // Close 02:30 shifts to 03:30 CEST on 29 March, so logical 29 March opens at 03:30.
        val days = DayBoundaries(berlin, LocalTime.of(9, 0), LocalTime.of(2, 30))
        val date = LocalDate.of(2026, 3, 29)
        assertEquals(days.openOf(date), days.instantAt(date, LocalTime.of(3, 10)))
        assertEquals(utc("2026-03-29T01:40:00"), days.instantAt(date, LocalTime.of(3, 40)))
    }

    @Test
    fun `every clock time round-trips on the days around DST changes`() {
        val closes = listOf(LocalTime.of(0, 0), LocalTime.of(1, 0), LocalTime.of(2, 0), LocalTime.of(2, 30), LocalTime.of(3, 0), LocalTime.of(5, 0), LocalTime.of(22, 0))
        val dates = listOf(LocalDate.of(2026, 3, 28), LocalDate.of(2026, 3, 29), LocalDate.of(2026, 10, 24), LocalDate.of(2026, 10, 25))
        for (close in closes) {
            val days = DayBoundaries(berlin, LocalTime.of(8, 0), close)
            for (date in dates) {
                for (minute in 0 until 24 * 60) {
                    val time = LocalTime.MIDNIGHT.plusMinutes(minute.toLong())
                    assertEquals(date, days.dateOf(days.instantAt(date, time)), "close $close, $date $time")
                    val end = days.instantAt(date, time, atClose = true)
                    assertTrue(end >= days.openOf(date) && end <= days.closeOf(date), "close $close, $date $time end")
                }
            }
        }
    }
}
