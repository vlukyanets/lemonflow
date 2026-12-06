package io.github.vlukyanets.lemonflow.notify

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.text.format.DateUtils
import io.github.vlukyanets.lemonflow.MainActivity
import io.github.vlukyanets.lemonflow.R
import io.github.vlukyanets.lemonflow.data.DayRepository
import io.github.vlukyanets.lemonflow.data.SettingsRepository
import io.github.vlukyanets.lemonflow.domain.day.DaySummary
import kotlinx.coroutines.flow.first
import java.time.Clock
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * DAY-9: when a day closes, a quiet notification sums it up - how many items were done, how
 * many went back to the catalog, how much was tracked - and opens that day in History when
 * tapped. One at a time: the next day's takes its place.
 */
class DaySummaryNotifier(
    private val context: Context,
    private val days: DayRepository,
    private val settings: SettingsRepository,
    private val clock: Clock,
) {
    private val notifications = context.getSystemService(NotificationManager::class.java)

    /** Creates the channel, or renames it in the app's current language. Quiet: days close at night. */
    fun createChannel() {
        val channel = NotificationChannel(CHANNEL_ID, context.getString(R.string.channel_day_summary), NotificationManager.IMPORTANCE_LOW).apply {
            description = context.getString(R.string.channel_day_summary_description)
        }
        notifications.createNotificationChannel(channel)
    }

    /** Sums up [date], a day that has just closed; nothing when it is off, blocked or the day was empty. */
    suspend fun post(date: LocalDate) {
        if (!settings.get().daySummary || !canPost()) return
        val day = days.observeDay(date).first()
        val summary = DaySummary.of(day.rows.map { it.planned.status }, day.entries, clock.instant())
        if (summary.isEmpty) return
        val text = listOfNotNull(
            context.getString(R.string.day_summary_done, summary.done, summary.items).takeIf { summary.items > 0 },
            context.resources.getQuantityString(R.plurals.day_summary_returned, summary.returned, summary.returned).takeIf { summary.returned > 0 },
            context.getString(R.string.day_summary_tracked, minutesText(context, summary.tracked.toMinutes())).takeIf { !summary.tracked.isZero },
        ).joinToString(context.getString(R.string.separator))
        val notification = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(R.string.day_summary_title, dateText(date)))
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setCategory(Notification.CATEGORY_STATUS)
            .setAutoCancel(true)
            .setLocalOnly(true)
            .setContentIntent(openHistory(date))
            // A lock screen hiding sensitive content shows only that a summary is there.
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(
                Notification.Builder(context, CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_notification)
                    .setContentTitle(context.getString(R.string.day_summary_public_title))
                    .build(),
            )
            .build()
        notifications.notify(NOTIFICATION_ID, notification)
    }

    private fun canPost(): Boolean =
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED &&
            notifications.areNotificationsEnabled()

    /** "Fri, 5 Dec" in the phone's own date style. */
    private fun dateText(date: LocalDate): String {
        val millis = date.atTime(LocalTime.NOON).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        return DateUtils.formatDateTime(context, millis, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_ALL)
    }

    private fun openHistory(date: LocalDate): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .setAction(MainActivity.ACTION_OPEN_HISTORY)
            .putExtra(MainActivity.EXTRA_DATE, date.toString())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(context, REQUEST_OPEN, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private companion object {
        const val CHANNEL_ID = "day_summary"
        const val NOTIFICATION_ID = 3
        const val REQUEST_OPEN = 300
    }
}

/** "45 min", "1 h", "1 h 20 min", for notifications. */
internal fun minutesText(context: Context, total: Long): String {
    val h = total / 60
    val m = total % 60
    return when {
        h == 0L -> context.getString(R.string.duration_min, m)
        m == 0L -> context.getString(R.string.duration_h, h)
        else -> context.getString(R.string.duration_h_min, h, m)
    }
}
