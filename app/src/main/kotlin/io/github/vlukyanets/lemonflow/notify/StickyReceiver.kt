package io.github.vlukyanets.lemonflow.notify

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import io.github.vlukyanets.lemonflow.AppContainer
import io.github.vlukyanets.lemonflow.data.key
import io.github.vlukyanets.lemonflow.data.plannedItemId
import io.github.vlukyanets.lemonflow.domain.day.Reminder
import io.github.vlukyanets.lemonflow.domain.day.ReminderKind
import io.github.vlukyanets.lemonflow.domain.model.PlannedItemId
import io.github.vlukyanets.lemonflow.ui.appContainer
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate

/**
 * The notification's own intents: its buttons, its delete intent (set only in the "Persistent" mode:
 * swiped away or "Clear all", post it again at once) and the refresh alarm. Not exported; only this app's pending intents
 * reach it.
 */
class StickyReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val app = context.appContainer()
        val item = intent.getStringExtra(EXTRA_ITEM)?.let(::plannedItemId)
        app.updateAsync(this) {
            when (intent.action) {
                ACTION_PAUSE -> app.days.pause()
                ACTION_DONE -> item?.let { app.days.setDone(it, true) }
                ACTION_INTERRUPT -> app.days.interrupt()
                ACTION_END_INTERRUPTION -> app.days.endInterruption()
                ACTION_RESUME, ACTION_START -> item?.let { app.days.start(it) }
                ACTION_START_RUN -> item?.let { app.days.startRun(it) }
                ACTION_REMIND -> app.reminders.fire(Instant.ofEpochMilli(intent.getLongExtra(EXTRA_AFTER, 0)))
                ACTION_SNOOZE -> item?.let {
                    app.reminders.snooze(it, Instant.ofEpochMilli(intent.getLongExtra(EXTRA_START, 0)), intent.getBooleanExtra(EXTRA_ALARM, false))
                }
                // No item: the settings' test alarm.
                ACTION_ALARM_STOP -> app.reminders.stopAlarm(item)
                ACTION_PLAN_NUDGE -> app.planNudge.fire()
                ACTION_PLAN_ADD_ALL -> intent.getStringExtra(EXTRA_DATE)
                    ?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
                    ?.let { app.planNudge.addAll(it) }
                ACTION_SNOOZE_ENDED -> item?.let { app.reminders.snoozeEnded(it, Instant.ofEpochMilli(intent.getLongExtra(EXTRA_START, 0))) }
                else -> Unit // ACTION_REPOST, ACTION_REFRESH: just post again.
            }
        }
    }

    companion object {
        const val ACTION_REPOST = "io.github.vlukyanets.lemonflow.action.REPOST"
        const val ACTION_REFRESH = "io.github.vlukyanets.lemonflow.action.REFRESH"
        const val ACTION_PAUSE = "io.github.vlukyanets.lemonflow.action.PAUSE"
        const val ACTION_DONE = "io.github.vlukyanets.lemonflow.action.DONE"
        const val ACTION_INTERRUPT = "io.github.vlukyanets.lemonflow.action.INTERRUPT"
        const val ACTION_END_INTERRUPTION = "io.github.vlukyanets.lemonflow.action.END_INTERRUPTION"
        const val ACTION_RESUME = "io.github.vlukyanets.lemonflow.action.RESUME"

        /** The reminder's Start button and the sticky notification's "Start next". */
        const val ACTION_START = "io.github.vlukyanets.lemonflow.action.START"

        /** REM-2: the reminder's Start button on a background item. */
        const val ACTION_START_RUN = "io.github.vlukyanets.lemonflow.action.START_RUN"

        /** The reminder alarm; [EXTRA_AFTER] is when it was set (epoch millis). */
        const val ACTION_REMIND = "io.github.vlukyanets.lemonflow.action.REMIND"
        /** REM-5: the reminder's "Remind in 5 min" button, and the alarm that ends the snooze; [EXTRA_START] is the item's start. */
        const val ACTION_SNOOZE = "io.github.vlukyanets.lemonflow.action.SNOOZE"
        const val ACTION_SNOOZE_ENDED = "io.github.vlukyanets.lemonflow.action.SNOOZE_ENDED"

        /** REM-7: the alarm's Stop button; it only silences the alarm. */
        const val ACTION_ALARM_STOP = "io.github.vlukyanets.lemonflow.action.ALARM_STOP"
        const val EXTRA_START = "start"
        const val EXTRA_ITEM = "item"
        const val EXTRA_AFTER = "after"

        /** On [ACTION_SNOOZE]: the snoozed reminder is an alarm (REM-7). */
        const val EXTRA_ALARM = "alarm"

        /** PLAN-14: the evening alarm, and the notification's "Add all" for the day in [EXTRA_DATE] ("2026-12-08"). */
        const val ACTION_PLAN_NUDGE = "io.github.vlukyanets.lemonflow.action.PLAN_NUDGE"
        const val ACTION_PLAN_ADD_ALL = "io.github.vlukyanets.lemonflow.action.PLAN_ADD_ALL"
        const val EXTRA_DATE = "date"

        /** REM-5, REM-7: "Remind in 5 min" or, for an alarm, "Snooze 5 min". */
        fun snooze(context: Context, reminder: Reminder): Intent = Intent(context, StickyReceiver::class.java)
            .setAction(ACTION_SNOOZE)
            .putExtra(EXTRA_ITEM, reminder.item.key())
            .putExtra(EXTRA_START, reminder.start.toEpochMilli())
            .putExtra(EXTRA_ALARM, reminder.alarm)

        fun stopAlarm(context: Context, item: PlannedItemId?): Intent = Intent(context, StickyReceiver::class.java)
            .setAction(ACTION_ALARM_STOP)
            .putExtra(EXTRA_ITEM, item?.key())

        /** REM-2: the reminder's (or the alarm's) Start or Done. */
        fun act(context: Context, reminder: Reminder): Intent = Intent(context, StickyReceiver::class.java)
            .setAction(
                when (reminder.kind) {
                    ReminderKind.FOCUS -> ACTION_START
                    ReminderKind.BACKGROUND -> ACTION_START_RUN
                    ReminderKind.CHECK -> ACTION_DONE
                },
            )
            .putExtra(EXTRA_ITEM, reminder.item.key())
    }
}

/**
 * Posts the notification and sets the reminder alarm again after a reboot or an app update, and
 * when the exact-alarm permission is granted (system broadcasts only).
 */
class SystemEventsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in SYSTEM_ACTIONS) return
        // A reboot or an update clears the notification without the owner swiping it: show it again.
        val show = intent.action != AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED
        context.appContainer().updateAsync(this, show) {}
    }

    private companion object {
        val SYSTEM_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED,
        )
    }
}

/**
 * Runs [command], then refreshes both notifiers (and the widget with the sticky one), keeping
 * the receiver alive until all finish.
 */
internal fun AppContainer.updateAsync(receiver: BroadcastReceiver, show: Boolean = false, command: suspend () -> Unit) {
    val pending = receiver.goAsync()
    scope.launch {
        try {
            runCatching { command() }
            runCatching { sticky.update(show) }
            runCatching { reminders.update() }
            runCatching { planNudge.update() }
        } finally {
            pending.finish()
        }
    }
}
