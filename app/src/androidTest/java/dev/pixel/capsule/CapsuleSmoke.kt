package dev.pixel.capsule

import android.app.Activity
import android.app.Instrumentation
import android.app.UiAutomation
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.*
import android.view.inspector.WindowInspector
import android.view.MotionEvent
import android.view.InputDevice
import java.io.File

/** Executed by scripts/emulator-smoke.sh on a disposable emulator. No audio or network. */
class CapsuleSmoke : Instrumentation() {
    private val automation by lazy { getUiAutomation(UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES) }
    private val report by lazy { File(targetContext.filesDir, "smoke").apply { mkdirs() } }
    private val session by lazy { MediaSession(targetContext, "CapsuleSmoke") }
    private val events = mutableListOf<String>()
    private var step = "setup"

    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        val result = Bundle()
        var code = Activity.RESULT_CANCELED
        try {
            exercise()
            result.putString("capsule", "PASS")
            code = Activity.RESULT_OK
        } catch (error: Throwable) {
            result.putString("capsule", "FAIL at $step: $error")
            events.add(error.stackTraceToString())
            runCatching { capture("failure") }
        } finally {
            runCatching { session.release() }
            Music.allowTestSession = false
            File(report, "events.txt").writeText(events.joinToString("\n"))
            finish(code, result)
        }
    }

    private fun shell(command: String) {
        val fd = automation.executeShellCommand(command)
        val output = ParcelFileDescriptor.AutoCloseInputStream(fd).bufferedReader().use { it.readText() }
        events.add("$command $output")
    }

    private fun capture(name: String, expanded: Boolean? = null) {
        val shot = checkNotNull(automation.takeScreenshot())
        try {
            File(report, "$name.png").outputStream().use { check(shot.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            if (expanded != null) verifyArtwork(shot, expanded)
        } finally { shot.recycle() }
    }

    // Verify composited pixels, since an attached View can still be invisible or clipped.
    private fun verifyArtwork(shot: Bitmap, expanded: Boolean) {
        val xy = IntArray(2)
        runOnMainSync {
            val p = checkNotNull(player())
            p.getLocationOnScreen(xy)
            val density = p.resources.displayMetrics.density
            xy[0] += if (expanded) (51 * density).toInt() else p.width / 2 - (49 * density).toInt()
            xy[1] += if (expanded) p.topBar + (53 * density).toInt() else p.topBar / 2
        }
        val pixels = if (shot.config == Bitmap.Config.HARDWARE)
            checkNotNull(shot.copy(Bitmap.Config.ARGB_8888, false)) else shot
        try {
            val color = pixels.getPixel(xy[0], xy[1])
            val expected = 0xffad582b.toInt()
            check(listOf(0, 8, 16).all { shift ->
                kotlin.math.abs(((color shr shift) and 255) - ((expected shr shift) and 255)) <= 12
            }) { "Missing fixture artwork at ${xy.toList()}, got ${color.toUInt().toString(16)}" }
        } finally { if (pixels !== shot) pixels.recycle() }
    }

    private fun player(): Player? = WindowInspector.getGlobalWindowViews()
        .filterIsInstance<Player>().filter { it.isAttachedToWindow }.let {
            check(it.size <= 1) { "Duplicate overlays" }
            it.singleOrNull()
        }

    // Poll the actual WindowManager roots on the UI thread. Reject transient success.
    private fun expect(name: String, expanded: Boolean?) {
        step = name
        // The overlay may disappear before SystemUI has rendered its panel.
        // Inspect only the foreground package on this disposable test device.
        val panel = name == "06-notifications" || name == "08-quick-settings"
        val settling = if (panel || name == "01-compact") 3000L else if (name in setOf("07-restored", "09-still-paused")) 1600L else 500L
        val started = SystemClock.elapsedRealtime()
        var since = 0L
        var last = ""
        while (SystemClock.elapsedRealtime() - started < 16000) {
            var matches = false
            runOnMainSync {
                val p = player()
                last = p?.let { "${it.width}x${it.height} open=${it.open} animating=${it.animating}" } ?: "hidden"
                matches = if (expanded == null) p == null else p != null && p.isShown &&
                    p.width > 0 && p.topBar > 0 && !p.animating && p.open == expanded &&
                    (if (expanded) p.height > p.topBar else p.height == p.topBar)
            }
            val now = SystemClock.elapsedRealtime()
            if (panel && matches) {
                val foreground = automation.rootInActiveWindow?.packageName?.toString()
                last += " foreground=$foreground"
                matches = foreground == "com.android.systemui"
            }
            if (!matches) since = 0L else if (since == 0L) since = now
            if (since != 0L && now - since >= settling) {
                events.add("$name $last stable at ${now - started}ms")
                capture(name, expanded)
                return
            }
            SystemClock.sleep(40)
        }
        error("$name expected expanded=$expanded, got $last")
    }

    private fun playback(playing: Boolean) {
        val state = if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED
        session.setPlaybackState(PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE)
            .setState(state, 42000L, if (playing) 1f else 0f).build())
    }

    private fun tap(pause: Boolean = false) {
        var x = 0f
        var y = 0f
        runOnMainSync {
            val p = checkNotNull(player())
            val loc = IntArray(2)
            p.getLocationOnScreen(loc)
            val offset = if (pause) p.topBar + (135 * p.resources.displayMetrics.density).toInt() else p.topBar / 2
            // Target the visible cover, away from the physical camera cutout.
            x = loc[0] + p.width / 2f - if (pause) 0f else 49f * p.resources.displayMetrics.density
            y = loc[1] + offset.toFloat()
        }
        events.add("Touchscreen tap $x $y")
        val down = SystemClock.uptimeMillis()
        for (action in intArrayOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try { check(automation.injectInputEvent(event, true)) { "Touch injection failed" } }
            finally { event.recycle() }
        }
    }

    private fun exercise() {
        val pkg = targetContext.packageName
        Music.allowTestSession = true
        targetContext.prefs.edit().putBoolean("enabled", true).commit()
        shell("cmd notification allow_listener $pkg/$pkg.SessionAccess")
        shell("settings put secure enabled_accessibility_services $pkg/$pkg.IslandService")
        shell("settings put secure accessibility_enabled 1")
        session.setCallback(object : MediaSession.Callback() {
            override fun onPause() = playback(false)
        }, Handler(Looper.getMainLooper()))
        session.setMetadata(MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, "Ранковий тест • Довга назва для перевірки")
            .putString(MediaMetadata.METADATA_KEY_ARTIST, "Pixel Capsule")
            .putLong(MediaMetadata.METADATA_KEY_DURATION, 180000L)
            .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
                .apply { eraseColor(0xffad582b.toInt()) }).build())
        playback(true)
        session.isActive = true
        expect("01-compact", false)
        val draws = mutableListOf<Long>()
        val frames = android.view.ViewTreeObserver.OnDrawListener {
            if (player()?.animating == true) draws.add(SystemClock.elapsedRealtimeNanos())
        }
        runOnMainSync { checkNotNull(player()).viewTreeObserver.addOnDrawListener(frames) }
        tap()
        expect("02-expanded", true)
        runOnMainSync { checkNotNull(player()).viewTreeObserver.removeOnDrawListener(frames) }
        File(report, "opening-draws-ns.txt").writeText(draws.joinToString("\n"))
        events.add("Cold opening at system speed: ${draws.size} intermediate draws")
        check(android.animation.ValueAnimator.areAnimatorsEnabled())
        // Exercise intermediate frames on the warmed renderer independently of cold-start cost.
        // Stretch only the running test animator, never the device's global settings.
        runOnMainSync { checkNotNull(player()).expand(false) }
        expect("warm-compact", false)
        draws.clear()
        val animatorField = Player::class.java.getDeclaredField("animator").apply { isAccessible = true }
        runOnMainSync {
            val p = checkNotNull(player())
            p.viewTreeObserver.addOnDrawListener(frames)
            p.expand(true)
            val animator = animatorField.get(p) as android.animation.ValueAnimator
            animator.duration *= 5L
        }
        expect("warm-expanded", true)
        runOnMainSync { checkNotNull(player()).viewTreeObserver.removeOnDrawListener(frames) }
        File(report, "warm-5x-draws-ns.txt").writeText(draws.joinToString("\n"))
        events.add("Warm opening at 5x duration: ${draws.size} intermediate draws")
        tap(pause = true)
        expect("03-paused", null)
        playback(true)
        expect("04-resumed", false)
        tap()
        expect("05-reopened", true)
        shell("cmd statusbar expand-notifications")
        expect("06-notifications", null)
        shell("cmd statusbar collapse")
        expect("07-restored", false)
        shell("cmd statusbar expand-settings")
        expect("08-quick-settings", null)
        playback(false)
        shell("cmd statusbar collapse")
        expect("09-still-paused", null)
        playback(true)
        expect("10-resumed", false)
        runOnMainSync {
            val p = checkNotNull(player())
            p.expand(true)
            check(p.open && p.animating) { "Opening never started" }
            // Reverse on the next animation pulse, without waiting for the full animation.
            p.postOnAnimation { p.expand(false) }
        }
        expect("11-interrupted", false)
        session.isActive = false
        expect("12-released", null)
        check(draws.size >= 2) { "Fewer than two intermediate draws in the slowed probe" }
    }
}
