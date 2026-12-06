package io.github.vlukyanets.lemonflow.ui.day

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.vlukyanets.lemonflow.R
import io.github.vlukyanets.lemonflow.ui.ChoiceRow
import io.github.vlukyanets.lemonflow.domain.attach.Attachments
import io.github.vlukyanets.lemonflow.domain.catalog.SharedDraft
import java.net.URI

/** Where a shared item goes: a day's plan, or the catalog only. */
private enum class ShareTarget(val day: DayChoice?, val label: Int) {
    TODAY(DayChoice.TODAY, R.string.today),
    TOMORROW(DayChoice.TOMORROW, R.string.tomorrow),
    CATALOG(null, R.string.share_catalog_only),
}

/**
 * CAT-12: the form for a text or link shared from another app: its title (editable), what will
 * be attached, and the day. [onAdd] gets the title and the day (null: the catalog only).
 */
@Composable
fun ShareDialog(draft: SharedDraft, onAdd: (title: String, day: DayChoice?) -> Unit, onDismiss: () -> Unit) {
    var title by rememberSaveable(draft) { mutableStateOf(draft.title) }
    var target by rememberSaveable(draft) { mutableStateOf(ShareTarget.TODAY) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.share_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text(stringResource(R.string.title)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(stringResource(R.string.share_hint), style = MaterialTheme.typography.bodySmall)
                draft.attachment?.let { attachment ->
                    val link = Attachments.linkOf(attachment)
                    Text(
                        if (link != null) {
                            stringResource(R.string.share_attached_link, runCatching { URI(link).host }.getOrNull() ?: link)
                        } else {
                            stringResource(R.string.share_attached_text, Attachments.titleOf(attachment))
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                ChoiceRow(ShareTarget.entries, target, { stringResource(it.label) }) { target = it }
            }
        },
        confirmButton = {
            TextButton(enabled = title.isNotBlank(), onClick = { onAdd(title.trim(), target.day) }) {
                Text(stringResource(R.string.share_add))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
