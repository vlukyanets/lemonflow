package io.github.vlukyanets.lemonflow.data.db

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Query
import androidx.room.Relation
import androidx.room.Transaction
import androidx.room.Upsert
import io.github.vlukyanets.lemonflow.domain.model.PlannedStatus
import kotlinx.coroutines.flow.Flow

@Dao
interface SettingsDao {
    @Query("SELECT * FROM settings WHERE id = ${SettingsEntity.SINGLETON_ID}")
    fun observe(): Flow<SettingsEntity?>

    @Query("SELECT * FROM settings WHERE id = ${SettingsEntity.SINGLETON_ID}")
    suspend fun get(): SettingsEntity?

    @Upsert
    suspend fun upsert(settings: SettingsEntity)
}

@Dao
interface CatalogDao {
    @Query("SELECT * FROM area ORDER BY sortOrder, name")
    fun observeAreas(): Flow<List<AreaEntity>>

    @Query("SELECT * FROM project ORDER BY sortOrder, name")
    fun observeProjects(): Flow<List<ProjectEntity>>

    @Query("SELECT * FROM item ORDER BY title COLLATE NOCASE")
    fun observeItems(): Flow<List<ItemEntity>>

    @Query("SELECT * FROM area WHERE id = :id")
    suspend fun area(id: String): AreaEntity?

    @Query("SELECT * FROM project WHERE id = :id")
    suspend fun project(id: String): ProjectEntity?

    @Query("SELECT * FROM project")
    suspend fun projects(): List<ProjectEntity>

    @Query("SELECT * FROM item WHERE id = :id")
    suspend fun item(id: String): ItemEntity?

    @Query("SELECT COALESCE(MAX(sortOrder), -1) FROM area")
    suspend fun maxAreaOrder(): Int

    @Query("SELECT COALESCE(MAX(sortOrder), -1) FROM project WHERE parentProjectId IS :parentId AND areaId IS :areaId")
    suspend fun maxProjectOrder(areaId: String?, parentId: String?): Int

    @Upsert
    suspend fun upsertArea(area: AreaEntity)

    @Upsert
    suspend fun upsertProject(project: ProjectEntity)

    @Upsert
    suspend fun upsertItem(item: ItemEntity)

    @Query("DELETE FROM item WHERE id = :id")
    suspend fun deleteItem(id: String)

    /** CAT-6: an item has history once it has been put on any day. */
    @Query("SELECT EXISTS(SELECT 1 FROM planned_item WHERE itemId = :itemId)")
    suspend fun itemHasHistory(itemId: String): Boolean

    /**
     * CAT-6: projects have history once one of their items has been put on any day, or unplanned
     * work has been recorded on one of them (TRK-7).
     */
    @Query(
        """SELECT EXISTS(SELECT 1 FROM planned_item WHERE itemId IN (SELECT id FROM item WHERE projectId IN (:projectIds)))
           OR EXISTS(SELECT 1 FROM time_entry WHERE projectId IN (:projectIds))""",
    )
    suspend fun projectsHaveHistory(projectIds: List<String>): Boolean

    @Query("DELETE FROM item WHERE projectId IN (:projectIds)")
    suspend fun deleteItemsIn(projectIds: List<String>)

    @Query("DELETE FROM project WHERE id = :id")
    suspend fun deleteProject(id: String)

    @Query("DELETE FROM area WHERE id = :id")
    suspend fun deleteArea(id: String)

    @Query("SELECT id FROM item WHERE projectId IN (:projectIds)")
    suspend fun itemIdsIn(projectIds: List<String>): List<String>

    // CAT-6, "With history": the history of [itemIds] and the unplanned work on [projectIds].

    /** The days that history is on: the items' plannings and the unplanned work on the projects. */
    @Query(
        """SELECT COUNT(*) FROM (
             SELECT p.logicalDate FROM planned_item AS pi JOIN day_plan AS p ON p.id = pi.dayPlanId WHERE pi.itemId IN (:itemIds)
             UNION SELECT logicalDate FROM time_entry WHERE projectId IN (:projectIds))""",
    )
    suspend fun historyDays(itemIds: List<String>, projectIds: List<String>): Int

    /** Interruptions of entries about to go stay, no longer tied to the entry they paused. */
    @Query(
        """UPDATE time_entry SET interruptedEntryId = NULL WHERE interruptedEntryId IN (
             SELECT id FROM time_entry WHERE plannedItemId IN (SELECT id FROM planned_item WHERE itemId IN (:itemIds))
             OR projectId IN (:projectIds))""",
    )
    suspend fun detachInterruptions(itemIds: List<String>, projectIds: List<String>)

    @Query(
        """DELETE FROM time_entry WHERE plannedItemId IN (SELECT id FROM planned_item WHERE itemId IN (:itemIds))
           OR projectId IN (:projectIds)""",
    )
    suspend fun deleteEntries(itemIds: List<String>, projectIds: List<String>)

    @Query("DELETE FROM background_run WHERE plannedItemId IN (SELECT id FROM planned_item WHERE itemId IN (:itemIds))")
    suspend fun deleteRuns(itemIds: List<String>)

    @Query("DELETE FROM planned_item WHERE itemId IN (:itemIds)")
    suspend fun deletePlannings(itemIds: List<String>)
}

/** A planned item and the catalog item it is. */
data class PlannedItemRef(val id: String, val itemId: String)

/** A catalog item on a day's plan and how that day ended for it (DAY-11). */
data class PlannedDayRow(val itemId: String, val logicalDate: String, val status: PlannedStatus)

/** A planned item with its catalog item. */
data class PlannedItemWithItem(
    @Embedded val planned: PlannedItemEntity,
    @Relation(parentColumn = "itemId", entityColumn = "id")
    val item: ItemEntity,
)

/** Where an item sits on a day plan (PLAN-4). */
data class PlacementRow(
    val plannedItemId: String,
    val logicalDate: String,
    val status: PlannedStatus,
)

/** A catalog item planned on a day, by catalog id (CAT-8). */
data class ItemPlacementRow(
    val itemId: String,
    val logicalDate: String,
    val status: PlannedStatus,
)

@Dao
interface DayDao {
    @Query("SELECT * FROM day_plan WHERE logicalDate = :date")
    suspend fun plan(date: String): DayPlanEntity?

    @Query("SELECT * FROM day_plan WHERE logicalDate = :date")
    fun observePlan(date: String): Flow<DayPlanEntity?>

    @Query("SELECT * FROM day_plan WHERE id = :id")
    suspend fun planById(id: String): DayPlanEntity?

    @Query("SELECT * FROM day_plan WHERE closedAtMillis IS NULL ORDER BY logicalDate")
    suspend fun openPlans(): List<DayPlanEntity>

    @Query("SELECT MAX(logicalDate) FROM day_plan WHERE closedAtMillis IS NOT NULL")
    suspend fun lastClosedDate(): String?

    /** DAY-10: the finished focus entries of the logical days [from]...[to] ("yyyy-MM-dd", both included), oldest first. */
    @Query("SELECT * FROM time_entry WHERE endMillis IS NOT NULL AND logicalDate BETWEEN :from AND :to ORDER BY startMillis")
    suspend fun finishedEntries(from: String, to: String): List<TimeEntryEntity>

    /** DAY-11: every focus entry, the running one included. */
    @Query("SELECT * FROM time_entry")
    suspend fun allEntries(): List<TimeEntryEntity>

    /** DAY-11: every planned item with its day and how that day ended for it. */
    @Query("SELECT p.itemId, d.logicalDate, p.status FROM planned_item p JOIN day_plan d ON d.id = p.dayPlanId")
    suspend fun plannedDays(): List<PlannedDayRow>

    /** DAY-10: which catalog item each planned item is. */
    @Query("SELECT id, itemId FROM planned_item")
    suspend fun plannedItemRefs(): List<PlannedItemRef>

    /**
     * PLAN-12: the time tracked on [itemId] on each of the latest [limit] days it was ticked done
     * with a minute or more tracked, latest first, in milliseconds. Finished entries only.
     */
    @Query(
        """
        SELECT SUM(t.endMillis - t.startMillis) AS tracked FROM planned_item p
        JOIN day_plan d ON d.id = p.dayPlanId
        JOIN time_entry t ON t.plannedItemId = p.id AND t.kind = 'PLANNED' AND t.endMillis IS NOT NULL
        WHERE p.itemId = :itemId AND p.status = 'DONE'
        GROUP BY p.id HAVING tracked >= 60000
        ORDER BY d.logicalDate DESC LIMIT :limit
        """,
    )
    suspend fun trackedOnDoneDays(itemId: String, limit: Int): List<Long>

    @Query("SELECT logicalDate FROM day_plan WHERE logicalDate < :before ORDER BY logicalDate DESC")
    fun observePastDates(before: String): Flow<List<String>>

    @Upsert
    suspend fun upsertPlan(plan: DayPlanEntity)

    @Transaction
    @Query("SELECT * FROM planned_item WHERE dayPlanId = :planId ORDER BY sortOrder")
    fun observePlanned(planId: String): Flow<List<PlannedItemWithItem>>

    @Transaction
    @Query("SELECT * FROM planned_item WHERE dayPlanId = :planId ORDER BY sortOrder")
    suspend fun planned(planId: String): List<PlannedItemWithItem>

    @Query("SELECT * FROM planned_item WHERE id = :id")
    suspend fun plannedItem(id: String): PlannedItemEntity?

    @Query(
        """
        SELECT p.id AS plannedItemId, d.logicalDate AS logicalDate, p.status AS status
        FROM planned_item p JOIN day_plan d ON d.id = p.dayPlanId
        WHERE p.itemId = :itemId
        """,
    )
    suspend fun placements(itemId: String): List<PlacementRow>

    /** Items on the given plans, for the catalog's "planned today / tomorrow" marks (CAT-8). */
    @Query(
        """
        SELECT p.itemId AS itemId, d.logicalDate AS logicalDate, p.status AS status
        FROM planned_item p JOIN day_plan d ON d.id = p.dayPlanId
        WHERE d.logicalDate IN (:dates)
        """,
    )
    fun observeItemPlacements(dates: List<String>): Flow<List<ItemPlacementRow>>

    @Query("SELECT COALESCE(MAX(sortOrder), -1) FROM planned_item WHERE dayPlanId = :planId")
    suspend fun maxPlannedOrder(planId: String): Int

    @Upsert
    suspend fun upsertPlanned(planned: PlannedItemEntity)

    @Upsert
    suspend fun upsertPlanned(planned: List<PlannedItemEntity>)

    @Query("DELETE FROM planned_item WHERE id = :id")
    suspend fun deletePlanned(id: String)

    @Query("SELECT * FROM time_entry WHERE logicalDate = :date ORDER BY startMillis")
    fun observeEntries(date: String): Flow<List<TimeEntryEntity>>

    @Query("SELECT * FROM time_entry WHERE logicalDate = :date ORDER BY startMillis")
    suspend fun entries(date: String): List<TimeEntryEntity>

    @Query("SELECT * FROM time_entry WHERE id = :id")
    suspend fun entry(id: String): TimeEntryEntity?

    @Query("SELECT * FROM time_entry WHERE endMillis IS NULL")
    suspend fun runningEntries(): List<TimeEntryEntity>

    @Query("SELECT * FROM time_entry WHERE plannedItemId = :plannedItemId")
    suspend fun entriesOf(plannedItemId: String): List<TimeEntryEntity>

    /** Focus entries that intersect [startMillis, endMillis); running ones count as open-ended. */
    @Query("SELECT * FROM time_entry WHERE startMillis < :endMillis AND (endMillis IS NULL OR endMillis > :startMillis)")
    suspend fun entriesIntersecting(startMillis: Long, endMillis: Long): List<TimeEntryEntity>

    @Upsert
    suspend fun upsertEntry(entry: TimeEntryEntity)

    @Query("DELETE FROM time_entry WHERE id = :id")
    suspend fun deleteEntry(id: String)

    @Query("UPDATE time_entry SET interruptedEntryId = NULL WHERE interruptedEntryId = :id")
    suspend fun clearInterruptedLinks(id: String)

    /** The interruptions that paused entry [id]. */
    @Query("SELECT * FROM time_entry WHERE interruptedEntryId = :id")
    suspend fun interruptionsOf(id: String): List<TimeEntryEntity>

    @Query(
        """
        SELECT r.* FROM background_run r JOIN planned_item p ON p.id = r.plannedItemId
        WHERE p.dayPlanId = :planId ORDER BY r.startMillis
        """,
    )
    fun observeRuns(planId: String): Flow<List<BackgroundRunEntity>>

    @Query(
        """
        SELECT r.* FROM background_run r JOIN planned_item p ON p.id = r.plannedItemId
        WHERE p.dayPlanId = :planId ORDER BY r.startMillis
        """,
    )
    suspend fun runs(planId: String): List<BackgroundRunEntity>

    @Query("SELECT * FROM background_run WHERE id = :id")
    suspend fun run(id: String): BackgroundRunEntity?

    @Upsert
    suspend fun upsertRun(run: BackgroundRunEntity)

    @Query("DELETE FROM background_run WHERE plannedItemId = :plannedItemId")
    suspend fun deleteRunsOf(plannedItemId: String)
}
