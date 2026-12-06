package io.github.vlukyanets.lemonflow.data

import androidx.room.withTransaction
import io.github.vlukyanets.lemonflow.data.db.BackgroundRunEntity
import io.github.vlukyanets.lemonflow.data.db.DayPlanEntity
import io.github.vlukyanets.lemonflow.data.db.DayTemplateEntity
import io.github.vlukyanets.lemonflow.data.db.DayTemplateItemEntity
import io.github.vlukyanets.lemonflow.data.db.DayTemplateSummary
import io.github.vlukyanets.lemonflow.data.db.TemplateItemWithTitle
import io.github.vlukyanets.lemonflow.data.db.TimeEntryEntity
import io.github.vlukyanets.lemonflow.data.db.ItemEntity
import io.github.vlukyanets.lemonflow.data.db.LemonFlowDatabase
import io.github.vlukyanets.lemonflow.data.db.PlannedDayRow
import io.github.vlukyanets.lemonflow.data.db.PlannedItemEntity
import io.github.vlukyanets.lemonflow.data.db.PlannedItemWithItem
import io.github.vlukyanets.lemonflow.domain.model.EntryKind
import io.github.vlukyanets.lemonflow.domain.model.ItemKind
import io.github.vlukyanets.lemonflow.domain.model.ItemState
import io.github.vlukyanets.lemonflow.domain.model.Measure
import io.github.vlukyanets.lemonflow.domain.model.PlannedItemId
import io.github.vlukyanets.lemonflow.domain.model.PlannedStatus
import io.github.vlukyanets.lemonflow.domain.model.ProjectId
import io.github.vlukyanets.lemonflow.domain.model.BackgroundRunId
import io.github.vlukyanets.lemonflow.domain.model.TimeEntryId
import io.github.vlukyanets.lemonflow.domain.plan.AddOutcome
import io.github.vlukyanets.lemonflow.domain.plan.DayClose
import io.github.vlukyanets.lemonflow.domain.plan.Estimates
import io.github.vlukyanets.lemonflow.domain.plan.Placement
import io.github.vlukyanets.lemonflow.domain.plan.PlannedItemSnapshot
import io.github.vlukyanets.lemonflow.domain.plan.PlanningRules
import io.github.vlukyanets.lemonflow.domain.time.DayBoundaries
import io.github.vlukyanets.lemonflow.domain.tracking.BackgroundRun
import io.github.vlukyanets.lemonflow.domain.plan.TimeWindow
import io.github.vlukyanets.lemonflow.domain.tracking.EntryValidation
import io.github.vlukyanets.lemonflow.domain.tracking.TimeEntry
import io.github.vlukyanets.lemonflow.domain.tracking.TimeEntryRules
import io.github.vlukyanets.lemonflow.domain.tracking.Tracker
import io.github.vlukyanets.lemonflow.domain.tracking.TrackingChange
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.util.UUID

/** Everything one day shows. [plan] is null until something is planned on that day. */
data class DayData(
    val date: LocalDate,
    val plan: DayPlanEntity?,
    /** The plan's boundaries, or those a plan created now would get. */
    val boundaries: DayBoundaries,
    /** Planned items in the owner's order. */
    val rows: List<PlannedItemWithItem>,
    /** Focus entries that start on this logical day (TRK-11). */
    val entries: List<TimeEntry>,
    val runs: List<BackgroundRun>,
) {
    val isClosed: Boolean get() = plan?.closedAtMillis != null
}

/**
 * Rows as they were before a command (remove, done, delete entry), for one-tap undo:
 * [DayRepository.undo] writes them back in this order (catalog items, planned items, entries, runs).
 */
class UndoSnapshot(
    val items: List<ItemEntity> = emptyList(),
    val planned: List<PlannedItemEntity> = emptyList(),
    val entries: List<TimeEntryEntity> = emptyList(),
    val runs: List<BackgroundRunEntity> = emptyList(),
    /** Planned items the command created (a move to tomorrow); undo deletes them first. */
    val createdPlanned: List<String> = emptyList(),
)

/** DAY-11: every focus entry, which catalog item each planned item is, and every item's planned days. */
class WorkLog(val entries: List<TimeEntryEntity>, val itemOfPlanned: Map<String, String>, val planned: List<PlannedDayRow>)

/** Result of adding or editing an entry by hand (TRK-8...TRK-10). */
sealed interface EntrySaveResult {
    data object Saved : EntrySaveResult
    data class Invalid(val reason: EntryValidation) : EntrySaveResult

    /** A planned item's entry must start within that item's day. */
    data object OutsideDay : EntrySaveResult
}

/**
 * Day plans, tracking and day close, persisted in one transaction per command. The rules
 * live in `:domain`; this class loads their inputs and writes their results.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DayRepository(
    private val db: suspend () -> LemonFlowDatabase,
    private val settings: SettingsRepository,
    private val clock: Clock,
    private val newId: () -> UUID = UUID::randomUUID,
) {
    private val tracker = Tracker { TimeEntryId(newId()) }

    private fun now(): Instant = clock.instant()

    // Reading

    fun observeDay(date: LocalDate): Flow<DayData> = flow {
        val dao = db().dayDao()
        val key = date.toString()
        // A write to another day's plan touches the table; only a change to this one restarts the rest.
        val content = dao.observePlan(key).distinctUntilChanged().flatMapLatest { plan ->
            if (plan == null) {
                combine(dao.observeEntries(key), settings.observe()) { entries, s ->
                    DayData(date, null, s.boundariesForNewPlan(), emptyList(), entries.map { it.toDomain() }, emptyList())
                }
            } else {
                combine(dao.observePlanned(plan.id), dao.observeEntries(key), dao.observeRuns(plan.id)) { rows, entries, runs ->
                    DayData(date, plan, plan.boundaries(), rows, entries.map { it.toDomain() }, runs.map { it.toDomain() })
                }
            }
        }
        emitAll(content)
    }.retryReads()

    /** CAT-8: catalog item id -> the given dates it is planned on. */
    fun observeItemPlacements(dates: List<LocalDate>): Flow<Map<String, Set<LocalDate>>> = flow {
        emitAll(
            db().dayDao().observeItemPlacements(dates.map { it.toString() }).map { rows ->
                rows.groupBy({ it.itemId }, { LocalDate.parse(it.logicalDate) }).mapValues { it.value.toSet() }
            },
        )
    }.retryReads()

    fun observePastDates(today: LocalDate): Flow<List<LocalDate>> = flow {
        emitAll(db().dayDao().observePastDates(today.toString()).map { dates -> dates.map(LocalDate::parse) })
    }.retryReads()

    /** PLAN-12: the minutes to offer in place of [current] for [itemId], from the days it was done; null for none. */
    /** DAY-11: everything the history search totals, read at once. */
    suspend fun workLog(): WorkLog {
        val database = db()
        return database.withTransaction {
            val dao = database.dayDao()
            WorkLog(dao.allEntries(), dao.plannedItemRefs().associate { it.id to it.itemId }, dao.plannedDays())
        }
    }

    suspend fun suggestedMinutes(itemId: String, current: Int?): Int? =
        Estimates.suggestedMinutes(current, db().dayDao().trackedOnDoneDays(itemId, Estimates.SAMPLES).map { Duration.ofMillis(it) })

    /**
     * DAY-5: closes every plan whose close has passed, cuts a running entry left over from a
     * past day, and returns today's logical date. Safe to call any number of times.
     */
    suspend fun refresh(): LocalDate {
        val database = db()
        val now = now()
        val closed = mutableListOf<LocalDate>()
        val today = database.withTransaction {
            closed.clear()
            for (plan in database.dayDao().openPlans()) {
                val close = plan.boundaries().closeOf(plan.date())
                if (now >= close) {
                    closePlan(database, plan, close, now)
                    closed += plan.date()
                }
            }
            cutStaleRunningEntry(database, now)
            today(database, now)
        }
        // Once the close is in: only the latest day, when several closed while the app slept.
        closed.maxOrNull()?.let { date -> onDayClosed?.invoke(date) }
        return today
    }

    /** DAY-9: told the date of a day once it has closed, for its summary. */
    @Volatile
    var onDayClosed: ((LocalDate) -> Unit)? = null

    /**
     * The open plan that has begun, else the date the current settings give. Never a closed
     * day: with the close moved later (or a flight west) after a day closed, the settings would
     * name that day again, and its items, timers and reminders would go nowhere.
     */
    private suspend fun today(database: LemonFlowDatabase, now: Instant): LocalDate {
        val dao = database.dayDao()
        val open = dao.openPlans().filter { now >= it.boundaries().openOf(it.date()) }
        val date = open.maxOfOrNull { it.date() } ?: settings.get().boundariesForNewPlan().dateOf(now)
        val closed = dao.lastClosedDate()?.let(LocalDate::parse)
        return if (closed != null && date <= closed) closed.plusDays(1) else date
    }

    private suspend fun closePlan(database: LemonFlowDatabase, plan: DayPlanEntity, close: Instant, now: Instant) {
        val dayDao = database.dayDao()
        val catalogDao = database.catalogDao()
        val rows = dayDao.planned(plan.id)
        val result = DayClose.close(
            close = close,
            items = rows.map { PlannedItemSnapshot(plannedItemId(it.planned.id), itemId(it.item.id), it.item.kind, it.planned.status) },
            entries = dayDao.entries(plan.logicalDate).map { it.toDomain() },
            runs = dayDao.runs(plan.id).map { it.toDomain() },
        )
        val returned = result.returned.mapTo(HashSet()) { it.key() }
        dayDao.upsertPlanned(rows.filter { it.planned.id in returned }.map { it.planned.copy(status = PlannedStatus.RETURNED) })
        for (id in result.backToBacklog) {
            val item = catalogDao.item(id.key()) ?: continue
            val elsewhere = dayDao.placements(item.id).any { it.status == PlannedStatus.PLANNED && it.plannedItemId !in returned }
            if (item.state == ItemState.PLANNED && !elsewhere) catalogDao.upsertItem(item.copy(state = ItemState.BACKLOG))
        }
        result.cutEntries.forEach { dayDao.upsertEntry(it.toEntity(plan.date())) }
        result.cutRuns.forEach { dayDao.upsertRun(it.toEntity()) }
        dayDao.upsertPlan(plan.copy(closedAtMillis = now.toEpochMilli()))
    }

    /** DAY-4 for entries on a day without a plan (unplanned work only). */
    private suspend fun cutStaleRunningEntry(database: LemonFlowDatabase, now: Instant) {
        val dao = database.dayDao()
        for (entry in dao.runningEntries()) {
            val date = LocalDate.parse(entry.logicalDate)
            val boundaries = dao.plan(entry.logicalDate)?.boundaries() ?: settings.get().boundariesForNewPlan()
            val close = boundaries.closeOf(date)
            if (now >= close) dao.upsertEntry(entry.copy(endMillis = maxOf(entry.startMillis, close.toEpochMilli())))
        }
    }

    // Planning (PLAN-1...PLAN-6)

    private suspend fun ensurePlan(database: LemonFlowDatabase, date: LocalDate): DayPlanEntity {
        val dao = database.dayDao()
        dao.plan(date.toString())?.let { plan ->
            // A closed day takes nothing more: it would never be closed again.
            check(plan.closedAtMillis == null) { "The day is closed" }
            return plan
        }
        val s = settings.get()
        val plan = DayPlanEntity(
            id = newId().toString(),
            logicalDate = date.toString(),
            zoneId = ZoneId.systemDefault().id,
            dayStart = s.dayStart.toString(),
            closeTime = s.closeTime.toString(),
            closedAtMillis = null,
        )
        dao.upsertPlan(plan)
        return plan
    }

    /** PLAN-1/PLAN-4: puts a catalog item at the end of [date]'s plan, or moves it there. */
    suspend fun addItem(itemId: String, date: LocalDate): AddOutcome = addItemUndoable(itemId, date).first

    /**
     * [addItem], with the undo of it when the item was on [date] already and went on it once more
     * (PLAN-4, PLAN-9): a second tap in the sheet is easily made by mistake.
     */
    suspend fun addItemUndoable(itemId: String, date: LocalDate): Pair<AddOutcome, UndoSnapshot?> {
        val today = refresh()
        val database = db()
        return database.withTransaction {
            val dayDao = database.dayDao()
            val catalogDao = database.catalogDao()
            val item = catalogDao.item(itemId) ?: return@withTransaction AddOutcome.Refused(AddOutcome.Reason.ARCHIVED) to null
            val outcome = checkAdd(database, item, date, today)
            var undo: UndoSnapshot? = null
            when (outcome) {
                AddOutcome.Add -> {
                    val again = dayDao.placements(item.id).any { LocalDate.parse(it.logicalDate) == date }
                    val id = insertPlanned(database, item, date, from = null)
                    if (again) undo = UndoSnapshot(items = listOf(item), createdPlanned = listOf(id))
                }
                is AddOutcome.MoveFrom -> {
                    val old = dayDao.plannedItem(outcome.plannedItem.key())
                    if (old != null) removePlanned(database, old, item)
                    insertPlanned(database, item, date, from = old)
                }
                else -> Unit
            }
            outcome to undo
        }
    }

    /**
     * PLAN-4: the item of [plannedItemId] once more at the end of its day, with that copy's minutes
     * and buffers but no fixed time (the other copy keeps it). Null when it can't be (a one-off
     * item, a closed day, an archived item); otherwise the undo of it (PLAN-9).
     */
    suspend fun addAgain(plannedItemId: PlannedItemId): UndoSnapshot? {
        val today = refresh()
        val database = db()
        return database.withTransaction {
            val dao = database.dayDao()
            val planned = dao.plannedItem(plannedItemId.key()) ?: return@withTransaction null
            requireOpen(database, planned)
            val item = database.catalogDao().item(planned.itemId) ?: return@withTransaction null
            val date = dao.planById(planned.dayPlanId)?.let { LocalDate.parse(it.logicalDate) } ?: return@withTransaction null
            if (!PlanningRules.repeatsInDay(item.kind) || checkAdd(database, item, date, today) != AddOutcome.Add) return@withTransaction null
            val id = insertPlanned(database, item, date, from = planned.copy(fixedTime = null, fixedEndTime = null))
            UndoSnapshot(items = listOf(item), createdPlanned = listOf(id))
        }
    }

    private suspend fun checkAdd(database: LemonFlowDatabase, item: ItemEntity, date: LocalDate, today: LocalDate): AddOutcome {
        val catalogDao = database.catalogDao()
        // CAT-7: an archived project hides its whole subtree from planning.
        var project = catalogDao.project(item.projectId)
        while (project != null) {
            if (project.archived) return AddOutcome.Refused(AddOutcome.Reason.ARCHIVED)
            project = project.parentProjectId?.let { catalogDao.project(it) }
        }
        val placements = database.dayDao().placements(item.id).map {
            Placement(plannedItemId(it.plannedItemId), LocalDate.parse(it.logicalDate), it.status)
        }
        return PlanningRules.checkAdd(item.kind, item.state, date, today, placements)
    }

    // Day templates (PLAN-13)

    fun observeTemplates(): Flow<List<DayTemplateSummary>> = flow { emitAll(db().templateDao().observeTemplates()) }

    /** Keeps [date]'s plan, in its order and with each item's settings for that day, as [name]. */
    suspend fun saveTemplate(name: String, date: LocalDate): Boolean {
        val items = dayAsTemplate(date).map { it.row }
        if (items.isEmpty()) return false
        val database = db()
        database.withTransaction {
            val id = newId().toString()
            database.templateDao().upsertTemplate(DayTemplateEntity(id, name, now().toEpochMilli()))
            database.templateDao().insertItems(items.mapIndexed { index, row -> row.copy(templateId = id, sortOrder = index) })
        }
        return true
    }

    /** [date]'s plan as template items (with no template yet), in its order. */
    suspend fun dayAsTemplate(date: LocalDate): List<TemplateItemWithTitle> {
        val dao = db().dayDao()
        val plan = dao.plan(date.toString()) ?: return emptyList()
        return dao.planned(plan.id).mapIndexed { index, row ->
            val p = row.planned
            TemplateItemWithTitle(
                DayTemplateItemEntity("", p.itemId, index, p.plannedMinutes, p.bufferBeforeMinutes, p.bufferAfterMinutes, p.fixedTime, p.fixedEndTime),
                row.item.title,
            )
        }
    }

    suspend fun templateItems(templateId: String): List<TemplateItemWithTitle> = db().templateDao().itemsWithTitles(templateId)

    /** Writes an edited template: its name, and [items] in this order. */
    suspend fun updateTemplate(templateId: String, name: String, items: List<DayTemplateItemEntity>) {
        val database = db()
        database.withTransaction {
            val dao = database.templateDao()
            dao.rename(templateId, name)
            dao.deleteItems(templateId)
            // An item deleted from the catalog while the editor was open is left out.
            val existing = items.filter { database.catalogDao().item(it.itemId) != null }
            dao.insertItems(existing.mapIndexed { index, row -> row.copy(templateId = templateId, sortOrder = index) })
        }
    }

    /**
     * Adds a template's items to the end of [date]'s plan with the settings they had, in one
     * command. Items already on the day, done, archived or deleted are left out, and so is a
     * one-off planned on another day: a template doesn't take it from there. An item the template
     * holds more than once (PLAN-4) is added as many times as the day lacks: applying a template
     * twice adds nothing the second time. Returns null when it added nothing.
     */
    suspend fun applyTemplate(templateId: String, date: LocalDate): UndoSnapshot? {
        val today = refresh()
        val database = db()
        return database.withTransaction {
            val rows = database.templateDao().items(templateId)
            val catalogDao = database.catalogDao()
            val onDay = database.dayDao().plan(date.toString())
                ?.let { plan -> database.dayDao().planned(plan.id).groupingBy { it.planned.itemId }.eachCount() }
                .orEmpty()
                .toMutableMap()
            val before = mutableListOf<ItemEntity>()
            val created = mutableListOf<String>()
            for (row in rows) {
                val item = catalogDao.item(row.itemId) ?: continue
                // This copy of the item is on the day already.
                val there = onDay[item.id] ?: 0
                if (there > 0) {
                    onDay[item.id] = there - 1
                    continue
                }
                if (checkAdd(database, item, date, today) != AddOutcome.Add) continue
                before += item
                val template = PlannedItemEntity(
                    id = "",
                    dayPlanId = "",
                    itemId = item.id,
                    sortOrder = 0,
                    plannedMinutes = row.plannedMinutes.takeIf { item.measure == Measure.DURATION },
                    bufferBeforeMinutes = row.bufferBeforeMinutes,
                    bufferAfterMinutes = row.bufferAfterMinutes,
                    status = PlannedStatus.PLANNED,
                    fixedTime = row.fixedTime,
                    fixedEndTime = row.fixedEndTime.takeIf { item.measure == Measure.DURATION },
                )
                created += insertPlanned(database, item, date, from = template)
            }
            UndoSnapshot(items = before, createdPlanned = created).takeIf { created.isNotEmpty() }
        }
    }

    suspend fun deleteTemplate(templateId: String) = db().templateDao().delete(templateId)

    /** Returns the new planned item's id. */
    private suspend fun insertPlanned(database: LemonFlowDatabase, item: ItemEntity, date: LocalDate, from: PlannedItemEntity?): String {
        val plan = ensurePlan(database, date)
        val dao = database.dayDao()
        val id = newId().toString()
        dao.upsertPlanned(
            PlannedItemEntity(
                id = id,
                dayPlanId = plan.id,
                itemId = item.id,
                sortOrder = dao.maxPlannedOrder(plan.id) + 1,
                // A move keeps the day's own choices, including "no estimate" and "no fixed time".
                plannedMinutes = if (from != null) from.plannedMinutes else item.defaultMinutes.takeIf { item.measure == Measure.DURATION },
                bufferBeforeMinutes = from?.bufferBeforeMinutes ?: item.bufferBeforeMinutes,
                bufferAfterMinutes = from?.bufferAfterMinutes ?: item.bufferAfterMinutes,
                status = PlannedStatus.PLANNED,
                fixedTime = if (from != null) from.fixedTime else item.fixedTime,
                fixedEndTime = if (from != null) from.fixedEndTime else item.fixedEndTime.takeIf { item.measure == Measure.DURATION },
            ),
        )
        if (item.kind == ItemKind.ONE_OFF) database.catalogDao().upsertItem(item.copy(state = ItemState.PLANNED))
        return id
    }

    /**
     * PLAN-10: moves today's items that don't fit before close to tomorrow, keeping each one's
     * per-day settings. A one-off item already on tomorrow stays where it is; a recurring or an
     * occasional one may be there twice (PLAN-4).
     */
    suspend fun moveToTomorrow(ids: List<PlannedItemId>): UndoSnapshot? {
        val today = refresh()
        val tomorrow = today.plusDays(1)
        val database = db()
        return database.withTransaction {
            val dao = database.dayDao()
            val moved = mutableListOf<UndoSnapshot>()
            val created = mutableListOf<String>()
            for (id in ids) {
                val planned = dao.plannedItem(id.key()) ?: continue
                val item = database.catalogDao().item(planned.itemId) ?: continue
                if (!PlanningRules.repeatsInDay(item.kind) && dao.placements(item.id).any { LocalDate.parse(it.logicalDate) == tomorrow }) continue
                requireOpen(database, planned)
                moved += snapshotOf(database, planned, item)
                removePlanned(database, planned, item)
                created += insertPlanned(database, item, tomorrow, from = planned)
            }
            if (moved.isEmpty()) return@withTransaction null
            UndoSnapshot(
                items = moved.flatMap { it.items },
                planned = moved.flatMap { it.planned },
                entries = moved.flatMap { it.entries },
                runs = moved.flatMap { it.runs },
                createdPlanned = created,
            )
        }
    }

    /** PLAN-2: takes a planned item off its day. */
    suspend fun remove(plannedItemId: PlannedItemId): UndoSnapshot? {
        refresh()
        val database = db()
        return database.withTransaction {
            val planned = database.dayDao().plannedItem(plannedItemId.key()) ?: return@withTransaction null
            requireOpen(database, planned)
            val item = database.catalogDao().item(planned.itemId) ?: return@withTransaction null
            val snapshot = snapshotOf(database, planned, item)
            removePlanned(database, planned, item)
            if (item.kind == ItemKind.ONE_OFF && item.state == ItemState.PLANNED) {
                database.catalogDao().upsertItem(item.copy(state = ItemState.BACKLOG))
            }
            snapshot
        }
    }

    /** A planned item with its catalog item, entries and runs, as they are now. */
    private suspend fun snapshotOf(database: LemonFlowDatabase, planned: PlannedItemEntity, item: ItemEntity): UndoSnapshot {
        val dao = database.dayDao()
        return UndoSnapshot(
            items = listOf(item),
            planned = listOf(planned),
            entries = dao.entriesOf(planned.id),
            runs = dao.runs(planned.dayPlanId).filter { it.plannedItemId == planned.id },
        )
    }

    /**
     * Writes [snapshot]'s rows back as they were before the command that made it. A timer the
     * snapshot had running comes back stopped now if another one has started since (one runs at a time).
     *
     * The plan may have changed since: rows the command created go the way a removal goes (time
     * tracked on them stays as unplanned work), and when a one-off item is on the day again (added
     * anew, moved back) the snapshot's row takes over that row's id, keeping its entries: a day
     * holds a one-off item once. A recurring or occasional item may be on a day more than once
     * (PLAN-4), so its row simply comes back beside the others.
     *
     * Returns false, changing nothing, when a day the snapshot's planned items were or went on
     * has closed since: day close has settled it (DAY-4). Of the catalog items only the state
     * comes back; a rename or an archive made since stays.
     */
    suspend fun undo(snapshot: UndoSnapshot): Boolean {
        refresh()
        val database = db()
        return database.withTransaction {
            val dao = database.dayDao()
            val catalogDao = database.catalogDao()
            val plans = snapshot.planned.map { it.dayPlanId } + snapshot.createdPlanned.mapNotNull { dao.plannedItem(it)?.dayPlanId }
            if (plans.any { dao.planById(it)?.closedAtMillis != null }) return@withTransaction false
            val now = now().toEpochMilli()
            val snapshotIds = snapshot.entries.mapTo(HashSet()) { it.id }
            val otherRunning = dao.runningEntries().any { it.id !in snapshotIds }
            for (id in snapshot.createdPlanned) {
                val created = dao.plannedItem(id) ?: continue
                val item = catalogDao.item(created.itemId) ?: continue
                removePlanned(database, created, item)
            }
            for (old in snapshot.items) {
                val current = catalogDao.item(old.id) ?: continue
                if (current.state != old.state && current.state != ItemState.ARCHIVED) catalogDao.upsertItem(current.copy(state = old.state))
            }
            val ids = HashMap<String, String>()
            for (old in snapshot.planned) {
                val date = dao.planById(old.dayPlanId)?.logicalDate
                val repeats = catalogDao.item(old.itemId)?.let { PlanningRules.repeatsInDay(it.kind) } ?: false
                val twin = if (repeats) null else dao.placements(old.itemId).firstOrNull { it.logicalDate == date && it.plannedItemId != old.id }
                val id = twin?.plannedItemId ?: old.id
                ids[old.id] = id
                dao.upsertPlanned(old.copy(id = id))
            }
            snapshot.entries.forEach { snap ->
                val entry = snap.copy(plannedItemId = snap.plannedItemId?.let { ids[it] ?: it })
                dao.upsertEntry(if (entry.endMillis == null && otherRunning) entry.copy(endMillis = maxOf(entry.startMillis, now)) else entry)
            }
            snapshot.runs.forEach { dao.upsertRun(it.copy(plannedItemId = ids[it.plannedItemId] ?: it.plannedItemId)) }
            true
        }
    }

    /** PLAN-6: tracked time stays as unplanned work under the item's title and project. */
    private suspend fun removePlanned(database: LemonFlowDatabase, planned: PlannedItemEntity, item: ItemEntity) {
        val dao = database.dayDao()
        val now = now().toEpochMilli()
        for (entry in dao.entriesOf(planned.id)) {
            dao.upsertEntry(
                entry.copy(
                    kind = EntryKind.UNPLANNED,
                    plannedItemId = null,
                    title = item.title,
                    projectId = item.projectId,
                    endMillis = entry.endMillis ?: maxOf(entry.startMillis, now),
                ),
            )
        }
        dao.deleteRunsOf(planned.id)
        dao.deletePlanned(planned.id)
    }

    /** PLAN-2: writes the owner's order; [order] lists every planned item of the plan. */
    suspend fun reorder(order: List<PlannedItemId>) {
        val database = db()
        database.withTransaction {
            val dao = database.dayDao()
            val updated = order.mapIndexedNotNull { index, id -> dao.plannedItem(id.key())?.copy(sortOrder = index) }
            dao.upsertPlanned(updated)
        }
    }

    /** PLAN-2: moves a planned item to the other of today / tomorrow, at its end. */
    suspend fun moveToDay(plannedItemId: PlannedItemId, date: LocalDate): AddOutcome {
        val today = refresh()
        if (date != today && date != today.plusDays(1)) return AddOutcome.Refused(AddOutcome.Reason.NOT_TODAY_OR_TOMORROW)
        val database = db()
        return database.withTransaction {
            val dao = database.dayDao()
            // Read here: a removal at the same moment must not see the item put back.
            val planned = dao.plannedItem(plannedItemId.key()) ?: return@withTransaction AddOutcome.AlreadyOnDay
            val item = database.catalogDao().item(planned.itemId) ?: return@withTransaction AddOutcome.AlreadyOnDay
            if (!PlanningRules.repeatsInDay(item.kind) && dao.placements(item.id).any { LocalDate.parse(it.logicalDate) == date }) {
                return@withTransaction AddOutcome.AlreadyOnDay
            }
            requireOpen(database, planned)
            removePlanned(database, planned, item)
            insertPlanned(database, item, date, from = planned)
            AddOutcome.MoveFrom(plannedItemId(planned.id), date)
        }
    }

    /**
     * PLAN-3: this day's estimate, buffers and from/to times (FIX-1, FIX-7), without touching the
     * catalog item. With both times the estimate is the window's length.
     */
    suspend fun updatePlanned(plannedItemId: PlannedItemId, minutes: Int?, bufferBefore: Int, bufferAfter: Int, from: LocalTime?, to: LocalTime?) =
        changePlanned(plannedItemId) { planned ->
            val window = if (from != null && to != null) TimeWindow.minutes(from, to) else null
            planned.copy(
                plannedMinutes = (window ?: minutes)?.coerceAtLeast(0),
                bufferBeforeMinutes = bufferBefore.coerceAtLeast(0),
                bufferAfterMinutes = bufferAfter.coerceAtLeast(0),
                fixedTime = from?.let(::clockText),
                fixedEndTime = to?.let(::clockText),
            )
        }

    /**
     * Reads, changes and writes a planned item in one transaction: a notification's Done landing
     * between the read and the write would otherwise be overwritten with the old status.
     */
    private suspend fun changePlanned(plannedItemId: PlannedItemId, change: (PlannedItemEntity) -> PlannedItemEntity) {
        val database = db()
        database.withTransaction {
            val dao = database.dayDao()
            val planned = dao.plannedItem(plannedItemId.key()) ?: return@withTransaction
            dao.upsertPlanned(change(planned))
        }
    }

    /**
     * FIX-1, FIX-7: this day's from/to times alone (checklist and background items have no other
     * per-day fields); [to] only for a timed item, whose estimate then follows the window.
     */
    suspend fun setFixedTimes(plannedItemId: PlannedItemId, from: LocalTime?, to: LocalTime?) =
        changePlanned(plannedItemId) { planned ->
            val window = if (from != null && to != null) TimeWindow.minutes(from, to) else null
            planned.copy(
                fixedTime = from?.let(::clockText),
                fixedEndTime = to?.let(::clockText),
                plannedMinutes = window ?: planned.plannedMinutes,
            )
        }

    private fun clockText(time: LocalTime): String = time.withSecond(0).withNano(0).toString()

    /** TRK-3/TRK-5: ticks an item done (stopping its timer) or reopens it. */
    suspend fun setDone(plannedItemId: PlannedItemId, done: Boolean): UndoSnapshot? {
        val today = refresh()
        val database = db()
        return database.withTransaction {
            val dao = database.dayDao()
            val planned = dao.plannedItem(plannedItemId.key()) ?: return@withTransaction null
            requireOpen(database, planned)
            val snapshot = database.catalogDao().item(planned.itemId)?.let { snapshotOf(database, planned, it) }
            if (done) {
                applyChange(database, tracker.done(todayEntries(database, today), plannedItemId, now()), today)
                dao.runs(planned.dayPlanId)
                    .filter { it.plannedItemId == planned.id && it.endMillis == null }
                    .forEach { dao.upsertRun(it.copy(endMillis = now().toEpochMilli())) }
            }
            dao.upsertPlanned(planned.copy(status = if (done) PlannedStatus.DONE else PlannedStatus.PLANNED))
            val item = database.catalogDao().item(planned.itemId)
            if (item != null && item.kind == ItemKind.ONE_OFF && item.state != ItemState.ARCHIVED) {
                database.catalogDao().upsertItem(item.copy(state = if (done) ItemState.DONE else ItemState.PLANNED))
            }
            snapshot
        }
    }

    private suspend fun requireOpen(database: LemonFlowDatabase, planned: PlannedItemEntity) {
        val plan = database.dayDao().planById(planned.dayPlanId)
        check(plan != null && plan.closedAtMillis == null) { "The day is closed" }
    }

    // Tracking (TRK-1...TRK-7)

    private suspend fun todayEntries(database: LemonFlowDatabase, today: LocalDate): List<TimeEntry> =
        database.dayDao().entries(today.toString()).map { it.toDomain() }

    private suspend fun applyChange(database: LemonFlowDatabase, change: TrackingChange, today: LocalDate) {
        val dao = database.dayDao()
        change.stopped?.let { stopped ->
            val existing = dao.entry(stopped.id.key())
            dao.upsertEntry(stopped.toEntity(existing?.logicalDate?.let(LocalDate::parse) ?: today))
        }
        change.started?.let { dao.upsertEntry(it.toEntity(today)) }
    }

    private suspend fun <T> track(block: (entries: List<TimeEntry>, now: Instant) -> Pair<TrackingChange, T>): T {
        val today = refresh()
        val database = db()
        return database.withTransaction {
            val (change, result) = block(todayEntries(database, today), now())
            applyChange(database, change, today)
            result
        }
    }

    /** TRK-1/TRK-2: starts or resumes a planned item on today's plan. */
    suspend fun start(plannedItemId: PlannedItemId) {
        val today = refresh()
        val database = db()
        // One transaction: reopening and starting the timer can't interleave with another write.
        database.withTransaction {
            val dao = database.dayDao()
            val planned = dao.plannedItem(plannedItemId.key()) ?: return@withTransaction
            val plan = dao.planById(planned.dayPlanId)
            check(plan?.date() == today && plan.closedAtMillis == null) { "Only today's items can be tracked" }
            if (planned.status != PlannedStatus.PLANNED) {
                dao.upsertPlanned(planned.copy(status = PlannedStatus.PLANNED))
                // Reopened like an unticked item: a one-off goes back to planned, so day close can return it.
                val item = database.catalogDao().item(planned.itemId)
                if (item != null && item.kind == ItemKind.ONE_OFF && item.state == ItemState.DONE) {
                    database.catalogDao().upsertItem(item.copy(state = ItemState.PLANNED))
                }
            }
            applyChange(database, tracker.start(todayEntries(database, today), plannedItemId, now()), today)
        }
    }

    suspend fun pause() = track { entries, now -> tracker.pause(entries, now) to Unit }

    /** TRK-6: pauses the running item and starts an interruption. */
    suspend fun interrupt(title: String? = null) = track { entries, now ->
        tracker.interrupt(entries, now, title?.trim()?.ifEmpty { null }) to Unit
    }

    /** TRK-6: ends the interruption; returns the item to offer for one-tap resume. */
    suspend fun endInterruption(): PlannedItemId? = track { entries, now -> tracker.endInterruption(entries, now) }

    /**
     * TRK-7: unplanned work from now, or from an earlier [from] of today (what ran stops there),
     * meant to end at [until] if given. A [from] reaching into other entries, in the future or
     * before the day opened is refused, changing nothing.
     */
    suspend fun startUnplanned(title: String?, projectId: ProjectId?, from: Instant? = null, until: Instant? = null): EntrySaveResult {
        val today = refresh()
        val database = db()
        return database.withTransaction {
            val now = now()
            val entries = todayEntries(database, today)
            if (from != null) {
                val boundaries = database.dayDao().plan(today.toString())?.boundaries() ?: settings.get().boundariesForNewPlan()
                if (from < boundaries.openOf(today)) return@withTransaction EntrySaveResult.OutsideDay
                val validation = TimeEntryRules.validateStart(from, entries, now)
                if (validation != EntryValidation.Ok) return@withTransaction EntrySaveResult.Invalid(validation)
            }
            val change = tracker.startUnplanned(entries, now, title?.trim()?.ifEmpty { null }, projectId, from ?: now, until)
            applyChange(database, change, today)
            EntrySaveResult.Saved
        }
    }

    /** TRK-6: an interruption's title can be added later; also renames unplanned work. */
    suspend fun retitle(entryId: TimeEntryId, title: String?) {
        val database = db()
        database.withTransaction {
            val dao = database.dayDao()
            val entry = dao.entry(entryId.key()) ?: return@withTransaction
            dao.upsertEntry(entry.copy(title = title?.trim()?.ifEmpty { null }))
        }
    }

    // Manual entries (TRK-8...TRK-10, DAY-8)

    /**
     * Adds ([entryId] null) or edits a finished entry. The logical date is the day it starts
     * in (TRK-11); an entry for a planned item must start on that item's day.
     */
    suspend fun saveEntry(
        entryId: TimeEntryId?,
        kind: EntryKind,
        plannedItemId: PlannedItemId?,
        title: String?,
        projectId: ProjectId?,
        start: Instant,
        end: Instant,
    ): EntrySaveResult {
        refresh()
        val database = db()
        return database.withTransaction {
            val dao = database.dayDao()
            val existing = entryId?.let { dao.entry(it.key()) }
            val candidate = TimeEntry(
                id = entryId ?: TimeEntryId(newId()),
                kind = kind,
                start = start,
                end = end,
                plannedItemId = plannedItemId,
                title = title?.trim()?.ifEmpty { null },
                projectId = projectId,
                interruptedEntryId = existing?.interruptedEntryId?.takeIf { kind == EntryKind.INTERRUPTION }?.let { TimeEntryId(uuid(it)) },
            )
            val others = dao.entriesIntersecting(start.toEpochMilli(), end.toEpochMilli()).map { it.toDomain() }
            val validation = TimeEntryRules.validate(candidate, others, now())
            if (validation != EntryValidation.Ok) return@withTransaction EntrySaveResult.Invalid(validation)

            val date = if (plannedItemId != null) {
                val planned = dao.plannedItem(plannedItemId.key()) ?: return@withTransaction EntrySaveResult.OutsideDay
                val plan = dao.planById(planned.dayPlanId) ?: return@withTransaction EntrySaveResult.OutsideDay
                if (plan.boundaries().dateOf(start) != plan.date()) return@withTransaction EntrySaveResult.OutsideDay
                plan.date()
            } else {
                logicalDateOf(database, start)
            }
            dao.upsertEntry(candidate.toEntity(date))
            EntrySaveResult.Saved
        }
    }

    private suspend fun logicalDateOf(database: LemonFlowDatabase, instant: Instant): LocalDate {
        val guess = settings.get().boundariesForNewPlan().dateOf(instant)
        return database.dayDao().plan(guess.toString())?.boundaries()?.dateOf(instant) ?: guess
    }

    suspend fun deleteEntry(entryId: TimeEntryId): UndoSnapshot? {
        val database = db()
        return database.withTransaction {
            val dao = database.dayDao()
            val entry = dao.entry(entryId.key()) ?: return@withTransaction null
            // The entry first, so the interruptions' links to it can be restored after it.
            val snapshot = UndoSnapshot(entries = listOf(entry) + dao.interruptionsOf(entry.id))
            dao.clearInterruptedLinks(entry.id)
            dao.deleteEntry(entry.id)
            snapshot
        }
    }

    // Background runs (BG-3...BG-6)

    /** BG-3: starts a run for its planned duration; the focus timer keeps running. */
    suspend fun startRun(plannedItemId: PlannedItemId) {
        val today = refresh()
        val database = db()
        database.withTransaction {
            val dao = database.dayDao()
            val planned = dao.plannedItem(plannedItemId.key()) ?: return@withTransaction
            val plan = dao.planById(planned.dayPlanId)
            check(plan?.date() == today && plan.closedAtMillis == null) { "Only today's items can run" }
            val item = database.catalogDao().item(planned.itemId) ?: return@withTransaction
            val minutes = (planned.plannedMinutes ?: item.defaultMinutes ?: 0).toLong()
            dao.upsertRun(BackgroundRun.start(BackgroundRunId(newId()), plannedItemId, now(), Duration.ofMinutes(minutes)).toEntity())
        }
    }

    /** BG-6: the owner ticks a run done. */
    suspend fun finishRun(runId: BackgroundRunId) {
        val database = db()
        database.withTransaction {
            val dao = database.dayDao()
            val run = dao.run(runId.key()) ?: return@withTransaction
            if (run.endMillis == null) dao.upsertRun(run.copy(endMillis = maxOf(run.startMillis, now().toEpochMilli())))
        }
    }
}
