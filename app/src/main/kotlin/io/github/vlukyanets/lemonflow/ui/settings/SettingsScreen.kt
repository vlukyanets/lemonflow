package io.github.vlukyanets.lemonflow.ui.settings

import android.app.Activity
import android.app.LocaleManager
import android.content.Intent
import android.media.RingtoneManager
import android.net.Uri
import android.os.LocaleList
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import java.util.Locale
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.RadioButton
import androidx.core.net.toUri
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Switch
import io.github.vlukyanets.lemonflow.data.db.AppFont
import io.github.vlukyanets.lemonflow.data.db.StickyDetail
import io.github.vlukyanets.lemonflow.data.db.StickyMode
import io.github.vlukyanets.lemonflow.data.db.ThemeMode
import androidx.compose.material3.TextButton
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.GenericShape
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import io.github.vlukyanets.lemonflow.ui.aboveIsland
import io.github.vlukyanets.lemonflow.ui.belowContent
import androidx.compose.ui.unit.em
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.vlukyanets.lemonflow.AppContainer
import io.github.vlukyanets.lemonflow.R
import io.github.vlukyanets.lemonflow.data.Settings
import io.github.vlukyanets.lemonflow.ui.ChoiceRow
import io.github.vlukyanets.lemonflow.ui.DropdownField
import io.github.vlukyanets.lemonflow.ui.minutesText
import io.github.vlukyanets.lemonflow.ui.MinutesField
import io.github.vlukyanets.lemonflow.ui.TimePickerDialog
import io.github.vlukyanets.lemonflow.ui.appContainer
import io.github.vlukyanets.lemonflow.ui.lock.AppLock
import io.github.vlukyanets.lemonflow.ui.timeText
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class SettingsViewModel(private val app: AppContainer) : ViewModel() {
    val settings: StateFlow<Settings?> = app.settings.observe().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Fair, so writes land in the order they were made. */
    private val writes = Mutex()

    private val _failed = Channel<Unit>(Channel.CONFLATED)

    /** A write failed; the screen says so. */
    val failed: Flow<Unit> = _failed.receiveAsFlow()

    /**
     * Applies [change] to the settings as stored now, one write at a time: typing "12" fast
     * must not end as "1", and editing two fields quickly must not undo the first.
     */
    fun update(change: (Settings) -> Settings) {
        viewModelScope.launch {
            writes.withLock { runCatching { app.settings.update(change) }.onFailure { _failed.trySend(Unit) } }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(onOpenAbout: () -> Unit, onOpenAttachments: () -> Unit, tabs: @Composable () -> Unit) {
    val container = appContainer()
    val vm: SettingsViewModel = viewModel { SettingsViewModel(container) }
    val settings by vm.settings.collectAsStateWithLifecycle()
    val backupVm: BackupViewModel = viewModel { BackupViewModel(container) }
    val snackbar = remember { SnackbarHostState() }
    var picking by rememberSaveable { mutableStateOf<String?>(null) }
    // BAK-7: 0 none, 1 the first confirmation, 2 the last one.
    var resetStep by rememberSaveable { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val failedText = stringResource(R.string.message_failed)
    LaunchedEffect(vm) { vm.failed.collect { snackbar.showSnackbar(failedText) } }
    // Starts parsing the licenses JSON now, so the licenses screen (About -> licenses) has it when opened.
    LaunchedEffect(container) { container.licenses }
    val context = LocalContext.current
    // Re-checked on every resume: the owner may come back from the system notification settings.
    var blocked by remember { mutableStateOf(false) }
    var exact by remember { mutableStateOf(true) }
    var lockAvailable by remember { mutableStateOf(true) }
    // The app's language (spec: Constraints, Languages): kept by the system, not in the database,
    // so the system's per-app language setting and this one are the same thing.
    val locales = remember(context) { context.getSystemService(LocaleManager::class.java) }
    var language by remember { mutableStateOf(appLanguage(locales)) }
    LifecycleResumeEffect(container) {
        language = appLanguage(locales)
        blocked = !container.sticky.isAllowedBySystem()
        exact = container.reminders.canBeExact()
        lockAvailable = container.lock.isAvailable()
        onPauseOrDispose {}
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_title)) },
            )
        },
        bottomBar = tabs,
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        val s = settings ?: return@Scaffold
        // The content runs on under the tab island; its end scrolls up to just above it.
        // imePadding: the keyboard shrinks the scroll area, so a focused field at the bottom stays
        // visible (the island is under the keyboard then).
        val above = padding.aboveIsland()
        Column(Modifier.fillMaxSize().padding(above).consumeWindowInsets(above).imePadding().verticalScroll(rememberScrollState())) {
            GroupHeader(stringResource(R.string.settings_group_day), first = true)
            SettingRow(stringResource(R.string.day_start), timeText(s.dayStart), stringResource(R.string.day_start_hint)) { picking = "start" }
            SettingRow(stringResource(R.string.close_time), timeText(s.closeTime), stringResource(R.string.close_time_hint)) { picking = "close" }
            Text(
                stringResource(R.string.default_buffers),
                style = settingTitle,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                MinutesField(stringResource(R.string.buffer_before), s.bufferBeforeMinutes, { m -> vm.update { it.copy(bufferBeforeMinutes = m ?: 0) } }, Modifier.weight(1f))
                MinutesField(stringResource(R.string.buffer_after), s.bufferAfterMinutes, { m -> vm.update { it.copy(bufferAfterMinutes = m ?: 0) } }, Modifier.weight(1f))
            }

            GroupHeader(stringResource(R.string.settings_group_notifications))
            val stickyOn = s.stickyMode != StickyMode.OFF
            val showBlocked = stickyOn && blocked
            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                Text(stringResource(R.string.sticky_setting), style = settingTitle)
                Choice(StickyMode.entries, s.stickyMode, {
                    stringResource(
                        when (it) {
                            StickyMode.PERSISTENT -> R.string.sticky_mode_persistent
                            StickyMode.DISMISSIBLE -> R.string.sticky_mode_dismissible
                            StickyMode.OFF -> R.string.sticky_mode_off
                        },
                    )
                }) { mode -> vm.update { it.copy(stickyMode = mode) } }
                Text(
                    stringResource(
                        when {
                            showBlocked -> R.string.sticky_setting_blocked
                            s.stickyMode == StickyMode.PERSISTENT -> R.string.sticky_mode_persistent_hint
                            s.stickyMode == StickyMode.DISMISSIBLE -> R.string.sticky_mode_dismissible_hint
                            else -> R.string.sticky_mode_off_hint
                        },
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (showBlocked) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (showBlocked) {
                TextButton(
                    onClick = {
                        context.startActivity(
                            Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName),
                        )
                    },
                    modifier = Modifier.padding(horizontal = 8.dp),
                ) { Text(stringResource(R.string.open_system_settings)) }
            }
            if (stickyOn) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    Text(stringResource(R.string.sticky_detail), style = settingTitle)
                    Choice(StickyDetail.entries, s.stickyDetail, {
                        stringResource(if (it == StickyDetail.COUNT) R.string.sticky_detail_count else R.string.sticky_detail_list)
                    }) { detail -> vm.update { it.copy(stickyDetail = detail) } }
                    Text(
                        stringResource(R.string.sticky_detail_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            // Spec: Reminders (REM-1, REM-3).
            SwitchRow(stringResource(R.string.reminders_setting), stringResource(R.string.reminders_setting_hint), s.reminders) { on ->
                vm.update { it.copy(reminders = on) }
            }
            if (s.reminders) {
                MinutesField(
                    stringResource(R.string.reminder_lead),
                    s.reminderLeadMinutes,
                    { m -> vm.update { it.copy(reminderLeadMinutes = (m ?: 0).coerceIn(0, 60)) } },
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    max = 60,
                )
                if (!exact) {
                    Text(
                        stringResource(R.string.reminders_inexact),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
                    )
                    TextButton(
                        onClick = {
                            context.startActivity(
                                Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, "package:${context.packageName}".toUri()),
                            )
                        },
                        modifier = Modifier.padding(horizontal = 8.dp),
                    ) { Text(stringResource(R.string.reminders_allow_exact)) }
                }
                Spacer(Modifier.height(8.dp))
            }
            // REM-7: how alarms sound, whether reminders are on or not.
            AlarmSoundSettings(s, vm) { container.reminders.testAlarm(s) }
            // DAY-9.
            SwitchRow(stringResource(R.string.day_summary_setting), stringResource(R.string.day_summary_setting_hint), s.daySummary) { on ->
                vm.update { it.copy(daySummary = on) }
            }
            // PLAN-14.
            SwitchRow(stringResource(R.string.plan_nudge_setting), stringResource(R.string.plan_nudge_setting_hint), s.planNudgeTime != null) { on ->
                vm.update { it.copy(planNudgeTime = if (on) it.planNudgeTime ?: Settings.DEFAULT_PLAN_NUDGE else null) }
            }
            s.planNudgeTime?.let { time ->
                SettingRow(stringResource(R.string.plan_nudge_time), timeText(time), null) { picking = "nudge" }
            }

            GroupHeader(stringResource(R.string.settings_group_appearance))
            Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
                Text(stringResource(R.string.theme), style = settingTitle)
                Choice(ThemeMode.entries, s.theme, {
                    stringResource(
                        when (it) {
                            ThemeMode.SYSTEM -> R.string.theme_system
                            ThemeMode.LIGHT -> R.string.theme_light
                            ThemeMode.DARK -> R.string.theme_dark
                        },
                    )
                }) { mode -> vm.update { it.copy(theme = mode) } }
            }
            Column(Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
                Text(stringResource(R.string.font), style = settingTitle)
                Choice(AppFont.entries, s.font, {
                    stringResource(if (it == AppFont.OPEN_DYSLEXIC) R.string.font_open_dyslexic else R.string.font_system)
                }) { font -> vm.update { it.copy(font = font) } }
                Text(
                    stringResource(R.string.font_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            SettingRow(stringResource(R.string.language), languageName(language), null) { picking = "language" }

            GroupHeader(stringResource(R.string.settings_group_privacy))
            // App lock hides the Recents snapshot as well.
            SwitchRow(
                stringResource(R.string.hide_in_recents),
                stringResource(if (s.appLock) R.string.hide_in_recents_locked else R.string.hide_in_recents_hint),
                s.hideInRecents || s.appLock,
                enabled = !s.appLock,
            ) { on ->
                vm.update { it.copy(hideInRecents = on) }
            }
            // Spec: App lock. Turning it on takes the check once, so it is known to work here.
            // Turning it off takes it too: someone handed the open app (or within the timeout)
            // must not switch it off for good. Without a screen lock there's nothing to ask.
            val lockPrompt = stringResource(R.string.app_lock_turn_on)
            val unlockPrompt = stringResource(R.string.app_lock_turn_off)
            SwitchRow(
                stringResource(R.string.app_lock),
                stringResource(if (lockAvailable || s.appLock) R.string.app_lock_hint else R.string.app_lock_unavailable),
                s.appLock,
                enabled = lockAvailable || s.appLock,
            ) { on ->
                if (!on) {
                    if (!container.lock.isAvailable()) {
                        vm.update { it.copy(appLock = false) }
                    } else {
                        AppLock.authenticate(context, unlockPrompt) { passed ->
                            if (passed) vm.update { it.copy(appLock = false) }
                        }
                    }
                } else {
                    AppLock.authenticate(context, lockPrompt) { passed ->
                        if (passed) {
                            container.lock.unlock()
                            vm.update { it.copy(appLock = true) }
                        }
                    }
                }
            }
            if (s.appLock) {
                DropdownField(
                    stringResource(R.string.app_lock_timeout),
                    Settings.LOCK_TIMEOUTS.map { seconds ->
                        seconds to if (seconds < 60) stringResource(R.string.duration_s, seconds) else minutesText(seconds / 60L)
                    },
                    s.appLockTimeoutSeconds,
                    { seconds -> vm.update { it.copy(appLockTimeoutSeconds = seconds) } },
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }

            GroupHeader(stringResource(R.string.settings_group_data))
            SettingRow(stringResource(R.string.attachments), null, stringResource(R.string.attachments_settings_hint), onClick = onOpenAttachments)

            GroupHeader(stringResource(R.string.backup_title))
            BackupSection(backupVm, snackbar)

            GroupHeader(stringResource(R.string.settings_group_app))
            SettingRow(stringResource(R.string.reset_title), null, stringResource(R.string.reset_hint), onClick = { resetStep = 1 })
            SettingRow(stringResource(R.string.about_title), null, null, onClick = onOpenAbout)
            Spacer(Modifier.height(padding.belowContent()))
        }

        // BAK-7: two confirmations, then the system wipes the data and ends the app.
        val resetFailed = stringResource(R.string.reset_failed)
        when (resetStep) {
            1 -> AlertDialog(
                onDismissRequest = { resetStep = 0 },
                title = { Text(stringResource(R.string.reset_confirm_title)) },
                text = { Text(stringResource(R.string.reset_confirm_text)) },
                confirmButton = { TextButton(onClick = { resetStep = 2 }) { Text(stringResource(R.string.reset_continue)) } },
                dismissButton = { TextButton(onClick = { resetStep = 0 }) { Text(stringResource(R.string.cancel)) } },
            )
            2 -> AlertDialog(
                onDismissRequest = { resetStep = 0 },
                title = { Text(stringResource(R.string.reset_final_title)) },
                text = { Text(stringResource(R.string.reset_final_text)) },
                confirmButton = {
                    TextButton(onClick = {
                        resetStep = 0
                        if (!container.resetEverything()) scope.launch { snackbar.showSnackbar(resetFailed) }
                    }) {
                        Text(stringResource(R.string.reset_delete_everything), color = MaterialTheme.colorScheme.error)
                    }
                },
                dismissButton = { TextButton(onClick = { resetStep = 0 }) { Text(stringResource(R.string.cancel)) } },
            )
        }

        when (picking) {
            "start" -> TimePickerDialog(stringResource(R.string.day_start), s.dayStart, onDismiss = { picking = null }) { time ->
                vm.update { it.copy(dayStart = time) }; picking = null
            }
            "close" -> TimePickerDialog(stringResource(R.string.close_time), s.closeTime, onDismiss = { picking = null }) { time ->
                vm.update { it.copy(closeTime = time) }; picking = null
            }
            "nudge" -> TimePickerDialog(stringResource(R.string.plan_nudge_time), s.planNudgeTime ?: Settings.DEFAULT_PLAN_NUDGE, onDismiss = { picking = null }) { time ->
                vm.update { it.copy(planNudgeTime = time) }; picking = null
            }
            "language" -> LanguageDialog(language, onDismiss = { picking = null }) { tag ->
                picking = null
                // The system keeps the choice and recreates the activity in the new language.
                locales.applicationLocales = if (tag.isEmpty()) LocaleList.getEmptyLocaleList() else LocaleList.forLanguageTags(tag)
            }
        }
    }
}

@Composable
private fun SwitchRow(title: String, hint: String, checked: Boolean, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Column(Modifier.weight(1f)) {
            val titleColor = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
            Text(title, style = settingTitle, color = titleColor)
            Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = HINT_GAP))
        }
        Switch(checked = checked, onCheckedChange = null, enabled = enabled, modifier = Modifier.padding(start = 12.dp))
    }
}

/**
 * A setting's name. Body text with a tighter line height than bodyLarge's 24sp: a name that
 * wraps (often in Russian and Ukrainian) read as two loose lines, further apart than the name
 * from its hint. In em, so it stays tight under any font size.
 */
internal val settingTitle: TextStyle
    @Composable get() = MaterialTheme.typography.bodyLarge.copy(lineHeight = 1.15.em)

/** The space between a setting's name and its hint, so the hint doesn't read as the name's next line. */
private val HINT_GAP = 2.dp

/** The start of a group of settings: a divider (but above the first) and the group's name. */
@Composable
internal fun GroupHeader(title: String, first: Boolean = false) {
    if (!first) HorizontalDivider(Modifier.padding(top = 8.dp))
    Text(
        title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 4.dp),
    )
}

/**
 * The languages the app is translated into (res/xml/locales_config.xml); "" follows the system.
 * Chinese is Simplified only (values-b+zh+Hans): Traditional Chinese readers get English.
 */
private val LANGUAGES = listOf("", "en", "ru", "uk", "zh-Hans")

/**
 * The app's own language tag, or "" when it follows the system. Matched by language alone: the
 * system's app settings may set "zh-CN" where this screen sets "zh-Hans".
 */
private fun appLanguage(locales: LocaleManager): String {
    val chosen = locales.applicationLocales
    if (chosen.isEmpty) return ""
    return LANGUAGES.firstOrNull { it.isNotEmpty() && Locale.forLanguageTag(it).language == chosen[0].language }.orEmpty()
}

/** Each language in its own words, so it can be found whatever the current one is. */
@Composable
private fun languageName(tag: String): String = stringResource(
    when (tag) {
        "en" -> R.string.language_en
        "ru" -> R.string.language_ru
        "uk" -> R.string.language_uk
        "zh-Hans" -> R.string.language_zh
        else -> R.string.language_system
    },
)

/** A flag emoji from a two-letter region code: its two regional indicator letters. */
private fun flag(region: String): String =
    region.map { String(Character.toChars(0x1F1E6 + (it - 'A'))) }.joinToString("")

/** The half below the diagonal from the top-right corner to the bottom-left one. */
private val LowerTriangle = GenericShape { size, _ ->
    moveTo(size.width, 0f)
    lineTo(size.width, size.height)
    lineTo(0f, size.height)
    close()
}

/**
 * The globe with meridians emoji, U+1F310, the usual mark of a language choice. A phone (U+1F4F1)
 * was tried first and looked out of place among the flags.
 */
private const val GLOBE = "🌐"

/**
 * A language's flag beside its name. English has two, the US and the UK one cut along the
 * diagonal into one. The system choice has a globe instead. Only decoration: the name says it all.
 */
@Composable
private fun LanguageFlag(tag: String, modifier: Modifier = Modifier) {
    val style = MaterialTheme.typography.titleLarge
    Box(modifier.clearAndSetSemantics {}) {
        when (tag) {
            "en" -> {
                Text(flag("US"), style = style)
                Text(flag("GB"), style = style, modifier = Modifier.clip(LowerTriangle))
            }
            "ru" -> Text(flag("RU"), style = style)
            "uk" -> Text(flag("UA"), style = style)
            "zh-Hans" -> Text(flag("CN"), style = style)
            // The globe, centred in a flag's width so the names still line up.
            else -> Box(contentAlignment = Alignment.Center) {
                Text(flag("UA"), style = style, modifier = Modifier.alpha(0f))
                Text(GLOBE, style = style)
            }
        }
    }
}

@Composable
private fun LanguageDialog(selected: String, onDismiss: () -> Unit, onSelect: (String) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.language)) },
        text = {
            Column(Modifier.selectableGroup()) {
                LANGUAGES.forEach { tag ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(tag == selected, role = Role.RadioButton, onClick = { onSelect(tag) })
                            .padding(vertical = 12.dp),
                    ) {
                        RadioButton(selected = tag == selected, onClick = null)
                        LanguageFlag(tag, Modifier.padding(start = 16.dp))
                        Text(languageName(tag), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(start = 12.dp))
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

/**
 * REM-7: the alarm's sound (the system's ringtone picker; the phone's default alarm sound
 * unless another is picked), how long it takes to reach full volume, and a test ring.
 */
@Composable
private fun AlarmSoundSettings(s: Settings, vm: SettingsViewModel, onTest: () -> Unit) {
    val context = LocalContext.current
    val default = android.provider.Settings.System.DEFAULT_ALARM_ALERT_URI
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK) return@rememberLauncherForActivityResult
        val uri = result.data?.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java)
        vm.update { it.copy(alarmSound = uri?.takeIf { picked -> picked != default }?.toString()) }
    }
    val pickerTitle = stringResource(R.string.alarm_sound)
    // A sound picked once and deleted since plays the default; its name says so too.
    val soundName = remember(s.alarmSound) {
        s.alarmSound?.let { runCatching { RingtoneManager.getRingtone(context, it.toUri())?.getTitle(context) }.getOrNull() }
    } ?: stringResource(R.string.alarm_sound_default)
    SettingRow(pickerTitle, soundName, stringResource(R.string.alarm_sound_hint)) {
        picker.launch(
            Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
                .putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALARM)
                .putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, pickerTitle)
                .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
                .putExtra(RingtoneManager.EXTRA_RINGTONE_DEFAULT_URI, default)
                .putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, false)
                .putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, s.alarmSound?.toUri() ?: default),
        )
    }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text(stringResource(R.string.alarm_ramp), style = settingTitle)
        Choice(Settings.ALARM_RAMPS, s.alarmRampSeconds, { seconds ->
            when {
                seconds == 0 -> stringResource(R.string.alarm_ramp_off)
                seconds % 60 == 0 -> minutesText(seconds / 60L)
                else -> stringResource(R.string.alarm_ramp_seconds, seconds)
            }
        }) { seconds -> vm.update { it.copy(alarmRampSeconds = seconds) } }
        Text(
            stringResource(R.string.alarm_ramp_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    TextButton(onClick = onTest, modifier = Modifier.padding(horizontal = 8.dp)) { Text(stringResource(R.string.alarm_test)) }
}

/** One of a few options as connected buttons, with room above and below. */
@Composable
private fun <T> Choice(options: List<T>, selected: T, label: @Composable (T) -> String, onSelect: (T) -> Unit) {
    ChoiceRow(options, selected, label, Modifier.padding(vertical = 8.dp), onSelect)
}

@Composable
internal fun SettingRow(title: String, value: String?, hint: String?, enabled: Boolean = true, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text(title, style = settingTitle)
        value?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary) }
        hint?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = if (value == null) HINT_GAP else 0.dp))
        }
    }
}
