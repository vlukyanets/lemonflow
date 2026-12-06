package io.github.vlukyanets.lemonflow.ui.day

import androidx.compose.foundation.clickable
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.vlukyanets.lemonflow.R
import io.github.vlukyanets.lemonflow.data.db.ItemEntity
import io.github.vlukyanets.lemonflow.domain.model.Measure
import io.github.vlukyanets.lemonflow.ui.minutesText
import io.github.vlukyanets.lemonflow.ui.joinDetails

/**
 * PLAN-1: the catalog slides up; tapping an item adds it to the selected day and the sheet
 * stays open. Recurring items due that day come first (PLAN-5); search covers the tree (CAT-9).
 * A title that matches no item can be created on the spot (CAT-11, quick add); [focusSearch]
 * opens the keyboard at once, for the "Quick add" shortcut.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AddSheet(
    items: List<SheetItem>,
    onAdd: (ItemEntity) -> Unit,
    onCreate: (String) -> Unit,
    onDismiss: () -> Unit,
    onOpenCatalog: () -> Unit,
    focusSearch: Boolean = false,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val title = query.trim()
    val shown = items.filter { title.isEmpty() || it.item.title.contains(title, ignoreCase = true) }
    val focus = remember { FocusRequester() }
    if (focusSearch) LaunchedEffect(Unit) { focus.requestFocus() }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = { Text(stringResource(R.string.search_or_create)) },
            leadingIcon = { Icon(painterResource(R.drawable.ic_search), contentDescription = null) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = {
                // Done on the keyboard creates the item when nothing in the catalog has that title.
                if (title.isNotEmpty() && items.none { it.item.title.equals(title, ignoreCase = true) }) {
                    onCreate(title)
                    query = ""
                }
            }),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp).focusRequester(focus),
        )
        if (title.isNotEmpty() && items.none { it.item.title.equals(title, ignoreCase = true) }) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onCreate(title); query = "" }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                Icon(painterResource(R.drawable.ic_add), contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Column(Modifier.weight(1f).padding(start = 16.dp)) {
                    Text(stringResource(R.string.quick_add_create, title), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.primary)
                    Text(stringResource(R.string.quick_add_hint), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        if (items.isEmpty() && title.isEmpty()) {
            Text(
                stringResource(R.string.catalog_empty_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(16.dp),
            )
            // Not a dead end: the catalog is where items come from.
            TextButton(onClick = onOpenCatalog, modifier = Modifier.padding(horizontal = 8.dp)) { Text(stringResource(R.string.open_catalog)) }
        }
        LazyColumn(Modifier.padding(top = 8.dp)) {
            items(shown, key = { it.item.id }) { entry ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier
                        .fillMaxWidth()
                        // PLAN-4: a recurring or occasional item already on the day goes on it once more.
                        .clickable(enabled = entry.addable) { onAdd(entry.item) }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            entry.item.title,
                            style = MaterialTheme.typography.bodyLarge,
                            color = if (entry.addable) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        val minutes = entry.item.defaultMinutes?.takeIf { entry.item.measure == Measure.DURATION }
                        val details = listOfNotNull(entry.path.takeIf { it.isNotEmpty() }, minutes?.let { minutesText(it.toLong()) })
                        Text(details.joinDetails(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    when {
                        entry.onSelectedDay -> AssistChip(
                            onClick = { onAdd(entry.item) },
                            enabled = entry.addable,
                            label = {
                                Text(if (entry.onDay > 1) stringResource(R.string.on_this_day_count, entry.onDay) else stringResource(R.string.on_this_day))
                            },
                        )
                        entry.due -> AssistChip(onClick = { onAdd(entry.item) }, label = { Text(stringResource(R.string.due)) })
                    }
                }
            }
        }
    }
}
