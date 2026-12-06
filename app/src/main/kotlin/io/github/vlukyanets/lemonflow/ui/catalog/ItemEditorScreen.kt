package io.github.vlukyanets.lemonflow.ui.catalog

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.vlukyanets.lemonflow.AppContainer
import io.github.vlukyanets.lemonflow.R
import io.github.vlukyanets.lemonflow.data.AttachmentOwner
import io.github.vlukyanets.lemonflow.data.db.ItemEntity
import io.github.vlukyanets.lemonflow.ui.attach.AttachmentsSection
import io.github.vlukyanets.lemonflow.ui.attach.DraftAttachments
import io.github.vlukyanets.lemonflow.ui.attach.InheritedAttachments
import io.github.vlukyanets.lemonflow.ui.attach.InheritedAttachmentsList
import io.github.vlukyanets.lemonflow.ui.attach.inheritedAttachments
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import io.github.vlukyanets.lemonflow.data.db.RecurrenceType
import io.github.vlukyanets.lemonflow.data.toMask
import io.github.vlukyanets.lemonflow.data.weekdaysOf
import io.github.vlukyanets.lemonflow.domain.model.Attention
import io.github.vlukyanets.lemonflow.domain.model.ItemKind
import io.github.vlukyanets.lemonflow.domain.model.Measure
import io.github.vlukyanets.lemonflow.domain.plan.TimeWindow
import io.github.vlukyanets.lemonflow.ui.TimeWindowFields
import io.github.vlukyanets.lemonflow.ui.OptionalDateField
import java.time.LocalDate
import io.github.vlukyanets.lemonflow.ui.ChoiceRow
import io.github.vlukyanets.lemonflow.ui.IconAction
import io.github.vlukyanets.lemonflow.ui.MinutesField
import io.github.vlukyanets.lemonflow.ui.EstimateHint
import io.github.vlukyanets.lemonflow.ui.appContainer
import android.os.Bundle
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.createSavedStateHandle
import io.github.vlukyanets.lemonflow.domain.model.ItemState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.DayOfWeek
import java.time.LocalTime
import java.time.format.TextStyle
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.imePadding
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue

/**
 * Edits one catalog item (CAT-3). A new item starts as a draft with buffers from settings (CAT-4).
 *
 * The item being edited is Compose state, not a flow: a typed character reaches the field in
 * the same frame (a flow's round trip dropped characters and moved the cursor, worst with a
 * keyboard composing words). The draft is kept in [handle] too, so edits outlive the process.
 */
class ItemEditorViewModel(private val app: AppContainer, itemId: String?, projectId: String?, private val handle: SavedStateHandle?) : ViewModel() {
    var item by mutableStateOf<ItemEntity?>(null)
        private set

    /** The item as loaded (or the fresh draft), to tell whether leaving would lose edits. */
    private var original: ItemEntity? = null

    /** Set once Save is tapped: a second tap must not save again, nor Back cut the save short. */
    var saving by mutableStateOf(false)
        private set

    /** The save went through: the editor closes. */
    var saved by mutableStateOf(false)
        private set

    /** The item is gone (deleted meanwhile) or couldn't be read: the editor closes. */
    var missing by mutableStateOf(false)
        private set

    init {
        val restored = handle?.get<Bundle>(KEY_ITEM)?.toItem()
        val restoredOriginal = handle?.get<Bundle>(KEY_ORIGINAL)?.toItem()
        if (restored != null && restoredOriginal != null) {
            original = restoredOriginal
            item = restored
        } else {
            viewModelScope.launch {
                val loaded = runCatching { itemId?.let { app.catalog.item(it) } ?: projectId?.let { app.catalog.draftItem(it) } }.getOrNull()
                if (loaded == null) {
                    missing = true
                    return@launch
                }
                original = loaded
                item = loaded
                handle?.set(KEY_ORIGINAL, loaded.toBundle())
            }
        }
    }

    /** Saved with the item; files picked are copied in at once, so a dropped edit leaves them unused. */
    val attachments = DraftAttachments(app, viewModelScope, restored = handle?.get<ArrayList<String>>(KEY_ATTACHMENTS)) {
        itemId?.let { app.attachments.links(AttachmentOwner.Item(it)) }.orEmpty()
    }

    init {
        attachments.picked.onEach { ids -> if (ids != null) handle?.set(KEY_ATTACHMENTS, ArrayList(ids)) }.launchIn(viewModelScope)
    }

    /** ATT-2: the attachments of the project chosen here and those above it, read-only. */
    val inherited: StateFlow<List<InheritedAttachments>> = inheritedAttachments(
        app,
        combine(app.catalog.observe(), snapshotFlow { item?.projectId }) { catalog, project ->
            project?.let { catalog.path(it).reversed() }.orEmpty()
        },
        attachments.attachments,
    ).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val hasChanges: Boolean get() = (item != null && item != original) || attachments.changed

    /** Leaving now would lose edits: there are some and no save is under way. */
    val hasUnsavedChanges: Boolean get() = hasChanges && !saving

    fun update(change: (ItemEntity) -> ItemEntity) {
        val next = item?.let(change) ?: return
        item = next
        handle?.set(KEY_ITEM, next.toBundle())
    }

    fun save() {
        val item = item ?: return
        if (saving) return
        saving = true
        val links = attachments.current.takeIf { attachments.changed }
        // In the app's scope: the save goes through whole even if the editor is closed meanwhile.
        app.scope.launch {
            val result = runCatching {
                val anchor = if (item.recurrenceType == RecurrenceType.EVERY_N_DAYS && item.recurrenceAnchorDate == null) {
                    app.days.refresh().toString()
                } else {
                    item.recurrenceAnchorDate
                }
                // Only one-off items keep a date (CAT-10).
                app.catalog.saveItem(item.copy(recurrenceAnchorDate = anchor, scheduledDate = item.scheduledDate.takeIf { item.kind == ItemKind.ONE_OFF }))
                if (links != null) app.attachments.setLinks(AttachmentOwner.Item(item.id), links)
            }
            withContext(Dispatchers.Main) {
                // A failed save leaves the editor open with Save enabled again, to retry.
                if (result.isSuccess) saved = true else saving = false
            }
        }
    }

    private companion object {
        const val KEY_ITEM = "item"
        const val KEY_ORIGINAL = "original"
        const val KEY_ATTACHMENTS = "attachments"
    }
}

/** The draft for the saved state: every field, by name. */
private fun ItemEntity.toBundle(): Bundle = Bundle().apply {
    putString("id", id)
    putString("projectId", projectId)
    putString("title", title)
    putString("kind", kind.name)
    putString("measure", measure.name)
    putString("attention", attention.name)
    defaultMinutes?.let { putInt("defaultMinutes", it) }
    putInt("bufferBefore", bufferBeforeMinutes)
    putInt("bufferAfter", bufferAfterMinutes)
    putString("recurrenceType", recurrenceType?.name)
    recurrenceWeekdays?.let { putInt("recurrenceWeekdays", it) }
    recurrenceIntervalDays?.let { putInt("recurrenceIntervalDays", it) }
    putString("recurrenceAnchorDate", recurrenceAnchorDate)
    putString("state", state.name)
    putString("notes", notes)
    putString("fixedTime", fixedTime)
    putString("fixedEndTime", fixedEndTime)
    putString("scheduledDate", scheduledDate)
}

/** Null when the bundle isn't a whole draft (an older layout): the item is read again instead. */
private fun Bundle.toItem(): ItemEntity? = runCatching {
    fun int(key: String): Int? = if (containsKey(key)) getInt(key) else null
    ItemEntity(
        id = checkNotNull(getString("id")),
        projectId = checkNotNull(getString("projectId")),
        title = getString("title").orEmpty(),
        kind = ItemKind.valueOf(checkNotNull(getString("kind"))),
        measure = Measure.valueOf(checkNotNull(getString("measure"))),
        attention = Attention.valueOf(checkNotNull(getString("attention"))),
        defaultMinutes = int("defaultMinutes"),
        bufferBeforeMinutes = getInt("bufferBefore"),
        bufferAfterMinutes = getInt("bufferAfter"),
        recurrenceType = getString("recurrenceType")?.let(RecurrenceType::valueOf),
        recurrenceWeekdays = int("recurrenceWeekdays"),
        recurrenceIntervalDays = int("recurrenceIntervalDays"),
        recurrenceAnchorDate = getString("recurrenceAnchorDate"),
        state = ItemState.valueOf(checkNotNull(getString("state"))),
        notes = getString("notes"),
        fixedTime = getString("fixedTime"),
        fixedEndTime = getString("fixedEndTime"),
        scheduledDate = getString("scheduledDate"),
    )
}.getOrNull()

/** True when the item can be saved: a title, and a usable recurrence for recurring items. */
fun ItemEntity.isValid(): Boolean = title.isNotBlank() && when {
    kind != ItemKind.RECURRING -> true
    recurrenceType == null -> false
    recurrenceType == RecurrenceType.WEEKDAYS -> (recurrenceWeekdays ?: 0) != 0
    recurrenceType == RecurrenceType.EVERY_N_DAYS -> (recurrenceIntervalDays ?: 0) >= 1
    else -> true
}

/**
 * Options as connected buttons. No check mark in the selected one, and labels may wrap to two
 * lines: three options in Russian or Ukrainian don't fit one line on a phone otherwise.
 */
@Composable
private fun <T> Choice(options: List<T>, selected: T, label: @Composable (T) -> String, onSelect: (T) -> Unit) {
    ChoiceRow(options, selected, label, onSelect = onSelect)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ItemEditorScreen(
    itemId: String?,
    projectId: String?,
    onDone: () -> Unit,
    onOpenAttachment: (String) -> Unit,
    onUnsaved: (() -> Boolean) -> Unit,
) {
    val container = appContainer()
    val vm: ItemEditorViewModel = viewModel(key = "item:$itemId:$projectId") {
        // Null if the host can't keep saved state; the draft then lives as long as the process.
        ItemEditorViewModel(container, itemId, projectId, runCatching { createSavedStateHandle() }.getOrNull())
    }
    val item = vm.item
    val saving = vm.saving
    // Navigation asks before dropping the editor for a notification tap, a share or Quick add.
    LaunchedEffect(vm) { onUnsaved { vm.hasUnsavedChanges } }
    LaunchedEffect(vm.saved, vm.missing) { if (vm.saved || vm.missing) onDone() }
    // Back (arrow or gesture) with unsaved edits asks first instead of dropping them. While
    // saving, Back waits: the editor closes by itself once the save is through.
    var confirmLeave by rememberSaveable { mutableStateOf(false) }
    fun leave() = if (vm.hasChanges) confirmLeave = true else onDone()
    BackHandler { if (!saving) leave() }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(if (itemId == null) R.string.new_item else R.string.edit_item)) },
                navigationIcon = { IconAction(R.drawable.ic_arrow_back, stringResource(R.string.navigate_back), { leave() }, enabled = !saving) },
                actions = {
                    TextButton(onClick = { vm.save() }, enabled = item?.isValid() == true && !saving) { Text(stringResource(R.string.save)) }
                },
            )
        },
    ) { padding ->
        val current = item ?: return@Scaffold
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize().padding(padding).imePadding().verticalScroll(rememberScrollState()).padding(16.dp),
        ) {
            OutlinedTextField(
                value = current.title,
                onValueChange = { text -> vm.update { it.copy(title = text) } },
                label = { Text(stringResource(R.string.title)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            Text(stringResource(R.string.kind), style = MaterialTheme.typography.labelLarge)
            Choice(ItemKind.entries, current.kind, {
                stringResource(
                    when (it) {
                        ItemKind.ONE_OFF -> R.string.kind_one_off
                        ItemKind.RECURRING -> R.string.kind_recurring
                        ItemKind.TIME_BOX -> R.string.kind_time_box
                    },
                )
            }) { kind ->
                vm.update {
                    it.copy(
                        kind = kind,
                        recurrenceType = if (kind == ItemKind.RECURRING) it.recurrenceType ?: RecurrenceType.DAILY else null,
                    )
                }
            }

            Text(stringResource(R.string.measure), style = MaterialTheme.typography.labelLarge)
            Choice(Measure.entries, current.measure, {
                stringResource(if (it == Measure.DURATION) R.string.measure_duration else R.string.measure_check)
            }) { measure -> vm.update { it.copy(measure = measure, attention = if (measure == Measure.CHECK) Attention.FOCUS else it.attention) } }

            if (current.measure == Measure.DURATION) {
                Choice(Attention.entries, current.attention, {
                    stringResource(if (it == Attention.FOCUS) R.string.attention_focus else R.string.attention_background)
                }) { attention -> vm.update { it.copy(attention = attention) } }
                Text(
                    stringResource(if (current.attention == Attention.FOCUS) R.string.attention_focus_hint else R.string.attention_background_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                // FIX-7: with both times on, the minutes are the window's.
                val windowed = current.fixedTime != null && current.fixedEndTime != null
                MinutesField(
                    stringResource(R.string.default_minutes),
                    current.defaultMinutes,
                    { m -> vm.update { it.copy(defaultMinutes = m) } },
                    Modifier.fillMaxWidth(),
                    enabled = !windowed,
                )
                if (!windowed) EstimateHint(itemId, current.defaultMinutes, { m -> vm.update { it.copy(defaultMinutes = m) } })
                if (current.attention == Attention.FOCUS) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        MinutesField(stringResource(R.string.buffer_before), current.bufferBeforeMinutes, { m -> vm.update { it.copy(bufferBeforeMinutes = m ?: 0) } }, Modifier.weight(1f))
                        MinutesField(stringResource(R.string.buffer_after), current.bufferAfterMinutes, { m -> vm.update { it.copy(bufferAfterMinutes = m ?: 0) } }, Modifier.weight(1f))
                    }
                }
            }

            // FIX-1, FIX-7: any kind of item has "from", timed ones "to" too; these are the
            // defaults, each day can change them.
            val timed = current.measure == Measure.DURATION
            TimeWindowFields(
                from = current.fixedTime?.let(LocalTime::parse),
                to = current.fixedEndTime?.takeIf { timed }?.let(LocalTime::parse),
                onChange = { from, to ->
                    vm.update {
                        val window = if (from != null && to != null) TimeWindow.minutes(from, to) else null
                        it.copy(
                            fixedTime = from?.toString(),
                            fixedEndTime = to?.toString(),
                            defaultMinutes = window ?: it.defaultMinutes,
                        )
                    }
                },
                withTo = timed,
                minutes = current.defaultMinutes,
            )
            Text(
                stringResource(
                    when {
                        current.measure == Measure.CHECK -> R.string.fixed_time_hint_check
                        current.attention == Attention.BACKGROUND -> R.string.fixed_time_hint_background
                        else -> R.string.fixed_time_hint
                    },
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            // CAT-10: a one-off item can be meant for a day; it is suggested from then on.
            if (current.kind == ItemKind.ONE_OFF) {
                OptionalDateField(current.scheduledDate?.let(LocalDate::parse), { date ->
                    vm.update { it.copy(scheduledDate = date?.toString()) }
                })
                Text(
                    stringResource(R.string.scheduled_date_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (current.kind == ItemKind.RECURRING) {
                Text(stringResource(R.string.recurrence), style = MaterialTheme.typography.labelLarge)
                Choice(RecurrenceType.entries, current.recurrenceType ?: RecurrenceType.DAILY, {
                    stringResource(
                        when (it) {
                            RecurrenceType.DAILY -> R.string.recurrence_daily
                            RecurrenceType.WEEKDAYS -> R.string.recurrence_weekdays
                            RecurrenceType.EVERY_N_DAYS -> R.string.recurrence_every_n
                        },
                    )
                }) { type -> vm.update { it.copy(recurrenceType = type) } }
                when (current.recurrenceType) {
                    RecurrenceType.WEEKDAYS -> {
                        val days = weekdaysOf(current.recurrenceWeekdays ?: 0)
                        val locale = LocalConfiguration.current.locales[0]
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            DayOfWeek.entries.forEach { day ->
                                FilterChip(
                                    selected = day in days,
                                    onClick = {
                                        val next = if (day in days) days - day else days + day
                                        vm.update { it.copy(recurrenceWeekdays = next.toMask()) }
                                    },
                                    label = { Text(day.getDisplayName(TextStyle.SHORT, locale)) },
                                )
                            }
                        }
                    }
                    RecurrenceType.EVERY_N_DAYS -> MinutesField(
                        stringResource(R.string.every_n_days),
                        current.recurrenceIntervalDays,
                        { n -> vm.update { it.copy(recurrenceIntervalDays = n) } },
                        Modifier.fillMaxWidth(),
                    )
                    else -> Unit
                }
            }

            OutlinedTextField(
                value = current.notes.orEmpty(),
                onValueChange = { text -> vm.update { it.copy(notes = text.ifEmpty { null }) } },
                label = { Text(stringResource(R.string.notes)) },
                minLines = 3,
                modifier = Modifier.fillMaxWidth(),
            )

            AttachmentsSection(vm.attachments, onOpenAttachment, Modifier.fillMaxWidth())
            val inherited by vm.inherited.collectAsStateWithLifecycle()
            if (inherited.isNotEmpty()) {
                Column { InheritedAttachmentsList(inherited, onOpenAttachment) }
            }
        }
    }

    if (confirmLeave) {
        AlertDialog(
            onDismissRequest = { confirmLeave = false },
            title = { Text(stringResource(R.string.discard_changes_title)) },
            confirmButton = { TextButton(onClick = { confirmLeave = false; onDone() }) { Text(stringResource(R.string.discard)) } },
            dismissButton = { TextButton(onClick = { confirmLeave = false }) { Text(stringResource(R.string.keep_editing)) } },
        )
    }
}
