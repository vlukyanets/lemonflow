package io.github.vlukyanets.lemonflow.ui.settings

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import io.github.vlukyanets.lemonflow.AppContainer
import io.github.vlukyanets.lemonflow.R
import io.github.vlukyanets.lemonflow.data.HistoryCsvLabels
import io.github.vlukyanets.lemonflow.domain.backup.BackupException
import io.github.vlukyanets.lemonflow.domain.backup.BackupFile
import io.github.vlukyanets.lemonflow.domain.day.DateRange
import io.github.vlukyanets.lemonflow.domain.day.ExportPeriod
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

/** A backup file picked to restore from; [encrypted] files ask for their password. */
data class PickedBackup(val encrypted: Boolean)

/**
 * Backup and restore (spec: Backup). The export asks for the password first and keeps it here
 * while the system file picker is open, so it never goes into saved state; an empty password,
 * once the owner confirms it, writes the backup unencrypted (BAK-5). The restore reads the
 * picked file first, then asks for its password (when encrypted) and for consent to replace
 * everything.
 */
class BackupViewModel(private val app: AppContainer) : ViewModel() {
    private val _askingExport = MutableStateFlow(false)
    val askingExport: StateFlow<Boolean> = _askingExport

    private val _restoring = MutableStateFlow<PickedBackup?>(null)

    /** The file picked to restore from; its dialog shows while set. */
    val restoring: StateFlow<PickedBackup?> = _restoring

    private val _restoreError = MutableStateFlow<Int?>(null)
    val restoreError: StateFlow<Int?> = _restoreError

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy

    private val _messages = Channel<Int>(Channel.BUFFERED)

    /** One-off results for the snackbar. */
    val messages = _messages.receiveAsFlow()

    /** Set while the file picker is open; empty means unencrypted. */
    private var exportPassword: CharArray? = null

    /** The picked file while its restore dialog shows. */
    private var restoreFile: Pair<ContentResolver, Uri>? = null

    fun askExport() {
        _askingExport.value = true
    }

    fun cancelExport() {
        _askingExport.value = false
        exportPassword?.fill('\u0000')
        exportPassword = null
    }

    /** The password is set (empty: unencrypted); the file picker comes next. */
    fun exportChosen(password: String) {
        _askingExport.value = false
        exportPassword = password.toCharArray()
    }

    fun export(resolver: ContentResolver, uri: Uri) {
        val password = exportPassword ?: return
        exportPassword = null
        viewModelScope.launch {
            _busy.value = true
            val result = runCatching {
                val output = withContext(Dispatchers.IO) { requireNotNull(resolver.openOutputStream(uri, "wt")) }
                app.exportBackup(output, password.takeIf { it.isNotEmpty() })
            }
            password.fill('\u0000')
            if (result.isFailure) {
                // Don't leave an empty or half-written file behind.
                withContext(Dispatchers.IO) { runCatching { DocumentsContract.deleteDocument(resolver, uri) } }
            }
            _busy.value = false
            _messages.send(if (result.isSuccess) R.string.backup_saved else R.string.backup_write_failed)
        }
    }

    private val _askingCsv = MutableStateFlow(false)

    /** DAY-10: the period dialog shows while set. */
    val askingCsv: StateFlow<Boolean> = _askingCsv

    /** The period picked, as days (null: all), while the file picker is open; [csvChosen] tells it from none. */
    private var csvRange: DateRange? = null
    private var csvChosen = false

    fun askCsv() {
        _askingCsv.value = true
    }

    fun cancelCsv() {
        _askingCsv.value = false
        csvChosen = false
    }

    /** The period is picked ([period] null: [custom] dates); returns its days on the logical today, the file picker comes next. */
    suspend fun chooseCsv(period: ExportPeriod?, custom: DateRange?): DateRange? {
        _askingCsv.value = false
        val today = runCatching { app.days.refresh() }.getOrElse { LocalDate.now() }
        csvRange = if (period == null) custom else period.range(today)
        csvChosen = true
        return csvRange
    }

    /** DAY-10: writes the history of the period picked as CSV into the file picked. */
    fun exportHistory(resolver: ContentResolver, uri: Uri, labels: HistoryCsvLabels) {
        if (!csvChosen) return
        csvChosen = false
        val range = csvRange
        viewModelScope.launch {
            _busy.value = true
            val result = runCatching {
                val output = withContext(Dispatchers.IO) { requireNotNull(resolver.openOutputStream(uri, "wt")) }
                app.historyExport.write(output, labels, range)
            }
            if (result.isFailure) withContext(Dispatchers.IO) { runCatching { DocumentsContract.deleteDocument(resolver, uri) } }
            _busy.value = false
            _messages.send(if (result.isSuccess) R.string.history_exported else R.string.backup_write_failed)
        }
    }

    /** Reads the start of the picked file, then shows the restore dialog for it. */
    fun askRestore(resolver: ContentResolver, uri: Uri) {
        viewModelScope.launch {
            _busy.value = true
            val read = runCatching { withContext(Dispatchers.IO) { requireNotNull(resolver.openInputStream(uri)).use { it.readNBytes(4) } } }
            _busy.value = false
            read.onSuccess { head ->
                restoreFile = resolver to uri
                _restoreError.value = null
                _restoring.value = PickedBackup(encrypted = BackupFile.isSealed(head))
            }.onFailure {
                _messages.send(R.string.backup_read_failed)
            }
        }
    }

    fun cancelRestore() {
        if (_busy.value) return
        _restoring.value = null
        restoreFile = null
    }

    fun restore(password: String) {
        val (resolver, uri) = restoreFile ?: return
        val picked = _restoring.value ?: return
        viewModelScope.launch {
            _busy.value = true
            _restoreError.value = null
            val chars = password.toCharArray()
            val result = runCatching { app.restoreBackup({ requireNotNull(resolver.openInputStream(uri)) }, chars.takeIf { picked.encrypted }) }
            chars.fill('\u0000')
            _busy.value = false
            result.onSuccess {
                _restoring.value = null
                restoreFile = null
                _messages.send(R.string.backup_restored)
            }.onFailure { e ->
                _restoreError.value = when ((e as? BackupException)?.reason) {
                    BackupException.Reason.WRONG_PASSWORD -> R.string.backup_error_password
                    BackupException.Reason.NOT_A_BACKUP, null -> R.string.backup_error_not_backup
                    BackupException.Reason.NEWER_FORMAT -> R.string.backup_error_newer
                    BackupException.Reason.OTHER_SCHEMA -> R.string.backup_error_schema
                    BackupException.Reason.DAMAGED -> R.string.backup_error_damaged
                }
            }
        }
    }

    override fun onCleared() {
        exportPassword?.fill('\u0000')
    }
}

@Composable
fun BackupSection(vm: BackupViewModel, snackbar: SnackbarHostState) {
    val resolver = LocalContext.current.applicationContext.contentResolver
    val askingExport by vm.askingExport.collectAsStateWithLifecycle()
    val restoring by vm.restoring.collectAsStateWithLifecycle()
    val restoreError by vm.restoreError.collectAsStateWithLifecycle()
    val busy by vm.busy.collectAsStateWithLifecycle()

    val onCreated: (Uri?) -> Unit = { uri -> if (uri != null) vm.export(resolver, uri) else vm.cancelExport() }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream"), onCreated)
    val createPlain = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json"), onCreated)
    // Any type: the provider may not know the file's extension.
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { vm.askRestore(resolver, it) } }
    val labels = HistoryCsvLabels(
        header = listOf(
            stringResource(R.string.csv_date),
            stringResource(R.string.csv_start),
            stringResource(R.string.csv_end),
            stringResource(R.string.csv_minutes),
            stringResource(R.string.csv_kind),
            stringResource(R.string.csv_title),
            stringResource(R.string.csv_project),
            stringResource(R.string.csv_area),
        ),
        planned = stringResource(R.string.csv_kind_planned),
        unplanned = stringResource(R.string.unplanned_work),
        interruption = stringResource(R.string.interruption),
    )
    val createCsv = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri != null) vm.exportHistory(resolver, uri, labels) else vm.cancelCsv()
    }
    val askingCsv by vm.askingCsv.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val texts = mapOf(
        R.string.history_exported to stringResource(R.string.history_exported),
        R.string.backup_saved to stringResource(R.string.backup_saved),
        R.string.backup_write_failed to stringResource(R.string.backup_write_failed),
        R.string.backup_restored to stringResource(R.string.backup_restored),
        R.string.backup_read_failed to stringResource(R.string.backup_read_failed),
        R.string.backup_error_not_backup to stringResource(R.string.backup_error_not_backup),
    )
    LaunchedEffect(vm) {
        vm.messages.collect { snackbar.showSnackbar(texts.getValue(it)) }
    }

    SettingRow(stringResource(R.string.backup_export), null, stringResource(R.string.backup_export_hint), enabled = !busy) { vm.askExport() }
    SettingRow(stringResource(R.string.backup_restore), null, stringResource(R.string.backup_restore_hint), enabled = !busy) {
        open.launch(arrayOf("*/*"))
    }

    val date = LocalDate.now().toString()
    val resources = LocalResources.current
    SettingRow(stringResource(R.string.history_export), null, stringResource(R.string.history_export_hint), enabled = !busy) { vm.askCsv() }
    if (askingCsv) {
        CsvPeriodDialog(onDismiss = vm::cancelCsv) { period, custom ->
            scope.launch {
                val range = vm.chooseCsv(period, custom)
                val days = range?.let { if (it.from == it.to) "${it.from}" else "${it.from}_${it.to}" } ?: date
                createCsv.launch(resources.getString(R.string.history_file_name, days))
            }
        }
    }
    val fileName = stringResource(R.string.backup_file_name, date)
    val plainName = stringResource(R.string.backup_file_name_plain, date)
    if (askingExport) {
        ExportDialog(onDismiss = vm::cancelExport) { password ->
            vm.exportChosen(password)
            if (password.isNotEmpty()) create.launch(fileName) else createPlain.launch(plainName)
        }
    }
    val picked = restoring
    if (picked != null) {
        RestoreDialog(picked.encrypted, busy, restoreError, onDismiss = vm::cancelRestore, onConfirm = vm::restore)
    } else if (busy) {
        AlertDialog(
            onDismissRequest = {},
            confirmButton = {},
            text = { WorkingIndicator() },
        )
    }
}

@Composable
private fun ExportDialog(onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    // Plain remember: a password is not written into saved state; rotation clears the fields.
    var password by remember { mutableStateOf("") }
    var repeat by remember { mutableStateOf("") }
    // BAK-5: an empty password asks once more before the file is written in the clear.
    var confirmingPlain by remember { mutableStateOf(false) }
    if (confirmingPlain) {
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(stringResource(R.string.backup_plain_title)) },
            text = { Text(stringResource(R.string.backup_plain_warning), style = MaterialTheme.typography.bodyMedium) },
            confirmButton = {
                TextButton(onClick = { onConfirm("") }) {
                    Text(stringResource(R.string.backup_plain_confirm), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = { TextButton(onClick = { confirmingPlain = false }) { Text(stringResource(R.string.backup_back)) } },
        )
        return
    }
    val empty = password.isEmpty() && repeat.isEmpty()
    val short = password.length < MIN_PASSWORD
    val mismatch = repeat.isNotEmpty() && repeat != password
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.backup_export)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                PasswordField(password, R.string.backup_password, if (password.isNotEmpty() && short) R.string.backup_password_short else null) { password = it }
                PasswordField(repeat, R.string.backup_password_repeat, if (mismatch) R.string.backup_password_mismatch else null) { repeat = it }
                Text(stringResource(R.string.backup_password_warning), style = MaterialTheme.typography.bodySmall)
                Text(
                    stringResource(R.string.backup_password_empty_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    stringResource(R.string.backup_files_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = empty || (!short && repeat == password),
                onClick = { if (empty) confirmingPlain = true else onConfirm(password) },
            ) { Text(stringResource(R.string.backup_continue)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun RestoreDialog(encrypted: Boolean, busy: Boolean, @StringRes error: Int?, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var password by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.backup_restore)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.backup_restore_warning), style = MaterialTheme.typography.bodyMedium)
                if (encrypted) {
                    PasswordField(password, R.string.backup_password, error, enabled = !busy) { password = it }
                } else {
                    Text(stringResource(R.string.backup_restore_plain), style = MaterialTheme.typography.bodySmall)
                    error?.let { Text(stringResource(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error) }
                }
                if (busy) WorkingIndicator()
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && (!encrypted || password.isNotEmpty()), onClick = { onConfirm(password) }) {
                Text(stringResource(R.string.backup_restore_confirm), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun PasswordField(value: String, @StringRes label: Int, @StringRes error: Int?, enabled: Boolean = true, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(stringResource(label)) },
        isError = error != null,
        supportingText = error?.let { { Text(stringResource(it)) } },
        enabled = enabled,
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
private fun WorkingIndicator() {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.backup_working), style = MaterialTheme.typography.bodyMedium)
        LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}

private const val MIN_PASSWORD = 8
