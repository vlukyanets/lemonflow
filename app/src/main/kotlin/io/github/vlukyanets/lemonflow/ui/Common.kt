package io.github.vlukyanets.lemonflow.ui

import android.content.Context
import android.text.format.DateFormat
import androidx.annotation.DrawableRes
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.material3.LocalTextStyle
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.ui.Alignment
import io.github.vlukyanets.lemonflow.domain.plan.TimeWindow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlin.math.abs
import io.github.vlukyanets.lemonflow.AppContainer
import io.github.vlukyanets.lemonflow.LemonFlowApp
import io.github.vlukyanets.lemonflow.R
import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.Locale

fun Context.appContainer(): AppContainer = (applicationContext as LemonFlowApp).container

@Composable
fun appContainer(): AppContainer = LocalContext.current.appContainer()

/** "45 min", "1 h", "1 h 20 min". */
@Composable
fun minutesText(minutes: Long): String {
    val h = minutes / 60
    val m = minutes % 60
    return when {
        h == 0L -> stringResource(R.string.duration_min, m)
        m == 0L -> stringResource(R.string.duration_h, h)
        else -> stringResource(R.string.duration_h_min, h, m)
    }
}

@Composable
fun durationText(duration: Duration): String = minutesText(duration.toMinutes())

/** A stopwatch reading: "4:07", "1:02:30". */
fun stopwatchText(duration: Duration): String {
    val total = duration.seconds.coerceAtLeast(0)
    val h = total / 3600
    val m = total % 3600 / 60
    val s = total % 60
    return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s) else String.format(Locale.ROOT, "%d:%02d", m, s)
}

/** Tabular figures, so a ticking stopwatch keeps its width. */
val TabularFigures = TextStyle(fontFeatureSettings = "tnum")

/**
 * [base] as measured at [at], kept growing second by second while shown: a running timer.
 * Only the composable showing it recomposes each second.
 */
@Composable
fun liveDuration(base: Duration, at: Instant): Duration {
    val now by produceState(Instant.now()) {
        while (true) {
            value = Instant.now()
            delay(1_000 - System.currentTimeMillis() % 1_000)
        }
    }
    return base + Duration.between(at, now).coerceAtLeast(Duration.ZERO)
}

/** A clock time in the device's current zone, 12 or 24 h as the device is set (TRK-10). */
@Composable
fun timeText(instant: Instant): String = timeText(instant.atZone(ZoneId.systemDefault()).toLocalTime())

@Composable
fun timeText(time: LocalTime): String {
    val pattern = if (DateFormat.is24HourFormat(LocalContext.current)) "HH:mm" else "h:mm a"
    return time.format(DateTimeFormatter.ofPattern(pattern))
}

/** "09:00-09:30" with the typographic dash; [end] null for a range still open ("09:00-..."). */
@Composable
fun timeRangeText(start: Instant, end: Instant?): String =
    end?.let { stringResource(R.string.time_range, timeText(start), timeText(it)) }
        ?: stringResource(R.string.time_range_open, timeText(start))

/** The details of a row on one line, joined by the separator string. */
@Composable
fun List<String>.joinDetails(): String = joinToString(stringResource(R.string.separator))

/**
 * One of a few options as connected buttons, all of one height: a label that wraps to a second
 * line (Russian, Ukrainian, a wide font, large text) makes the whole row taller, not only its
 * own button. No check mark: the fill marks the choice, as everywhere in the app.
 */
@Composable
fun <T> ChoiceRow(
    options: List<T>,
    selected: T,
    label: @Composable (T) -> String,
    modifier: Modifier = Modifier,
    onSelect: (T) -> Unit,
) {
    SingleChoiceSegmentedButtonRow(modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
        options.forEachIndexed { index, option ->
            SegmentedButton(
                selected = option == selected,
                onClick = { onSelect(option) },
                shape = SegmentedButtonDefaults.itemShape(index, options.size),
                icon = {},
                // Less than the default 12 dp at the sides: "Нерегулярный" fits a third of a phone's width.
                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                modifier = Modifier.fillMaxHeight(),
            ) {
                // A word too long for its button breaks at a syllable with a hyphen, never mid-syllable.
                Text(
                    label(option),
                    maxLines = 2,
                    textAlign = TextAlign.Center,
                    style = LocalTextStyle.current.copy(hyphens = Hyphens.Auto, lineBreak = LineBreak.Paragraph),
                )
            }
        }
    }
}

@Composable
fun IconAction(@DrawableRes icon: Int, description: String, onClick: () -> Unit, enabled: Boolean = true, iconModifier: Modifier = Modifier) {
    IconButton(onClick = onClick, enabled = enabled) {
        Icon(painterResource(icon), contentDescription = description, modifier = iconModifier)
    }
}

/**
 * A whole-number field; empty means null. Numbers above [max] can't be typed.
 *
 * It shows what is typed, not [value]: callers may store something else for an empty field
 * (0 for a buffer) and may hand the value back late (through the database). Echoing that
 * into the field while typing put "0" back under the cursor, so clearing it and typing 3 gave
 * "30". The field takes [value] again only while it doesn't have focus, e.g. once loaded and
 * after editing ends, when an empty field shows what was stored for it.
 */
@Composable
fun MinutesField(label: String, value: Int?, onChange: (Int?) -> Unit, modifier: Modifier = Modifier, max: Int = 9999, enabled: Boolean = true) {
    var text by rememberSaveable { mutableStateOf(value?.toString().orEmpty()) }
    var focused by remember { mutableStateOf(false) }
    LaunchedEffect(value, focused) {
        if (!focused) text = value?.toString().orEmpty()
    }
    OutlinedTextField(
        value = text,
        onValueChange = { new ->
            val number = new.toIntOrNull()
            if (new.length <= 4 && new.all(Char::isDigit) && (number == null || number <= max)) {
                text = new
                onChange(number)
            }
        },
        label = { Text(label) },
        singleLine = true,
        enabled = enabled,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = modifier.onFocusChanged { focused = it.isFocused },
    )
}

/** Asks for one line of text; [allowEmpty] for optional titles. */
@Composable
fun TextInputDialog(
    title: String,
    initial: String,
    label: String,
    confirm: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
    allowEmpty: Boolean = false,
) {
    var text by rememberSaveable { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(value = text, onValueChange = { text = it }, label = { Text(label) }, singleLine = true)
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(text) }, enabled = allowEmpty || text.isNotBlank()) { Text(confirm) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/** A read-only field that picks one of [options] (key to label) from a menu. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun <K> DropdownField(
    label: String,
    options: List<Pair<K, String>>,
    selected: K,
    onSelect: (K) -> Unit,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }, modifier = modifier) {
        OutlinedTextField(
            value = options.firstOrNull { it.first == selected }?.second.orEmpty(),
            onValueChange = {},
            readOnly = true,
            singleLine = true,
            label = { Text(label) },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded) },
            modifier = Modifier.fillMaxWidth().menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { (key, text) ->
                DropdownMenuItem(text = { Text(text) }, onClick = { onSelect(key); expanded = false })
            }
        }
    }
}

/**
 * A horizontal swipe across the screen moves between days: right goes to the earlier day,
 * left to the later one (mirrored in right-to-left layouts). Vertical scrolling is unaffected.
 */
fun Modifier.swipeDays(onEarlier: (() -> Unit)?, onLater: (() -> Unit)?): Modifier = composed {
    val threshold = with(LocalDensity.current) { 96.dp.toPx() }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val earlier by rememberUpdatedState(onEarlier)
    val later by rememberUpdatedState(onLater)
    pointerInput(Unit) {
        var total = 0f
        detectHorizontalDragGestures(
            onDragStart = { total = 0f },
            onDragEnd = {
                val towardsEarlier = if (rtl) total < 0 else total > 0
                if (abs(total) >= threshold) (if (towardsEarlier) earlier else later)?.invoke()
            },
            onHorizontalDrag = { _, delta -> total += delta },
        )
    }
}

/**
 * FIX-1, FIX-7: the "from" and "to" times, each switched on or off. [withTo] false (checklist
 * items) shows "from" alone. Turning "to" on puts it [minutes] after "from"; a "to" equal to
 * "from" is not taken. With both on, the window's length shows below.
 */
@Composable
fun TimeWindowFields(
    from: LocalTime?,
    to: LocalTime?,
    onChange: (from: LocalTime?, to: LocalTime?) -> Unit,
    modifier: Modifier = Modifier,
    withTo: Boolean = true,
    minutes: Int? = null,
    /** What a time switched on starts from when the other one is off; 09:00 if null. */
    base: LocalTime? = null,
) {
    val start = base ?: LocalTime.of(9, 0)
    Column(modifier) {
        TimeToggle(R.string.time_from, from, default = { to?.minusMinutes((minutes ?: DEFAULT_WINDOW).toLong()) ?: start }) { time ->
            if (time == null || time != to) onChange(time, to)
        }
        if (withTo) {
            TimeToggle(R.string.time_to, to, default = { TimeWindow.endAfter(from ?: start, minutes ?: DEFAULT_WINDOW) }) { time ->
                if (time == null || time != from) onChange(from, time)
            }
            val window = if (from != null && to != null) TimeWindow.minutes(from, to) else null
            if (window != null) {
                Text(
                    stringResource(R.string.window_length, durationText(Duration.ofMinutes(window.toLong()))),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun TimeToggle(label: Int, time: LocalTime?, default: () -> LocalTime, onChange: (LocalTime?) -> Unit) {
    var picking by rememberSaveable { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Switch(checked = time != null, onCheckedChange = { on -> onChange(if (on) default() else null) })
        Text(stringResource(label), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = 12.dp).weight(1f))
        if (time != null) TextButton(onClick = { picking = true }) { Text(timeText(time), style = MaterialTheme.typography.titleMedium) }
    }
    if (picking && time != null) {
        TimePickerDialog(stringResource(label), time, onDismiss = { picking = false }) {
            onChange(it.withSecond(0).withNano(0))
            picking = false
        }
    }
}

private const val DEFAULT_WINDOW = 60

/** CAT-10: an optional day; null means the item has no date. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OptionalDateField(date: LocalDate?, onChange: (LocalDate?) -> Unit, modifier: Modifier = Modifier) {
    var picking by rememberSaveable { mutableStateOf(false) }
    Column(modifier) {
        Text(stringResource(R.string.scheduled_date), style = MaterialTheme.typography.bodyLarge)
        Text(
            date?.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)) ?: stringResource(R.string.scheduled_date_none),
            style = MaterialTheme.typography.bodyMedium,
            color = if (date != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row {
            TextButton(onClick = { picking = true }) { Text(stringResource(R.string.set_date)) }
            if (date != null) TextButton(onClick = { onChange(null) }) { Text(stringResource(R.string.clear)) }
        }
    }
    if (picking) {
        // The picker works in UTC midnights; the date itself has no zone.
        val state = rememberDatePickerState(initialSelectedDateMillis = (date ?: LocalDate.now()).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let { onChange(Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate()) }
                    picking = false
                }) { Text(stringResource(R.string.ok)) }
            },
            dismissButton = { TextButton(onClick = { picking = false }) { Text(stringResource(R.string.cancel)) } },
        ) { DatePicker(state = state) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimePickerDialog(title: String, initial: LocalTime, onDismiss: () -> Unit, onConfirm: (LocalTime) -> Unit) {
    val state = rememberTimePickerState(
        initialHour = initial.hour,
        initialMinute = initial.minute,
        is24Hour = DateFormat.is24HourFormat(LocalContext.current),
    )
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { TimePicker(state = state) } },
        confirmButton = {
            TextButton(onClick = { onConfirm(LocalTime.of(state.hour, state.minute)) }) { Text(stringResource(R.string.ok)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
