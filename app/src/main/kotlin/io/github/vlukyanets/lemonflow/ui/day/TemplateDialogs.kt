package io.github.vlukyanets.lemonflow.ui.day

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.vlukyanets.lemonflow.R
import io.github.vlukyanets.lemonflow.data.db.DayTemplateSummary
import io.github.vlukyanets.lemonflow.data.db.TemplateItemWithTitle
import io.github.vlukyanets.lemonflow.ui.IconAction
import io.github.vlukyanets.lemonflow.ui.joinDetails
import io.github.vlukyanets.lemonflow.ui.minutesText
import io.github.vlukyanets.lemonflow.ui.timeText
import java.time.LocalTime

/** PLAN-13: the saved day templates. A tap adds one to the day; the pencil opens its editor. */
@Composable
fun TemplatesDialog(
    templates: List<DayTemplateSummary>,
    onApply: (String) -> Unit,
    onEdit: (DayTemplateSummary) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.templates_title)) },
        text = {
            if (templates.isEmpty()) {
                Text(stringResource(R.string.templates_empty))
            } else {
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(templates, key = { it.id }) { template ->
                        Row(
                            Modifier.fillMaxWidth().clickable { onApply(template.id) }.padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(template.name, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(
                                    pluralStringResource(R.plurals.template_items, template.items, template.items),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            IconAction(R.drawable.ic_edit, stringResource(R.string.edit_named, template.name), { onEdit(template) })
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/**
 * PLAN-13: a template's name and items. Items can be moved and taken out, or all replaced with
 * the shown day's plan as it is now; nothing is written before Save. Delete asks first: a
 * deleted template has no undo.
 */
@Composable
fun TemplateEditorDialog(
    draft: TemplateDraft,
    dayHasItems: Boolean,
    onChange: (TemplateDraft) -> Unit,
    onTakeDay: () -> Unit,
    onSave: () -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    var deleting by rememberSaveable { mutableStateOf(false) }
    var replacing by rememberSaveable { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.template_edit_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = draft.name,
                    onValueChange = { onChange(draft.copy(name = it)) },
                    label = { Text(stringResource(R.string.name)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                if (draft.items.isEmpty()) {
                    Text(
                        stringResource(R.string.template_no_items),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                LazyColumn(Modifier.heightIn(max = 300.dp)) {
                    // An item may be in a template twice (PLAN-4); its place as loaded is unique and
                    // moves with it until saved.
                    itemsIndexed(draft.items, key = { _, it -> it.row.sortOrder }) { index, item ->
                        TemplateItemRow(
                            item,
                            onUp = { onChange(draft.copy(items = draft.items.moved(index, index - 1))) }.takeIf { index > 0 },
                            onDown = { onChange(draft.copy(items = draft.items.moved(index, index + 1))) }.takeIf { index < draft.items.lastIndex },
                            onRemove = { onChange(draft.copy(items = draft.items.filterIndexed { i, _ -> i != index })) },
                        )
                    }
                }
                Row {
                    TextButton(onClick = { replacing = true }, enabled = dayHasItems) { Text(stringResource(R.string.template_take_day)) }
                    TextButton(onClick = { deleting = true }) { Text(stringResource(R.string.delete), color = MaterialTheme.colorScheme.error) }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onSave, enabled = draft.name.isNotBlank() && draft.items.isNotEmpty()) { Text(stringResource(R.string.save)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )

    if (replacing) {
        AlertDialog(
            onDismissRequest = { replacing = false },
            title = { Text(stringResource(R.string.template_take_day_title)) },
            text = { Text(stringResource(R.string.template_take_day_text)) },
            confirmButton = { TextButton(onClick = { onTakeDay(); replacing = false }) { Text(stringResource(R.string.template_take_day_confirm)) } },
            dismissButton = { TextButton(onClick = { replacing = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (deleting) {
        AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text(stringResource(R.string.template_delete_title)) },
            text = { Text(stringResource(R.string.template_delete_text, draft.name)) },
            confirmButton = { TextButton(onClick = { deleting = false; onDelete() }) { Text(stringResource(R.string.delete)) } },
            dismissButton = { TextButton(onClick = { deleting = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun TemplateItemRow(item: TemplateItemWithTitle, onUp: (() -> Unit)?, onDown: (() -> Unit)?, onRemove: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.weight(1f)) {
            Text(item.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val row = item.row
            val details = listOfNotNull(
                row.fixedTime?.let { from ->
                    val start = timeText(LocalTime.parse(from))
                    row.fixedEndTime?.let { "$start – ${timeText(LocalTime.parse(it))}" } ?: start
                },
                row.plannedMinutes?.takeIf { row.fixedEndTime == null }?.let { minutesText(it.toLong()) },
            )
            if (details.isNotEmpty()) {
                Text(details.joinDetails(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        IconAction(R.drawable.ic_expand_more, stringResource(R.string.move_up_named, item.title), { onUp?.invoke() }, enabled = onUp != null, iconModifier = Modifier.rotate(180f))
        IconAction(R.drawable.ic_expand_more, stringResource(R.string.move_down_named, item.title), { onDown?.invoke() }, enabled = onDown != null)
        IconAction(R.drawable.ic_close, stringResource(R.string.template_remove_named, item.title), onRemove)
    }
}

private fun <T> List<T>.moved(from: Int, to: Int): List<T> = toMutableList().apply { add(to, removeAt(from)) }
