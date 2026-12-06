package io.github.vlukyanets.lemonflow.ui.history

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.vlukyanets.lemonflow.AppContainer
import io.github.vlukyanets.lemonflow.data.Catalog
import io.github.vlukyanets.lemonflow.data.WorkLog
import io.github.vlukyanets.lemonflow.data.key
import io.github.vlukyanets.lemonflow.data.projectId
import io.github.vlukyanets.lemonflow.domain.catalog.Snippet
import io.github.vlukyanets.lemonflow.domain.catalog.TextSearch
import io.github.vlukyanets.lemonflow.domain.day.PlannedDay
import io.github.vlukyanets.lemonflow.domain.day.WorkEntry
import io.github.vlukyanets.lemonflow.domain.day.WorkHistory
import io.github.vlukyanets.lemonflow.domain.day.WorkSubject
import io.github.vlukyanets.lemonflow.domain.day.WorkTotals
import io.github.vlukyanets.lemonflow.domain.model.ItemKind
import io.github.vlukyanets.lemonflow.domain.model.ItemState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import java.time.Duration
import java.time.LocalDate

/** One found item, project or title of unplanned work, with its days. [key] tells it apart. */
data class HistoryHit(val key: String, val title: Snippet, val path: String?, val totals: WorkTotals, val inactive: Boolean)

data class HistoryResults(val items: List<HistoryHit>, val projects: List<HistoryHit>, val titles: List<HistoryHit>) {
    val isEmpty: Boolean get() = items.isEmpty() && projects.isEmpty() && titles.isEmpty()
}

/** The history as the search reads it: entries and planned days in domain terms. */
private class WorkData(val catalog: Catalog, val entries: List<WorkEntry>, val planned: List<PlannedDay>)

/**
 * DAY-11: searches the history for an item, a project (with its sub-projects) or a title of
 * unplanned work, and totals each one's days and time. Only what has history is listed.
 */
class HistorySearchViewModel(private val app: AppContainer) : ViewModel() {

    /** Compose state, not a flow: a typed character reaches the field in the same frame. */
    var query by mutableStateOf("")

    /** The hits opened up to show their days. */
    var expanded by mutableStateOf(emptySet<String>())
        private set

    fun toggle(key: String) {
        expanded = if (key in expanded) expanded - key else expanded + key
    }

    // Read once when the screen opens: the history doesn't change while it is searched.
    private val data = combine(app.catalog.observe(), flow { emit(app.days.workLog()) }) { catalog, log -> prepare(catalog, log) }

    /** Null while the query has no words. */
    val results: StateFlow<HistoryResults?> = combine(data, snapshotFlow { query }) { data, q ->
        TextSearch.words(q).takeIf { it.isNotEmpty() }?.let { search(data, it) }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private fun prepare(catalog: Catalog, log: WorkLog): WorkData {
        val items = catalog.items.associateBy { it.id }
        val now = app.clock.millis()
        val entries = log.entries.map { entry ->
            val itemId = entry.plannedItemId?.let(log.itemOfPlanned::get)
            WorkEntry(
                date = LocalDate.parse(entry.logicalDate),
                itemId = itemId,
                projectId = itemId?.let(items::get)?.projectId ?: entry.projectId,
                title = entry.title,
                // The running entry counts up to now.
                tracked = Duration.ofMillis(maxOf(0, (entry.endMillis ?: now) - entry.startMillis)),
            )
        }
        val planned = log.planned.map { PlannedDay(LocalDate.parse(it.logicalDate), it.itemId, it.status) }
        return WorkData(catalog, entries, planned)
    }

    private fun search(data: WorkData, words: List<String>): HistoryResults {
        val catalog = data.catalog
        // Most recently worked on first.
        val order = compareByDescending<HistoryHit> { it.totals.days.first().date }.thenBy { it.title.text.lowercase() }

        val items = catalog.items.filter { TextSearch.matches(words, it.title) }.mapNotNull { item ->
            val totals = WorkHistory.of(WorkSubject.Item(item.id), data.entries, data.planned).takeUnless { it.isEmpty } ?: return@mapNotNull null
            val inactive = item.state == ItemState.ARCHIVED ||
                (item.kind == ItemKind.ONE_OFF && item.state == ItemState.DONE) ||
                catalog.isProjectArchived(item.projectId)
            HistoryHit("i:${item.id}", TextSearch.highlight(item.title, words), catalog.pathText(item.projectId), totals, inactive)
        }
        val projects = catalog.projects.filter { TextSearch.matches(words, it.name) }.mapNotNull { project ->
            val ids = catalog.tree.subtree(projectId(project.id)).mapTo(HashSet()) { it.key() }
            val totals = WorkHistory.of(WorkSubject.Projects(ids), data.entries, data.planned).takeUnless { it.isEmpty } ?: return@mapNotNull null
            val parent = project.parentProjectId?.let(catalog::pathText)
                ?: project.areaId?.let { id -> catalog.areas.firstOrNull { it.id == id }?.name }
            HistoryHit("p:${project.id}", TextSearch.highlight(project.name, words), parent, totals, catalog.isProjectArchived(project.id))
        }
        val titles = WorkHistory.titles(data.entries, words).map { title ->
            HistoryHit("t:$title", TextSearch.highlight(title, words), null, WorkHistory.of(WorkSubject.Title(title), data.entries, data.planned), false)
        }
        return HistoryResults(items.sortedWith(order), projects.sortedWith(order), titles.sortedWith(order))
    }
}
