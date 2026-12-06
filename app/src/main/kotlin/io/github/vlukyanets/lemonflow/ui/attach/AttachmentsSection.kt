package io.github.vlukyanets.lemonflow.ui.attach

import android.net.Uri
import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.RadioButton
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.Role
import androidx.core.net.toUri
import io.github.vlukyanets.lemonflow.data.db.AttachmentStorage
import io.github.vlukyanets.lemonflow.data.AttachmentMarkKind
import kotlinx.coroutines.flow.map
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.vlukyanets.lemonflow.AppContainer
import io.github.vlukyanets.lemonflow.R
import io.github.vlukyanets.lemonflow.data.AttachmentOwner
import io.github.vlukyanets.lemonflow.data.db.AttachmentEntity
import io.github.vlukyanets.lemonflow.domain.attach.AttachmentKind
import io.github.vlukyanets.lemonflow.ui.IconAction
import io.github.vlukyanets.lemonflow.ui.appContainer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The attachments of one item or project as a list to add to and take from (spec: Attachments).
 * Files stay where they are on the phone; where the list goes is up to the subclass.
 */
abstract class AttachmentHost(protected val app: AppContainer, protected val scope: CoroutineScope) {
    /** Null until loaded. */
    abstract val attachments: StateFlow<List<AttachmentEntity>?>

    private val _importing = MutableStateFlow(0)

    /** Picked files being attached (a preview is made for each). */
    val importing: StateFlow<Int> = _importing

    private val _failures = Channel<Unit>(Channel.CONFLATED)

    /** A picked file that couldn't be attached. */
    val failures = _failures.receiveAsFlow()

    protected abstract suspend fun attach(ids: List<String>)

    abstract fun detach(id: String)

    /** [copy]: the app keeps copies of its own; otherwise the files stay where they are (ATT-3). */
    fun addFiles(uris: List<Uri>, copy: Boolean) {
        if (uris.isEmpty()) return
        _importing.update { it + uris.size }
        scope.launch {
            val ids = mutableListOf<String>()
            for (uri in uris) {
                try {
                    ids += app.attachments.importFile(uri, copy)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    _failures.trySend(Unit)
                } finally {
                    _importing.update { it - 1 }
                }
            }
            if (ids.isNotEmpty()) attachOrReport(ids)
        }
    }

    fun addText(title: String, text: String) {
        scope.launch {
            runCatching { app.attachments.createText(title, text) }
                .onSuccess { attachOrReport(listOf(it)) }
                .onFailure { if (it is CancellationException) throw it else _failures.trySend(Unit) }
        }
    }

    /** Attaches what is in the library already. */
    fun addExisting(ids: List<String>) {
        if (ids.isNotEmpty()) scope.launch { attachOrReport(ids) }
    }

    /** A failure is said on screen (as for a file), not left to end the app. */
    private suspend fun attachOrReport(ids: List<String>) {
        try {
            attach(ids)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            _failures.trySend(Unit)
        }
    }
}

/** The item editor's list: kept here and saved with the item, or dropped with its other edits. */
@OptIn(ExperimentalCoroutinesApi::class)
class DraftAttachments(
    app: AppContainer,
    scope: CoroutineScope,
    /** The list as it was when the process ended, from the editor's saved state. */
    restored: List<String>? = null,
    load: suspend () -> List<String>,
) : AttachmentHost(app, scope) {
    private val ids = MutableStateFlow<List<String>?>(null)
    private var original: List<String>? = null

    /** The list as picked; null until loaded. */
    val picked: StateFlow<List<String>?> = ids

    init {
        scope.launch {
            val loaded = runCatching { load() }.getOrDefault(emptyList())
            original = loaded
            ids.update { picked -> ((restored ?: loaded) + picked.orEmpty()).distinct() }
        }
    }

    override val attachments: StateFlow<List<AttachmentEntity>?> =
        ids.flatMapLatest { list -> list?.let(app.attachments::observeByIds) ?: flowOf(null) }.stateIn(scope, SharingStarted.Eagerly, null)

    val current: List<String> get() = ids.value.orEmpty()

    val changed: Boolean get() = ids.value != null && ids.value != original

    override suspend fun attach(ids: List<String>) {
        this.ids.update { (it.orEmpty() + ids).distinct() }
    }

    override fun detach(id: String) {
        ids.update { it?.minus(id) }
    }
}

/** A project's or item's list outside the editor: every change is saved at once. */
class LinkedAttachments(app: AppContainer, scope: CoroutineScope, private val owner: AttachmentOwner) : AttachmentHost(app, scope) {
    override val attachments: StateFlow<List<AttachmentEntity>?> = app.attachments.observe(owner).stateIn(scope, SharingStarted.Eagerly, null)

    override suspend fun attach(ids: List<String>) = app.attachments.attach(owner, ids)

    override fun detach(id: String) {
        scope.launch { runCatching { app.attachments.detach(owner, id) } }
    }
}

/** The list with an Attach button: photos and videos, files, a text or link, or the library. */
@Composable
fun AttachmentsSection(host: AttachmentHost, onOpen: (String) -> Unit, modifier: Modifier = Modifier) {
    val list by host.attachments.collectAsStateWithLifecycle()
    val importing by host.importing.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val app = appContainer()
    val storage by remember { app.settings.observe().map { it.attachmentStorage } }.collectAsStateWithLifecycle(null)
    var menu by remember { mutableStateOf(false) }
    var writing by rememberSaveable { mutableStateOf(false) }
    var picking by rememberSaveable { mutableStateOf(false) }
    // Picked files waiting for the owner to choose how to keep them; strings so they survive rotation.
    var choosing by rememberSaveable { mutableStateOf<List<String>>(emptyList()) }
    val picked: (List<Uri>) -> Unit = { uris ->
        when (storage) {
            AttachmentStorage.LINK -> host.addFiles(uris, copy = false)
            AttachmentStorage.COPY -> host.addFiles(uris, copy = true)
            else -> choosing = uris.map(Uri::toString)
        }
    }
    // Both pickers grant read access that can be kept past restarts.
    val media = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(), picked)
    // Any type; the system picker shows Drive, Downloads and other providers too.
    val documents = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), picked)
    val failed = stringResource(R.string.attachment_add_failed)
    LaunchedEffect(host) {
        host.failures.collect { Toast.makeText(context, failed, Toast.LENGTH_LONG).show() }
    }

    Column(modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.attachments), style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
            Box {
                TextButton(onClick = { menu = true }) {
                    Icon(painterResource(R.drawable.ic_attach_file), contentDescription = null, modifier = Modifier.size(18.dp))
                    Text(stringResource(R.string.attach), modifier = Modifier.padding(start = 8.dp))
                }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    MenuItem(R.drawable.ic_image, R.string.attach_media) {
                        menu = false
                        media.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
                    }
                    MenuItem(R.drawable.ic_description, R.string.attach_file) {
                        menu = false
                        documents.launch(arrayOf("*/*"))
                    }
                    MenuItem(R.drawable.ic_notes, R.string.attach_text) {
                        menu = false
                        writing = true
                    }
                    MenuItem(R.drawable.ic_attach_file, R.string.attach_from_library) {
                        menu = false
                        picking = true
                    }
                }
            }
        }
        list?.forEach { attachment ->
            AttachmentRow(attachment, onClick = { onOpen(attachment.id) }) {
                IconAction(R.drawable.ic_close, stringResource(R.string.detach_named, attachment.name), { host.detach(attachment.id) })
            }
        }
        if (importing > 0) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 8.dp)) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                Text(stringResource(R.string.attachment_adding), style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(start = 12.dp))
            }
        }
        if (list?.isEmpty() == true && importing == 0) {
            Text(stringResource(R.string.no_attachments), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }

    if (writing) {
        TextAttachmentDialog(null, onDismiss = { writing = false }) { title, text ->
            writing = false
            host.addText(title, text)
        }
    }
    if (picking) {
        LibraryPicker(exclude = list.orEmpty().map { it.id }.toSet(), onDismiss = { picking = false }) { host.addExisting(it) }
    }
    if (choosing.isNotEmpty()) {
        StorageChoiceDialog(choosing.size, onDismiss = { choosing = emptyList() }) { copy, remember ->
            host.addFiles(choosing.map(String::toUri), copy)
            choosing = emptyList()
            if (remember) {
                val storage = if (copy) AttachmentStorage.COPY else AttachmentStorage.LINK
                app.scope.launch { runCatching { app.settings.update { it.copy(attachmentStorage = storage) } } }
            }
        }
    }
}

/** ATT-3: link the picked files where they are, or keep copies in the app; optionally for good. */
@Composable
private fun StorageChoiceDialog(count: Int, onDismiss: () -> Unit, onChoose: (copy: Boolean, remember: Boolean) -> Unit) {
    var copy by rememberSaveable { mutableStateOf(false) }
    var remember by rememberSaveable { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (count == 1) stringResource(R.string.attach_how_one) else pluralStringResource(R.plurals.attach_how, count, count)) },
        text = {
            Column(Modifier.selectableGroup()) {
                StorageOption(!copy, R.string.storage_link, R.string.storage_link_hint) { copy = false }
                StorageOption(copy, R.string.storage_copy, R.string.storage_copy_hint) { copy = true }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp).toggleable(remember, role = Role.Checkbox) { remember = it },
                ) {
                    Checkbox(checked = remember, onCheckedChange = null)
                    Column(Modifier.padding(start = 12.dp)) {
                        Text(stringResource(R.string.remember_choice), style = MaterialTheme.typography.bodyLarge)
                        Text(
                            stringResource(R.string.remember_choice_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onChoose(copy, remember) }) { Text(stringResource(R.string.attach)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun StorageOption(selected: Boolean, label: Int, hint: Int, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.Top,
        modifier = Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton, onClick = onClick).padding(vertical = 6.dp),
    ) {
        RadioButton(selected = selected, onClick = null)
        Column(Modifier.padding(start = 12.dp)) {
            Text(stringResource(label), style = MaterialTheme.typography.bodyLarge)
            Text(stringResource(hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun MenuItem(@DrawableRes icon: Int, label: Int, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(stringResource(label)) },
        leadingIcon = { Icon(painterResource(icon), contentDescription = null) },
        onClick = onClick,
    )
}

/** One attachment: preview or kind icon, name, and size, address or first line. */
@Composable
fun AttachmentRow(attachment: AttachmentEntity, onClick: (() -> Unit)?, details: String? = null, trailing: @Composable () -> Unit = {}) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(vertical = 4.dp),
    ) {
        AttachmentThumb(attachment, 44.dp)
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(attachment.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                details ?: attachmentDetails(attachment),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        trailing()
    }
}

/** Size for a file (or that it can't be read any more), the address of a link, a text's start. */
@Composable
fun attachmentDetails(attachment: AttachmentEntity): String {
    val context = LocalContext.current
    val app = appContainer()
    return when {
        attachment.isFile -> {
            val readable by produceState(true, attachment.uri) { value = app.attachments.isReadable(attachment) }
            val size = if (attachment.size >= 0) Formatter.formatShortFileSize(context, attachment.size) else null
            val copy = if (attachment.stored) stringResource(R.string.attachment_copy_mark) else null
            when {
                !readable -> stringResource(R.string.attachment_unavailable_short)
                else -> listOfNotNull(size, copy).joinToString(stringResource(R.string.separator))
            }
        }
        else -> attachment.text.orEmpty().lineSequence().map(String::trim).firstOrNull(String::isNotEmpty).orEmpty()
    }
}

/**
 * A small paperclip after a title: the item or project has attachments; a faint one when it only
 * sees those of a project above it (ATT-2).
 */
@Composable
fun AttachmentMark(kind: AttachmentMarkKind, modifier: Modifier = Modifier) {
    Icon(
        painterResource(R.drawable.ic_attach_file),
        contentDescription = stringResource(if (kind == AttachmentMarkKind.OWN) R.string.has_attachments else R.string.has_project_attachments),
        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (kind == AttachmentMarkKind.OWN) 1f else 0.38f),
        modifier = modifier.size(16.dp),
    )
}

@DrawableRes
fun kindIcon(kind: AttachmentKind): Int = when (kind) {
    AttachmentKind.TEXT -> R.drawable.ic_notes
    AttachmentKind.LINK -> R.drawable.ic_link
    AttachmentKind.IMAGE -> R.drawable.ic_image
    AttachmentKind.VIDEO -> R.drawable.ic_movie
    AttachmentKind.DOCUMENT -> R.drawable.ic_description
}

@Composable
fun AttachmentThumb(attachment: AttachmentEntity, size: Dp) {
    val app = appContainer()
    val bitmap by produceState<ImageBitmap?>(null, attachment.id) {
        value = if (attachment.isFile) runCatching { app.attachments.thumbnail(attachment.id)?.asImageBitmap() }.getOrNull() else null
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier.size(size).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
    ) {
        val image = bitmap
        if (image != null) {
            Image(image, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Icon(painterResource(kindIcon(attachment.kind)), contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** A new text or link, or [editing] one; the title may stay empty. */
@Composable
fun TextAttachmentDialog(editing: AttachmentEntity?, onDismiss: () -> Unit, onSave: (title: String, text: String) -> Unit) {
    var title by rememberSaveable { mutableStateOf(editing?.name.orEmpty()) }
    var text by rememberSaveable { mutableStateOf(editing?.text.orEmpty()) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (editing == null) R.string.attach_text else R.string.edit)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text(stringResource(R.string.attachment_title_optional)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text(stringResource(R.string.attachment_text_or_link)) },
                    minLines = 3,
                    maxLines = 10,
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(stringResource(R.string.attachment_text_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton(onClick = { onSave(title, text) }, enabled = text.isNotBlank()) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Attaching from the library: what was attached before, picked without copying anything again. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryPicker(exclude: Set<String>, onDismiss: () -> Unit, onPick: (List<String>) -> Unit) {
    val app = appContainer()
    val library by remember { app.attachments.observeLibrary() }.collectAsStateWithLifecycle(null)
    var query by rememberSaveable { mutableStateOf("") }
    var chosen by remember { mutableStateOf(listOf<String>()) }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.padding(horizontal = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.attach_from_library), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Button(enabled = chosen.isNotEmpty(), onClick = { onPick(chosen); onDismiss() }) {
                    Text(stringResource(R.string.attach_count, chosen.size))
                }
            }
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                label = { Text(stringResource(R.string.search)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
            )
            val shown = library.orEmpty().map { it.attachment }.filter { it.id !in exclude }.filter { a ->
                query.isBlank() || a.name.contains(query.trim(), ignoreCase = true) || a.text?.contains(query.trim(), ignoreCase = true) == true
            }
            if (library != null && shown.isEmpty()) {
                Text(
                    stringResource(R.string.library_nothing),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(vertical = 24.dp),
                )
            }
            LazyColumn(Modifier.fillMaxWidth()) {
                items(shown, key = { it.id }) { attachment ->
                    val selected = attachment.id in chosen
                    AttachmentRow(attachment, onClick = { chosen = if (selected) chosen - attachment.id else chosen + attachment.id }) {
                        Checkbox(checked = selected, onCheckedChange = null, modifier = Modifier.padding(end = 12.dp))
                    }
                }
            }
        }
    }
}
