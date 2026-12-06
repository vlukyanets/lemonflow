package io.github.vlukyanets.lemonflow.ui.search

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.vlukyanets.lemonflow.AppContainer
import io.github.vlukyanets.lemonflow.data.Catalog
import io.github.vlukyanets.lemonflow.data.SearchableAttachment
import io.github.vlukyanets.lemonflow.domain.catalog.Snippet
import io.github.vlukyanets.lemonflow.domain.catalog.TextSearch
import io.github.vlukyanets.lemonflow.domain.model.ItemKind
import io.github.vlukyanets.lemonflow.domain.model.ItemState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn

/** Where a hit leads. */
sealed interface SearchTarget {
    data class Area(val id: String) : SearchTarget
    data class Project(val id: String) : SearchTarget
    data class Item(val id: String, val projectId: String) : SearchTarget
    data class Attachment(val id: String) : SearchTarget
}

/**
 * One line of the results: the [title] with its hits, a [path] (where it sits), a [snippet] of
 * the notes or text the words were found in, and the names of what an attachment is [usedIn].
 */
data class SearchHit(
    val target: SearchTarget,
    val title: Snippet,
    val path: String?,
    val snippet: Snippet?,
    val usedIn: List<String>?,
    val inactive: Boolean,
)

data class SearchResults(val places: List<SearchHit>, val items: List<SearchHit>, val attachments: List<SearchHit>) {
    val isEmpty: Boolean get() = places.isEmpty() && items.isEmpty() && attachments.isEmpty()
}

/** CAT-9: search across the catalog and the texts and links attached to it. */
class SearchViewModel(app: AppContainer) : ViewModel() {

    /**
     * Compose state, not a flow: a typed character reaches the field in the same frame (a flow's
     * round trip dropped characters, worst with a keyboard composing words).
     */
    var query by mutableStateOf("")

    /** Null while the query has no words. */
    val results: StateFlow<SearchResults?> = combine(app.catalog.observe(), app.attachments.observeSearchable(), snapshotFlow { query }) { catalog, attachments, q ->
        TextSearch.words(q).takeIf { it.isNotEmpty() }?.let { search(catalog, attachments, it) }
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private fun search(catalog: Catalog, attachments: List<SearchableAttachment>, words: List<String>): SearchResults {
        // Live things first, then by name.
        val order = compareBy<SearchHit> { it.inactive }.thenBy { it.title.text.lowercase() }

        val areas = catalog.areas.filter { TextSearch.matches(words, it.name) }.map { area ->
            SearchHit(SearchTarget.Area(area.id), TextSearch.highlight(area.name, words), null, null, null, area.archived)
        }
        val projects = catalog.projects.filter { TextSearch.matches(words, it.name) }.map { project ->
            // Where it sits: its area and the projects above it.
            val parent = project.parentProjectId?.let(catalog::pathText)
                ?: project.areaId?.let { id -> catalog.areas.firstOrNull { it.id == id }?.name }
            SearchHit(
                SearchTarget.Project(project.id),
                TextSearch.highlight(project.name, words),
                parent,
                null,
                null,
                catalog.isProjectArchived(project.id),
            )
        }
        val items = catalog.items.filter { TextSearch.matches(words, it.title, it.notes) }.map { item ->
            val notes = item.notes?.takeIf { TextSearch.contains(it, words) }?.let { TextSearch.snippet(it, words) }
            val inactive = item.state == ItemState.ARCHIVED ||
                (item.kind == ItemKind.ONE_OFF && item.state == ItemState.DONE) ||
                catalog.isProjectArchived(item.projectId)
            SearchHit(
                SearchTarget.Item(item.id, item.projectId),
                TextSearch.highlight(item.title, words),
                catalog.pathText(item.projectId),
                notes,
                null,
                inactive,
            )
        }

        val itemTitles = catalog.items.associate { it.id to it.title }
        val projectNames = catalog.projects.associate { it.id to it.name }
        val found = attachments.filter { TextSearch.matches(words, it.attachment.name, it.attachment.text) }.map { entry ->
            val text = entry.attachment.text?.takeIf { TextSearch.contains(it, words) }?.let { TextSearch.snippet(it, words) }
            val usedIn = entry.itemIds.mapNotNull(itemTitles::get) + entry.projectIds.mapNotNull(projectNames::get)
            SearchHit(SearchTarget.Attachment(entry.attachment.id), TextSearch.highlight(entry.attachment.name, words), null, text, usedIn, usedIn.isEmpty())
        }

        return SearchResults((areas + projects).sortedWith(order), items.sortedWith(order), found.sortedWith(order))
    }
}
