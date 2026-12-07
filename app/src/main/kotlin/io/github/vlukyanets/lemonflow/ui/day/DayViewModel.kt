package io.github.vlukyanets.lemonflow.ui.day

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import io.github.vlukyanets.lemonflow.AppContainer
import io.github.vlukyanets.lemonflow.data.Catalog
import io.github.vlukyanets.lemonflow.data.DayData
import io.github.vlukyanets.lemonflow.data.EntrySaveResult
import io.github.vlukyanets.lemonflow.data.UndoSnapshot
import io.github.vlukyanets.lemonflow.domain.model.ProjectId
import io.github.vlukyanets.lemonflow.data.db.DayTemplateSummary
import io.github.vlukyanets.lemonflow.data.db.ItemEntity
import io.github.vlukyanets.lemonflow.data.db.PlannedItemWithItem
import io.github.vlukyanets.lemonflow.data.db.TemplateItemWithTitle
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.github.vlukyanets.lemonflow.data.key
import io.github.vlukyanets.lemonflow.data.plannedItemId
import io.github.vlukyanets.lemonflow.data.recurrence
import io.github.vlukyanets.lemonflow.data.fixedTime
import io.github.vlukyanets.lemonflow.data.fixedEndTime
import io.github.vlukyanets.lemonflow.data.planRows
import io.github.vlukyanets.lemonflow.domain.catalog.Due
import io.github.vlukyanets.lemonflow.domain.plan.PlanningRules
import io.github.vlukyanets.lemonflow.domain.day.DaySchedule
import io.github.vlukyanets.lemonflow.domain.model.Attention
import io.github.vlukyanets.lemonflow.domain.model.BackgroundRunId
import io.github.vlukyanets.lemonflow.domain.model.EntryKind
import io.github.vlukyanets.lemonflow.domain.model.ItemKind
import io.github.vlukyanets.lemonflow.domain.model.Measure
import io.github.vlukyanets.lemonflow.data.AttachmentOwner
import io.github.vlukyanets.lemonflow.domain.catalog.SharedDraft
import io.github.vlukyanets.lemonflow.domain.model.PlannedItemId
import io.github.vlukyanets.lemonflow.domain.model.PlannedStatus
import io.github.vlukyanets.lemonflow.domain.model.TimeEntryId
import io.github.vlukyanets.lemonflow.domain.plan.AddOutcome
import io.github.vlukyanets.lemonflow.domain.schedule.FocusState
import io.github.vlukyanets.lemonflow.domain.schedule.OverflowEntry
import io.github.vlukyanets.lemonflow.domain.schedule.Slot
import io.github.vlukyanets.lemonflow.domain.tracking.BackgroundRun
import io.github.vlukyanets.lemonflow.domain.tracking.FocusStates
import io.github.vlukyanets.lemonflow.domain.tracking.TimeEntry
import io.github.vlukyanets.lemonflow.domain.tracking.trackedByItem
import io.github.vlukyanets.lemonflow.domain.day.DaySummary
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectIndexed
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime

enum class DayChoice { TODAY, TOMORROW }

data class TimedRowUi(
    val id: PlannedItemId,
    /** The catalog item, for its attachments. */
    val itemId: String,
    val title: String,
    val path: String,
    val plannedMinutes: Int?,
    val tracked: Duration,
    val status: PlannedStatus,
    val bufferBefore: Int,
    val bufferAfter: Int,
    /** FIX-1: this day's fixed start; such a row has no drag handle (FIX-4). */
    val fixedTime: LocalTime?,
    /** FIX-7: this day's "to" time; alone, the time it should be done by. */
    val fixedEndTime: LocalTime? = null,
    /** FIX-7: how far past [fixedEndTime] the schedule ends it; zero when it makes it. */
    val missesBy: Duration = Duration.ZERO,
    /** In time order; more than one when the item is split around a fixed one (FIX-3). */
    val slots: List<Slot>,
    val overflow: OverflowEntry?,
    /** The first overflowing item: the day-close line is drawn above it (PLAN-7). */
    val firstOverflow: Boolean,
    val usedUp: Boolean,
    val running: Boolean,
)

data class CheckRowUi(
    val id: PlannedItemId,
    val itemId: String,
    val title: String,
    val path: String,
    val done: Boolean,
    val fixedTime: LocalTime? = null,
    val lateBy: Duration = Duration.ZERO,
)

data class BackgroundRowUi(
    val id: PlannedItemId,
    val itemId: String,
    val title: String,
    val path: String,
    val minutes: Int?,
    val done: Boolean,
    /** The latest run of this item today, if any. */
    val run: BackgroundRun?,
    /** FIX-1: when it should be started; late once that passed without a run. */
    val fixedTime: LocalTime? = null,
    val lateBy: Duration = Duration.ZERO,
    /** FIX-7: this day's "to" time. */
    val fixedEndTime: LocalTime? = null,
)

data class EntryUi(val entry: TimeEntry, val title: String?, val projectPath: String? = null)

/** Entries newest first, titled by their planned item where they have one. */
fun entryRows(day: DayData, catalog: Catalog, newestFirst: Boolean = true): List<EntryUi> {
    val titles = day.rows.associate { plannedItemId(it.planned.id) to it.item.title }
    val sorted = if (newestFirst) day.entries.sortedByDescending { it.start } else day.entries.sortedBy { it.start }
    return sorted.map { entry ->
        EntryUi(
            entry = entry,
            title = entry.plannedItemId?.let(titles::get) ?: entry.title,
            projectPath = entry.projectId?.let { catalog.pathText(it.key()) }?.ifEmpty { null },
        )
    }
}

sealed interface FocusUi {
    /** Nothing runs; [resume] is the item to offer for one-tap resume (TRK-2, TRK-6). */
    data class Idle(val resume: PlannedItemId?, val resumeTitle: String?) : FocusUi
    data class RunningItem(val id: PlannedItemId, val title: String, val since: Instant, val tracked: Duration, val planned: Int?) : FocusUi
    data class Interruption(val entry: TimeEntry, val pausedTitle: String?) : FocusUi
    data class Unplanned(val entry: TimeEntry) : FocusUi
}

data class DayUiState(
    val today: LocalDate,
    val choice: DayChoice,
    val date: LocalDate,
    val closed: Boolean,
    val now: Instant,
    val close: Instant,
    val closeTime: LocalTime,
    val timed: List<TimedRowUi>,
    val checklist: List<CheckRowUi>,
    val background: List<BackgroundRowUi>,
    val entries: List<EntryUi>,
    /** Null on tomorrow's plan: only today is tracked. */
    val focus: FocusUi?,
    val overflowAmount: Duration,
    /** PLAN-11: every stretch until close that nothing takes. */
    val freeTime: Duration,
    /** PLAN-11: when the last timed item ends; null with nothing left or when the plan overflows. */
    val endsAt: Instant? = null,
    val endsApproximate: Boolean = true,
    val entryDay: EntryDay,
    /** PLAN-11, the summary line: items on the day, how many are done, focus time tracked, timed minutes planned. */
    val itemCount: Int = 0,
    val doneCount: Int = 0,
    val trackedTotal: Duration = Duration.ZERO,
    val plannedTotal: Duration = Duration.ZERO,
    /** PLAN-4: the catalog items on the day that may go on it once more (recurring, occasional). */
    val repeatable: Set<String> = emptySet(),
    /** REM-6: the planned items that ring an alarm at their fixed time. */
    val alarms: Set<PlannedItemId> = emptySet(),
) {
    val isToday: Boolean get() = choice == DayChoice.TODAY
}

/** A catalog item as the add-sheet shows it (PLAN-1, PLAN-5, CAT-8, CAT-9). */
data class SheetItem(
    val item: ItemEntity,
    val path: String,
    val due: Boolean,
    /** How many times the item is on the selected day already. */
    val onDay: Int,
) {
    val onSelectedDay: Boolean get() = onDay > 0

    /** PLAN-4: a tap adds it (once more, unless it is a one-off item already on the day). */
    val addable: Boolean get() = onDay == 0 || PlanningRules.repeatsInDay(item.kind)
}

sealed interface DayMessage {
    data class Moved(val date: LocalDate) : DayMessage
    data object AlreadyOnDay : DayMessage
    data object Refused : DayMessage
    data object Failed : DayMessage

    /** Undo came after the day closed: day close has settled it. */
    data object UndoClosed : DayMessage

    /** Shown with an "Undo" action that writes [snapshot] back. */
    data class Undoable(val what: UndoKind, val snapshot: UndoSnapshot) : DayMessage

    data object TemplateSaved : DayMessage

    /** PLAN-13: every item of the template is on the day already, done, archived or deleted. */
    data object TemplateAddedNothing : DayMessage
}

/** PLAN-13: a template being edited: its name and items, written only on Save. */
data class TemplateDraft(val id: String, val name: String, val items: List<TemplateItemWithTitle>)

enum class UndoKind { REMOVED, DONE, ENTRY_DELETED, MOVED_TO_TOMORROW, FROM_TEMPLATE, ADDED_AGAIN }

@OptIn(ExperimentalCoroutinesApi::class)
class DayViewModel(private val app: AppContainer) : ViewModel() {

    private val choice = MutableStateFlow(DayChoice.TODAY)
    private val today = MutableStateFlow<LocalDate?>(null)

    /** A recompute now, after a command (spec: Live schedule, Recompute). */
    private val tick = MutableStateFlow(0L)

    private val messageChannel = Channel<DayMessage>(Channel.BUFFERED)
    val messages: Flow<DayMessage> = messageChannel.receiveAsFlow()

    init {
        // A tap on the sticky notification opens Today, also when Tomorrow was shown; the evening
        // "plan tomorrow" one (PLAN-14) opens Tomorrow, also when this screen is made for it.
        viewModelScope.launch {
            app.openTodayRequests.collectIndexed { index, request ->
                when {
                    request != 0L && app.tomorrowRequests.compareAndSet(request, 0L) -> choice.value = DayChoice.TOMORROW
                    index > 0 -> choice.value = DayChoice.TODAY
                }
            }
        }
    }

    /**
     * Which day is today (one may have closed) and a recompute, at once and then on every
     * minute. Part of [state], so it runs only while the screen is shown: in the background the
     * app does no work of its own.
     */
    private val minutes: Flow<Unit> = flow {
        while (true) {
            runCatching { today.value = app.days.refresh() }
            emit(Unit)
            delay(60_000 - app.clock.millis() % 60_000)
        }
    }

    private val dayFlow: Flow<Pair<DayData, Catalog>> =
        combine(today.filterNotNull(), choice) { t, c -> if (c == DayChoice.TODAY) t else t.plusDays(1) }
            .flatMapLatest { date -> combine(app.days.observeDay(date), app.catalog.observe()) { d, c -> d to c } }

    // The choice is derived from the loaded day, so a switch never shows one day's data under the other's tab.
    val state: StateFlow<DayUiState?> = combine(dayFlow, today.filterNotNull(), tick, minutes) { (day, catalog), t, _, _ ->
        build(day, catalog, t, if (day.date == t) DayChoice.TODAY else DayChoice.TOMORROW, app.clock.instant())
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Catalog items for the add-sheet of the selected day. */
    val sheet: StateFlow<List<SheetItem>> = combine(dayFlow, choice) { (day, catalog), _ ->
        val onDay = day.rows.groupingBy { it.item.id }.eachCount()
        catalog.plannable().map { item ->
            SheetItem(
                item = item,
                path = pathOf(catalog, item.projectId),
                due = Due.isDue(item.kind, item.state, item.recurrence(), item.scheduledDate?.let(LocalDate::parse), day.date),
                onDay = onDay[item.id] ?: 0,
            )
        }.sortedWith(compareByDescending<SheetItem> { it.due }.thenBy { it.path }.thenBy { it.item.title.lowercase() })
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** PLAN-8: recurring items due on the selected day that are not on it yet; never added by themselves. */
    val suggestions: StateFlow<List<SheetItem>> = sheet
        .map { items -> items.filter { it.due && !it.onSelectedDay } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private fun build(day: DayData, catalog: Catalog, today: LocalDate, choice: DayChoice, now: Instant): DayUiState {
        val boundaries = day.boundaries
        val close = boundaries.closeOf(day.date)
        val planRows = day.planRows()
        val schedule = DaySchedule.build(planRows, day.entries, now, boundaries.dayStartOf(day.date), close)
        val slots = schedule.slots.groupBy { it.item }
        val listOrder = DaySchedule.listOrder(planRows, schedule).withIndex().associate { (index, id) -> id to index }
        val overflow = schedule.overflow.associateBy { it.item }
        val firstOverflow = schedule.overflow.firstOrNull()?.item
        val usedUp = schedule.estimateUsedUp.toSet()
        val misses = DaySchedule.deadlineMisses(planRows, schedule, close)
        val tracked = trackedByItem(day.entries, now)
        val focusState = FocusStates.of(day.entries) { id ->
            Duration.ofMinutes(day.rows.firstOrNull { it.planned.id == id.key() }?.planned?.bufferAfterMinutes?.toLong() ?: 0)
        }
        val running = (focusState as? FocusState.RunningItem)?.item
        val titles = day.rows.associate { plannedItemId(it.planned.id) to it.item.title }

        fun PlannedItemWithItem.id() = plannedItemId(planned.id)
        fun PlannedItemWithItem.path() = pathOf(catalog, item.projectId)

        // FIX-4: fixed items sit where their time falls; flexible ones keep the owner's order.
        val timedRows = day.rows.filter { it.item.measure == Measure.DURATION && it.item.attention == Attention.FOCUS }
            .sortedBy { listOrder[it.id()] ?: Int.MAX_VALUE }
        val timed = timedRows.map { row ->
            val id = row.id()
            TimedRowUi(
                id = id,
                itemId = row.item.id,
                title = row.item.title,
                path = row.path(),
                plannedMinutes = row.planned.plannedMinutes,
                tracked = tracked[id] ?: Duration.ZERO,
                status = row.planned.status,
                bufferBefore = row.planned.bufferBeforeMinutes,
                bufferAfter = row.planned.bufferAfterMinutes,
                fixedTime = row.fixedTime(),
                fixedEndTime = row.fixedEndTime(),
                missesBy = misses[id] ?: Duration.ZERO,
                slots = slots[id].orEmpty(),
                overflow = overflow[id],
                firstOverflow = id == firstOverflow,
                usedUp = id in usedUp,
                running = id == running,
            )
        }
        // FIX-1, FIX-5: checklist and background items can have a fixed time too; late once it
        // has passed and the item is neither ticked nor started (only today runs late).
        val fixedStarts = planRows.associate { it.id to it.fixedStart }
        fun lateBy(id: PlannedItemId, open: Boolean): Duration {
            val start = fixedStarts[id] ?: return Duration.ZERO
            return if (open && choice == DayChoice.TODAY && now > start) Duration.between(start, now) else Duration.ZERO
        }
        val checklist = day.rows.filter { it.item.measure == Measure.CHECK }.map {
            val done = it.planned.status == PlannedStatus.DONE
            CheckRowUi(it.id(), it.item.id, it.item.title, it.path(), done, it.fixedTime(), lateBy(it.id(), !done))
        }
        val background = day.rows.filter { it.item.measure == Measure.DURATION && it.item.attention == Attention.BACKGROUND }.map { row ->
            val run = day.runs.filter { it.plannedItemId == row.id() }.maxByOrNull { it.start }
            val done = row.planned.status == PlannedStatus.DONE
            BackgroundRowUi(
                id = row.id(),
                itemId = row.item.id,
                title = row.item.title,
                path = row.path(),
                minutes = row.planned.plannedMinutes,
                done = done,
                run = run,
                fixedTime = row.fixedTime(),
                lateBy = lateBy(row.id(), !done && run == null),
                fixedEndTime = row.fixedEndTime(),
            )
        }

        val isToday = choice == DayChoice.TODAY
        val summary = DaySummary.of(day.rows.map { it.planned.status }, day.entries, now)
        val focus = if (!isToday) null else when (focusState) {
            is FocusState.RunningItem -> {
                val entry = day.entries.first { it.isRunning }
                val row = day.rows.first { it.planned.id == focusState.item.key() }
                FocusUi.RunningItem(focusState.item, row.item.title, entry.start, tracked[focusState.item] ?: Duration.ZERO, row.planned.plannedMinutes)
            }
            is FocusState.RunningOther -> {
                val entry = day.entries.first { it.isRunning }
                if (entry.kind == EntryKind.INTERRUPTION) FocusUi.Interruption(entry, focusState.paused?.let(titles::get))
                else FocusUi.Unplanned(entry)
            }
            is FocusState.Stopped -> {
                val candidate = (focusState.paused ?: focusState.lastItem)?.takeIf { id ->
                    day.rows.any { it.planned.id == id.key() && it.planned.status == PlannedStatus.PLANNED }
                }
                FocusUi.Idle(candidate, candidate?.let(titles::get))
            }
            FocusState.NotStarted -> FocusUi.Idle(null, null)
        }

        return DayUiState(
            today = today,
            choice = choice,
            date = day.date,
            closed = day.isClosed,
            now = now,
            close = close,
            closeTime = boundaries.closeTime,
            timed = timed,
            checklist = checklist,
            background = background,
            entries = entryRows(day, catalog),
            focus = focus,
            overflowAmount = schedule.overflowAmount,
            freeTime = schedule.freeTime,
            endsAt = schedule.endsAt,
            // A fixed item last ends when it ends; anything else moves with the plan.
            endsApproximate = schedule.slots.lastOrNull()?.item?.let { last -> timed.firstOrNull { it.id == last }?.fixedTime == null } ?: true,
            entryDay = entryDay(day, catalog),
            itemCount = summary.items,
            doneCount = summary.done,
            trackedTotal = summary.tracked,
            plannedTotal = Duration.ofMinutes(timed.sumOf { (it.plannedMinutes ?: 0).toLong() }),
            repeatable = day.rows.filter { PlanningRules.repeatsInDay(it.item.kind) }.mapTo(HashSet()) { it.item.id },
            alarms = day.rows.filter { it.item.alarm && it.planned.fixedTime != null }.mapTo(HashSet()) { plannedItemId(it.planned.id) },
        )
    }

    private fun pathOf(catalog: Catalog, projectId: String): String = catalog.pathText(projectId)

    // Commands

    fun select(value: DayChoice) {
        choice.value = value
    }

    private fun run(block: suspend () -> Unit) {
        viewModelScope.launch {
            runCatching { block() }.onFailure { messageChannel.send(DayMessage.Failed) }
            tick.value = app.clock.millis()
        }
    }

    private fun selectedDate(): LocalDate? = today.value?.let { if (choice.value == DayChoice.TODAY) it else it.plusDays(1) }

    fun add(item: ItemEntity) = run {
        val date = selectedDate() ?: return@run
        val (outcome, undo) = app.days.addItemUndoable(item.id, date)
        val message = when (outcome) {
            AddOutcome.Add -> undo?.let { DayMessage.Undoable(UndoKind.ADDED_AGAIN, it) }
            is AddOutcome.MoveFrom -> DayMessage.Moved(date)
            AddOutcome.AlreadyOnDay -> DayMessage.AlreadyOnDay
            is AddOutcome.Refused -> DayMessage.Refused
        }
        message?.let { messageChannel.send(it) }
    }

    /** CAT-11: a new one-off item in "Unsorted", added to the selected day at once. */
    fun quickAdd(title: String, unsortedName: String) = run {
        val date = selectedDate() ?: return@run
        if (title.isBlank()) return@run
        val id = app.catalog.quickItem(title, unsortedName)
        if (app.days.addItem(id, date) is AddOutcome.Refused) messageChannel.send(DayMessage.Refused)
    }

    /**
     * CAT-12: the shared text's item in "Unsorted" with its attachment, added to [day] (null: the
     * catalog only). Tomorrow's plan is shown afterwards, so the new item is in sight.
     */
    fun addShared(title: String, draft: SharedDraft, day: DayChoice?, unsortedName: String) = run {
        if (title.isBlank()) return@run
        val id = app.catalog.quickItem(title, unsortedName)
        draft.attachment?.let { text ->
            val attachment = app.attachments.createText(draft.attachmentTitle, text)
            app.attachments.attach(AttachmentOwner.Item(id), listOf(attachment))
        }
        if (day == null) return@run
        val today = today.value ?: app.days.refresh().also { today.value = it }
        val date = if (day == DayChoice.TODAY) today else today.plusDays(1)
        if (app.days.addItem(id, date) is AddOutcome.Refused) messageChannel.send(DayMessage.Refused)
        choice.value = day
    }

    fun remove(id: PlannedItemId) = run { app.days.remove(id)?.let { offerUndo(UndoKind.REMOVED, it) } }

    /** PLAN-4: the row's item once more on its day, with undo. */
    fun addAgain(id: PlannedItemId) = run {
        val undo = app.days.addAgain(id)
        if (undo != null) offerUndo(UndoKind.ADDED_AGAIN, undo) else messageChannel.send(DayMessage.Refused)
    }

    private suspend fun offerUndo(what: UndoKind, snapshot: UndoSnapshot) = messageChannel.send(DayMessage.Undoable(what, snapshot))

    fun undo(snapshot: UndoSnapshot) = run { if (!app.days.undo(snapshot)) messageChannel.send(DayMessage.UndoClosed) }

    fun reorder(order: List<PlannedItemId>) = run { app.days.reorder(order) }

    /** Keeps the other sections' items in place: only the timed list is reordered by drag. */
    fun moveTo(id: PlannedItemId, top: Boolean) {
        val current = state.value ?: return
        val all = current.timed.map { it.id } + current.background.map { it.id } + current.checklist.map { it.id }
        val rest = all.filter { it != id }
        reorder(if (top) listOf(id) + rest else rest + id)
    }

    fun moveToOtherDay(id: PlannedItemId) = run {
        val t = today.value ?: return@run
        val target = if (choice.value == DayChoice.TODAY) t.plusDays(1) else t
        when (app.days.moveToDay(id, target)) {
            is AddOutcome.MoveFrom -> messageChannel.send(DayMessage.Moved(target))
            AddOutcome.AlreadyOnDay -> messageChannel.send(DayMessage.AlreadyOnDay)
            else -> messageChannel.send(DayMessage.Refused)
        }
    }

    fun updatePlanned(id: PlannedItemId, minutes: Int?, before: Int, after: Int, from: LocalTime?, to: LocalTime?) =
        run { app.days.updatePlanned(id, minutes, before, after, from, to) }

    /** PLAN-10: today's items below the close line go to tomorrow, with undo. */
    fun moveOverflowToTomorrow() = run {
        val current = state.value?.takeIf { it.isToday && !it.closed } ?: return@run
        val ids = current.timed.filter { it.overflow != null }.map { it.id }
        app.days.moveToTomorrow(ids)?.let { offerUndo(UndoKind.MOVED_TO_TOMORROW, it) }
    }

    /** FIX-1/FIX-7 for checklist and background items, this day only; checklist items pass no [to]. */
    fun setFixedTimes(id: PlannedItemId, from: LocalTime?, to: LocalTime?) = run { app.days.setFixedTimes(id, from, to) }

    // Day templates (PLAN-13)

    val templates: StateFlow<List<DayTemplateSummary>> =
        app.days.observeTemplates().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun saveTemplate(name: String) = run {
        val date = state.value?.date ?: return@run
        if (app.days.saveTemplate(name.trim(), date)) messageChannel.send(DayMessage.TemplateSaved)
    }

    fun applyTemplate(id: String) = run {
        val date = state.value?.date ?: return@run
        val undo = app.days.applyTemplate(id, date)
        if (undo != null) offerUndo(UndoKind.FROM_TEMPLATE, undo) else messageChannel.send(DayMessage.TemplateAddedNothing)
    }

    /** The template open in the editor; Compose state, so a typed character reaches its name field at once. */
    var templateDraft by mutableStateOf<TemplateDraft?>(null)
        private set

    fun editTemplate(template: DayTemplateSummary) = run {
        templateDraft = TemplateDraft(template.id, template.name, app.days.templateItems(template.id))
    }

    fun changeDraft(draft: TemplateDraft) {
        if (templateDraft?.id == draft.id) templateDraft = draft
    }

    /** The shown day's plan, as it is now, replaces the draft's items. */
    fun takeDayIntoDraft() = run {
        val date = state.value?.date ?: return@run
        val items = app.days.dayAsTemplate(date)
        templateDraft?.let { templateDraft = it.copy(items = items) }
    }

    fun closeDraft() {
        templateDraft = null
    }

    fun saveDraft() {
        val draft = templateDraft ?: return
        templateDraft = null
        run { app.days.updateTemplate(draft.id, draft.name.trim(), draft.items.map { it.row }) }
    }

    fun deleteDraft() {
        val draft = templateDraft ?: return
        templateDraft = null
        run { app.days.deleteTemplate(draft.id) }
    }

    fun setDone(id: PlannedItemId, done: Boolean) = run {
        val snapshot = app.days.setDone(id, done)
        if (done && snapshot != null) offerUndo(UndoKind.DONE, snapshot)
    }
    fun start(id: PlannedItemId) = run { app.days.start(id) }
    fun pause() = run { app.days.pause() }
    fun interrupt() = run { app.days.interrupt() }
    fun endInterruption() = run { app.days.endInterruption() }
    /** TRK-7: an earlier start [from] and a planned end [until] are optional. */
    suspend fun startUnplanned(title: String, projectId: ProjectId?, from: Instant?, until: Instant?): EntrySaveResult =
        app.days.startUnplanned(title, projectId, from, until).also { tick.value = app.clock.millis() }
    fun startRun(id: PlannedItemId) = run { app.days.startRun(id) }

    /** BG-6: ticking a run done also ticks its item done. */
    fun finishRun(runId: BackgroundRunId?, item: PlannedItemId) = run {
        runId?.let { app.days.finishRun(it) }
        app.days.setDone(item, true)
    }

    fun retitle(id: TimeEntryId, title: String) = run { app.days.retitle(id, title) }
    fun deleteEntry(id: TimeEntryId) = run { app.days.deleteEntry(id)?.let { offerUndo(UndoKind.ENTRY_DELETED, it) } }

    suspend fun saveEntry(id: TimeEntryId?, form: EntryForm): EntrySaveResult =
        app.days.saveEntry(id, form).also { tick.value = app.clock.millis() }
}
