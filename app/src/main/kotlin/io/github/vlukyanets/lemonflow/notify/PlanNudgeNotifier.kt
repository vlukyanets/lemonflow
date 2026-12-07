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
import io.github.vlukyanets.lemonflow.MainActivity
import io.github.vlukyanets.lemonflow.R
import io.github.vlukyanets.lemonflow.data.CatalogRepository
import io.github.vlukyanets.lemonflow.data.DayRepository
import io.github.vlukyanets.lemonflow.data.SettingsRepository
import io.github.vlukyanets.lemonflow.data.db.ItemEntity
import io.github.vlukyanets.lemonflow.data.recurrence
import io.github.vlukyanets.lemonflow.domain.catalog.Due
import io.github.vlukyanets.lemonflow.domain.plan.PlanNudge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.time.Clock
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * PLAN-14: at the set evening time, a quiet notification when tomorrow's plan lacks items
 * suggested for it (PLAN-8): "Not planned for tomorrow: Wake up, Gym +2". A tap opens Tomorrow;
 * "Add all" puts them on it. One inexact alarm a day, set again when it goes off, when the time
 * changes, after a reboot and after an update.
 */
class PlanNudgeNotifier(
    private val context: Context,
    private val days: DayRepository,
    private val catalog: CatalogRepository,
    private val settings: SettingsRepository,
    private val scope: CoroutineScope,
    private val clock: Clock,
) {
    private val notifications = context.getSystemService(NotificationManager::class.java)
    private val alarms = context.getSystemService(AlarmManager::class.java)

    /** Creates the channel and keeps the alarm at the set time while the process lives. */
    fun start() {
        createChannel()
        scope.launch {
            settings.observe().map { it.planNudgeTime }.distinctUntilChanged().collect { runCatching { schedule(it) } }
        }
    }

    /** Creates the channel, or renames it in the app's current language. Quiet: a nudge, not an alarm. */
    fun createChannel() {
        val channel = NotificationChannel(CHANNEL_ID, context.getString(R.string.channel_plan_nudge), NotificationManager.IMPORTANCE_LOW).apply {
            description = context.getString(R.string.channel_plan_nudge_description)
        }
        notifications.createNotificationChannel(channel)
    }

    /** Sets the alarm again (after a reboot, an update or a receiver command); drops the notification once nothing is missing. */
    suspend fun update() {
        schedule(settings.get().planNudgeTime)
        if (notifications.activeNotifications.any { it.id == NOTIFICATION_ID } && missing(tomorrow()).isEmpty()) {
            notifications.cancel(NOTIFICATION_ID)
        }
    }

    /** The alarm went off: names what tomorrow lacks, if anything, and sets the next one. */
    suspend fun fire() {
        val time = settings.get().planNudgeTime ?: return schedule(null)
        val date = tomorrow()
        val items = missing(date)
        if (items.isNotEmpty() && canPost()) post(date, items.map { it.title })
        schedule(time)
    }

    /**
     * "Add all": every item [date] still lacks goes on it, each once, as the add sheet would. The
     * day the notification named, even when it is today by now (tapped after the close).
     */
    suspend fun addAll(date: LocalDate) {
        missing(date).forEach { runCatching { days.addItem(it.id, date) } }
        notifications.cancel(NOTIFICATION_ID)
    }

    /** The logical day after today. */
    private suspend fun tomorrow(): LocalDate = days.refresh().plusDays(1)

    /** The items suggested for [date] (PLAN-8) that are not on its plan yet, by title. */
    private suspend fun missing(date: LocalDate): List<ItemEntity> {
        val day = days.observeDay(date).first()
        if (day.isClosed) return emptyList()
        val due = catalog.observe().first().plannable()
            .filter { Due.isDue(it.kind, it.state, it.recurrence(), it.scheduledDate?.let(LocalDate::parse), date) }
            .sortedBy { it.title.lowercase() }
        val planned = day.rows.mapTo(HashSet()) { it.item.id }
        return PlanNudge.missing(due, planned) { it.id }
    }

    private fun schedule(time: LocalTime?) {
        val pending = alarmIntent()
        if (time == null) {
            alarms.cancel(pending)
            notifications.cancel(NOTIFICATION_ID)
            return
        }
        // Inexact is enough for a nudge, and it wakes the phone so the evening one isn't lost.
        val at = PlanNudge.nextAt(time, clock.instant(), ZoneId.systemDefault())
        alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at.toEpochMilli(), pending)
    }

    private fun post(date: LocalDate, titles: List<String>) {
        val (shown, more) = PlanNudge.summary(titles)
        val names = shown.joinToString(", ")
        val text = if (more > 0) context.getString(R.string.plan_nudge_more, names, more) else names
        val notification = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.plan_nudge_title))
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(titles.joinToString(", ")))
            .setCategory(Notification.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setLocalOnly(true)
            .setContentIntent(openTomorrow())
            .addAction(addAllAction(date))
            // A lock screen hiding sensitive content says only that tomorrow wants planning.
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(
                Notification.Builder(context, CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_notification)
                    .setContentTitle(context.getString(R.string.plan_nudge_public_title))
                    .build(),
            )
            .build()
        notifications.notify(NOTIFICATION_ID, notification)
    }

    private fun canPost(): Boolean =
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED &&
            notifications.areNotificationsEnabled()

    private fun openTomorrow(): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .setAction(MainActivity.ACTION_OPEN_TOMORROW)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(context, REQUEST_OPEN, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    /** Changes the plan, so on a locked phone it asks to unlock first. */
    private fun addAllAction(date: LocalDate): Notification.Action {
        val intent = Intent(context, StickyReceiver::class.java)
            .setAction(StickyReceiver.ACTION_PLAN_ADD_ALL)
            .putExtra(StickyReceiver.EXTRA_DATE, date.toString())
        val pending = PendingIntent.getBroadcast(context, REQUEST_ADD_ALL, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Action.Builder(Icon.createWithResource(context, R.drawable.ic_add), context.getString(R.string.plan_nudge_add_all), pending)
            .setAuthenticationRequired(true)
            .build()
    }

    private fun alarmIntent(): PendingIntent {
        val intent = Intent(context, StickyReceiver::class.java).setAction(StickyReceiver.ACTION_PLAN_NUDGE)
        return PendingIntent.getBroadcast(context, REQUEST_ALARM, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private companion object {
        const val CHANNEL_ID = "plan_nudge"
        const val NOTIFICATION_ID = 5
        const val REQUEST_ALARM = 500
        const val REQUEST_OPEN = 501
        const val REQUEST_ADD_ALL = 502
    }
}
