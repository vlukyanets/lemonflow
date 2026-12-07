package io.github.vlukyanets.lemonflow.notify

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.IBinder
import android.text.format.DateFormat
import android.util.Log
import androidx.core.net.toUri
import io.github.vlukyanets.lemonflow.R
import io.github.vlukyanets.lemonflow.data.key
import io.github.vlukyanets.lemonflow.data.plannedItemId
import io.github.vlukyanets.lemonflow.domain.day.Reminder
import io.github.vlukyanets.lemonflow.domain.day.ReminderKind
import io.github.vlukyanets.lemonflow.domain.day.Reminders
import io.github.vlukyanets.lemonflow.domain.model.PlannedItemId
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.time.Duration
import java.time.Instant
import java.util.Date

/**
 * One ringing alarm (REM-6, REM-7): the planned [item] (null for the settings' "Test alarm"),
 * its [start] and [kind], the [title] to show, and how it sounds: the ringtone [sound] (null for
 * the phone's default alarm sound) rising to full volume over [rampSeconds].
 */
internal data class Ring(
    val item: PlannedItemId?,
    val start: Instant,
    val kind: ReminderKind,
    val title: String,
    val sound: String?,
    val rampSeconds: Int,
) {
    val reminder: Reminder? get() = item?.let { Reminder(it, start, start, kind, alarm = true) }

    /** One request code per item, so each alarm's buttons act on their own item. */
    val requestCode: Int get() = item?.key().hashCode()

    fun into(intent: Intent): Intent = intent
        .putExtra(EXTRA_ITEM, item?.key())
        .putExtra(EXTRA_START, start.toEpochMilli())
        .putExtra(EXTRA_KIND, kind.name)
        .putExtra(EXTRA_TITLE, title)
        .putExtra(EXTRA_SOUND, sound)
        .putExtra(EXTRA_RAMP, rampSeconds)

    companion object {
        private const val EXTRA_ITEM = "item"
        private const val EXTRA_START = "start"
        private const val EXTRA_KIND = "kind"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_SOUND = "sound"
        private const val EXTRA_RAMP = "ramp"

        fun of(intent: Intent): Ring? {
            if (!intent.hasExtra(EXTRA_START)) return null
            val kind = intent.getStringExtra(EXTRA_KIND)?.let { runCatching { ReminderKind.valueOf(it) }.getOrNull() } ?: ReminderKind.FOCUS
            return Ring(
                item = intent.getStringExtra(EXTRA_ITEM)?.let { runCatching { plannedItemId(it) }.getOrNull() },
                start = Instant.ofEpochMilli(intent.getLongExtra(EXTRA_START, 0)),
                kind = kind,
                title = intent.getStringExtra(EXTRA_TITLE).orEmpty(),
                sound = intent.getStringExtra(EXTRA_SOUND),
                rampSeconds = intent.getIntExtra(EXTRA_RAMP, 0),
            )
        }
    }
}

/**
 * REM-7: plays the ringing alarm. A foreground service of the type Android grants alarm apps
 * holding the exact-alarm permission (systemExempted), so the sound goes on with the app out of
 * sight. Its notification is the alarm: a silent channel with a repeating vibration and, on a
 * locked phone, [AlarmActivity] full screen; the sound is the chosen ringtone on the alarm
 * stream, rising from quiet over the ramp. It stops on Stop, Snooze, Start or Done, once the
 * item is started elsewhere, and after [Reminders.ALARM_GRACE]. When Android won't start it
 * (no exact-alarm permission), [ringFallback] rings through a notification with a sound instead.
 */
class AlarmService : Service() {

    private val scope = MainScope()
    private var ringtone: Ringtone? = null
    private var job: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val ring = intent?.let(Ring::of)
        if (ring == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            startForeground(RING_NOTIFICATION_ID, ringNotification(this, ring, RING_CHANNEL_ID, Instant.now()), ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED)
        } catch (e: RuntimeException) {
            // Android refused the service after all: ring the old way.
            Log.w(TAG, "Alarm service refused", e)
            ringFallback(this, ring)
            stopSelf()
            return START_NOT_STICKY
        }
        ringing.value = ring
        play(ring)
        return START_NOT_STICKY
    }

    private fun play(ring: Ring) {
        job?.cancel()
        ringtone?.stop()
        val tone = ringtoneOf(this, ring.sound)
        ringtone = tone
        tone?.apply {
            audioAttributes = ALARM_AUDIO
            isLooping = true
            volume = if (ring.rampSeconds > 0) QUIET else 1f
            play()
        }
        job = scope.launch {
            val steps = ring.rampSeconds * STEPS_PER_SECOND
            for (step in 1..steps) {
                delay(1_000L / STEPS_PER_SECOND)
                tone?.volume = QUIET + (1f - QUIET) * step / steps
            }
            delay((Reminders.ALARM_GRACE - Duration.ofSeconds(ring.rampSeconds.toLong())).toMillis().coerceAtLeast(0))
            stopSelf()
        }
    }

    override fun onDestroy() {
        ringtone?.stop()
        ringing.value = null
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "AlarmService"

        /** The notification channels: the service's silent one, and one with a sound for [ringFallback]. */
        const val RING_CHANNEL_ID = "alarm_ring"
        const val FALLBACK_CHANNEL_ID = "alarms"

        /** The service's notification; a fallback alarm is tagged with its item and uses [FALLBACK_NOTIFICATION_ID]. */
        private const val RING_NOTIFICATION_ID = 4
        const val FALLBACK_NOTIFICATION_ID = 3

        /** The ramp starts this quiet, not silent: a ring nobody can hear yet would seem broken. */
        private const val QUIET = 0.05f
        private const val STEPS_PER_SECOND = 4

        val ALARM_AUDIO: AudioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

        private val ringing = MutableStateFlow<Ring?>(null)

        /** The alarm the service plays now, if any. */
        internal val current: StateFlow<Ring?> get() = ringing

        /** Starts ringing; false when Android won't start the service from here. */
        internal fun start(context: Context, ring: Ring): Boolean = try {
            context.startForegroundService(ring.into(Intent(context, AlarmService::class.java)))
            true
        } catch (e: RuntimeException) {
            Log.w(TAG, "Alarm service not allowed", e)
            false
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, AlarmService::class.java))
        }

        /** Whether [item]'s alarm (null: the test alarm) rings now, through the service or its fallback. */
        internal fun isRinging(context: Context, item: PlannedItemId?): Boolean {
            if (ringing.value?.let { it.item == item } == true) return true
            val tag = item?.key() ?: return false
            return context.getSystemService(NotificationManager::class.java).activeNotifications
                .any { it.tag == tag && it.id == FALLBACK_NOTIFICATION_ID }
        }

        /**
         * Rings with the fallback channel's own sound, repeated (insistent): no ramp and no
         * chosen ringtone, but it rings. Gone after [Reminders.ALARM_GRACE].
         */
        internal fun ringFallback(context: Context, ring: Ring) {
            val tag = ring.item?.key() ?: return
            val notification = ringNotification(context, ring, FALLBACK_CHANNEL_ID, Instant.now())
            context.getSystemService(NotificationManager::class.java).notify(tag, FALLBACK_NOTIFICATION_ID, notification)
        }
    }
}

/** The ringtone for [sound], or the phone's default alarm sound when it is unset or gone. */
internal fun ringtoneOf(context: Context, sound: String?): Ringtone? =
    sound?.let { runCatching { RingtoneManager.getRingtone(context, it.toUri()) }.getOrNull() }
        ?: RingtoneManager.getRingtone(context, android.provider.Settings.System.DEFAULT_ALARM_ALERT_URI)
        ?: RingtoneManager.getRingtone(context, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE))

/**
 * REM-7: the ringing alarm's notification: the title (on a lock screen hiding sensitive content,
 * just "Alarm" and the time), Stop, Snooze and Start or Done, the alarm screen full screen. Its
 * alerts repeat (insistent): the vibration on [channel], and the sound too on the fallback channel.
 */
internal fun ringNotification(context: Context, ring: Ring, channel: String, now: Instant): Notification {
    val time = DateFormat.getTimeFormat(context).format(Date.from(ring.start))
    val late = Duration.between(ring.start, now).toMinutes()
    val text = when {
        ring.item == null -> context.getString(R.string.alarm_test_text)
        late >= 1 -> context.getString(R.string.reminder_started, minutesText(context, late))
        else -> context.getString(R.string.alarm_at, time)
    }
    val screen = PendingIntent.getActivity(
        context,
        ring.requestCode,
        AlarmActivity.intent(context, ring),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
    val builder = Notification.Builder(context, channel)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(ring.title)
        .setContentText(text)
        .setCategory(Notification.CATEGORY_ALARM)
        .setOngoing(true)
        .setLocalOnly(true)
        .setFullScreenIntent(screen, true)
        .setContentIntent(screen)
        .addAction(stopAction(context, ring))
        .setVisibility(Notification.VISIBILITY_PRIVATE)
        .setPublicVersion(
            Notification.Builder(context, channel)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(context.getString(R.string.alarm_public_title))
                .setContentText(context.getString(R.string.alarm_at, time))
                .build(),
        )
    if (channel == AlarmService.FALLBACK_CHANNEL_ID) builder.setTimeoutAfter(Reminders.ALARM_GRACE.toMillis())
    ring.reminder?.let { builder.addAction(snoozeAction(context, it)).addAction(reminderAction(context, it)) }
    return builder.build().apply { flags = flags or Notification.FLAG_INSISTENT }
}

/** REM-7: silences the alarm; shows nothing of the plan, so it works on a locked phone. */
private fun stopAction(context: Context, ring: Ring): Notification.Action {
    val pending = PendingIntent.getBroadcast(
        context,
        ring.requestCode,
        StickyReceiver.stopAlarm(context, ring.item),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
    return Notification.Action.Builder(Icon.createWithResource(context, R.drawable.ic_alarm), context.getString(R.string.alarm_stop), pending).build()
}

/**
 * REM-2: Start for a focus item (its timer) or a background item (a run), Done for a checklist
 * item. One request code per item, so each reminder's button acts on its own item.
 */
internal fun reminderAction(context: Context, reminder: Reminder): Notification.Action {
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

/** REM-5, REM-7: "Remind in 5 min" or "Snooze 5 min"; shows nothing of the plan, so it works on a locked phone. */
internal fun snoozeAction(context: Context, reminder: Reminder): Notification.Action {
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
