package io.github.vlukyanets.lemonflow.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.vlukyanets.lemonflow.R
import io.github.vlukyanets.lemonflow.domain.day.DateRange
import io.github.vlukyanets.lemonflow.domain.day.ExportPeriod
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * DAY-10: which days a history export covers: a preset period, or dates picked. [onConfirm]
 * gets the period, or null and the dates picked.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CsvPeriodDialog(onDismiss: () -> Unit, onConfirm: (ExportPeriod?, DateRange?) -> Unit) {
    // Null: the dates picked.
    var period by rememberSaveable { mutableStateOf<ExportPeriod?>(ExportPeriod.ALL) }
    var from by rememberSaveable { mutableStateOf<LocalDate?>(null) }
    var to by rememberSaveable { mutableStateOf<LocalDate?>(null) }
    var picking by rememberSaveable { mutableStateOf(false) }
    val custom = from?.let { start -> to?.let { end -> DateRange(start, end) } }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.history_export)) },
        text = {
            Column(Modifier.selectableGroup()) {
                ExportPeriod.entries.forEach { option ->
                    PeriodRow(periodLabel(option), period == option) { period = option }
                }
                val format = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
                val customLabel = custom?.let { stringResource(R.string.csv_period_range, it.from.format(format), it.to.format(format)) }
                    ?: stringResource(R.string.csv_period_custom)
                PeriodRow(customLabel, period == null) {
                    period = null
                    picking = true
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(period, custom.takeIf { period == null }) }, enabled = period != null || custom != null) {
                Text(stringResource(R.string.csv_export))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )

    if (picking) {
        // The picker works in UTC midnights; the dates themselves have no zone.
        fun millis(date: LocalDate?) = date?.atStartOfDay(ZoneOffset.UTC)?.toInstant()?.toEpochMilli()
        fun date(millis: Long?) = millis?.let { Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() }
        val state = rememberDateRangePickerState(initialSelectedStartDateMillis = millis(from), initialSelectedEndDateMillis = millis(to))
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        from = date(state.selectedStartDateMillis)
                        // One day picked: that day alone.
                        to = date(state.selectedEndDateMillis) ?: from
                        picking = false
                    },
                    enabled = state.selectedStartDateMillis != null,
                ) { Text(stringResource(R.string.ok)) }
            },
            dismissButton = { TextButton(onClick = { picking = false }) { Text(stringResource(R.string.cancel)) } },
        ) {
            DateRangePicker(state = state, modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun PeriodRow(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected, role = Role.RadioButton, onClick = onClick)
            .padding(vertical = 12.dp),
    ) {
        RadioButton(selected = selected, onClick = null)
        Text(label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = 16.dp))
    }
}

@Composable
private fun periodLabel(period: ExportPeriod): String = stringResource(
    when (period) {
        ExportPeriod.ALL -> R.string.csv_period_all
        ExportPeriod.LAST_7_DAYS -> R.string.csv_period_last_7
        ExportPeriod.LAST_30_DAYS -> R.string.csv_period_last_30
        ExportPeriod.THIS_MONTH -> R.string.csv_period_this_month
        ExportPeriod.LAST_MONTH -> R.string.csv_period_last_month
    },
)
