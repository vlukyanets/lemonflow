package io.github.vlukyanets.lemonflow.ui.catalog

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.RadioButton
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.Surface
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import io.github.vlukyanets.lemonflow.ui.timeText
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.unit.dp
import io.github.vlukyanets.lemonflow.ui.aboveIsland
import io.github.vlukyanets.lemonflow.ui.belowContent
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.vlukyanets.lemonflow.R
import io.github.vlukyanets.lemonflow.data.db.AreaEntity
import io.github.vlukyanets.lemonflow.data.db.ItemEntity
import io.github.vlukyanets.lemonflow.data.db.ProjectEntity
import io.github.vlukyanets.lemonflow.domain.model.ItemKind
import io.github.vlukyanets.lemonflow.domain.model.ItemState
import io.github.vlukyanets.lemonflow.domain.model.Measure
import io.github.vlukyanets.lemonflow.ui.IconAction
import io.github.vlukyanets.lemonflow.ui.TextInputDialog
import io.github.vlukyanets.lemonflow.ui.appContainer
import io.github.vlukyanets.lemonflow.ui.minutesText
import io.github.vlukyanets.lemonflow.ui.joinDetails
import io.github.vlukyanets.lemonflow.data.AttachmentMarks
import io.github.vlukyanets.lemonflow.data.db.CatalogFilter
import io.github.vlukyanets.lemonflow.data.AttachmentMarkKind
import io.github.vlukyanets.lemonflow.data.DeleteTarget
import androidx.annotation.StringRes
import androidx.compose.runtime.produceState
import io.github.vlukyanets.lemonflow.ui.attach.AttachmentMark

/**
 * Area colours (CAT-1); stored as ARGB ints, so new ones go at the end and existing values never
 * change. All dark enough for a white check mark; on a dark background [areaColor] rings them.
 */
val AreaColors = listOf(
    0xFF14185C, 0xFF2A9A50, 0xFFD98C00, 0xFFB3261E, 0xFF6750A4, 0xFF00796B,
    0xFF1565C0, 0xFF0097A7, 0xFF689F38, 0xFFE64A19, 0xFFC2185B, 0xFF6D4C41, 0xFF546E7A, 0xFF8E24AA,
).map { it.toInt() }

/**
 * A round area colour. In the dark theme it gets a thin light ring: the navy default, and the
 * other deep colours, all but vanish on a dark background otherwise.
 */
@Composable
private fun Modifier.areaColor(color: Int): Modifier {
    val ring = if (isSystemInDarkTheme()) Modifier.border(1.dp, MaterialTheme.colorScheme.outline, CircleShape) else Modifier
    return clip(CircleShape).background(Color(color)).then(ring)
}

/**
 * What a dialog on this screen is editing. Only one is open at a time. It holds ids, not rows,
 * so it survives rotation ([CatalogDialogSaver]); the rows come from the current state.
 */
private sealed interface CatalogDialog {
    data object NewArea : CatalogDialog
    data class EditArea(val areaId: String) : CatalogDialog
    data class NewProject(val areaId: String?, val parentId: String?) : CatalogDialog
    data class RenameProject(val projectId: String) : CatalogDialog
    data class MoveProject(val projectId: String) : CatalogDialog
    data class MoveItem(val itemId: String) : CatalogDialog
}

/** As a list of strings: the kind, then its ids. An empty list is no dialog. */
private val CatalogDialogSaver = Saver<CatalogDialog?, ArrayList<String?>>(
    save = { dialog ->
        when (dialog) {
            null -> arrayListOf()
            CatalogDialog.NewArea -> arrayListOf("newArea")
            is CatalogDialog.EditArea -> arrayListOf("editArea", dialog.areaId)
            is CatalogDialog.NewProject -> arrayListOf("newProject", dialog.areaId, dialog.parentId)
            is CatalogDialog.RenameProject -> arrayListOf("renameProject", dialog.projectId)
            is CatalogDialog.MoveProject -> arrayListOf("moveProject", dialog.projectId)
            is CatalogDialog.MoveItem -> arrayListOf("moveItem", dialog.itemId)
        }
    },
    restore = { saved ->
        val id = saved.getOrNull(1)
        when (saved.firstOrNull()) {
            "newArea" -> CatalogDialog.NewArea
            "editArea" -> id?.let(CatalogDialog::EditArea)
            "newProject" -> CatalogDialog.NewProject(id, saved.getOrNull(2))
            "renameProject" -> id?.let(CatalogDialog::RenameProject)
            "moveProject" -> id?.let(CatalogDialog::MoveProject)
            "moveItem" -> id?.let(CatalogDialog::MoveItem)
            else -> null
        }
    },
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CatalogScreen(
    onEditItem: (itemId: String?, projectId: String?) -> Unit,
    onOpenAttachments: (projectId: String) -> Unit,
    onOpenUpcoming: () -> Unit,
    onOpenSearch: () -> Unit,
    reveal: String?,
    onRevealed: () -> Unit,
    tabs: @Composable () -> Unit,
) {
    val container = appContainer()
    val vm: CatalogViewModel = viewModel { CatalogViewModel(container) }
    val state by vm.state.collectAsStateWithLifecycle()
    val marks by remember { container.attachments.observeMarks() }.collectAsStateWithLifecycle(AttachmentMarks(emptySet(), emptySet()))
    val snackbar = remember { SnackbarHostState() }
    var dialog by rememberSaveable(stateSaver = CatalogDialogSaver) { mutableStateOf<CatalogDialog?>(null) }
    var menu by remember { mutableStateOf(false) }

    // CAT-9: an area or project picked in the search is opened up in the tree, scrolled to and
    // lit up for a moment. Given up if it doesn't show up soon (deleted meanwhile).
    val listState = rememberLazyListState()
    var flashing by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(reveal) {
        val key = reveal ?: return@LaunchedEffect
        try {
            vm.reveal(key)
            val index = withTimeoutOrNull(2_000) {
                vm.state.mapNotNull { ui -> ui?.nodes?.indexOfFirst { it.key == key }?.takeIf { it >= 0 } }.first()
            } ?: return@LaunchedEffect
            listState.animateScrollToItem(index)
            flashing = key
            delay(1_500)
        } finally {
            flashing = null
            onRevealed()
        }
    }

    val archivedText = stringResource(R.string.message_archived_instead)
    val treeArchivedText = stringResource(R.string.message_tree_archived_instead)
    val cannotMoveText = stringResource(R.string.message_cannot_move)
    val failedText = stringResource(R.string.message_failed)
    LaunchedEffect(vm) {
        vm.messages.collect {
            snackbar.showSnackbar(
                when (it) {
                    CatalogMessage.ArchivedInstead -> archivedText
                    CatalogMessage.TreeArchivedInstead -> treeArchivedText
                    CatalogMessage.CannotMove -> cannotMoveText
                    CatalogMessage.Failed -> failedText
                },
            )
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    // A filtered tree says so, so it isn't taken for the whole catalog.
                    Column {
                        Text(stringResource(R.string.catalog_title))
                        state?.filter?.takeIf { it != CatalogFilter.ACTIVE }?.let {
                            Text(stringResource(filterLabel(it)), style = MaterialTheme.typography.bodySmall)
                        }
                    }
                },
                actions = {
                    IconAction(R.drawable.ic_search, stringResource(R.string.search), onOpenSearch)
                    IconAction(R.drawable.ic_add, stringResource(R.string.new_area), { dialog = CatalogDialog.NewArea })
                    Box {
                        IconAction(R.drawable.ic_more_vert, stringResource(R.string.more), { menu = true })
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.upcoming_title)) },
                                onClick = { menu = false; onOpenUpcoming() },
                            )
                            HorizontalDivider()
                            CatalogFilter.entries.forEach { filter ->
                                DropdownMenuItem(
                                    text = { Text(stringResource(filterLabel(filter))) },
                                    leadingIcon = { RadioButton(selected = state?.filter == filter, onClick = null) },
                                    onClick = { menu = false; vm.setFilter(filter) },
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
        val ui = state ?: return@Scaffold
        Column(Modifier.fillMaxSize().padding(padding.aboveIsland())) {
            if (ui.catalog.areas.isEmpty()) {
                Text(
                    stringResource(R.string.catalog_start_hint),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            } else if (ui.nodes.isEmpty() && ui.filter == CatalogFilter.ARCHIVED) {
                Text(
                    stringResource(R.string.catalog_archive_empty),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            }
            LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(bottom = padding.belowContent())) {
                items(ui.nodes, key = { it.key }) { node ->
                    val flash by animateColorAsState(
                        if (node.key == flashing) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
                        animationSpec = tween(durationMillis = 600),
                        label = "revealed row",
                    )
                    Box(Modifier.background(flash)) {
                        when (node) {
                            is CatalogNode.Area -> AreaRow(node, vm, onDialog = { dialog = it })
                            is CatalogNode.Project -> ProjectRow(
                                node,
                                vm,
                                marked = marks.ofProject(node.project.id),
                                onDialog = { dialog = it },
                                onNewItem = { onEditItem(null, node.project.id) },
                                onAttachments = { onOpenAttachments(node.project.id) },
                            )
                            is CatalogNode.Item -> ItemRow(
                                node,
                                vm,
                                marked = marks.ofItem(node.item.id),
                                onOpen = { onEditItem(node.item.id, null) },
                                onMove = { dialog = CatalogDialog.MoveItem(node.item.id) },
                            )
                        }
                    }
                }
            }
        }
    }

    val catalog = state?.catalog
    when (val d = dialog) {
        null -> Unit
        CatalogDialog.NewArea -> AreaDialog(null, onDismiss = { dialog = null }) { name, color -> vm.addArea(name, color); dialog = null }
        is CatalogDialog.EditArea -> catalog?.areas?.firstOrNull { it.id == d.areaId }?.let { area ->
            AreaDialog(area, onDismiss = { dialog = null }) { name, color ->
                vm.updateArea(area.copy(name = name, color = color)); dialog = null
            }
        }
        is CatalogDialog.NewProject -> TextInputDialog(
            title = stringResource(R.string.new_project),
            initial = "",
            label = stringResource(R.string.name),
            confirm = stringResource(R.string.create),
            onConfirm = { vm.addProject(it, d.areaId, d.parentId); dialog = null },
            onDismiss = { dialog = null },
        )
        is CatalogDialog.RenameProject -> catalog?.project(d.projectId)?.let { project ->
            TextInputDialog(
                title = stringResource(R.string.rename),
                initial = project.name,
                label = stringResource(R.string.name),
                confirm = stringResource(R.string.save),
                onConfirm = { vm.renameProject(project.id, it); dialog = null },
                onDismiss = { dialog = null },
            )
        }
        is CatalogDialog.MoveProject -> {
            val ui = state
            val project = catalog?.project(d.projectId)
            if (ui != null && project != null) {
                val targets = ui.catalog.areas.map { MoveTarget(it.name, areaId = it.id, projectId = null) } +
                    vm.projectTargets(project).map { p ->
                        MoveTarget(ui.catalog.path(p.id).joinToString(" / ") { it.name }, areaId = null, projectId = p.id)
                    }
                MoveDialog(targets, onDismiss = { dialog = null }) { target ->
                    vm.moveProject(project.id, target.areaId, target.projectId); dialog = null
                }
            }
        }
        is CatalogDialog.MoveItem -> {
            val ui = state
            val item = catalog?.items?.firstOrNull { it.id == d.itemId }
            if (ui != null && item != null) {
                val targets = ui.catalog.projects.filter { !ui.catalog.isProjectArchived(it.id) }.map { p ->
                    MoveTarget(ui.catalog.path(p.id).joinToString(" / ") { it.name }, areaId = null, projectId = p.id)
                }.sortedBy { it.label.lowercase() }
                MoveDialog(targets, onDismiss = { dialog = null }) { target ->
                    vm.moveItem(item, target.projectId!!); dialog = null
                }
            }
        }
    }
}

private fun Modifier.indent(depth: Int) = padding(start = (8 + depth * 20).dp)

@Composable
private fun ExpandIcon(expanded: Boolean) {
    Icon(
        painterResource(if (expanded) R.drawable.ic_expand_more else R.drawable.ic_chevron_right),
        contentDescription = null,
        modifier = Modifier.padding(8.dp),
    )
}

@Composable
private fun AreaRow(node: CatalogNode.Area, vm: CatalogViewModel, onDialog: (CatalogDialog) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    val area = node.area
    if (confirmDelete) {
        DeleteDialogs(
            name = area.name,
            target = DeleteTarget.Area(area.id),
            contents = vm.areaDeletionContents(area.id),
            text = R.string.delete_tree_text,
            vm = vm,
            onDelete = { vm.deleteArea(area.id) },
            onDismiss = { confirmDelete = false },
        )
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().clickable { vm.toggle(node) }.indent(0),
    ) {
        ExpandIcon(node.expanded)
        Box(Modifier.size(12.dp).areaColor(area.color))
        Spacer(Modifier.width(12.dp))
        Text(
            area.name,
            style = MaterialTheme.typography.titleMedium,
            textDecoration = if (area.archived) TextDecoration.LineThrough else null,
            modifier = Modifier.weight(1f),
        )
        Box {
            IconAction(R.drawable.ic_more_vert, stringResource(R.string.more_for, area.name), { menu = true })
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text(stringResource(R.string.new_project)) }, onClick = { menu = false; onDialog(CatalogDialog.NewProject(area.id, null)) })
                DropdownMenuItem(text = { Text(stringResource(R.string.edit)) }, onClick = { menu = false; onDialog(CatalogDialog.EditArea(area.id)) })
                DropdownMenuItem(text = { Text(stringResource(R.string.move_up)) }, onClick = { menu = false; vm.moveArea(area, up = true) })
                DropdownMenuItem(text = { Text(stringResource(R.string.move_down)) }, onClick = { menu = false; vm.moveArea(area, up = false) })
                DropdownMenuItem(
                    text = { Text(stringResource(if (area.archived) R.string.unarchive else R.string.archive)) },
                    onClick = { menu = false; vm.updateArea(area.copy(archived = !area.archived)) },
                )
                DropdownMenuItem(text = { Text(stringResource(R.string.delete)) }, onClick = { menu = false; confirmDelete = true })
            }
        }
    }
}

@Composable
private fun ProjectRow(
    node: CatalogNode.Project,
    vm: CatalogViewModel,
    marked: AttachmentMarkKind?,
    onDialog: (CatalogDialog) -> Unit,
    onNewItem: () -> Unit,
    onAttachments: () -> Unit,
) {
    var menu by remember { mutableStateOf(false) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    val project = node.project
    if (confirmDelete) {
        DeleteDialogs(
            name = project.name,
            target = DeleteTarget.Project(project.id),
            contents = vm.deletionContents(listOf(project.id)),
            text = R.string.delete_tree_text,
            vm = vm,
            onDelete = { vm.deleteProject(project.id) },
            onDismiss = { confirmDelete = false },
        )
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().clickable { vm.toggle(node) }.indent(node.depth),
    ) {
        ExpandIcon(node.expanded)
        // One weighted child: two (text + spacer) split the free width and left the menu mid-row.
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
            Text(
                project.name,
                style = MaterialTheme.typography.bodyLarge,
                color = if (node.archived) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                textDecoration = if (project.archived) TextDecoration.LineThrough else null,
                modifier = Modifier.weight(1f, fill = false),
            )
            marked?.let { AttachmentMark(it, Modifier.padding(start = 6.dp)) }
        }
        Box {
            IconAction(R.drawable.ic_more_vert, stringResource(R.string.more_for, project.name), { menu = true })
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text(stringResource(R.string.new_item)) }, onClick = { menu = false; onNewItem() })
                DropdownMenuItem(text = { Text(stringResource(R.string.new_subproject)) }, onClick = { menu = false; onDialog(CatalogDialog.NewProject(null, project.id)) })
                DropdownMenuItem(text = { Text(stringResource(R.string.attachments)) }, onClick = { menu = false; onAttachments() })
                DropdownMenuItem(text = { Text(stringResource(R.string.rename)) }, onClick = { menu = false; onDialog(CatalogDialog.RenameProject(project.id)) })
                DropdownMenuItem(text = { Text(stringResource(R.string.move_to)) }, onClick = { menu = false; onDialog(CatalogDialog.MoveProject(project.id)) })
                DropdownMenuItem(
                    text = { Text(stringResource(if (project.archived) R.string.unarchive else R.string.archive)) },
                    onClick = { menu = false; vm.setProjectArchived(project.id, !project.archived) },
                )
                DropdownMenuItem(text = { Text(stringResource(R.string.delete)) }, onClick = { menu = false; confirmDelete = true })
            }
        }
    }
}

/**
 * CAT-6: asks before an item, a project or an area is deleted, saying what goes with it
 * ([contents], null for an item); one with history is archived instead. Either way a second,
 * last confirmation follows: of the deletion, or, after "With history" (offered when there is
 * history), of deleting that history too.
 */
@Composable
private fun DeleteDialogs(
    name: String,
    target: DeleteTarget,
    contents: DeletionContents?,
    @StringRes text: Int,
    vm: CatalogViewModel,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    var step by rememberSaveable { mutableStateOf(DeleteStep.FIRST) }
    val days by produceState(0, target) { value = vm.historyDays(target) }
    val error = MaterialTheme.colorScheme.error

    if (step == DeleteStep.SURE) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.delete_sure_title, name)) },
            text = { Text(stringResource(R.string.delete_sure_text)) },
            confirmButton = {
                TextButton(onClick = { onDismiss(); onDelete() }) { Text(stringResource(R.string.delete), color = error) }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        )
        return
    }
    if (step == DeleteStep.WITH_HISTORY) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.delete_history_title, name)) },
            text = { Text(pluralStringResource(R.plurals.delete_history_text, days, days)) },
            confirmButton = {
                TextButton(onClick = { onDismiss(); vm.deleteWithHistory(target) }) {
                    Text(stringResource(R.string.delete_with_history_confirm), color = error)
                }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
        )
        return
    }

    val projects = contents?.projects ?: 0
    val items = contents?.items ?: 0
    val parts = listOfNotNull(
        pluralStringResource(R.plurals.delete_count_projects, projects, projects).takeIf { projects > 0 },
        pluralStringResource(R.plurals.delete_count_items, items, items).takeIf { items > 0 },
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.delete_item_title, name)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (parts.isNotEmpty()) Text(stringResource(R.string.delete_tree_contents, parts.joinToString(", ")))
                Text(stringResource(text))
            }
        },
        confirmButton = {
            Row {
                // The last resort, offered only when there is history to lose.
                if (days > 0) TextButton(onClick = { step = DeleteStep.WITH_HISTORY }) { Text(stringResource(R.string.delete_with_history), color = error) }
                TextButton(onClick = { step = DeleteStep.SURE }) { Text(stringResource(R.string.delete), color = error) }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

private enum class DeleteStep { FIRST, SURE, WITH_HISTORY }

@Composable
private fun ItemRow(node: CatalogNode.Item, vm: CatalogViewModel, marked: AttachmentMarkKind?, onOpen: () -> Unit, onMove: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    val item = node.item
    val inactive = item.state == ItemState.ARCHIVED || item.state == ItemState.DONE
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onOpen).indent(node.depth).padding(start = 40.dp),
    ) {
        Column(Modifier.weight(1f).heightIn(min = 40.dp).padding(vertical = 6.dp), verticalArrangement = Arrangement.Center) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    item.title,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (inactive) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                    textDecoration = if (inactive) TextDecoration.LineThrough else null,
                    modifier = Modifier.weight(1f, fill = false),
                )
                marked?.let { AttachmentMark(it, Modifier.padding(start = 6.dp)) }
            }
            val details = listOfNotNull(
                when (item.kind) {
                    ItemKind.ONE_OFF -> null
                    ItemKind.RECURRING -> stringResource(R.string.kind_recurring)
                    ItemKind.TIME_BOX -> stringResource(R.string.kind_time_box)
                },
                if (item.measure == Measure.CHECK) stringResource(R.string.measure_check) else item.defaultMinutes?.let { minutesText(it.toLong()) },
                // CAT-10, FIX-1: when it is meant for.
                item.scheduledDate?.let { LocalDate.parse(it).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)) },
                item.fixedTime?.let { stringResource(R.string.at_time, timeText(LocalTime.parse(it))) },
            )
            if (details.isNotEmpty()) {
                Text(details.joinDetails(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        // CAT-8: labels, not buttons (a chip with a no-op click looked and read as tappable).
        if (node.today) DayLabel(stringResource(R.string.today))
        if (node.tomorrow) DayLabel(stringResource(R.string.tomorrow), Modifier.padding(start = 4.dp))
        Box {
            IconAction(R.drawable.ic_more_vert, stringResource(R.string.more_for, item.title), { menu = true })
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text(stringResource(R.string.move_to)) }, onClick = { menu = false; onMove() })
                DropdownMenuItem(
                    text = { Text(stringResource(if (item.state == ItemState.ARCHIVED) R.string.unarchive else R.string.archive)) },
                    onClick = { menu = false; vm.setItemArchived(item.id, item.state != ItemState.ARCHIVED) },
                )
                DropdownMenuItem(text = { Text(stringResource(R.string.delete)) }, onClick = { menu = false; confirmDelete = true })
            }
        }
    }
    // Deleting can't be undone, and it sits right below Archive: ask first.
    if (confirmDelete) {
        DeleteDialogs(
            name = item.title,
            target = DeleteTarget.Item(item.id),
            contents = null,
            text = R.string.delete_item_text,
            vm = vm,
            onDelete = { vm.deleteItem(item.id) },
            onDismiss = { confirmDelete = false },
        )
    }
}

/** "Today" / "Tomorrow" beside a catalog item that is planned there. */
@Composable
private fun DayLabel(text: String, modifier: Modifier = Modifier) {
    Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.secondaryContainer, modifier = modifier) {
        Text(
            text,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun AreaDialog(area: AreaEntity?, onDismiss: () -> Unit, onSave: (String, Int) -> Unit) {
    var name by rememberSaveable { mutableStateOf(area?.name.orEmpty()) }
    var color by rememberSaveable { mutableIntStateOf(area?.color ?: AreaColors.first()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (area == null) R.string.new_area else R.string.edit)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text(stringResource(R.string.name)) }, singleLine = true)
                // Same-size swatches in wrapping rows; the chosen one carries a check mark.
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    AreaColors.forEachIndexed { index, c ->
                        // A 48 dp touch target around the 32 dp swatch, and a name for screen readers.
                        val label = stringResource(R.string.colour_n, index + 1, AreaColors.size)
                        Box(
                            contentAlignment = Alignment.Center,
                            modifier = Modifier
                                .selectable(selected = c == color, role = Role.RadioButton) { color = c }
                                .semantics { contentDescription = label }
                                .minimumInteractiveComponentSize()
                                .size(32.dp)
                                .areaColor(c),
                        ) {
                            if (c == color) Icon(painterResource(R.drawable.ic_check), contentDescription = null, tint = Color.White, modifier = Modifier.size(20.dp))
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(name, color) }, enabled = name.isNotBlank()) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

private data class MoveTarget(val label: String, val areaId: String?, val projectId: String?)

private fun filterLabel(filter: CatalogFilter): Int = when (filter) {
    CatalogFilter.ACTIVE -> R.string.catalog_show_active
    CatalogFilter.ARCHIVED -> R.string.catalog_show_archived
    CatalogFilter.ALL -> R.string.catalog_show_all
}

@Composable
private fun MoveDialog(targets: List<MoveTarget>, onDismiss: () -> Unit, onPick: (MoveTarget) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.move_to)) },
        text = {
            LazyColumn {
                items(targets, key = { (it.areaId ?: "") + "/" + (it.projectId ?: "") }) { target ->
                    Text(
                        target.label,
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.fillMaxWidth().clickable { onPick(target) }.padding(vertical = 12.dp),
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
