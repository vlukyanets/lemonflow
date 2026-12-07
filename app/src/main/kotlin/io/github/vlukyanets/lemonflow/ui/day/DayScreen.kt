package io.github.vlukyanets.lemonflow.ui.day

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.vlukyanets.lemonflow.R
import io.github.vlukyanets.lemonflow.data.key
import io.github.vlukyanets.lemonflow.domain.model.EntryKind
import io.github.vlukyanets.lemonflow.domain.model.PlannedItemId
import io.github.vlukyanets.lemonflow.domain.model.PlannedStatus
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import io.github.vlukyanets.lemonflow.data.EntrySaveResult
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import io.github.vlukyanets.lemonflow.ui.ChoiceRow
import io.github.vlukyanets.lemonflow.ui.IconAction
import io.github.vlukyanets.lemonflow.ui.lock.LockNowAction
import io.github.vlukyanets.lemonflow.ui.lock.isAppCovered
import io.github.vlukyanets.lemonflow.ui.TabularFigures
import io.github.vlukyanets.lemonflow.ui.belowContent
import io.github.vlukyanets.lemonflow.ui.liveDuration
import io.github.vlukyanets.lemonflow.ui.stopwatchText
import io.github.vlukyanets.lemonflow.domain.plan.TimeWindow
import io.github.vlukyanets.lemonflow.ui.TimeWindowFields
import androidx.compose.material3.SnackbarDuration
import kotlinx.coroutines.launch
import androidx.compose.material3.SnackbarResult
import io.github.vlukyanets.lemonflow.domain.model.Measure
import androidx.compose.ui.draw.alpha
import io.github.vlukyanets.lemonflow.ui.MinutesField
import io.github.vlukyanets.lemonflow.ui.EstimateHint
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import java.time.LocalTime
import io.github.vlukyanets.lemonflow.ui.TextInputDialog
import io.github.vlukyanets.lemonflow.ui.appContainer
import io.github.vlukyanets.lemonflow.ui.durationText
import io.github.vlukyanets.lemonflow.ui.minutesText
import io.github.vlukyanets.lemonflow.ui.swipeDays
import io.github.vlukyanets.lemonflow.ui.timeText
import io.github.vlukyanets.lemonflow.ui.timeRangeText
import io.github.vlukyanets.lemonflow.ui.joinDetails
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf
import io.github.vlukyanets.lemonflow.ui.attach.AttachmentMark
import io.github.vlukyanets.lemonflow.data.AttachmentMarks
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private fun timedKey(id: PlannedItemId) = "timed:${id.key()}"

/**
 * The whole timed order after a drag of the open rows: done ones, shown under Done, keep their
 * places among them, so unticking one puts it back where it was.
 */
private fun timedOrder(open: List<TimedRowUi>, all: List<TimedRowUi>): List<PlannedItemId> {
    val done = all.filter { it.status == PlannedStatus.DONE }
    if (open.size + done.size != all.size) return open.map { it.id } + done.map { it.id }
    val moved = open.iterator()
    return all.map { if (it.status == PlannedStatus.DONE) it.id else moved.next().id }
}

/** Opens a catalog item's attachments; given by [DayScreen] to the rows' menus. */
private val LocalOpenAttachments = staticCompositionLocalOf<(String) -> Unit> { {} }

/** Which catalog items have attachments, their own or a project's, for the rows' paperclip marks. */
private val LocalAttachmentMarks = compositionLocalOf { AttachmentMarks(emptySet(), emptySet()) }

@Composable
fun DayScreen(
    onOpenCatalog: () -> Unit,
    onOpenHistory: (LocalDate) -> Unit,
    onOpenSearch: () -> Unit,
    onOpenAttachments: (itemId: String) -> Unit,
    tabs: @Composable () -> Unit,
) {
    val container = appContainer()
    val marks by remember { container.attachments.observeMarks() }.collectAsStateWithLifecycle(null)
    CompositionLocalProvider(
        LocalOpenAttachments provides onOpenAttachments,
        LocalAttachmentMarks provides (marks ?: AttachmentMarks(emptySet(), emptySet())),
    ) {
        DayScreen(onOpenCatalog, onOpenHistory, onOpenSearch, tabs)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DayScreen(onOpenCatalog: () -> Unit, onOpenHistory: (LocalDate) -> Unit, onOpenSearch: () -> Unit, tabs: @Composable () -> Unit) {
    val container = appContainer()
    val vm: DayViewModel = viewModel { DayViewModel(container) }
    val state by vm.state.collectAsStateWithLifecycle()
    val sheetItems by vm.sheet.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    var showSheet by rememberSaveable { mutableStateOf(false) }
    var dayMenu by remember { mutableStateOf(false) }
    var savingTemplate by rememberSaveable { mutableStateOf(false) }
    var showTemplates by rememberSaveable { mutableStateOf(false) }
    val templates by vm.templates.collectAsStateWithLifecycle()

    val movedText = stringResource(R.string.message_moved)
    val alreadyText = stringResource(R.string.message_already_on_day)
    val refusedText = stringResource(R.string.message_refused)
    val failedText = stringResource(R.string.message_failed)
    val undoClosedText = stringResource(R.string.message_undo_closed)
    val undoTexts = mapOf(
        UndoKind.REMOVED to stringResource(R.string.message_removed),
        UndoKind.DONE to stringResource(R.string.message_done),
        UndoKind.ENTRY_DELETED to stringResource(R.string.message_entry_deleted),
        UndoKind.MOVED_TO_TOMORROW to stringResource(R.string.message_moved_tomorrow),
        UndoKind.FROM_TEMPLATE to stringResource(R.string.message_template_applied),
        UndoKind.ADDED_AGAIN to stringResource(R.string.message_added_again),
    )
    val templateSavedText = stringResource(R.string.message_template_saved)
    val templateNothingText = stringResource(R.string.message_template_nothing)
    val undoLabel = stringResource(R.string.undo)
    LaunchedEffect(vm) {
        vm.messages.collect { message ->
            if (message is DayMessage.Undoable) {
                // Shown from its own coroutine, so a newer message can dismiss it and take its place.
                snackbar.currentSnackbarData?.dismiss()
                launch {
                    val result = snackbar.showSnackbar(undoTexts.getValue(message.what), actionLabel = undoLabel, duration = SnackbarDuration.Short)
                    if (result == SnackbarResult.ActionPerformed) vm.undo(message.snapshot)
                }
                return@collect
            }
            val text = when (message) {
                is DayMessage.Moved -> movedText.format(message.date.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)))
                DayMessage.AlreadyOnDay -> alreadyText
                DayMessage.Refused -> refusedText
                DayMessage.Failed -> failedText
                DayMessage.UndoClosed -> undoClosedText
                DayMessage.TemplateSaved -> templateSavedText
                DayMessage.TemplateAddedNothing -> templateNothingText
                is DayMessage.Undoable -> return@collect
            }
            snackbar.showSnackbar(text)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.app_name)) },
                actions = {
                    IconAction(R.drawable.ic_search, stringResource(R.string.search), onOpenSearch)
                    LockNowAction()
                    if (state?.closed == false) {
                        IconAction(R.drawable.ic_add, stringResource(R.string.add_to_day), { showSheet = true })
                        // The Box anchors the menu to the ⋮ button; straight in the actions row it
                        // opened under the + button.
                        Box {
                            IconAction(R.drawable.ic_more_vert, stringResource(R.string.more), { dayMenu = true })
                            DropdownMenu(expanded = dayMenu, onDismissRequest = { dayMenu = false }) {
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.template_save)) },
                                    enabled = (state?.itemCount ?: 0) > 0,
                                    onClick = { dayMenu = false; savingTemplate = true },
                                )
                                DropdownMenuItem(
                                    text = { Text(stringResource(R.string.template_apply)) },
                                    onClick = { dayMenu = false; showTemplates = true },
                                )
                            }
                        }
                    }
                },
            )
        },
        bottomBar = tabs,
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        val layoutDirection = LocalLayoutDirection.current
        val current = state
        if (current == null) {
            Box(Modifier.fillMaxSize().padding(padding))
        } else {
            DayContent(
                state = current,
                vm = vm,
                // All four sides (a side navigation bar or cutout in landscape); the bottom one
                // includes the tab island, which the list scrolls on under.
                padding = PaddingValues(
                    start = padding.calculateStartPadding(layoutDirection),
                    top = padding.calculateTopPadding(),
                    end = padding.calculateEndPadding(layoutDirection),
                    bottom = padding.belowContent(),
                ),
                onOpenHistory = onOpenHistory,
            )
        }
    }

    // A day that has closed meanwhile takes no template.
    if (state?.closed == false) {
        if (savingTemplate) {
            TextInputDialog(
                title = stringResource(R.string.template_save),
                initial = "",
                label = stringResource(R.string.name),
                confirm = stringResource(R.string.save),
                onConfirm = { name -> vm.saveTemplate(name); savingTemplate = false },
                onDismiss = { savingTemplate = false },
            )
        }
        if (showTemplates) {
            TemplatesDialog(
                templates = templates,
                onApply = { id -> vm.applyTemplate(id); showTemplates = false },
                onEdit = vm::editTemplate,
                onDismiss = { showTemplates = false },
            )
        }
        vm.templateDraft?.let { draft ->
            TemplateEditorDialog(
                draft = draft,
                dayHasItems = (state?.itemCount ?: 0) > 0,
                onChange = vm::changeDraft,
                onTakeDay = vm::takeDayIntoDraft,
                onSave = vm::saveDraft,
                onDelete = vm::deleteDraft,
                onDismiss = vm::closeDraft,
            )
        }
    }

    // The "Quick add" launcher shortcut: the sheet opens on Today with the keyboard up. The handled
    // request is saved, so recreating the activity doesn't open the sheet again. While App lock
    // covers the app it waits for the unlock: a sheet opened now would be a window above the cover.
    val covered = isAppCovered()
    val quickAddRequest by container.quickAddRequests.collectAsStateWithLifecycle()
    var handledQuickAdd by rememberSaveable { mutableLongStateOf(0L) }
    var focusSearch by remember { mutableStateOf(false) }
    LaunchedEffect(quickAddRequest, covered) {
        if (!covered && quickAddRequest != 0L && quickAddRequest != handledQuickAdd) {
            handledQuickAdd = quickAddRequest
            focusSearch = true
            showSheet = true
        }
    }

    if (showSheet) {
        val unsortedName = stringResource(R.string.unsorted_name)
        AddSheet(
            items = sheetItems,
            onAdd = vm::add,
            onCreate = { vm.quickAdd(it, unsortedName) },
            onDismiss = { showSheet = false; focusSearch = false },
            onOpenCatalog = { showSheet = false; onOpenCatalog() },
            focusSearch = focusSearch,
        )
    }

    // CAT-12: a share from another app waits in the container until its form is saved or dismissed.
    // Held back while App lock covers the app: a dialog window made after the cover would sit above it.
    val shared by container.sharedDrafts.collectAsStateWithLifecycle()
    shared?.takeIf { !covered }?.let { draft ->
        val unsortedName = stringResource(R.string.unsorted_name)
        ShareDialog(
            draft = draft,
            onAdd = { title, day ->
                container.sharedDrafts.value = null
                vm.addShared(title, draft, day, unsortedName)
            },
            onDismiss = { container.sharedDrafts.value = null },
        )
    }
}

@Composable
private fun DayContent(state: DayUiState, vm: DayViewModel, padding: PaddingValues, onOpenHistory: (LocalDate) -> Unit) {
    val listState = rememberLazyListState()
    val suggestions by vm.suggestions.collectAsStateWithLifecycle()
    // The order being dragged, with the rows it was made from. Shown while dragging, and after
    // the drop until the day's rows move on (the new order read back); worked out as the list
    // is drawn, so another day's rows (Today/Tomorrow) never show for a frame.
    var dragged by remember { mutableStateOf<Pair<List<TimedRowUi>, List<TimedRowUi>>?>(null) }
    var dragging by remember { mutableStateOf(false) }
    // Only the open rows drag: done ones show under Done at the bottom.
    fun shown() = dragged?.takeIf { dragging || it.first === state.timed }?.second
        ?: state.timed.filter { it.status != PlannedStatus.DONE }
    val timed = shown()
    val background = state.background.filter { !it.done }
    val checklist = state.checklist.filter { !it.done }
    val doneTimed = state.timed.filter { it.status == PlannedStatus.DONE }
    val doneBackground = state.background.filter { it.done }
    val doneChecklist = state.checklist.filter { it.done }
    val reorderState = rememberReorderableLazyListState(listState) { from, to ->
        // Read afresh: two moves can come before the list is drawn again.
        val current = shown()
        val fromIndex = current.indexOfFirst { timedKey(it.id) == from.key }
        val toIndex = current.indexOfFirst { timedKey(it.id) == to.key }
        if (fromIndex >= 0 && toIndex >= 0) {
            dragged = state.timed to current.toMutableList().apply { add(toIndex, removeAt(fromIndex)) }
        }
    }
    val editable = !state.closed
    // Ids, not rows, so an open dialog survives rotation; the row is looked up in the current state.
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    val editing = editingId?.let { id -> state.timed.firstOrNull { it.id.key() == id } }
    var addingEntry by rememberSaveable { mutableStateOf(false) }
    var editingEntryId by rememberSaveable { mutableStateOf<String?>(null) }
    val editingEntry = editingEntryId?.let { id -> state.entries.firstOrNull { it.entry.id.key() == id }?.entry }

    // DAY-7: swiping back from Today opens yesterday; Today and Tomorrow swap the same way.
    val swipe = if (state.isToday) {
        Modifier.swipeDays(onEarlier = { onOpenHistory(state.today.minusDays(1)) }, onLater = { vm.select(DayChoice.TOMORROW) })
    } else {
        Modifier.swipeDays(onEarlier = { vm.select(DayChoice.TODAY) }, onLater = null)
    }

    LazyColumn(state = listState, contentPadding = padding, modifier = Modifier.fillMaxSize().then(swipe)) {
        item(key = "switch") {
            ChoiceRow(
                DayChoice.entries,
                state.choice,
                { stringResource(if (it == DayChoice.TODAY) R.string.today else R.string.tomorrow) },
                Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                onSelect = vm::select,
            )
        }
        state.focus?.let { focus -> item(key = "focus") { FocusCard(focus, state, vm) } }
        item(key = "summary") { Summary(state, vm::moveOverflowToTomorrow) }

        if (state.timed.isEmpty() && state.checklist.isEmpty() && state.background.isEmpty()) {
            item(key = "empty") {
                Text(
                    // A closed day has no + button to point at.
                    stringResource(if (state.closed) R.string.day_empty_closed else R.string.day_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }

        items(timed, key = { timedKey(it.id) }) { row ->
            // FIX-4: a fixed-time item sits where its time falls, so it neither drags nor moves aside.
            val fixed = row.fixedTime != null
            ReorderableItem(reorderState, key = timedKey(row.id), enabled = editable && !fixed) { isDragging ->
                Surface(tonalElevation = if (isDragging) 4.dp else 0.dp) {
                    Column {
                        if (row.firstOverflow) CloseLine(state)
                        TimedRow(
                            row = row,
                            state = state,
                            vm = vm,
                            onEdit = { editingId = row.id.key() },
                            handle = {
                                if (fixed) {
                                    Icon(
                                        painterResource(R.drawable.ic_schedule),
                                        contentDescription = stringResource(R.string.fixed_time),
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.padding(12.dp),
                                    )
                                } else if (editable) {
                                    Icon(
                                        painterResource(R.drawable.ic_drag_indicator),
                                        contentDescription = stringResource(R.string.reorder),
                                        modifier = Modifier.draggableHandle(
                                            onDragStarted = { dragging = true },
                                            onDragStopped = {
                                                val order = shown()
                                                dragging = false
                                                vm.reorder(timedOrder(order, state.timed) + state.background.map { it.id } + state.checklist.map { it.id })
                                            },
                                        ).padding(12.dp),
                                    )
                                } else {
                                    // A closed day has no handle; keep the titles off the screen edge.
                                    Spacer(Modifier.width(16.dp))
                                }
                            },
                        )
                    }
                }
            }
        }

        if (background.isNotEmpty()) {
            item(key = "bg-header") { SectionHeader(stringResource(R.string.section_background)) }
            items(background, key = { "bg:${it.id.key()}" }) { BackgroundRow(it, state, vm) }
        }
        if (checklist.isNotEmpty()) {
            item(key = "check-header") { SectionHeader(stringResource(R.string.section_checklist)) }
            items(checklist, key = { "check:${it.id.key()}" }) { CheckRow(it, state, vm) }
        }
        // PLAN-8: below the plan, dimmed; a tap adds the item like the catalog sheet does.
        if (!state.closed && suggestions.isNotEmpty()) {
            item(key = "suggested-header") { SectionHeader(stringResource(R.string.section_suggested)) }
            items(suggestions, key = { "suggested:${it.item.id}" }) { SuggestedRow(it) { vm.add(it.item) } }
        }
        // PLAN-15: items ticked done leave their sections for this one, in plan order; unticked,
        // one goes back to its place. Own keys, so a drag never lands among them.
        if (doneTimed.isNotEmpty() || doneBackground.isNotEmpty() || doneChecklist.isNotEmpty()) {
            item(key = "done-header") { SectionHeader(stringResource(R.string.section_done)) }
            items(doneTimed, key = { "done:${it.id.key()}" }) { row ->
                TimedRow(row, state, vm, onEdit = { editingId = row.id.key() }, handle = { Spacer(Modifier.width(16.dp)) })
            }
            items(doneBackground, key = { "done-bg:${it.id.key()}" }) { BackgroundRow(it, state, vm) }
            items(doneChecklist, key = { "done-check:${it.id.key()}" }) { CheckRow(it, state, vm) }
        }
        if (state.isToday) {
            item(key = "entries-header") { AddEntryButton { addingEntry = true } }
            items(state.entries, key = { "entry:${it.entry.id.key()}" }) { EntryRow(it, vm, onEdit = { editingEntryId = it.entry.id.key() }) }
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

    editing?.let { row ->
        EditPlannedDialog(row, onDismiss = { editingId = null }) { minutes, before, after, from, to ->
            vm.updatePlanned(row.id, minutes, before, after, from, to)
            editingId = null
        }
    }
}

@Composable
fun SectionHeader(text: String, action: (@Composable () -> Unit)? = null) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = if (action == null) 20.dp else 8.dp, bottom = 4.dp),
    ) {
        Text(
            text,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.weight(1f),
        )
        action?.invoke()
    }
}

@Composable
private fun Summary(state: DayUiState, onMoveOverflow: () -> Unit) {
    val closes = stringResource(R.string.closes_at, timeText(state.closeTime))
    val overflowing = !state.closed && state.overflowAmount > Duration.ZERO
    val text = when {
        state.closed -> stringResource(R.string.day_closed)
        overflowing -> stringResource(R.string.doesnt_fit, durationText(state.overflowAmount))
        else -> stringResource(R.string.free_time, durationText(state.freeTime))
    }
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text,
                style = MaterialTheme.typography.titleMedium,
                color = if (overflowing) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            Text(closes, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        // PLAN-11: the day at a glance. Today counts what is done and tracked, tomorrow what is planned.
        if (state.itemCount > 0) {
            val summary = if (state.isToday) {
                stringResource(R.string.summary_today, state.doneCount, state.itemCount, durationText(state.trackedTotal))
            } else {
                stringResource(R.string.summary_tomorrow, state.itemCount, durationText(state.plannedTotal))
            }
            // When the last timed item ends; a forecast ("~") unless it is a fixed item's end.
            val ends = state.endsAt?.takeIf { !state.closed }?.let {
                stringResource(R.string.summary_ends, (if (state.endsApproximate) "~" else "") + timeText(it))
            }
            Text(
                listOfNotNull(summary, ends).joinDetails(),
                style = MaterialTheme.typography.bodySmall.merge(TabularFigures),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        // PLAN-10: only today's plan can be moved on; tomorrow's overflow is for the owner to trim.
        if (overflowing && state.isToday) {
            TextButton(onClick = onMoveOverflow, modifier = Modifier.padding(start = 0.dp)) {
                Text(stringResource(R.string.move_overflow_to_tomorrow))
            }
        }
    }
}

@Composable
private fun CloseLine(state: DayUiState) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.error)
        Text(
            stringResource(R.string.closes_at, timeText(state.closeTime)),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(horizontal = 8.dp),
        )
        HorizontalDivider(Modifier.weight(1f), color = MaterialTheme.colorScheme.error)
    }
}

@Composable
private fun FocusCard(focus: FocusUi, state: DayUiState, vm: DayViewModel) {
    var askUnplanned by rememberSaveable { mutableStateOf(false) }
    val haptics = rememberHaptics()
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when (focus) {
                is FocusUi.RunningItem -> {
                    Text(focus.title, style = MaterialTheme.typography.titleMedium)
                    Stopwatch(liveDuration(focus.tracked, state.now))
                    val planned = focus.planned?.let { stringResource(R.string.of_planned, minutesText(it.toLong())) }
                    Text(
                        listOfNotNull(planned, stringResource(R.string.since, timeText(focus.since))).joinDetails(),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilledTonalButton(onClick = { haptics.stopped(); vm.pause() }) { Text(stringResource(R.string.pause)) }
                        FilledTonalButton(onClick = { haptics.ticked(true); vm.setDone(focus.id, true) }) { Text(stringResource(R.string.done)) }
                        Button(onClick = { haptics.started(); vm.interrupt() }) { Text(stringResource(R.string.interruption)) }
                    }
                }
                is FocusUi.Interruption -> {
                    Text(focus.entry.title ?: stringResource(R.string.interruption), style = MaterialTheme.typography.titleMedium)
                    Stopwatch(liveDuration(focus.entry.duration(state.now), state.now))
                    focus.pausedTitle?.let { Text(stringResource(R.string.paused_item, it), style = MaterialTheme.typography.bodyMedium) }
                    Button(onClick = { haptics.stopped(); vm.endInterruption() }) { Text(stringResource(R.string.end_interruption)) }
                }
                is FocusUi.Unplanned -> {
                    Text(focus.entry.title ?: stringResource(R.string.unplanned_work), style = MaterialTheme.typography.titleMedium)
                    Stopwatch(liveDuration(focus.entry.duration(state.now), state.now))
                    FilledTonalButton(onClick = { haptics.stopped(); vm.pause() }) { Text(stringResource(R.string.stop)) }
                }
                is FocusUi.Idle -> {
                    Text(stringResource(R.string.nothing_running), style = MaterialTheme.typography.titleMedium)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (focus.resume != null && focus.resumeTitle != null) {
                            Button(onClick = { haptics.started(); vm.start(focus.resume) }) {
                                Text(stringResource(R.string.resume_item, focus.resumeTitle), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        OutlinedButton(onClick = { askUnplanned = true }) { Text(stringResource(R.string.unplanned_work)) }
                    }
                }
            }
        }
    }
    if (askUnplanned) {
        StartUnplannedDialog(
            day = state.entryDay,
            onStart = { title, project, from, until ->
                vm.startUnplanned(title, project, from, until).also { if (it == EntrySaveResult.Saved) haptics.started() }
            },
            onDismiss = { askUnplanned = false },
        )
    }
}

/**
 * A short buzz when tracking changes, so a tap is felt to have taken: one kind for a start, one
 * for a stop and one for a tick done. They are the system's touch feedback (no VIBRATE permission),
 * so its own setting turns them off.
 */
private class Haptics(private val feedback: HapticFeedback) {
    fun started() = feedback.performHapticFeedback(HapticFeedbackType.ToggleOn)
    fun stopped() = feedback.performHapticFeedback(HapticFeedbackType.ToggleOff)
    fun ticked(done: Boolean) = feedback.performHapticFeedback(if (done) HapticFeedbackType.Confirm else HapticFeedbackType.ToggleOff)
}

@Composable
private fun rememberHaptics(): Haptics {
    val feedback = LocalHapticFeedback.current
    return remember(feedback) { Haptics(feedback) }
}

/** A running timer in the focus card. */
@Composable
private fun Stopwatch(elapsed: Duration) {
    Text(stopwatchText(elapsed), style = MaterialTheme.typography.displaySmall.merge(TabularFigures))
}

@Composable
private fun trackedText(tracked: Duration, planned: Int?): String =
    if (planned == null) durationText(tracked)
    else stringResource(R.string.tracked_of, tracked.toMinutes(), minutesText(planned.toLong()))

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TimedRow(row: TimedRowUi, state: DayUiState, vm: DayViewModel, onEdit: () -> Unit, handle: @Composable () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val haptics = rememberHaptics()
    val done = row.status == PlannedStatus.DONE
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        handle()
        // PLAN-2 long-press menu; kept off the drag handle so holding the handle still drags.
        Column(
            Modifier
                .weight(1f)
                // A tap opens the same menu as a long press; a closed day has no menu, so no ripple either.
                .combinedClickable(enabled = !state.closed, onClick = { menu = true }, onLongClick = { menu = true })
                .padding(vertical = 8.dp),
        ) {
            TitleWithMark(row.itemId, row.id in state.alarms) {
                Text(
                    row.title,
                    style = MaterialTheme.typography.bodyLarge,
                    textDecoration = if (done) TextDecoration.LineThrough else null,
                    color = if (done) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                    modifier = it,
                )
            }
            PathText(row.path)
            val (info, problem) = timedInfo(row, state.now)
            Text(
                info,
                style = MaterialTheme.typography.bodySmall.merge(TabularFigures),
                color = if (problem) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (state.isToday && !state.closed && !done) {
            if (row.running) {
                IconAction(R.drawable.ic_pause, stringResource(R.string.pause_item, row.title), { haptics.stopped(); vm.pause() })
            } else {
                IconAction(R.drawable.ic_play_arrow, stringResource(R.string.start_item, row.title), { haptics.started(); vm.start(row.id) })
            }
        }
        if (state.isToday && !state.closed) {
            Checkbox(
                checked = done,
                onCheckedChange = { haptics.ticked(it); vm.setDone(row.id, it) },
                modifier = Modifier.labelled(stringResource(R.string.done_item, row.title)),
            )
        }
        if (!state.closed) {
            Box {
                IconAction(R.drawable.ic_more_vert, stringResource(R.string.more_for, row.title), { menu = true })
                PlannedMenu(menu, row.id, row.itemId, state, vm, onEdit, onDismiss = { menu = false }, movable = row.fixedTime == null)
            }
        } else {
            Spacer(Modifier.width(16.dp))
        }
    }
}

@Composable
private fun timedInfo(row: TimedRowUi, now: Instant): Pair<String, Boolean> {
    // Once time is tracked, "12 of 30 min" replaces the bare estimate; a running item ticks: "12:34 of 30 min".
    val hasTracked = row.tracked.toMinutes() > 0 || row.running
    val amount = when {
        row.running -> {
            val elapsed = stopwatchText(liveDuration(row.tracked, now))
            row.plannedMinutes?.let { stringResource(R.string.elapsed_of, elapsed, minutesText(it.toLong())) } ?: elapsed
        }
        hasTracked -> trackedText(row.tracked, row.plannedMinutes)
        else -> row.plannedMinutes?.let { minutesText(it.toLong()) } ?: stringResource(R.string.no_estimate)
    }
    val tracked = if (hasTracked) stringResource(R.string.separator) + amount else ""
    val first = row.slots.firstOrNull()
    return when {
        row.status == PlannedStatus.DONE -> stringResource(R.string.done) + tracked to false
        row.status == PlannedStatus.RETURNED -> stringResource(R.string.returned) + tracked to false
        first != null && first.overBy > Duration.ZERO -> stringResource(R.string.over_by, durationText(first.overBy)) to true
        // Every part of an item split around a fixed one (FIX-3), then "late by" for a fixed one (FIX-5).
        first != null -> {
            // FIX-4: a flexible item not started yet moves with the plan: its times are a forecast.
            val approximate = row.fixedTime == null && row.tracked.isZero && !row.running
            val ranges = (if (approximate) "~" else "") + row.slots.map { timeRangeText(it.start, it.end) }.joinToString(", ")
            val late = first.lateBy.takeIf { it.toMinutes() > 0 }?.let { stringResource(R.string.late_by, durationText(it)) }
            // FIX-7: a "to" time alone is a deadline the schedule may miss.
            val deadline = row.fixedEndTime?.takeIf { row.fixedTime == null }?.let { to ->
                if (row.missesBy.toMinutes() > 0) stringResource(R.string.misses_deadline, timeText(to), durationText(row.missesBy))
                else stringResource(R.string.by_time, timeText(to))
            }
            val alarming = late != null || row.missesBy.toMinutes() > 0
            listOfNotNull(ranges, amount, late, deadline).joinDetails() to alarming
        }
        row.overflow != null && row.overflow.fits > Duration.ZERO ->
            stringResource(R.string.fits_of, minutesText(row.overflow.fits.toMinutes()), minutesText(row.overflow.remaining.toMinutes())) to true
        row.overflow != null -> stringResource(R.string.doesnt_fit, minutesText(row.overflow.remaining.toMinutes())) to true
        row.usedUp -> stringResource(R.string.estimate_used_up) + tracked to false
        else -> amount to false
    }
}

@Composable
private fun PlannedMenu(
    expanded: Boolean,
    id: PlannedItemId,
    itemId: String,
    state: DayUiState,
    vm: DayViewModel,
    onEdit: (() -> Unit)?,
    onDismiss: () -> Unit,
    /** False for a fixed-time item: its place follows its time (FIX-4). */
    movable: Boolean = true,
    /** What [onEdit] opens: "Time and buffers" for timed items, "Fixed time" for the others. */
    editLabel: Int = R.string.edit_time,
) {
    val openAttachments = LocalOpenAttachments.current
    DropdownMenu(expanded = expanded, onDismissRequest = onDismiss) {
        if (onEdit != null) {
            DropdownMenuItem(text = { Text(stringResource(editLabel)) }, onClick = { onDismiss(); onEdit() })
        }
        DropdownMenuItem(text = { Text(stringResource(R.string.attachments)) }, onClick = { onDismiss(); openAttachments(itemId) })
        if (movable) {
            DropdownMenuItem(text = { Text(stringResource(R.string.move_to_top)) }, onClick = { onDismiss(); vm.moveTo(id, top = true) })
            DropdownMenuItem(text = { Text(stringResource(R.string.move_to_bottom)) }, onClick = { onDismiss(); vm.moveTo(id, top = false) })
        }
        DropdownMenuItem(
            text = { Text(stringResource(if (state.isToday) R.string.move_to_tomorrow else R.string.move_to_today)) },
            onClick = { onDismiss(); vm.moveToOtherDay(id) },
        )
        // PLAN-4: a recurring or occasional item once more, such as the drive back.
        if (itemId in state.repeatable) {
            DropdownMenuItem(text = { Text(stringResource(R.string.add_again)) }, onClick = { onDismiss(); vm.addAgain(id) })
        }
        DropdownMenuItem(text = { Text(stringResource(R.string.remove)) }, onClick = { onDismiss(); vm.remove(id) })
    }
}

@Composable
private fun BackgroundRow(row: BackgroundRowUi, state: DayUiState, vm: DayViewModel) {
    var menu by remember { mutableStateOf(false) }
    var editingTime by rememberSaveable { mutableStateOf(false) }
    val haptics = rememberHaptics()
    val run = row.run
    val running = run?.isRunning == true
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(start = 16.dp)) {
        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
            TitleWithMark(row.itemId, row.id in state.alarms) {
                Text(row.title, style = MaterialTheme.typography.bodyLarge, textDecoration = if (row.done) TextDecoration.LineThrough else null, modifier = it)
            }
            PathText(row.path)
            val info = when {
                row.done -> stringResource(R.string.done)
                run != null && run.shouldBeReady(state.now) -> stringResource(R.string.should_be_ready)
                running -> stringResource(R.string.ends_at, timeText(run!!.expectedEnd))
                else -> listOfNotNull(
                    windowText(row.fixedTime, row.fixedEndTime),
                    row.minutes?.let { minutesText(it.toLong()) } ?: stringResource(R.string.no_estimate),
                ).joinDetails()
            }
            Text(info, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            LateText(row.lateBy)
        }
        if (state.isToday && !state.closed && !row.done && !running) {
            IconAction(R.drawable.ic_play_arrow, stringResource(R.string.start_item, row.title), { haptics.started(); vm.startRun(row.id) })
        }
        if (state.isToday && !state.closed) {
            Checkbox(
                checked = row.done,
                onCheckedChange = { checked ->
                    haptics.ticked(checked)
                    if (checked) vm.finishRun(run?.takeIf { it.isRunning }?.id, row.id) else vm.setDone(row.id, false)
                },
                modifier = Modifier.labelled(stringResource(R.string.done_item, row.title)),
            )
        }
        if (!state.closed) {
            Box {
                IconAction(R.drawable.ic_more_vert, stringResource(R.string.more_for, row.title), { menu = true })
                PlannedMenu(menu, row.id, row.itemId, state, vm, onEdit = { editingTime = true }, onDismiss = { menu = false }, editLabel = R.string.fixed_time)
            }
        } else {
            Spacer(Modifier.width(16.dp))
        }
    }
    if (editingTime) {
        FixedTimeDialog(row.title, row.fixedTime, row.fixedEndTime, withTo = true, minutes = row.minutes, onDismiss = { editingTime = false }) { from, to ->
            vm.setFixedTimes(row.id, from, to)
        }
    }
}

/** FIX-1, FIX-7: "at 14:00", "14:00-15:00" or "by 15:00"; null with no times. */
@Composable
private fun windowText(from: LocalTime?, to: LocalTime?): String? = when {
    from != null && to != null -> stringResource(R.string.time_range, timeText(from), timeText(to))
    from != null -> stringResource(R.string.at_time, timeText(from))
    to != null -> stringResource(R.string.by_time, timeText(to))
    else -> null
}

/** A row's project path ("Area / Project"), under its title; the same in every group of the day. */
@Composable
private fun PathText(path: String) {
    if (path.isNotEmpty()) {
        Text(path, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** A row's title, with an alarm clock (REM-6) and a paperclip after it when the item has them. */
@Composable
private fun TitleWithMark(itemId: String, alarm: Boolean, title: @Composable (Modifier) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        title(Modifier.weight(1f, fill = false))
        if (alarm) {
            Icon(
                painterResource(R.drawable.ic_alarm),
                contentDescription = stringResource(R.string.alarm),
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 6.dp).size(16.dp),
            )
        }
        LocalAttachmentMarks.current.ofItem(itemId)?.let { AttachmentMark(it, Modifier.padding(start = 6.dp)) }
    }
}

@Composable
private fun CheckRow(row: CheckRowUi, state: DayUiState, vm: DayViewModel) {
    var menu by remember { mutableStateOf(false) }
    var editingTime by rememberSaveable { mutableStateOf(false) }
    val haptics = rememberHaptics()
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(start = 4.dp)) {
        Checkbox(
            checked = row.done,
            onCheckedChange = { haptics.ticked(it); vm.setDone(row.id, it) },
            enabled = state.isToday && !state.closed,
            modifier = Modifier.labelled(stringResource(R.string.done_item, row.title)),
        )
        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
            TitleWithMark(row.itemId, row.id in state.alarms) {
                Text(
                    row.title,
                    style = MaterialTheme.typography.bodyLarge,
                    textDecoration = if (row.done) TextDecoration.LineThrough else null,
                    modifier = it,
                )
            }
            PathText(row.path)
            row.fixedTime?.let {
                Text(stringResource(R.string.at_time, timeText(it)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            LateText(row.lateBy)
        }
        if (!state.closed) {
            Box {
                IconAction(R.drawable.ic_more_vert, stringResource(R.string.more_for, row.title), { menu = true })
                PlannedMenu(menu, row.id, row.itemId, state, vm, onEdit = { editingTime = true }, onDismiss = { menu = false }, editLabel = R.string.fixed_time)
            }
        } else {
            Spacer(Modifier.width(16.dp))
        }
    }
    if (editingTime) {
        FixedTimeDialog(row.title, row.fixedTime, null, withTo = false, minutes = null, onDismiss = { editingTime = false }) { from, _ ->
            vm.setFixedTimes(row.id, from, null)
        }
    }
}

/** Names a control for screen readers ("Done: Report"); a checkbox alone reads only its state. */
private fun Modifier.labelled(label: String): Modifier = semantics { contentDescription = label }

/** FIX-5: "late by 10 min" in red, for an item whose fixed time has passed; nothing otherwise. */
@Composable
private fun LateText(lateBy: Duration) {
    if (lateBy.toMinutes() > 0) {
        Text(stringResource(R.string.late_by, durationText(lateBy)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
    }
}

/** FIX-1, FIX-7: this day's times of a checklist item (start only) or background item. */
@Composable
private fun FixedTimeDialog(
    title: String,
    initialFrom: LocalTime?,
    initialTo: LocalTime?,
    withTo: Boolean,
    minutes: Int?,
    onDismiss: () -> Unit,
    onSave: (LocalTime?, LocalTime?) -> Unit,
) {
    var from by rememberSaveable { mutableStateOf(initialFrom) }
    var to by rememberSaveable { mutableStateOf(initialTo) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.edit_time_hint), style = MaterialTheme.typography.bodySmall)
                TimeWindowFields(from, to, { f, t -> from = f; to = t }, withTo = withTo, minutes = minutes)
            }
        },
        confirmButton = { TextButton(onClick = { onSave(from, to.takeIf { withTo }); onDismiss() }) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Opens the form for a time entry entered by hand (TRK-8); it also heads the entries below it. */
@Composable
fun AddEntryButton(onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = Modifier.padding(start = 8.dp, top = 8.dp)) {
        Icon(painterResource(R.drawable.ic_add), contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.add_entry))
    }
}

/** PLAN-8: a due recurring item not on the day yet, dimmed; tapping it adds it. */
@Composable
private fun SuggestedRow(item: SheetItem, onAdd: () -> Unit) {
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    val minutes = item.item.defaultMinutes?.takeIf { item.item.measure == Measure.DURATION }?.let { minutesText(it.toLong()) }
    val details = listOfNotNull(item.path.ifEmpty { null }, minutes).joinDetails()
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onAdd).alpha(0.75f).padding(start = 16.dp),
    ) {
        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
            Text(item.item.title, style = MaterialTheme.typography.bodyLarge, color = dim)
            if (details.isNotEmpty()) Text(details, style = MaterialTheme.typography.labelSmall, color = dim)
        }
        IconAction(R.drawable.ic_add, stringResource(R.string.add_named, item.item.title), onAdd)
    }
}

/** One time entry; a finished one opens the entry form, a running one can only be renamed. */
@Composable
private fun EntryRow(entry: EntryUi, vm: DayViewModel, onEdit: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var renaming by rememberSaveable { mutableStateOf(false) }
    val e = entry.entry
    val name = entry.title ?: stringResource(if (e.kind == EntryKind.INTERRUPTION) R.string.interruption else R.string.unplanned_work)
    // A running planned entry has nothing to do here (its item's row has the controls): no dead tap, no empty menu.
    val actionable = !e.isRunning || e.kind != EntryKind.PLANNED
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = actionable) { if (e.isRunning) renaming = true else onEdit() }
            .padding(start = 16.dp),
    ) {
        EntryText(entry, Modifier.weight(1f).padding(vertical = 6.dp))
        if (!actionable) {
            Spacer(Modifier.width(16.dp))
            return@Row
        }
        Box {
            IconAction(R.drawable.ic_more_vert, stringResource(R.string.more_for, name), { menu = true })
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                if (!e.isRunning) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.edit)) }, onClick = { menu = false; onEdit() })
                } else if (e.kind != EntryKind.PLANNED) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.rename)) }, onClick = { menu = false; renaming = true })
                }
                if (!e.isRunning) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.delete)) }, onClick = { menu = false; vm.deleteEntry(e.id) })
                }
            }
        }
    }
    if (renaming) {
        TextInputDialog(
            title = stringResource(R.string.rename),
            initial = e.title.orEmpty(),
            label = stringResource(R.string.title_optional),
            confirm = stringResource(R.string.save),
            allowEmpty = true,
            onConfirm = { vm.retitle(e.id, it); renaming = false },
            onDismiss = { renaming = false },
        )
    }
}

/** Title, time range, kind and project of an entry, in the device's current zone (TRK-10). */
@Composable
fun EntryText(entry: EntryUi, modifier: Modifier = Modifier) {
    val e = entry.entry
    val kind = when (e.kind) {
        EntryKind.PLANNED -> null
        EntryKind.UNPLANNED -> stringResource(R.string.unplanned_work)
        EntryKind.INTERRUPTION -> stringResource(R.string.interruption)
    }
    Column(modifier) {
        Text(entry.title ?: kind.orEmpty(), style = MaterialTheme.typography.bodyMedium)
        val range = e.end?.let { listOf(timeRangeText(e.start, it), durationText(Duration.between(e.start, it))).joinDetails() }
            ?: stringResource(R.string.since, timeText(e.start))
        Text(
            listOfNotNull(range, kind.takeIf { entry.title != null }, entry.projectPath).joinDetails(),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** PLAN-3: this day's estimate, buffers and fixed time (FIX-1). */
@Composable
private fun EditPlannedDialog(row: TimedRowUi, onDismiss: () -> Unit, onSave: (Int?, Int, Int, LocalTime?, LocalTime?) -> Unit) {
    var minutes by rememberSaveable { mutableStateOf(row.plannedMinutes) }
    var before by rememberSaveable { mutableStateOf<Int?>(row.bufferBefore) }
    var after by rememberSaveable { mutableStateOf<Int?>(row.bufferAfter) }
    var from by rememberSaveable { mutableStateOf(row.fixedTime) }
    var to by rememberSaveable { mutableStateOf(row.fixedEndTime) }
    // FIX-7: with both times on, the window is the estimate.
    val window = from?.let { f -> to?.let { TimeWindow.minutes(f, it) } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(row.title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.edit_time_hint), style = MaterialTheme.typography.bodySmall)
                TimeWindowFields(from, to, { f, t -> from = f; to = t }, minutes = minutes)
                MinutesField(stringResource(R.string.planned_minutes), window ?: minutes, { minutes = it }, enabled = window == null)
                if (window == null) EstimateHint(row.itemId, minutes, { minutes = it })
                MinutesField(stringResource(R.string.buffer_before), before, { before = it })
                MinutesField(stringResource(R.string.buffer_after), after, { after = it })
            }
        },
        confirmButton = { TextButton(onClick = { onSave(window ?: minutes, before ?: 0, after ?: 0, from, to) }) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
