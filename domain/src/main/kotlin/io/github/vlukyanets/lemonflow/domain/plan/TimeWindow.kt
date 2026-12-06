package io.github.vlukyanets.lemonflow.domain.plan

import java.time.LocalTime

/** FIX-7: an item's "from" and "to" times of day, either or both of which may be off. */
object TimeWindow {
    private const val DAY_MINUTES = 24 * 60

    /**
     * Minutes from [from] to [to] on the clock, across midnight when [to] is earlier
     * (23:00 to 00:30 is 90); null when both are the same minute, which is no window.
     */
    fun minutes(from: LocalTime, to: LocalTime): Int? {
        val diff = Math.floorMod(minuteOfDay(to) - minuteOfDay(from), DAY_MINUTES)
        return diff.takeIf { it > 0 }
    }

    /** Where "to" lands when "from" is set and the item lasts [minutes]; the default when "to" is turned on. */
    fun endAfter(from: LocalTime, minutes: Int): LocalTime = from.plusMinutes(minutes.toLong()).withSecond(0).withNano(0)

    private fun minuteOfDay(time: LocalTime): Int = time.hour * 60 + time.minute
}
