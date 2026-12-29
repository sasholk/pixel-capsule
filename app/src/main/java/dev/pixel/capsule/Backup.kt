package dev.pixel.capsule

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import java.io.IOException

/** Keeps one file chosen by the user equal to the workout records. Restoring is the usual text import. */
object Backup {
    private const val QUIET_MS = 5 * 60_000L
    private val main = Handler(Looper.getMainLooper())
    private const val STALL_MS = 60_000L
    private var busy = false
    private var since = 0L
    private var again = false

    fun chosen(context: Context): Uri? = context.prefs.getString("copyUri", null)?.let(Uri::parse)
    fun failed(context: Context) = context.prefs.getBoolean("copyFailed", false)

    /** A file with records unknown to this list is an older copy, so it is refused and stays as it was. */
    fun choose(context: Context, uri: Uri, refused: () -> Unit) {
        val app = context.applicationContext
        if (uri == chosen(app)) return accept(app, uri)
        Net.run({ app.contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() }.orEmpty() }) { text ->
            // A new document may have nothing to read yet.
            if (GymBook.read(text.getOrDefault("")).missing(Workout.book(app)) > 0) refused() else accept(app, uri)
        }
    }

    private fun accept(context: Context, uri: Uri) {
        val access = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        val old = chosen(context)
        // Without a lasting permission the first copy still works and the next one reports a failure.
        try { context.contentResolver.takePersistableUriPermission(uri, access) } catch (_: SecurityException) { }
        if (old != null && old != uri)
            try { context.contentResolver.releasePersistableUriPermission(old, access) } catch (_: SecurityException) { }
        context.prefs.edit().putString("copyUri", uri.toString()).remove("copyHash").remove("copyAt").remove("copyFailed").apply()
        now(context)
    }

    /** A workout may never be finished by hand, so a quiet pause after the last set also makes a copy. */
    fun later(context: Context) {
        val app = context.applicationContext
        main.removeCallbacksAndMessages(null)
        if (chosen(app) != null) main.postDelayed({ now(app) }, QUIET_MS)
    }

    fun now(context: Context) {
        val app = context.applicationContext
        main.removeCallbacksAndMessages(null)
        val uri = chosen(app) ?: return
        val book = Workout.book(app)
        // An empty list must never replace the last good copy.
        if (book.exercises.none { it.sessions.isNotEmpty() }) return
        val text = book.write()
        if (!failed(app) && app.prefs.getInt("copyHash", 0) == text.hashCode()) return
        if (busy) {
            again = true
            if (SystemClock.elapsedRealtime() - since > STALL_MS) app.prefs.edit().putBoolean("copyFailed", true).apply()
            return
        }
        busy = true
        since = SystemClock.elapsedRealtime()
        app.prefs.edit().remove("copyHash").apply()
        Net.run({
            // "wt" also cuts off the tail of a longer previous copy.
            (app.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("No stream")).use { it.write(text.toByteArray()) }
            val kept = app.contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() }
            if (kept != text) throw IOException("The copy differs")
        }) { result ->
            busy = false
            if (chosen(app) == uri) app.prefs.edit().putBoolean("copyFailed", result.isFailure).apply {
                if (result.isSuccess) putInt("copyHash", text.hashCode()).putLong("copyAt", System.currentTimeMillis())
            }.apply()
            if (again) { again = false; now(app) }
        }
    }
}
