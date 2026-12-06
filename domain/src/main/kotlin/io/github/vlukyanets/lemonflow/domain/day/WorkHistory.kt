package io.github.vlukyanets.lemonflow.domain.day

import io.github.vlukyanets.lemonflow.domain.catalog.TextSearch
import io.github.vlukyanets.lemonflow.domain.model.PlannedStatus
import java.time.Duration
import java.time.LocalDate

/**
 * One focus entry as the history search sees it: the catalog item it was planned as (null for
 * unplanned work and interruptions), the project it counts for (the item's, or the one picked
 * for unplanned work) and its own title.
 */
data class WorkEntry(
    val date: LocalDate,
    val itemId: String?,
    val projectId: String?,
    val title: String?,
    val tracked: Duration,
)

/** An item on a day's plan, with how that day ended for it. */
data class PlannedDay(val date: LocalDate, val itemId: String, val status: PlannedStatus)

/** What the history search totals: an item, a project with its sub-projects, or a title of unplanned work. */
sealed interface WorkSubject {
    data class Item(val id: String) : WorkSubject

    /** [ids]: the project and every project under it. */
    data class Projects(val ids: Set<String>) : WorkSubject

    /** Unplanned work and interruptions under this title, case and spacing ignored. */
    data class Title(val title: String) : WorkSubject
}

/** One day of a subject's history: time tracked on it, and for an item how the day ended for it. */
data class WorkDay(val date: LocalDate, val tracked: Duration, val status: PlannedStatus?)

/** A subject's history, newest day first. */
data class WorkTotals(val days: List<WorkDay>, val total: Duration) {
    val isEmpty: Boolean get() = days.isEmpty()
}

/** DAY-11: where the time went, for one item, project or title, across every day. */
object WorkHistory {

    fun of(subject: WorkSubject, entries: List<WorkEntry>, planned: List<PlannedDay>): WorkTotals {
        val counted = entries.filter { counts(subject, it) }
        val tracked = counted.groupBy { it.date }.mapValues { (_, list) -> list.fold(Duration.ZERO) { sum, e -> sum + e.tracked } }
        // A checklist item ticked done has no time, but it is still a day worked on; a day still
        // open (today, tomorrow) with nothing tracked on the item yet is not.
        // PLAN-4: an item on a day more than once ends it the best way any of its copies did.
        val statuses = if (subject is WorkSubject.Item) {
            planned.filter { it.itemId == subject.id }.groupBy({ it.date }, { it.status }).mapValues { (_, list) -> list.maxBy(::rank) }
        } else {
            emptyMap()
        }
        val ended = statuses.filterValues { it != PlannedStatus.PLANNED }.keys
        val days = (tracked.keys + ended).toSortedSet().reversed().map { date ->
            WorkDay(date, tracked[date] ?: Duration.ZERO, statuses[date])
        }
        return WorkTotals(days, tracked.values.fold(Duration.ZERO, Duration::plus))
    }

    private fun rank(status: PlannedStatus): Int = when (status) {
        PlannedStatus.PLANNED -> 0
        PlannedStatus.RETURNED -> 1
        PlannedStatus.DONE -> 2
    }

    private fun counts(subject: WorkSubject, entry: WorkEntry): Boolean = when (subject) {
        is WorkSubject.Item -> entry.itemId == subject.id
        is WorkSubject.Projects -> entry.projectId in subject.ids
        is WorkSubject.Title -> entry.itemId == null && entry.title != null && key(entry.title) == key(subject.title)
    }

    /**
     * The titles of unplanned work and interruptions that match [words], each once (as last
     * written), newest first.
     */
    fun titles(entries: List<WorkEntry>, words: List<String>): List<String> =
        entries
            .filter { it.itemId == null && !it.title.isNullOrBlank() && TextSearch.matches(words, it.title) }
            .sortedByDescending { it.date }
            .distinctBy { key(checkNotNull(it.title)) }
            .map { checkNotNull(it.title).trim() }

    private fun key(title: String): String = title.trim().replace(Regex("\\s+"), " ").lowercase()
}
