package io.github.vlukyanets.lemonflow.ui.catalog

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.vlukyanets.lemonflow.AppContainer
import io.github.vlukyanets.lemonflow.data.Catalog
import io.github.vlukyanets.lemonflow.data.DeleteItemResult
import io.github.vlukyanets.lemonflow.data.DeleteTarget
import io.github.vlukyanets.lemonflow.data.db.AreaEntity
import io.github.vlukyanets.lemonflow.data.db.CatalogFilter
import kotlinx.coroutines.flow.map
import io.github.vlukyanets.lemonflow.data.db.ItemEntity
import io.github.vlukyanets.lemonflow.data.db.ProjectEntity
import io.github.vlukyanets.lemonflow.data.key
import io.github.vlukyanets.lemonflow.data.projectId
import io.github.vlukyanets.lemonflow.domain.model.ItemKind
import io.github.vlukyanets.lemonflow.domain.model.ItemState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate

/** One line of the catalog tree, flattened for a LazyColumn. */
sealed interface CatalogNode {
    val key: String

    data class Area(val area: AreaEntity, val expanded: Boolean) : CatalogNode {
        override val key get() = "a:${area.id}"
    }

    data class Project(val project: ProjectEntity, val depth: Int, val expanded: Boolean, val archived: Boolean) : CatalogNode {
        override val key get() = "p:${project.id}"
    }

    data class Item(
        val item: ItemEntity,
        val depth: Int,
        val today: Boolean,
        val tomorrow: Boolean,
    ) : CatalogNode {
        override val key get() = "i:${item.id}"
    }
}

data class CatalogUi(
    val nodes: List<CatalogNode>,
    val catalog: Catalog,
    val filter: CatalogFilter,
)

sealed interface CatalogMessage {
    data object ArchivedInstead : CatalogMessage

    /** A project or an area asked to be deleted had history somewhere in it (CAT-6). */
    data object TreeArchivedInstead : CatalogMessage
    data object CannotMove : CatalogMessage
    data object Failed : CatalogMessage
}

@OptIn(ExperimentalCoroutinesApi::class)
class CatalogViewModel(private val app: AppContainer) : ViewModel() {

    /** CAT-8: kept in the settings, so the catalog opens as it was left. */
    private val filter: StateFlow<CatalogFilter?> =
        app.settings.observe().map { it.catalogFilter }.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    private val collapsed = MutableStateFlow<Set<String>>(emptySet())
    private val today = MutableStateFlow<LocalDate?>(null)

    private val messageChannel = Channel<CatalogMessage>(Channel.BUFFERED)
    val messages: Flow<CatalogMessage> = messageChannel.receiveAsFlow()

    init {
        run { today.value = app.days.refresh() }
    }

    private val placements = today.filterNotNull().flatMapLatest { t -> app.days.observeItemPlacements(listOf(t, t.plusDays(1))) }

    val state: StateFlow<CatalogUi?> = combine(
        app.catalog.observe(),
        combine(placements, today.filterNotNull()) { p, t -> p to t },
        filter.filterNotNull(),
        collapsed,
    ) { catalog, (marks, t), shown, closed ->
        CatalogUi(build(catalog, marks, t, shown, closed), catalog, shown)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private fun build(
        catalog: Catalog,
        marks: Map<String, Set<LocalDate>>,
        today: LocalDate,
        filter: CatalogFilter,
        collapsed: Set<String>,
    ): List<CatalogNode> {
        val itemsByProject = catalog.items.groupBy { it.projectId }
        val children = catalog.projects.groupBy { it.parentProjectId }

        // Out of the active tree on its own: archived, or a one-off item that is done.
        fun finished(item: ItemEntity) = item.state == ItemState.ARCHIVED || (item.kind == ItemKind.ONE_OFF && item.state == ItemState.DONE)

        // [archived]: the item's project, a project above it or its area is archived.
        fun shows(item: ItemEntity, archived: Boolean) = when (filter) {
            CatalogFilter.ACTIVE -> !finished(item)
            CatalogFilter.ARCHIVED -> archived || finished(item)
            CatalogFilter.ALL -> true
        }

        // [archivedAbove]: a project above it or its area is archived. In the archive a live
        // project shows only to hold something archived or done; everything in an archived one shows.
        fun shows(project: ProjectEntity, archivedAbove: Boolean): Boolean {
            val archived = archivedAbove || project.archived
            return when (filter) {
                CatalogFilter.ACTIVE -> !archived
                CatalogFilter.ARCHIVED -> archived ||
                    itemsByProject[project.id].orEmpty().any(::finished) ||
                    children[project.id].orEmpty().any { shows(it, archivedAbove = false) }
                CatalogFilter.ALL -> true
            }
        }

        fun itemNode(item: ItemEntity, depth: Int) = CatalogNode.Item(
            item = item,
            depth = depth,
            today = marks[item.id]?.contains(today) == true,
            tomorrow = marks[item.id]?.contains(today.plusDays(1)) == true,
        )

        val nodes = mutableListOf<CatalogNode>()

        fun addProject(project: ProjectEntity, depth: Int, archivedAbove: Boolean) {
            if (!shows(project, archivedAbove)) return
            val archived = archivedAbove || project.archived
            val expanded = "p:${project.id}" !in collapsed
            nodes += CatalogNode.Project(project, depth, expanded, catalog.isProjectArchived(project.id))
            if (!expanded) return
            children[project.id].orEmpty().forEach { addProject(it, depth + 1, archived) }
            itemsByProject[project.id].orEmpty().filter { shows(it, archived) }.forEach { nodes += itemNode(it, depth + 1) }
        }

        for (area in catalog.areas) {
            val roots = catalog.projects.filter { it.areaId == area.id && it.parentProjectId == null }
            val shown = when (filter) {
                CatalogFilter.ACTIVE -> !area.archived
                CatalogFilter.ARCHIVED -> area.archived || roots.any { shows(it, archivedAbove = false) }
                CatalogFilter.ALL -> true
            }
            if (!shown) continue
            val expanded = "a:${area.id}" !in collapsed
            nodes += CatalogNode.Area(area, expanded)
            if (expanded) roots.forEach { addProject(it, 1, area.archived) }
        }
        return nodes
    }

    fun toggle(node: CatalogNode) {
        collapsed.value = collapsed.value.let { if (node.key in it) it - node.key else it + node.key }
    }

    /**
     * CAT-9: makes an area or a project found by the search show up in the tree: everything above
     * it opened, and everything shown when the filter would hide it. [key] is the node's key.
     */
    suspend fun reveal(key: String) {
        val catalog = app.catalog.observe().first()
        val id = key.substringAfter(':')
        val (areaId, projects) = when {
            key.startsWith("a:") -> id to emptyList()
            key.startsWith("p:") -> catalog.areaOf(id) to catalog.path(id)
            else -> return
        }
        val area = catalog.areas.firstOrNull { it.id == areaId }
        val archived = area?.archived == true || projects.any { it.archived }
        val hidden = when (filter.value) {
            CatalogFilter.ACTIVE -> archived
            // A live one shows there only while it holds something archived: not counted on.
            CatalogFilter.ARCHIVED -> !archived
            CatalogFilter.ALL, null -> false
        }
        if (hidden) runCatching { app.settings.update { it.copy(catalogFilter = CatalogFilter.ALL) } }
        collapsed.value = collapsed.value - listOfNotNull(areaId?.let { "a:$it" }) - projects.map { "p:${it.id}" }.toSet()
    }

    fun setFilter(value: CatalogFilter) = run { app.settings.update { it.copy(catalogFilter = value) } }

    /** A failure says so on screen instead of ending the app. */
    private fun run(block: suspend () -> Unit) {
        viewModelScope.launch { runCatching { block() }.onFailure { messageChannel.send(CatalogMessage.Failed) } }
    }

    // Areas (CAT-1)

    fun addArea(name: String, color: Int) = run { app.catalog.addArea(name, color) }
    fun updateArea(area: AreaEntity) = run { app.catalog.updateArea(area) }

    /**
     * Swaps [area] with the area shown above or below it. Areas the filter hides from the tree
     * are stepped over: swapping with one would change nothing that can be seen.
     */
    fun moveArea(area: AreaEntity, up: Boolean) = run {
        val ui = state.value ?: return@run
        val areas = ui.catalog.areas
        val shownIds = ui.nodes.mapNotNullTo(HashSet()) { (it as? CatalogNode.Area)?.area?.id }
        val visible = areas.filter { it.id in shownIds }
        val index = visible.indexOfFirst { it.id == area.id }
        if (index < 0) return@run
        val neighbour = visible.getOrNull(if (up) index - 1 else index + 1) ?: return@run
        val moving = visible[index]
        val order = areas.filter { it.id != moving.id }.toMutableList()
        val at = order.indexOfFirst { it.id == neighbour.id }
        order.add(if (up) at else at + 1, moving)
        app.catalog.reorderAreas(order)
    }

    // Projects (CAT-2, CAT-5, CAT-7)

    fun addProject(name: String, areaId: String?, parentId: String?) = run { app.catalog.addProject(name, areaId, parentId) }
    fun renameProject(id: String, name: String) = run { app.catalog.renameProject(id, name) }
    fun setProjectArchived(id: String, archived: Boolean) = run { app.catalog.setProjectArchived(id, archived) }

    fun moveProject(id: String, areaId: String?, parentId: String?) = run {
        if (!app.catalog.moveProject(id, areaId, parentId)) messageChannel.send(CatalogMessage.CannotMove)
    }

    /** Projects a project may move under: everything outside its own subtree (CAT-2). */
    fun projectTargets(project: ProjectEntity): List<ProjectEntity> {
        val catalog = state.value?.catalog ?: return emptyList()
        val subtree = catalog.tree.subtree(projectId(project.id)).mapTo(HashSet()) { it.value.toString() }
        return catalog.projects.filter { it.id !in subtree && !catalog.isProjectArchived(it.id) }
    }

    // Items (CAT-5, CAT-6)

    fun moveItem(item: ItemEntity, projectId: String) = run { app.catalog.saveItem(item.copy(projectId = projectId)) }
    fun setItemArchived(id: String, archived: Boolean) = run { app.catalog.setItemArchived(id, archived) }

    fun deleteItem(id: String) = run {
        if (app.catalog.deleteItem(id) == DeleteItemResult.Archived) messageChannel.send(CatalogMessage.ArchivedInstead)
    }

    // Projects and areas (CAT-6)

    /** What deleting goes with: the projects under [projectIds] (not counting them) and every item in them all. */
    fun deletionContents(projectIds: List<String>): DeletionContents {
        val catalog = state.value?.catalog ?: return DeletionContents(0, 0)
        val all = projectIds.flatMapTo(HashSet()) { id -> catalog.tree.subtree(projectId(id)).map { it.key() } }
        return DeletionContents(projects = all.size - projectIds.size, items = catalog.items.count { it.projectId in all })
    }

    /** What deleting an area goes with: every project in it, at any depth, and their items. */
    fun areaDeletionContents(areaId: String): DeletionContents {
        val roots = state.value?.catalog?.projects.orEmpty().filter { it.areaId == areaId }.map { it.id }
        return deletionContents(roots).let { it.copy(projects = it.projects + roots.size) }
    }

    fun deleteProject(id: String) = run {
        if (app.catalog.deleteProject(id) == DeleteItemResult.Archived) messageChannel.send(CatalogMessage.TreeArchivedInstead)
    }

    fun deleteArea(id: String) = run {
        if (app.catalog.deleteArea(id) == DeleteItemResult.Archived) messageChannel.send(CatalogMessage.TreeArchivedInstead)
    }

    /** CAT-6: on how many days [target]'s history is; 0, and no "With history" offered, when none or unknown. */
    suspend fun historyDays(target: DeleteTarget): Int = runCatching { app.catalog.historyDays(target) }.getOrDefault(0)

    /** CAT-6, the last resort; today's plan may lose items, so both notifiers catch up. */
    fun deleteWithHistory(target: DeleteTarget) = run {
        app.catalog.deleteWithHistory(target)
        runCatching { app.sticky.update() }
        runCatching { app.reminders.update() }
    }
}

data class DeletionContents(val projects: Int, val items: Int)
