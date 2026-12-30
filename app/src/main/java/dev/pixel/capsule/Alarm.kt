package dev.pixel.capsule

import android.app.*
import android.content.*
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.SystemClock

/** Optional sound for a finished timer. It also works while the capsule is hidden by the lock screen. */
class Alarm : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Hush.ACTION) return Hush.off(context, true)
        if (!context.prefs.getBoolean("signal", false) ||
            Clocks.items(context).none { it.kind == "timer" && it.finished }) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        // The sound of an existing channel cannot be changed, so silence needs its own one.
        val quiet = context.prefs.getBoolean("signalQuiet", false)
        val channel = if (quiet) QUIET else CHANNEL
        manager.createNotificationChannel(NotificationChannel(channel, if (quiet) "Вібрація таймера" else "Сигнал таймера",
            NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(if (quiet) null else RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
            enableVibration(true)
            if (quiet) vibrationPattern = longArrayOf(0, 400, 200, 400, 200, 400)
        })
        val rest = Workout.resting(context)
        val open = PendingIntent.getActivity(context, if (rest) 1 else 0,
            if (rest) GymActivity.intent(context) else Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        manager.notify(ID, Notification.Builder(context, channel)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(if (rest) "Відпочинок закінчився" else "Час вийшов")
            .setContentText(if (rest) Workout.upcoming(context) else null).setCategory(Notification.CATEGORY_ALARM)
            .setContentIntent(open).setAutoCancel(true).build())
    }

    companion object {
        private const val CHANNEL = "timer"
        private const val QUIET = "timer-quiet"
        private const val ID = 1

        fun sync(context: Context) {
            val alarms = context.getSystemService(AlarmManager::class.java) ?: return
            val intent = PendingIntent.getBroadcast(context, 0, Intent(context, Alarm::class.java),
                PendingIntent.FLAG_IMMUTABLE)
            context.getSystemService(NotificationManager::class.java)?.cancel(ID)
            val left = Clocks.timerLeft(context)
            if (left == null || !context.prefs.getBoolean("signal", false)) alarms.cancel(intent)
            else alarms.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP,
                SystemClock.elapsedRealtime() + left, intent)
        }
    }
}
