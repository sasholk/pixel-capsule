package dev.pixel.capsule

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import java.util.Locale

/** Changes are written only on user commands. Elapsed realtime includes deep sleep. */
object Clocks {
    private data class Snapshot(val value: Long, val running: Boolean, val duration: Long)

    private fun boot(context: Context) =
        Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)

    private fun read(context: Context, kind: String, now: Long): Snapshot? {
        val raw = context.prefs.getString(kind, null) ?: return null
        val parts = raw.split(':')
        if (parts.size != 5 || parts[0].toIntOrNull() != boot(context)) return null
        val base = parts[1].toLongOrNull()?.takeIf { it in 0..now } ?: return null
        val saved = parts[2].toLongOrNull()?.takeIf { it >= 0 } ?: return null
        val running = parts[3] == "1"
        val duration = parts[4].toLongOrNull() ?: return null
        val delta = if (running) now - base else 0L
        if (kind == "watch") return Snapshot(saved + delta, running, 0L)
        val left = (saved - delta).coerceAtLeast(0L)
        return Snapshot(left, running && left > 0, duration)
    }

    private fun save(context: Context, kind: String, now: Long, clock: Snapshot) {
        val record = "${boot(context)}:$now:${clock.value}:${if (clock.running) 1 else 0}:${clock.duration}"
        context.prefs.edit().putString(kind, record).apply()
        if (kind == "timer") Alarm.sync(context)
    }

    /** Milliseconds until a running timer ends. */
    fun timerLeft(context: Context): Long? =
        read(context, "timer", SystemClock.elapsedRealtime())?.takeIf { it.running }?.value

    fun startTimer(context: Context, seconds: Int) {
        if (seconds <= 0) return
        val ms = seconds * 1000L
        save(context, "timer", SystemClock.elapsedRealtime(), Snapshot(ms, true, ms))
    }

    fun startWatch(context: Context) =
        save(context, "watch", SystemClock.elapsedRealtime(), Snapshot(0L, true, 0L))

    fun action(context: Context, kind: String, command: String) {
        if (kind != "timer" && kind != "watch") return
        when (command) {
            "reset" -> {
                context.prefs.edit().remove(kind).apply()
                if (kind == "timer") Alarm.sync(context)
            }
            "toggle" -> {
                val now = SystemClock.elapsedRealtime()
                val clock = read(context, kind, now) ?: return
                val value = if (kind == "timer" && clock.value == 0L) clock.duration else clock.value
                save(context, kind, now, clock.copy(value = value, running = !clock.running))
            }
        }
    }

    private fun time(seconds: Long): String {
        val mmss = String.format(Locale.ROOT, "%02d:%02d", seconds / 60 % 60, seconds % 60)
        return if (seconds >= 3600) "${seconds / 3600}:$mmss" else mmss
    }

    fun items(context: Context): List<LiveItem> {
        val now = SystemClock.elapsedRealtime()
        return buildList {
            read(context, "timer", now)?.let {
                val done = it.value == 0L
                add(LiveItem("timer", if (done) "Час вийшов" else "Таймер",
                    time((it.value + 999L) / 1000L), it.running, done))
            }
            read(context, "watch", now)?.let {
                add(LiveItem("watch", "Секундомір", time(it.value / 1000L), it.running))
            }
        }
    }
}
