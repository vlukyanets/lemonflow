package io.github.vlukyanets.lemonflow.domain.plan

import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * PLAN-14: the evening "plan tomorrow" notification. Pure: the app sets one alarm at [nextAt]
 * and, when it goes off, names what [missing] finds.
 */
object PlanNudge {

    /**
     * The next time [at] on the clock in [zone], strictly after [now]. A time a DST jump skips
     * comes right after the jump; a time a fall-back repeats comes the first time.
     */
    fun nextAt(at: LocalTime, now: Instant, zone: ZoneId): Instant {
        val date = now.atZone(zone).toLocalDate()
        val today = ZonedDateTime.of(date, at, zone).withEarlierOffsetAtOverlap().toInstant()
        return if (today > now) today else ZonedDateTime.of(date.plusDays(1), at, zone).withEarlierOffsetAtOverlap().toInstant()
    }

    /**
     * The items worth a nudge: those suggested for the day (PLAN-8, [due] in the add sheet's
     * order) that are not on its plan yet ([planned] item ids). Empty means nothing to say.
     */
    fun <T> missing(due: List<T>, planned: Set<String>, id: (T) -> String): List<T> = due.filter { id(it) !in planned }

    /**
     * The notification's text: the first [shown] titles, and how many more there are. Two titles
     * and "+3" read at a glance; the whole list is a tap away.
     */
    fun summary(titles: List<String>, shown: Int = 2): Pair<List<String>, Int> =
        titles.take(shown) to (titles.size - shown).coerceAtLeast(0)
}
