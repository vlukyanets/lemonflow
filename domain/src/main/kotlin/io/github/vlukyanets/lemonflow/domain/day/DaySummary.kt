package io.github.vlukyanets.lemonflow.domain.day

import io.github.vlukyanets.lemonflow.domain.model.PlannedStatus
import io.github.vlukyanets.lemonflow.domain.tracking.TimeEntry
import java.time.Duration
import java.time.Instant

/**
 * A day in numbers: the summary line under the day switch (PLAN-11) and the day summary
 * notification at close (DAY-9).
 */
data class DaySummary(
    /** Items on the day's plan, timed and checklist ones alike. */
    val items: Int,
    val done: Int,
    /** Unfinished at close and gone back to the catalog (DAY-2); 0 while the day is open. */
    val returned: Int,
    /** Focus time tracked, every kind of entry; a running one counts up to [now][of]. */
    val tracked: Duration,
) {
    /** Nothing was planned and nothing tracked: no summary worth showing. */
    val isEmpty: Boolean get() = items == 0 && tracked.isZero

    companion object {
        fun of(statuses: List<PlannedStatus>, entries: List<TimeEntry>, now: Instant): DaySummary = DaySummary(
            items = statuses.size,
            done = statuses.count { it == PlannedStatus.DONE },
            returned = statuses.count { it == PlannedStatus.RETURNED },
            tracked = entries.fold(Duration.ZERO) { sum, e -> sum + Duration.between(e.start, e.end ?: now).coerceAtLeast(Duration.ZERO) },
        )
    }
}
