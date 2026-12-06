package io.github.vlukyanets.lemonflow.ui.history

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SelectableDates
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.vlukyanets.lemonflow.ui.aboveIsland
import io.github.vlukyanets.lemonflow.ui.belowContent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.vlukyanets.lemonflow.AppContainer
import io.github.vlukyanets.lemonflow.R
import io.github.vlukyanets.lemonflow.data.EntrySaveResult
import io.github.vlukyanets.lemonflow.data.key
import io.github.vlukyanets.lemonflow.data.plannedItemId
import io.github.vlukyanets.lemonflow.domain.model.Attention
import io.github.vlukyanets.lemonflow.domain.model.Measure
import io.github.vlukyanets.lemonflow.domain.model.PlannedStatus
import io.github.vlukyanets.lemonflow.domain.model.TimeEntryId
import io.github.vlukyanets.lemonflow.domain.tracking.TimeEntry
import io.github.vlukyanets.lemonflow.domain.tracking.trackedByItem
import io.github.vlukyanets.lemonflow.ui.IconAction
import io.github.vlukyanets.lemonflow.ui.appContainer
import io.github.vlukyanets.lemonflow.ui.day.AddEntryButton
import io.github.vlukyanets.lemonflow.ui.day.EntryDay
import io.github.vlukyanets.lemonflow.ui.day.EntryEditorDialog
import io.github.vlukyanets.lemonflow.ui.day.EntryForm
import io.github.vlukyanets.lemonflow.ui.day.EntryText
import io.github.vlukyanets.lemonflow.ui.day.EntryUi
import io.github.vlukyanets.lemonflow.ui.day.SectionHeader
import io.github.vlukyanets.lemonflow.ui.day.entryDay
import io.github.vlukyanets.lemonflow.ui.day.entryRows
import io.github.vlukyanets.lemonflow.ui.day.saveEntry
import io.github.vlukyanets.lemonflow.ui.durationText
import io.github.vlukyanets.lemonflow.ui.minutesText
import io.github.vlukyanets.lemonflow.ui.swipeDays
import io.github.vlukyanets.lemonflow.ui.joinDetails
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.LaunchedEffect
import io.github.vlukyanets.lemonflow.data.UndoSnapshot
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** A planned item of a past day: its status and planned versus tracked time (DAY-7). */
data class HistoryRow(
    /** The planned item's id: a stable list key. */
    val id: String,
    val title: String,
    val path: String,
    val status: PlannedStatus,
    val check: Boolean,
    val plannedMinutes: Int?,
    /** Null for checklist and background items, which are not tracked. */
    val tracked: Duration?,
)

data class HistoryUi(
    val date: LocalDate,
    val today: LocalDate,
    val plan: List<HistoryRow>,
    val checklist: List<HistoryRow>,
    val entries: List<EntryUi>,
    val entryDay: EntryDay,
    val now: Instant,
)

class HistoryViewModel(private val app: AppContainer, val date: LocalDate) : ViewModel() {

    private val today = MutableStateFlow<LocalDate?>(null)

    private val _failed = Channel<Unit>(Channel.CONFLATED)

    /** A command failed; the screen says so instead of the app ending. */
    val failed: Flow<Unit> = _failed.receiveAsFlow()

    private fun run(block: suspend () -> Unit) {
        viewModelScope.launch { runCatching { block() }.onFailure { _failed.trySend(Unit) } }
    }

    init {
        run { today.value = app.days.refresh() }
    }

    val state: StateFlow<HistoryUi?> = combine(app.days.observeDay(date), app.catalog.observe(), today.filterNotNull()) { day, catalog, t ->
        val now = app.clock.instant()
        val tracked = trackedByItem(day.entries, now)
        val rows = day.rows.map { row ->
            val check = row.item.measure == Measure.CHECK
            HistoryRow(
                id = row.planned.id,
                title = row.item.title,
                path = catalog.pathText(row.item.projectId),
                status = row.planned.status,
                check = check,
                plannedMinutes = row.planned.plannedMinutes,
                tracked = if (check || row.item.attention == Attention.BACKGROUND) null else tracked[plannedItemId(row.planned.id)] ?: Duration.ZERO,
            )
        }
        HistoryUi(
            date = date,
            today = t,
            plan = rows.filter { !it.check },
            checklist = rows.filter { it.check },
            entries = entryRows(day, catalog, newestFirst = false),
            entryDay = entryDay(day, catalog),
            now = now,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    suspend fun saveEntry(id: TimeEntryId?, form: EntryForm): EntrySaveResult = app.days.saveEntry(id, form)

    private val undoChannel = Channel<UndoSnapshot>(Channel.BUFFERED)

    /** Deleted entries, each offered for one-tap undo like on the day screen (PLAN-9). */
    val undoable: Flow<UndoSnapshot> = undoChannel.receiveAsFlow()

    fun deleteEntry(id: TimeEntryId) = run { app.days.deleteEntry(id)?.let { undoChannel.send(it) } }

    /** An entry alone: nothing for day close to have settled, so it always comes back. */
    fun undo(snapshot: UndoSnapshot) = run { app.days.undo(snapshot) }
}

/**
 * A past day, read-only except for its time entries (DAY-7, DAY-8). [onOpenDate] replaces this
 * screen with another past day; moving on to today calls [onOpenToday] instead, which returns
 * to the day screen from the later side, unlike [onBack].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(
    date: LocalDate,
    onOpenDate: (LocalDate) -> Unit,
    onOpenToday: () -> Unit,
    onOpenSearch: () -> Unit,
    tabs: @Composable () -> Unit,
) {
    val container = appContainer()
    val vm: HistoryViewModel = viewModel(key = "history:$date") { HistoryViewModel(container, date) }
    val state by vm.state.collectAsStateWithLifecycle()
    var picking by rememberSaveable { mutableStateOf(false) }
    val title = date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
    val snackbar = remember { SnackbarHostState() }
    val deletedText = stringResource(R.string.message_entry_deleted)
    val undoLabel = stringResource(R.string.undo)
    val failedText = stringResource(R.string.message_failed)
    LaunchedEffect(vm) { vm.failed.collect { snackbar.showSnackbar(failedText) } }
    LaunchedEffect(vm) {
        vm.undoable.collect { snapshot ->
            snackbar.currentSnackbarData?.dismiss()
            launch {
                if (snackbar.showSnackbar(deletedText, actionLabel = undoLabel, duration = SnackbarDuration.Short) == SnackbarResult.ActionPerformed) {
                    vm.undo(snapshot)
                }
            }
        }
    }

    fun open(target: LocalDate) {
        val today = state?.today ?: return
        if (target >= today) onOpenToday() else onOpenDate(target)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title) },
                actions = {
                    IconAction(R.drawable.ic_search, stringResource(R.string.history_search), onOpenSearch)
                    IconAction(R.drawable.ic_chevron_left, stringResource(R.string.previous_day), { open(date.minusDays(1)) })
                    IconAction(R.drawable.ic_calendar_month, stringResource(R.string.pick_date), { picking = true })
                    IconAction(R.drawable.ic_chevron_right, stringResource(R.string.next_day), { open(date.plusDays(1)) })
                },
            )
        },
        bottomBar = tabs,
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        val current = state
        if (current == null) {
            Box(Modifier.fillMaxSize().padding(padding))
        } else {
            HistoryContent(
                state = current,
                vm = vm,
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding.aboveIsland())
                    .swipeDays(onEarlier = { open(date.minusDays(1)) }, onLater = { open(date.plusDays(1)) }),
                bottom = padding.belowContent(),
            )
        }
    }

    val today = state?.today
    if (picking && today != null) {
        val pickerState = rememberDatePickerState(
            initialSelectedDateMillis = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
            selectableDates = remember(today) {
                object : SelectableDates {
                    override fun isSelectableDate(utcTimeMillis: Long): Boolean =
                        Instant.ofEpochMilli(utcTimeMillis).atZone(ZoneOffset.UTC).toLocalDate() < today

                    override fun isSelectableYear(year: Int): Boolean = year <= today.year
                }
            },
        )
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton(onClick = {
                    picking = false
                    pickerState.selectedDateMillis
                        ?.let { Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() }
                        ?.takeIf { it != date }
                        ?.let(::open)
                }) { Text(stringResource(R.string.ok)) }
            },
            dismissButton = { TextButton(onClick = { picking = false }) { Text(stringResource(R.string.cancel)) } },
        ) {
            DatePicker(state = pickerState)
        }
    }
}

@Composable
private fun HistoryContent(state: HistoryUi, vm: HistoryViewModel, modifier: Modifier, bottom: Dp) {
    var addingEntry by rememberSaveable { mutableStateOf(false) }
    // An id, so an open dialog survives rotation; the entry is looked up in the current state.
    var editingEntryId by rememberSaveable { mutableStateOf<String?>(null) }
    val editingEntry = editingEntryId?.let { id -> state.entries.firstOrNull { it.entry.id.key() == id }?.entry }

    LazyColumn(modifier, contentPadding = PaddingValues(bottom = bottom)) {
        item(key = "hint") {
            Text(
                stringResource(if (state.plan.isEmpty() && state.checklist.isEmpty() && state.entries.isEmpty()) R.string.history_empty else R.string.history_hint),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
        if (state.plan.isNotEmpty()) {
            item(key = "plan-header") { SectionHeader(stringResource(R.string.section_plan)) }
            items(state.plan, key = { it.id }) { HistoryPlanRow(it) }
        }
        if (state.checklist.isNotEmpty()) {
            item(key = "check-header") { SectionHeader(stringResource(R.string.section_checklist)) }
            items(state.checklist, key = { it.id }) { HistoryPlanRow(it) }
        }
        item(key = "entries-header") { AddEntryButton { addingEntry = true } }
        items(state.entries, key = { it.entry.id.key() }) { entry ->
            EntryText(
                entry,
                Modifier
                    .fillMaxWidth()
                    .clickable(enabled = !entry.entry.isRunning) { editingEntryId = entry.entry.id.key() }
                    .padding(horizontal = 16.dp, vertical = 6.dp),
            )
        }
    }

    if (addingEntry || editingEntry != null) {
        val entry = editingEntry
        EntryEditorDialog(
            day = state.entryDay,
            entry = entry,
            now = state.now,
            onSave = { form -> vm.saveEntry(entry?.id, form) },
            onDelete = entry?.let { { vm.deleteEntry(it.id) } },
            onDismiss = { addingEntry = false; editingEntryId = null },
        )
    }
}

@Composable
private fun HistoryPlanRow(row: HistoryRow) {
    val done = row.status == PlannedStatus.DONE
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Text(
            row.title,
            style = MaterialTheme.typography.bodyLarge,
            textDecoration = if (done) TextDecoration.LineThrough else null,
        )
        if (row.path.isNotEmpty()) {
            Text(row.path, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val status = when (row.status) {
            PlannedStatus.DONE -> stringResource(R.string.done)
            PlannedStatus.RETURNED -> stringResource(R.string.returned)
            PlannedStatus.PLANNED -> stringResource(R.string.not_done)
        }
        val time = when {
            row.tracked == null -> null
            row.plannedMinutes != null -> stringResource(R.string.tracked_of, row.tracked.toMinutes(), minutesText(row.plannedMinutes.toLong()))
            else -> durationText(row.tracked)
        }
        Text(
            listOfNotNull(status, time).joinDetails(),
            style = MaterialTheme.typography.bodySmall,
            // "Returned" is a status, not an error: neutral, as on the day screen.
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
