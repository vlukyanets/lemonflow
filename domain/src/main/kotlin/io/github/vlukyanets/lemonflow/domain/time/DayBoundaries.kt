package io.github.vlukyanets.lemonflow.domain.time

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * Maps instants to logical days and back (spec: Data model, Logical day; Day start).
 *
 * A logical day runs from one [closeTime] to the next, in [zone], and is named by the calendar
 * date its [dayStart] falls on. With close 03:00 and start 07:00, logical 27 Nov runs from
 * 27 Nov 03:00 to 28 Nov 03:00, so 02:30 on 28 Nov belongs to 27 Nov. With close 22:00 and
 * start 08:00, logical 5 Dec runs from 4 Dec 22:00 to 5 Dec 22:00: 10:00 on 5 Dec is 5 Dec.
 *
 * Every boundary is computed through [closeOf], so the mapping stays consistent across DST
 * gaps and overlaps: a local time inside a gap is shifted later by the gap's length, an
 * ambiguous one takes the earlier offset (java.time rules).
 */
data class DayBoundaries(
    val zone: ZoneId,
    val dayStart: LocalTime,
    val closeTime: LocalTime,
) {
    /**
     * Days from the calendar date a logical day opens on to its name: 0 when the close is in the
     * small hours (at or before the day start on the clock), 1 when it is later in the evening.
     */
    private val shift: Long = if (closeTime <= dayStart) 0 else 1

    /** The calendar date logical [date] opens on (at [closeTime]). */
    private fun openDate(date: LocalDate): LocalDate = date.minusDays(shift)

    /** The instant logical [date] ends and the next one begins. */
    fun closeOf(date: LocalDate): Instant =
        openDate(date).plusDays(1).atTime(closeTime).atZone(zone).toInstant()

    /** The instant logical [date] begins. */
    fun openOf(date: LocalDate): Instant = closeOf(date.minusDays(1))

    /** The logical date [instant] belongs to. */
    fun dateOf(instant: Instant): LocalDate {
        val calendarDate = instant.atZone(zone).toLocalDate()
        // The logical day that opens on this calendar date, or the one before it.
        val opening = calendarDate.plusDays(shift)
        return if (instant >= openOf(opening)) opening else opening.minusDays(1)
    }

    /** When the owner usually starts on logical [date]: [dayStart] on that calendar date. */
    fun dayStartOf(date: LocalDate): Instant = date.atTime(dayStart).atZone(zone).toInstant()

    /**
     * The instant on logical [date] whose clock shows [time] (TRK-8: past entries are entered as
     * clock times on a day). A time earlier than [closeTime] on the clock falls on the calendar
     * date the day closes on, a later one on the date it opens on. [closeTime] itself is the
     * day's open, or its close when [atClose] is set (for an end time).
     *
     * A time inside a DST gap shortly before close would be shifted to or past the close; it stays
     * on the day instead: at the close for an end time, a minute before it otherwise. When the
     * close itself is in a gap, the day opens late (02:30 becomes 03:30), and a time between
     * the close and that open (03:10) would come before it; it is the open then.
     */
    fun instantAt(date: LocalDate, time: LocalTime, atClose: Boolean = false): Instant {
        val nextDate = time < closeTime || (time == closeTime && atClose)
        val opens = openDate(date)
        val instant = (if (nextDate) opens.plusDays(1) else opens).atTime(time).atZone(zone).toInstant()
        if (!nextDate) return maxOf(instant, openOf(date))
        val close = closeOf(date)
        return if (instant < close) instant else if (atClose) close else close.minus(Duration.ofMinutes(1))
    }
}
