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

    /** Creates the channel and keeps the alarm in step with today's plan while the process lives. */
    fun start() {
        createChannel()
        refreshes.tryEmit(Unit)
        scope.launch {
            refreshes
                .flatMapLatest { flow { emitAll(combine(days.observeDay(days.refresh()), settings.observe(), ::Pair)) }.retryReads() }
                .collectLatest { (day, s) -> runCatching { schedule(day, s) } }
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
    }

    /** Re-reads today and sets the alarm again; receivers await this. */
    suspend fun update() {
        schedule(days.observeDay(days.refresh()).first(), settings.get())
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

    /** REM-3: without this permission Android may deliver reminders late. */
    fun canBeExact(): Boolean = alarms.canScheduleExactAlarms()

    private fun reminders(day: DayData, s: Settings): List<Reminder> =
        if (day.isClosed) emptyList() else Reminders.of(day.planRows(), day.entries, Duration.ofMinutes(s.reminderLeadMinutes.toLong()), day.runs)

    /**
     * Posts the reminders due and not posted yet, then sets the next alarm. Every recompute
     * does both, so a change to the plan while an alarm is late never loses a reminder, and an
     * item added after its reminder was due still gets it while it hasn't started (REM-4).
     */
    private suspend fun schedule(day: DayData, s: Settings) = mutex.withLock {
        val now = clock.instant()
        val reminders = if (s.reminders) reminders(day, s) else emptyList()
        val due = Reminders.due(reminders, posted, since, now)
        // Notifications off: skipped for good, as if posted, not saved up for later.
        if (canPost()) due.forEach { post(it, day, now) }
        due.forEach { posted[it.item] = it.start }
        posted.values.removeIf { start -> now >= start + Reminders.GRACE }
        // REM-2: a reminder goes away once its item is started, done or removed.
        val open = reminders.mapTo(HashSet()) { it.item.key() }
        notifications.activeNotifications
            .filter { it.id == NOTIFICATION_ID && it.tag !in open }
            .forEach { notifications.cancel(it.tag, NOTIFICATION_ID) }

        val pending = alarmIntent(after = now)
        val next = Reminders.next(reminders, now)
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
        val text = if (minutes <= 0) context.getString(R.string.reminder_now) else context.getString(R.string.reminder_in, minutesText(context, minutes))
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
            // REM-2: gone a few minutes after the start time.
            .setTimeoutAfter((left + Duration.ofMinutes(5)).toMillis().coerceAtLeast(1))
            .addAction(action(reminder))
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

    private fun alarmIntent(after: Instant): PendingIntent {
        val intent = Intent(context, StickyReceiver::class.java)
            .setAction(StickyReceiver.ACTION_REMIND)
            .putExtra(StickyReceiver.EXTRA_AFTER, after.toEpochMilli())
        return PendingIntent.getBroadcast(context, REQUEST_ALARM, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    /**
     * REM-2: Start for a focus item (its timer) or a background item (a run), Done for a
     * checklist item. One request code per item, so each reminder's button acts on its own item.
     */
    private fun action(reminder: Reminder): Notification.Action {
        val (icon, label, action) = when (reminder.kind) {
            ReminderKind.FOCUS -> Triple(R.drawable.ic_play_arrow, R.string.start, StickyReceiver.ACTION_START)
            ReminderKind.BACKGROUND -> Triple(R.drawable.ic_play_arrow, R.string.start, StickyReceiver.ACTION_START_RUN)
            ReminderKind.CHECK -> Triple(R.drawable.ic_check, R.string.done, StickyReceiver.ACTION_DONE)
        }
        val intent = Intent(context, StickyReceiver::class.java)
            .setAction(action)
            .putExtra(StickyReceiver.EXTRA_ITEM, reminder.item.key())
        val pending = PendingIntent.getBroadcast(context, reminder.item.key().hashCode(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        // On a locked phone the button asks to unlock it first, as the sticky notification's do.
        return Notification.Action.Builder(Icon.createWithResource(context, icon), context.getString(label), pending)
            .setAuthenticationRequired(true)
            .build()
    }

    private companion object {
        /** New id: a channel's alerts are fixed once it is made, and the first one didn't vibrate. */
        const val CHANNEL_ID = "reminder_alerts"
        const val OLD_CHANNEL_ID = "reminders"
        const val NOTIFICATION_ID = 2
        const val REQUEST_ALARM = 100
    }
}

/** Spec, Sticky notification and REM-2: a tap opens Today, from whatever screen the app showed. */
internal fun openToday(context: Context): PendingIntent {
    val intent = Intent(context, MainActivity::class.java)
        .setAction(MainActivity.ACTION_OPEN_TODAY)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    return PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
}
