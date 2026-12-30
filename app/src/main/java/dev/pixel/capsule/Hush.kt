package dev.pixel.capsule

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Handler
import android.os.Looper

/** Turns the ringer to vibration for a workout. It touches only a ringer that was loud. */
object Hush {
    const val ACTION = "dev.pixel.capsule.HUSH_END"
    // A forgotten workout must not keep the phone quiet for the whole day.
    private const val LIMIT_MS = 3600_000L
    private const val RETRY_MS = 15 * 60_000L
    /** When the sound must be back. Present until the ringer is really restored. */
    private const val END = "hushEnd"

    private fun set(audio: AudioManager, mode: Int): Boolean {
        // «Не турбувати» may forbid the change, and Android 17 ignores it silently in the background.
        try { audio.ringerMode = mode } catch (_: SecurityException) { return false }
        return audio.ringerMode == mode
    }

    private fun alarm(context: Context) = PendingIntent.getBroadcast(context, 0,
        Intent(context, Alarm::class.java).setAction(ACTION), PendingIntent.FLAG_IMMUTABLE)

    private fun arm(context: Context, at: Long) {
        context.prefs.edit().putLong(END, at).apply()
        context.getSystemService(AlarmManager::class.java)
            ?.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, alarm(context))
    }

    private fun clear(context: Context) {
        context.prefs.edit().remove(END).apply()
        context.getSystemService(AlarmManager::class.java)?.cancel(alarm(context))
    }

    fun on(context: Context) {
        val audio = context.getSystemService(AudioManager::class.java) ?: return
        if (context.prefs.getBoolean("hush", true) && audio.ringerMode == AudioManager.RINGER_MODE_NORMAL &&
            set(audio, AudioManager.RINGER_MODE_VIBRATE)) arm(context, System.currentTimeMillis() + LIMIT_MS)
        else extend(context)
    }

    /** Counts the hour from the last action again. A sound turned on by hand ends the hush. */
    fun extend(context: Context) {
        if (!context.prefs.contains(END)) return
        if (context.getSystemService(AudioManager::class.java)?.ringerMode == AudioManager.RINGER_MODE_NORMAL) clear(context)
        else arm(context, System.currentTimeMillis() + LIMIT_MS)
    }

    /** Restores an alarm lost in a reboot or a sound that could not be restored in time. */
    fun check(context: Context) {
        val end = context.prefs.getLong(END, 0L)
        if (end == 0L) return
        if (end <= System.currentTimeMillis() || !Workout.active(context)) off(context) else arm(context, end)
    }

    /** A mode chosen by hand meanwhile stays. True when there is nothing left to restore. */
    fun restore(context: Context): Boolean {
        if (!context.prefs.contains(END)) return true
        val audio = context.getSystemService(AudioManager::class.java) ?: return true
        val manager = context.getSystemService(NotificationManager::class.java)
        val disturb = manager == null || manager.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALL
        val done = when (audio.ringerMode) {
            AudioManager.RINGER_MODE_NORMAL -> true
            // «Не турбувати» shows silence and brings the vibration back later.
            AudioManager.RINGER_MODE_SILENT -> disturb
            else -> set(audio, AudioManager.RINGER_MODE_NORMAL)
        }
        if (done) clear(context)
        return done
    }

    fun off(context: Context, fromAlarm: Boolean = false) {
        if (restore(context)) return
        val now = System.currentTimeMillis()
        arm(context, now + RETRY_MS)
        try {
            context.startForegroundService(Intent(context, HushService::class.java))
        } catch (_: IllegalStateException) {
            // An exact alarm may always start the service.
            if (!fromAlarm) arm(context, now)
        }
    }
}

/** Lives for a moment, because Android 17 lets only a visible application change the ringer. */
class HushService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var tries = 0
    private val attempt = object : Runnable {
        override fun run() {
            if (Hush.restore(this@HushService) || ++tries > 15) stopSelf()
            else handler.postDelayed(this, 200L)
        }
    }

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, id: Int): Int {
        getSystemService(NotificationManager::class.java)?.createNotificationChannel(
            NotificationChannel(CHANNEL, "Звук після тренування", NotificationManager.IMPORTANCE_MIN))
        startForeground(2, Notification.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.ic_lock_silent_mode_off)
            .setContentTitle("Повертаю звук дзвінка").build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        tries = 0
        handler.removeCallbacks(attempt)
        attempt.run()
        return START_NOT_STICKY
    }

    override fun onDestroy() = handler.removeCallbacks(attempt)

    private companion object { const val CHANNEL = "hush" }
}
