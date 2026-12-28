package dev.pixel.capsule

import android.app.*
import android.content.*
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.SystemClock

/** Optional sound for a finished timer. It also works while the capsule is hidden by the lock screen. */
class Alarm : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!context.prefs.getBoolean("signal", false) ||
            Clocks.items(context).none { it.kind == "timer" && it.finished }) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Сигнал таймера",
            NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
            enableVibration(true)
        })
        val open = PendingIntent.getActivity(context, 0, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE)
        manager.notify(ID, Notification.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle("Час вийшов").setCategory(Notification.CATEGORY_ALARM)
            .setContentIntent(open).setAutoCancel(true).build())
    }

    companion object {
        private const val CHANNEL = "timer"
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
