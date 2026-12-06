package io.github.vlukyanets.lemonflow.data

import androidx.room.withTransaction
import io.github.vlukyanets.lemonflow.data.db.AreaEntity
import io.github.vlukyanets.lemonflow.data.db.CatalogDao
import io.github.vlukyanets.lemonflow.data.db.ItemEntity
import io.github.vlukyanets.lemonflow.data.db.LemonFlowDatabase
import io.github.vlukyanets.lemonflow.data.db.ProjectEntity
import io.github.vlukyanets.lemonflow.domain.catalog.ProjectTree
import io.github.vlukyanets.lemonflow.domain.model.Attention
import io.github.vlukyanets.lemonflow.domain.model.ItemKind
import io.github.vlukyanets.lemonflow.domain.model.ItemState
import io.github.vlukyanets.lemonflow.domain.model.Measure
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import java.util.UUID

/** The whole catalog: small enough to hold in memory (spec: Catalog). */
data class Catalog(
    val areas: List<AreaEntity>,
    val projects: List<ProjectEntity>,
    val items: List<ItemEntity>,
) {
    private val projectsById = projects.associateBy { it.id }

    val tree: ProjectTree = ProjectTree(projects.associate { projectId(it.id) to it.parentProjectId?.let(::projectId) })

    fun project(id: String): ProjectEntity? = projectsById[id]

    /** Projects from the top level down to [projectId]. */
    fun path(projectId: String): List<ProjectEntity> =
        tree.path(projectId(projectId)).mapNotNull { projectsById[it.key()] }

    /** "Area / Project / Sub-project" for display. */
    fun pathText(projectId: String): String {
        val path = path(projectId)
        val area = path.firstOrNull()?.areaId?.let { id -> areas.firstOrNull { it.id == id }?.name }
        return (listOfNotNull(area) + path.map { it.name }).joinToString(" / ")
    }

    /** CAT-7: a project is hidden from planning when it or any ancestor is archived. */
    fun isProjectArchived(projectId: String): Boolean = path(projectId).any { it.archived }

    /** The area of a project: nested projects take their top-level project's area. */
    fun areaOf(projectId: String): String? = path(projectId).firstOrNull()?.areaId

    /** Items that can be put on a day: not archived, not done, in a live project (CAT-7, CAT-8). */
    fun plannable(): List<ItemEntity> = items.filter { item ->
        item.state != ItemState.ARCHIVED &&
            !(item.kind == ItemKind.ONE_OFF && item.state == ItemState.DONE) &&
            !isProjectArchived(item.projectId)
    }
}

/** What a catalog delete is about (CAT-6). */
sealed interface DeleteTarget {
    data class Item(val id: String) : DeleteTarget
    data class Project(val id: String) : DeleteTarget
    data class Area(val id: String) : DeleteTarget
}

sealed interface DeleteItemResult {
    data object Deleted : DeleteItemResult

    /** CAT-6: the item has history, so it was archived instead. */
    data object Archived : DeleteItemResult
}

class CatalogRepository(
    private val db: suspend () -> LemonFlowDatabase,
    private val settings: SettingsRepository,
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {

    fun observe(): Flow<Catalog> = flow {
        val dao = db().catalogDao()
        emitAll(combine(dao.observeAreas(), dao.observeProjects(), dao.observeItems(), ::Catalog))
    }.retryReads()

    // Areas (CAT-1)

    suspend fun addArea(name: String, color: Int): String {
        val dao = db().catalogDao()
        val id = newId()
        dao.upsertArea(AreaEntity(id, name.trim(), color, dao.maxAreaOrder() + 1, archived = false))
        return id
    }

    suspend fun updateArea(area: AreaEntity) = db().catalogDao().upsertArea(area.copy(name = area.name.trim()))

    /** Writes the new order of all areas at once. */
    suspend fun reorderAreas(areas: List<AreaEntity>) {
        val database = db()
        database.withTransaction {
            areas.forEachIndexed { index, area -> database.catalogDao().upsertArea(area.copy(sortOrder = index)) }
        }
    }

    // Projects (CAT-2, CAT-5, CAT-7)

    /** Exactly one of [areaId] (top level) and [parentId] (nested) is set. */
    suspend fun addProject(name: String, areaId: String?, parentId: String?): String {
        require((areaId == null) != (parentId == null)) { "A project sits in an area or in a project" }
        val dao = db().catalogDao()
        val id = newId()
        val order = dao.maxProjectOrder(areaId, parentId) + 1
        dao.upsertProject(ProjectEntity(id, areaId, parentId, name.trim(), order, archived = false))
        return id
    }

    suspend fun renameProject(id: String, name: String) = changeProject(id) { it.copy(name = name.trim()) }

    suspend fun setProjectArchived(id: String, archived: Boolean) = changeProject(id) { it.copy(archived = archived) }

    /** Reads and writes a project in one transaction, so a move at the same time isn't undone. */
    private suspend fun changeProject(id: String, change: (ProjectEntity) -> ProjectEntity) {
        val database = db()
        database.withTransaction {
            val dao = database.catalogDao()
            dao.project(id)?.let { dao.upsertProject(change(it)) }
        }
    }

    /** CAT-2/CAT-5: returns false when the move would put a project under itself. */
    suspend fun moveProject(id: String, areaId: String?, parentId: String?): Boolean {
        require((areaId == null) != (parentId == null)) { "A project sits in an area or in a project" }
        val database = db()
        return database.withTransaction {
            val dao = database.catalogDao()
            val tree = ProjectTree(dao.projects().associate { projectId(it.id) to it.parentProjectId?.let(::projectId) })
            if (!tree.canMove(projectId(id), parentId?.let(::projectId))) return@withTransaction false
            val project = dao.project(id) ?: return@withTransaction false
            val order = dao.maxProjectOrder(areaId, parentId) + 1
            dao.upsertProject(project.copy(areaId = areaId, parentProjectId = parentId, sortOrder = order))
            true
        }
    }

    // Items (CAT-3...CAT-6)

    /** A new item with buffers from settings (CAT-4), not yet saved. */
    suspend fun draftItem(projectId: String): ItemEntity {
        val defaults = settings.get()
        return ItemEntity(
            id = newId(),
            projectId = projectId,
            title = "",
            kind = ItemKind.ONE_OFF,
            measure = Measure.DURATION,
            attention = Attention.FOCUS,
            defaultMinutes = 30,
            bufferBeforeMinutes = defaults.bufferBeforeMinutes,
            bufferAfterMinutes = defaults.bufferAfterMinutes,
            recurrenceType = null,
            recurrenceWeekdays = null,
            recurrenceIntervalDays = null,
            recurrenceAnchorDate = null,
            state = ItemState.BACKLOG,
            notes = null,
        )
    }

    suspend fun item(id: String): ItemEntity? = db().catalogDao().item(id)

    /**
     * CAT-14: a new, unsaved item with every field of [sourceId] (same project), waiting in the
     * backlog. An "every N days" rhythm counts again from the day it is saved; null if the
     * source is gone.
     */
    suspend fun draftCopy(sourceId: String): ItemEntity? =
        item(sourceId)?.copy(id = newId(), state = ItemState.BACKLOG, recurrenceAnchorDate = null)

    /**
     * CAT-11, quick add: saves a one-off item with only a title in the "Unsorted" project and
     * returns its id. The project, in an area of the same name, is made on first use and found
     * again by its id in settings, so the owner may rename or move it; one archived or deleted is
     * replaced by a new one. [unsortedName] names what is made, in the owner's language.
     */
    suspend fun quickItem(title: String, unsortedName: String): String {
        val database = db()
        return database.withTransaction {
            val dao = database.catalogDao()
            val current = settings.get().unsortedProjectId?.let { dao.project(it) }
            val usable = current != null && !current.archived && current.areaId?.let { dao.area(it)?.archived } != true
            val projectId = if (usable) {
                current.id
            } else {
                val project = addProject(unsortedName, areaId = addArea(unsortedName, UNSORTED_COLOR), parentId = null)
                settings.update { it.copy(unsortedProjectId = project) }
                project
            }
            val item = draftItem(projectId).copy(title = title.trim())
            dao.upsertItem(item)
            item.id
        }
    }

    /**
     * Writes the editor's fields. The state is not the editor's: planning, day close and archiving
     * change it meanwhile (a reminder's Done while the editor is open), so the stored one is kept.
     */
    suspend fun saveItem(item: ItemEntity) {
        val database = db()
        database.withTransaction {
            val dao = database.catalogDao()
            val state = dao.item(item.id)?.state ?: item.state
            // FIX-7: only timed items have a "to" time.
            dao.upsertItem(item.copy(title = item.title.trim(), state = state, fixedEndTime = item.fixedEndTime.takeIf { item.measure == Measure.DURATION }))
        }
    }

    suspend fun setItemArchived(id: String, archived: Boolean) {
        val database = db()
        // Read and written in one go: a Done from a notification in between would be undone.
        database.withTransaction {
            val dao = database.catalogDao()
            val item = dao.item(id) ?: return@withTransaction
            val state = when {
                archived -> ItemState.ARCHIVED
                item.state == ItemState.ARCHIVED -> ItemState.BACKLOG
                else -> item.state
            }
            dao.upsertItem(item.copy(state = state))
        }
    }

    /** CAT-6: items with history are archived, never hard-deleted. */
    suspend fun deleteItem(id: String): DeleteItemResult {
        val database = db()
        return database.withTransaction {
            val dao = database.catalogDao()
            if (dao.itemHasHistory(id)) {
                dao.item(id)?.let { dao.upsertItem(it.copy(state = ItemState.ARCHIVED)) }
                DeleteItemResult.Archived
            } else {
                dao.deleteItem(id)
                DeleteItemResult.Deleted
            }
        }
    }

    /**
     * CAT-6: deletes a project with its sub-projects and their items; when any of them has
     * history, nothing is deleted and the project is archived instead (CAT-7 hides its subtree).
     */
    suspend fun deleteProject(id: String): DeleteItemResult {
        val database = db()
        return database.withTransaction {
            val dao = database.catalogDao()
            val project = dao.project(id) ?: return@withTransaction DeleteItemResult.Deleted
            if (deleteTree(dao, listOf(id))) {
                DeleteItemResult.Deleted
            } else {
                dao.upsertProject(project.copy(archived = true))
                DeleteItemResult.Archived
            }
        }
    }

    /** CAT-6: the same for an area and every project in it. */
    suspend fun deleteArea(id: String): DeleteItemResult {
        val database = db()
        return database.withTransaction {
            val dao = database.catalogDao()
            val area = dao.area(id) ?: return@withTransaction DeleteItemResult.Deleted
            val roots = dao.projects().filter { it.areaId == id }.map { it.id }
            if (deleteTree(dao, roots)) {
                dao.deleteArea(id)
                DeleteItemResult.Deleted
            } else {
                dao.upsertArea(area.copy(archived = true))
                DeleteItemResult.Archived
            }
        }
    }

    /** Deletes [roots] with everything under them, sub-projects first; false, deleting nothing, when any has history. */
    private suspend fun deleteTree(dao: CatalogDao, roots: List<String>): Boolean {
        val reach = projectsReach(dao, roots)
        if (reach.projects.isEmpty()) return true
        if (dao.projectsHaveHistory(reach.projects)) return false
        dao.deleteItemsIn(reach.projects)
        reach.projects.forEach { dao.deleteProject(it) }
        return true
    }

    /** CAT-6: on how many days [target]'s history is (plannings, unplanned work on its projects); 0 when it has none. */
    suspend fun historyDays(target: DeleteTarget): Int {
        val dao = db().catalogDao()
        val reach = reach(dao, target)
        return dao.historyDays(reach.items, reach.projects)
    }

    /**
     * CAT-6, "With history", the last resort: deletes [target] with everything under it and all
     * its history: plannings, tracked time, background runs and the unplanned work on its
     * projects. Interruptions stay, no longer tied to the entry they paused.
     */
    suspend fun deleteWithHistory(target: DeleteTarget) {
        val database = db()
        database.withTransaction {
            val dao = database.catalogDao()
            val reach = reach(dao, target)
            dao.detachInterruptions(reach.items, reach.projects)
            dao.deleteEntries(reach.items, reach.projects)
            dao.deleteRuns(reach.items)
            dao.deletePlannings(reach.items)
            when (target) {
                is DeleteTarget.Item -> dao.deleteItem(target.id)
                is DeleteTarget.Project, is DeleteTarget.Area -> {
                    dao.deleteItemsIn(reach.projects)
                    reach.projects.forEach { dao.deleteProject(it) }
                    if (target is DeleteTarget.Area) dao.deleteArea(target.id)
                }
            }
        }
    }

    /** What deleting [target] covers: its projects, each after its sub-projects, and the items in them. */
    private class Reach(val projects: List<String>, val items: List<String>)

    private suspend fun reach(dao: CatalogDao, target: DeleteTarget): Reach = when (target) {
        is DeleteTarget.Item -> Reach(emptyList(), listOf(target.id))
        is DeleteTarget.Project -> projectsReach(dao, listOf(target.id))
        is DeleteTarget.Area -> projectsReach(dao, dao.projects().filter { it.areaId == target.id }.map { it.id })
    }

    private suspend fun projectsReach(dao: CatalogDao, roots: List<String>): Reach {
        if (roots.isEmpty()) return Reach(emptyList(), emptyList())
        val tree = ProjectTree(dao.projects().associate { projectId(it.id) to it.parentProjectId?.let(::projectId) })
        val order = tree.deletionOrder(roots.map(::projectId)).map { it.key() }
        return Reach(order, dao.itemIdsIn(order))
    }

    private companion object {
        /** Blue grey, one of the catalog's area colours: an area that is nobody's on purpose. */
        const val UNSORTED_COLOR = 0xFF546E7A.toInt()
    }
}
