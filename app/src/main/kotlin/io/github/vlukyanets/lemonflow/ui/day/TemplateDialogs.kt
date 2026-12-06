package io.github.vlukyanets.lemonflow.ui.day

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.vlukyanets.lemonflow.R
import io.github.vlukyanets.lemonflow.data.db.DayTemplateSummary
import io.github.vlukyanets.lemonflow.ui.IconAction
import io.github.vlukyanets.lemonflow.ui.TextInputDialog

/**
 * PLAN-13: the saved day templates. A tap adds one to the day; each row can be renamed or
 * deleted (after a confirmation: a deleted template has no undo).
 */
@Composable
fun TemplatesDialog(
    templates: List<DayTemplateSummary>,
    onApply: (String) -> Unit,
    onRename: (String, String) -> Unit,
    onDelete: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var renaming by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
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
                            IconAction(R.drawable.ic_edit, stringResource(R.string.rename_named, template.name), { renaming = template.id })
                            IconAction(R.drawable.ic_delete, stringResource(R.string.delete_named, template.name), { deleting = template.id })
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )

    templates.firstOrNull { it.id == renaming }?.let { template ->
        TextInputDialog(
            title = stringResource(R.string.rename),
            initial = template.name,
            label = stringResource(R.string.name),
            confirm = stringResource(R.string.save),
            onConfirm = { name -> onRename(template.id, name); renaming = null },
            onDismiss = { renaming = null },
        )
    }
    templates.firstOrNull { it.id == deleting }?.let { template ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.template_delete_title)) },
            text = { Text(stringResource(R.string.template_delete_text, template.name)) },
            confirmButton = { TextButton(onClick = { onDelete(template.id); deleting = null }) { Text(stringResource(R.string.delete)) } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}
