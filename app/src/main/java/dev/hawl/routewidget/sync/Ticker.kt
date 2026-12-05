package dev.hawl.routewidget.sync

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.edit
import androidx.work.ForegroundInfo
import dev.hawl.routewidget.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * The minute ticker that keeps "Abfahrt in 7 min" true.
 *
 * A non-waking RTC alarm at the start of every minute: while the screen is off
 * it is held back and costs nothing, and the first one after the screen comes
 * on fires right away, so the countdown is correct the moment anyone looks.
 * With the "Alarms & reminders" permission it is exact; without it Android may
 * deliver it up to ~45 s late, which the widget tolerates (it always computes
 * from the real clock when it draws).
 */
object Ticker {
    private const val PREFS = "ticker"
    private const val KEY_LAST = "last_tick"

    /** A gap this long between ticks means the screen was off. */
    private const val WAKE_GAP_MS = 150_000L

    fun schedule(context: Context) {
        val am = context.getSystemService(AlarmManager::class.java)
        val now = System.currentTimeMillis()
        val next = (now / 60_000 + 1) * 60_000 + 300
        val pi = pendingIntent(context)
        val exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
        if (exact) am.setExact(AlarmManager.RTC, next, pi) else am.set(AlarmManager.RTC, next, pi)
    }

    fun cancel(context: Context) {
        val am = context.getSystemService(AlarmManager::class.java)
        am.cancel(pendingIntent(context))
        am.cancel(pendingIntent(context, WAKE_REQUEST))
    }

    /**
     * One extra redraw (and due check) at `atMs`, for something that changes
     * between minute ticks: the trip-planner budget refilling, or an error's
     * retry coming due. Ignored when the next minute tick comes first anyway.
     */
    fun wakeAt(context: Context, atMs: Long) {
        val now = System.currentTimeMillis()
        val nextTick = (now / 60_000 + 1) * 60_000
        if (atMs <= now || atMs >= nextTick) return
        val am = context.getSystemService(AlarmManager::class.java)
        val pi = pendingIntent(context, WAKE_REQUEST)
        val exact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms()
        if (exact) am.setExact(AlarmManager.RTC, atMs + 200, pi) else am.set(AlarmManager.RTC, atMs + 200, pi)
    }

    /** Records this tick; true when the previous one was long ago (the screen was off). */
    fun markTick(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val last = prefs.getLong(KEY_LAST, 0)
        prefs.edit { putLong(KEY_LAST, now) }
        return last == 0L || now - last > WAKE_GAP_MS
    }

    private const val WAKE_REQUEST = 1

    private fun pendingIntent(context: Context, request: Int = 0): PendingIntent = PendingIntent.getBroadcast(
        context,
        request,
        Intent(context, TickReceiver::class.java).setAction(if (request == 0) ACTION_TICK else ACTION_WAKE),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    const val ACTION_TICK = "dev.hawl.routewidget.TICK"
    const val ACTION_WAKE = "dev.hawl.routewidget.WAKE"
}

/** Shared scope for receivers using goAsync(). */
internal val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

internal fun BroadcastReceiver.runAsync(block: suspend () -> Unit) {
    val pending = goAsync()
    receiverScope.launch {
        try {
            block()
        } finally {
            pending.finish()
        }
    }
}

class TickReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        runAsync {
            if (WidgetRepo.ids(context).isEmpty()) {
                Ticker.cancel(context)
                return@runAsync
            }
            if (intent.action == Ticker.ACTION_WAKE) {
                Refresher.onTick(context, woke = false)
                return@runAsync
            }
            val woke = Ticker.markTick(context)
            Ticker.schedule(context)
            Refresher.onTick(context, woke)
        }
    }
}

/**
 * Lets Home Assistant push an update through the companion app. An automation
 * sends the companion app's `command_broadcast_intent` notification command
 * with `intent_package_name: dev.hawl.routewidget` and
 * `intent_action: dev.hawl.routewidget.REFRESH`; the companion app turns it
 * into an explicit broadcast to this receiver. All it can do is make the
 * route widgets re-read their sensor from the configured HA, debounced.
 */
class PushReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_PUSH_REFRESH) return
        runAsync { Refresher.onPush(context) }
    }

    companion object {
        const val ACTION_PUSH_REFRESH = "dev.hawl.routewidget.REFRESH"
    }
}

/** Re-arms the ticker and the backstop after a reboot, an app update, or a
 *  change of the exact-alarm permission. */
class RescheduleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in RESCHEDULE_ACTIONS) return
        runAsync {
            if (WidgetRepo.ids(context).isEmpty()) return@runAsync
            BackstopWorker.schedule(context)
            Ticker.schedule(context)
            Refresher.onTick(context, woke = true)
        }
    }
}

private val RESCHEDULE_ACTIONS = setOf(
    Intent.ACTION_BOOT_COMPLETED,
    Intent.ACTION_MY_PACKAGE_REPLACED,
    "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED",
)

object Notifications {
    private const val CHANNEL = "sync"

    fun foregroundInfo(context: Context): ForegroundInfo {
        val nm = context.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL, context.getString(R.string.channel_sync), NotificationManager.IMPORTANCE_MIN),
            )
        }
        val notification: Notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_map_marker_path)
            .setContentTitle(context.getString(R.string.syncing))
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setOngoing(true)
            .build()
        return ForegroundInfo(4711, notification)
    }
}
