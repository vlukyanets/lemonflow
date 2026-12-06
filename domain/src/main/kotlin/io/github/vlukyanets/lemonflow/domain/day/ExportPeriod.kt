package io.github.vlukyanets.lemonflow.domain.day

import java.time.LocalDate

/** Logical days from [from] to [to], both included. */
data class DateRange(val from: LocalDate, val to: LocalDate) {
    init {
        require(from <= to) { "The range ends before it starts" }
    }

    operator fun contains(date: LocalDate): Boolean = date in from..to
}

/** DAY-10: the periods a history export offers; [ALL] has no range. */
enum class ExportPeriod {
    ALL,
    LAST_7_DAYS,
    LAST_30_DAYS,
    THIS_MONTH,
    LAST_MONTH,
    ;

    /** The days the period covers, counted back from [today] (included); null for [ALL]. */
    fun range(today: LocalDate): DateRange? = when (this) {
        ALL -> null
        LAST_7_DAYS -> DateRange(today.minusDays(6), today)
        LAST_30_DAYS -> DateRange(today.minusDays(29), today)
        THIS_MONTH -> DateRange(today.withDayOfMonth(1), today)
        LAST_MONTH -> today.minusMonths(1).let { month -> DateRange(month.withDayOfMonth(1), month.withDayOfMonth(month.lengthOfMonth())) }
    }
}
