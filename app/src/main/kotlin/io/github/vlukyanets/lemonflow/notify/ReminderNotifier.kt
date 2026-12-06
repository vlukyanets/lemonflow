package io.github.vlukyanets.lemonflow.notify

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.text.format.DateFormat
import io.github.vlukyanets.lemonflow.MainActivity
import io.github.vlukyanets.lemonflow.R
import io.github.vlukyanets.lemonflow.data.DayData
import io.github.vlukyanets.lemonflow.data.DayRepository
import io.github.vlukyanets.lemonflow.data.Settings
import io.github.vlukyanets.lemonflow.data.SettingsRepository
import io.github.vlukyanets.lemonflow.data.key
import io.github.vlukyanets.lemonflow.data.planRows
import io.github.vlukyanets.lemonflow.data.retryReads
import io.github.vlukyanets.lemonflow.data.plannedItemId
import io.github.vlukyanets.lemonflow.domain.day.Reminder
import io.github.vlukyanets.lemonflow.domain.model.PlannedItemId
import io.github.vlukyanets.lemonflow.domain.day.ReminderKind
import io.github.vlukyanets.lemonflow.domain.day.Reminders
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Date

/**
 * Reminders before fixed-time items (spec: Reminders). One alarm is kept at the next reminder,
 * or at the day's close to move on to the next day; when it goes off, [fire] posts what is due
 * and not posted yet (REM-4: each reminder once) and sets the next one.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ReminderNotifier(
    private val context: Context,
    private val days: DayRepository,
    private val settings: SettingsRepository,
    private val scope: CoroutineScope,
    private val clock: Clock,
) {
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val alarms = context.getSystemService(AlarmManager::class.java)
    private val mutex = Mutex()
    private val refreshes = MutableSharedFlow<Unit>(replay = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /**
     * Reminders due before this are not posted. Starts at process start: after a reboot or an
     * update nothing from before is replayed (REM-4); an alarm that started the process brings
     * back the time it was set (see [fire]).
     */
    private var since: Instant = clock.instant()

    /** REM-4: item -> the start its reminder was posted (or skipped) for, so each comes once. */
    private val posted = HashMap<PlannedItemId, Instant>()

    /**
     * Creates the channels and keeps the alarms in step with today's plan (and tomorrow's, for
     * its alarms, REM-8) while the process lives.
     */
    fun start() {
        createChannel()
        refreshes.tryEmit(Unit)
        scope.launch {
            refreshes
                .flatMapLatest {
                    flow {
                        val today = days.refresh()
                        emitAll(combine(days.observeDay(today), days.observeDay(today.plusDays(1)), settings.observe(), ::Triple))
                    }.retryReads()
                }
                .collectLatest { (day, next, s) -> runCatching { schedule(day, next, s) } }
        }
    }

    /**
     * Creates the channel, or renames it in the app's current language (the system keeps the rest).
     * REM-2: it sounds, vibrates and pops up; the user may turn any of that off in the system.
     */
    fun createChannel() {
        val channel = NotificationChannel(CHANNEL_ID, context.getString(R.string.channel_reminders), NotificationManager.IMPORTANCE_HIGH).apply {
            description = context.getString(R.string.channel_reminders_description)
            enableVibration(true)
        }
        notifications.deleteNotificationChannel(OLD_CHANNEL_ID)
        notifications.createNotificationChannel(channel)
        // REM-6: the alarm sound at alarm volume, a long vibration; Do not disturb lets alarms through.
        val alarmChannel = NotificationChannel(ALARM_CHANNEL_ID, context.getString(R.string.channel_alarms), NotificationManager.IMPORTANCE_HIGH).apply {
            description = context.getString(R.string.channel_alarms_description)
            setSound(
                android.provider.Settings.System.DEFAULT_ALARM_ALERT_URI,
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build(),
            )
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 800, 600, 800, 600)
            lockscreenVisibility = Notification.VISIBILITY_PRIVATE
        }
        notifications.createNotificationChannel(alarmChannel)
    }

    /** Re-reads today and sets the alarms again; receivers await this. */
    suspend fun update() {
        val today = days.refresh()
        schedule(days.observeDay(today).first(), days.observeDay(today.plusDays(1)).first(), settings.get())
        refreshes.tryEmit(Unit)
    }

    /**
     * The alarm went off; [after] is when it was set. The process may have died since, so
     * everything due from then on is posted, then the next alarm is set.
     */
    suspend fun fire(after: Instant) {
        mutex.withLock { since = minOf(since, after) }
        update()
    }

    /**
     * REM-5: the reminder's "Remind in 5 min" button. The reminder goes away and an alarm of its
     * own brings it back; that alarm outlives the process, an in-memory note would not. A snoozed
     * [alarm] (REM-7) stops ringing and rings again; its alarm is the system's alarm clock.
     */
    fun snooze(item: PlannedItemId, start: Instant, alarm: Boolean = false) {
        notifications.cancel(item.key(), NOTIFICATION_ID)
        notifications.cancel(item.key(), ALARM_NOTIFICATION_ID)
        val at = (clock.instant() + Reminders.SNOOZE).toEpochMilli()
        val intent = Intent(context, StickyReceiver::class.java)
            .setAction(StickyReceiver.ACTION_SNOOZE_ENDED)
            .putExtra(StickyReceiver.EXTRA_ITEM, item.key())
            .putExtra(StickyReceiver.EXTRA_START, start.toEpochMilli())
        val pending = PendingIntent.getBroadcast(context, item.key().hashCode(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        when {
            alarm && canBeExact() -> alarms.setAlarmClock(AlarmManager.AlarmClockInfo(at, openToday(context)), pending)
            canBeExact() -> alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
            else -> alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending)
        }
    }

    /** REM-7: Stop silences a ringing alarm; the item stays in the plan as it was. */
    fun stopAlarm(item: PlannedItemId) {
        notifications.cancel(item.key(), ALARM_NOTIFICATION_ID)
    }

    /** REM-5: a snooze ended; the reminder comes again unless its item started, is done or moved meanwhile. */
    suspend fun snoozeEnded(item: PlannedItemId, start: Instant) {
        val day = days.observeDay(days.refresh()).first()
        val s = settings.get()
        mutex.withLock {
            if (!canPost()) return
            // Reminders switched off meanwhile: only an alarm still comes back.
            val reminder = Reminders.afterSnooze(reminders(day, s), item, start) ?: return
            if (reminder.alarm) ring(reminder, day, clock.instant()) else post(reminder, day, clock.instant())
        }
    }

    /** REM-3: without this permission Android may deliver reminders late. */
    fun canBeExact(): Boolean = alarms.canScheduleExactAlarms()

    /** REM-8: without this permission a ringing alarm can't show its screen over the lock screen. */
    fun canRingFullScreen(): Boolean = notifications.canUseFullScreenIntent()

    /** The day's reminders, and its alarms whether reminders are on or not (REM-6). */
    private fun reminders(day: DayData, s: Settings): List<Reminder> =
        if (day.isClosed) {
            emptyList()
        } else {
            Reminders.of(day.planRows(), day.entries, Duration.ofMinutes(s.reminderLeadMinutes.toLong()), day.runs, reminders = s.reminders)
        }

    /**
     * Posts the reminders due and not posted yet, then sets the next alarm. Every recompute
     * does both, so a change to the plan while an alarm is late never loses a reminder, and an
     * item added after its reminder was due still gets it while it hasn't started (REM-4).
     */
    private suspend fun schedule(day: DayData, tomorrow: DayData, s: Settings) = mutex.withLock {
        val now = clock.instant()
        val reminders = reminders(day, s)
        val due = Reminders.due(reminders, posted, since, now)
        // Notifications off: skipped for good, as if posted, not saved up for later.
        if (canPost()) due.forEach { if (it.alarm) ring(it, day, now) else post(it, day, now) }
        due.forEach { posted[it.item] = it.start }
        // Kept as long as the longest grace, so an alarm stopped early never rings again for that start.
        posted.values.removeIf { start -> now >= start + Reminders.ALARM_GRACE }
        // REM-2, REM-7: a reminder or an alarm goes away once its item is started, done or removed.
        val open = reminders.mapTo(HashSet()) { it.item.key() }
        notifications.activeNotifications
            .filter { (it.id == NOTIFICATION_ID || it.id == ALARM_NOTIFICATION_ID) && it.tag !in open }
            .forEach { notifications.cancel(it.tag, it.id) }

        // REM-8: the next alarm, today's or tomorrow's (a wake-up after the day's close), is set
        // as the system's alarm clock: it shows in the status bar and wakes the phone on time.
        val clockPending = alarmIntent(after = now, request = REQUEST_ALARM_CLOCK)
        val nextAlarm = Reminders.next(reminders.filter { it.alarm } + alarmsOf(tomorrow), now)
        when {
            nextAlarm != null && canBeExact() -> alarms.setAlarmClock(AlarmManager.AlarmClockInfo(nextAlarm.toEpochMilli(), openToday(context)), clockPending)
            nextAlarm != null -> alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, nextAlarm.toEpochMilli(), clockPending)
            else -> alarms.cancel(clockPending)
        }

        val pending = alarmIntent(after = now)
        val next = Reminders.next(reminders.filterNot { it.alarm }, now)
        when {
            next != null && canBeExact() -> alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.toEpochMilli(), pending)
            next != null -> alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next.toEpochMilli(), pending)
            // Nothing left today: wake at close to pick up the next day's reminders. It wakes the
            // phone: one asleep until after tomorrow's first reminder would lose it. Never in
            // the past (a day closed early), which would go off again and again.
            s.reminders -> {
                val close = maxOf(day.boundaries.closeOf(day.date), now + Duration.ofMinutes(1))
                alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, close.toEpochMilli(), pending)
            }
            else -> alarms.cancel(pending)
        }
    }

    private fun canPost(): Boolean =
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED &&
            notifications.areNotificationsEnabled()

    private fun post(reminder: Reminder, day: DayData, now: Instant) {
        val title = day.rows.firstOrNull { plannedItemId(it.planned.id) == reminder.item }?.item?.title ?: return
        val left = Duration.between(now, reminder.start)
        val minutes = (left.toSeconds() + 59) / 60
        val late = -left.toMinutes()
        val text = when {
            minutes > 0 -> context.getString(R.string.reminder_in, minutesText(context, minutes))
            // REM-5: snoozed past the start.
            late >= 1 -> context.getString(R.string.reminder_started, minutesText(context, late))
            else -> context.getString(R.string.reminder_now)
        }
        val notification = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.reminder_title, title, time(reminder.start)))
            .setContentText(text)
            .setCategory(Notification.CATEGORY_REMINDER)
            // Posted again (an alarm racing a recompute) it stays silent.
            .setOnlyAlertOnce(true)
            .setAutoCancel(true)
            .setLocalOnly(true)
            .setContentIntent(openToday(context))
            // REM-2: gone a few minutes after the start time (or after coming back from a snooze).
            .setTimeoutAfter((maxOf(left, Duration.ZERO) + Duration.ofMinutes(5)).toMillis())
            .addAction(action(reminder))
            .addAction(snoozeAction(reminder))
            // A lock screen hiding sensitive content shows that something starts soon, not what.
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(
                Notification.Builder(context, CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_notification)
                    .setContentTitle(context.getString(R.string.reminder_public_title))
                    .setContentText(text)
                    .build(),
            )
            .build()
        notifications.notify(reminder.item.key(), NOTIFICATION_ID, notification)
    }

    private fun time(instant: Instant): String = DateFormat.getTimeFormat(context).format(Date.from(instant))

    /** Tomorrow's alarms (REM-8): only to set the alarm clock ahead; they ring once that day is today. */
    private fun alarmsOf(day: DayData): List<Reminder> =
        if (day.isClosed) emptyList() else Reminders.of(day.planRows(), day.entries, Duration.ZERO, day.runs, reminders = false)

    /**
     * REM-6, REM-7: the ringing alarm. The channel's alarm sound repeats (insistent) until Stop,
     * Snooze, Start or Done, the item is started elsewhere, or [Reminders.ALARM_GRACE] passes;
     * on a locked phone it opens [AlarmActivity] full screen.
     */
    private fun ring(reminder: Reminder, day: DayData, now: Instant) {
        val title = day.rows.firstOrNull { plannedItemId(it.planned.id) == reminder.item }?.item?.title ?: return
        val late = Duration.between(reminder.start, now).toMinutes()
        val text = if (late >= 1) {
            context.getString(R.string.reminder_started, minutesText(context, late))
        } else {
            context.getString(R.string.alarm_at, time(reminder.start))
        }
        val screen = PendingIntent.getActivity(
            context,
            reminder.item.key().hashCode(),
            AlarmActivity.intent(context, reminder, title),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = Notification.Builder(context, ALARM_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setCategory(Notification.CATEGORY_ALARM)
            .setOngoing(true)
            .setLocalOnly(true)
            .setFullScreenIntent(screen, true)
            .setContentIntent(screen)
            .setTimeoutAfter(Reminders.ALARM_GRACE.toMillis())
            .addAction(stopAction(reminder))
            .addAction(snoozeAction(reminder))
            .addAction(action(reminder))
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(
                Notification.Builder(context, ALARM_CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_notification)
                    .setContentTitle(context.getString(R.string.alarm_public_title))
                    .setContentText(context.getString(R.string.alarm_at, time(reminder.start)))
                    .build(),
            )
            .build()
        notification.flags = notification.flags or Notification.FLAG_INSISTENT
        notifications.notify(reminder.item.key(), ALARM_NOTIFICATION_ID, notification)
    }

    /** REM-7: silences the alarm; shows nothing of the plan, so it works on a locked phone. */
    private fun stopAction(reminder: Reminder): Notification.Action {
        val pending = PendingIntent.getBroadcast(
            context,
            reminder.item.key().hashCode(),
            StickyReceiver.stopAlarm(context, reminder.item),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Action.Builder(Icon.createWithResource(context, R.drawable.ic_alarm), context.getString(R.string.alarm_stop), pending).build()
    }

    private fun alarmIntent(after: Instant, request: Int = REQUEST_ALARM): PendingIntent {
        val intent = Intent(context, StickyReceiver::class.java)
            .setAction(StickyReceiver.ACTION_REMIND)
            .putExtra(StickyReceiver.EXTRA_AFTER, after.toEpochMilli())
        return PendingIntent.getBroadcast(context, request, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    /**
     * REM-2: Start for a focus item (its timer) or a background item (a run), Done for a
     * checklist item. One request code per item, so each reminder's button acts on its own item.
     */
    private fun action(reminder: Reminder): Notification.Action {
        val (icon, label) = when (reminder.kind) {
            ReminderKind.FOCUS, ReminderKind.BACKGROUND -> R.drawable.ic_play_arrow to R.string.start
            ReminderKind.CHECK -> R.drawable.ic_check to R.string.done
        }
        val intent = StickyReceiver.act(context, reminder)
        val pending = PendingIntent.getBroadcast(context, reminder.item.key().hashCode(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        // On a locked phone the button asks to unlock it first, as the sticky notification's do.
        return Notification.Action.Builder(Icon.createWithResource(context, icon), context.getString(label), pending)
            .setAuthenticationRequired(true)
            .build()
    }

    /** REM-5: shows nothing of the plan, so it works on a locked phone too. */
    private fun snoozeAction(reminder: Reminder): Notification.Action {
        val pending = PendingIntent.getBroadcast(
            context,
            reminder.item.key().hashCode(),
            StickyReceiver.snooze(context, reminder),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val label = context.getString(
            if (reminder.alarm) R.string.alarm_snooze else R.string.reminder_snooze,
            minutesText(context, Reminders.SNOOZE.toMinutes()),
        )
        return Notification.Action.Builder(Icon.createWithResource(context, R.drawable.ic_schedule), label, pending).build()
    }

    internal companion object {
        /** New id: a channel's alerts are fixed once it is made, and the first one didn't vibrate. */
        const val CHANNEL_ID = "reminder_alerts"
        const val OLD_CHANNEL_ID = "reminders"
        const val ALARM_CHANNEL_ID = "alarms"
        const val NOTIFICATION_ID = 2
        const val ALARM_NOTIFICATION_ID = 3
        const val REQUEST_ALARM = 100
        const val REQUEST_ALARM_CLOCK = 101
    }
}

/** Spec, Sticky notification and REM-2: a tap opens Today, from whatever screen the app showed. */
internal fun openToday(context: Context): PendingIntent {
    val intent = Intent(context, MainActivity::class.java)
        .setAction(MainActivity.ACTION_OPEN_TODAY)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
}
