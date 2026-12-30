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
    private val skips = java.util.concurrent.LinkedBlockingQueue<Int>()
    private var artwork = 0xffad582b.toInt()
    private val metrics by lazy { File(report, "metrics.txt") }

    // OnDraw timestamps are callback spacing, not display presentation times.
    private fun intervals(label: String, draws: List<Long>) {
        val gaps = draws.zipWithNext { before, after -> after - before }.sorted()
        check(gaps.all { it > 0 }) { "Non-monotonic draw times in $label" }
        fun rank(percent: Int): String {
            if (gaps.isEmpty()) return "NA"
            val index = (gaps.size * percent + 99) / 100 - 1
            return (gaps[index] / 1_000_000.0).toString()
        }
        metrics.appendText("$label intervals=${gaps.size} p50_ms=${rank(50)} p95_ms=${rank(95)} p99_ms=${rank(99)}\n")
    }

    private fun memory(label: String) {
        val runtime = Runtime.getRuntime()
        val heap = (runtime.totalMemory() - runtime.freeMemory()) / 1024
        metrics.appendText("$label pss_kib=${Debug.getPss()} java_used_kib=$heap native_allocated_kib=${Debug.getNativeHeapAllocatedSize() / 1024}\n")
    }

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

    private fun shell(command: String): String {
        val fd = automation.executeShellCommand(command)
        val output = ParcelFileDescriptor.AutoCloseInputStream(fd).bufferedReader().use { it.readText() }
        events.add("$command $output")
        return output.trim()
    }

    private fun capture(name: String, expanded: Boolean? = null): Boolean {
        val shot = checkNotNull(automation.takeScreenshot())
        try {
            if (expanded != null && !verifyArtwork(shot, expanded)) return false
            File(report, "$name.png").outputStream().use { check(shot.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            return true
        } finally { shot.recycle() }
    }

    // Verify composited pixels, since an attached View can still be invisible or clipped.
    private fun verifyArtwork(shot: Bitmap, expanded: Boolean): Boolean {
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
            val expected = artwork
            return listOf(0, 8, 16).all { shift ->
                kotlin.math.abs(((color shr shift) and 255) - ((expected shr shift) and 255)) <= 12
            }
        } finally { if (pixels !== shot) pixels.recycle() }
    }

    // The system can animate a resized window on its own, dragging the capsule off the camera.
    private fun checkSteadyCollapse() {
        step = "steady collapse"
        runOnMainSync { checkNotNull(player()).expand(false) }
        await("collapsed") {
            var done = false
            runOnMainSync { done = checkNotNull(player()).run { !animating && height == topBar } }
            done
        }
        // A slow emulator needs up to 170 ms per frame, so wait for the collapsed frame itself.
        val drawn = java.util.concurrent.CountDownLatch(1)
        runOnMainSync {
            val view = checkNotNull(player())
            view.viewTreeObserver.registerFrameCommitCallback { drawn.countDown() }
            view.invalidate()
        }
        check(drawn.await(2, java.util.concurrent.TimeUnit.SECONDS)) { "No collapsed frame" }
        SystemClock.sleep(50)
        repeat(4) { check(capture("steady-$it", expanded = false)) { "Capsule drifted from the camera, frame $it" } }
    }

    // One capsule replaces another over the same black base: the wallpaper must never show through.
    private fun checkSolid(name: String) {
        step = "solid $name"
        val metrics = targetContext.resources.displayMetrics
        val x = metrics.widthPixels / 2 + (24 * metrics.density).toInt()
        var y = 0
        runOnMainSync {
            y = checkNotNull(activityPanel()?.topBar ?: player()?.topBar) / 2 + (16 * metrics.density).toInt()
        }
        val from = SystemClock.elapsedRealtime()
        repeat(8) {
            val shot = checkNotNull(automation.takeScreenshot())
            val pixels = checkNotNull(shot.copy(Bitmap.Config.ARGB_8888, false))
            shot.recycle()
            val color = pixels.getPixel(x, y)
            val at = SystemClock.elapsedRealtime() - from
            File(report, "solid-$name-$it.png").outputStream().use { out ->
                Bitmap.createBitmap(pixels, 0, 0, pixels.width, 2 * y).compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            pixels.recycle()
            events.add("Solid $name at ${at}ms ${color.toUInt().toString(16)}")
            check(listOf(0, 8, 16).all { shift -> (color shr shift) and 255 < 24 }) { "Capsule blinked at ${at}ms" }
        }
    }

    private fun player(): Player? = WindowInspector.getGlobalWindowViews()
        .filterIsInstance<Player>().filter { it.isAttachedToWindow }.let {
            check(it.size <= 1) { "Duplicate overlays" }
            it.singleOrNull()
        }

    private val selection by lazy {
        IslandService::class.java.getDeclaredField("selected").apply { isAccessible = true }
    }

    private fun activityPanel(): ActivityPanel? = WindowInspector.getGlobalWindowViews()
        .filterIsInstance<ActivityPanel>().filter { it.isAttachedToWindow }.let {
            check(it.size <= 1) { "Duplicate activity panels" }
            it.singleOrNull()
        }

    // Poll the actual WindowManager roots on the UI thread. Reject transient success.
    private fun expect(name: String, expanded: Boolean?, kind: String? = null, shade: Boolean = false) {
        step = name
        // The overlay may disappear before SystemUI has rendered its panel.
        // Inspect only the foreground package on this disposable test device.
        val panel = shade || name == "06-notifications" || name == "08-quick-settings"
        val settling = if (panel || name == "01-compact") 3000L else if (name in setOf("07-restored", "09-still-paused")) 1600L else 500L
        val started = SystemClock.elapsedRealtime()
        var since = 0L
        var last = ""
        while (SystemClock.elapsedRealtime() - started < 16000) {
            var matches = false
            runOnMainSync {
                val p = player()
                val card = activityPanel()
                val selected = card?.let { selection.get(it.context) }
                last = p?.let { "${it.width}x${it.height} open=${it.open} animating=${it.animating}" }
                    ?: card?.let { "panel=$selected ${it.width}x${it.height}" } ?: "hidden"
                matches = if (kind != null) {
                    p == null && card != null && card.isShown && card.width > 0 && card.height > 0 &&
                        card.alpha == 1f && selected == kind && !card.animating &&
                        (expanded == null || card.open == expanded) &&
                        (name != "20-timer-finished" || card.contentDescription?.startsWith("Час вийшов") == true)
                } else if (expanded == null) p == null && (card == null || (!panel && selected == "quick" && !card.open))
                else card == null && p != null && p.isShown &&
                    p.alpha == 1f && p.scaleX == 1f && p.scaleY == 1f &&
                    (p.layoutParams as android.view.WindowManager.LayoutParams).flags and
                        android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE == 0 &&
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
                if (capture(name, expanded.takeIf { kind == null })) {
                    events.add("$name $last stable at ${now - started}ms")
                    return
                }
                // Geometry is unchanged while MediaSession delivers new artwork.
                last += " waiting for artwork ${artwork.toUInt().toString(16)}"
                check(name == "album-changed") { "$name $last" }
                since = now
            }
            SystemClock.sleep(40)
        }
        error("$name expected expanded=$expanded kind=$kind, got $last")
    }

    @Volatile private var sought = -1L

    private fun playback(playing: Boolean, at: Long = 42000L) {
        val state = if (playing) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED
        session.setPlaybackState(PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or
                PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                PlaybackState.ACTION_SEEK_TO)
            .setState(state, at, if (playing) 1f else 0f).build())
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
        touch(x, y)
    }

    private fun tapClock(toggle: Boolean) {
        var x = 0f
        var y = 0f
        runOnMainSync {
            val panel = checkNotNull(activityPanel())
            val loc = IntArray(2)
            panel.getLocationOnScreen(loc)
            val dp = panel.resources.displayMetrics.density
            x = loc[0] + if (toggle) panel.width * .25f else panel.width / 2f - 48f * dp
            y = loc[1] + if (toggle) panel.topBar + 131f * dp else panel.topBar / 2f
        }
        touch(x, y)
    }

    private fun touch(x: Float, y: Float) {
        events.add("Touchscreen tap $x $y")
        val down = SystemClock.uptimeMillis()
        for (action in intArrayOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            // Waiting for DOWN to be handled can outlast the long-press timeout on a cold emulator.
            val wait = action == MotionEvent.ACTION_UP
            try { check(automation.injectInputEvent(event, wait)) { "Touch injection failed" } }
            finally { event.recycle() }
        }
    }

    private fun swipeLeft() = swipe(true)

    private fun swipe(left: Boolean) {
        var start = 0f
        var end = 0f
        var y = 0f
        runOnMainSync {
            val panel = checkNotNull(activityPanel() ?: player())
            val loc = IntArray(2)
            panel.getLocationOnScreen(loc)
            start = loc[0] + panel.width * .84f
            end = loc[0] + panel.width * .16f
            y = loc[1] + minOf(panel.height / 2f, 24f * panel.resources.displayMetrics.density)
        }
        if (!left) start = end.also { end = start }
        events.add("Touchscreen swipe $start → $end at $y")
        val down = SystemClock.uptimeMillis()
        for (i in 0..4) {
            val action = when (i) {
                0 -> MotionEvent.ACTION_DOWN
                4 -> MotionEvent.ACTION_UP
                else -> MotionEvent.ACTION_MOVE
            }
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                start + (end - start) * i / 4f, y, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try { check(automation.injectInputEvent(event, true)) { "Swipe injection failed" } }
            finally { event.recycle() }
            if (i < 4) SystemClock.sleep(20)
        }
    }

    private fun track(title: String, color: Int) {
        artwork = color
        session.setMetadata(MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, "Pixel Capsule")
            .putLong(MediaMetadata.METADATA_KEY_DURATION, 180000L)
            .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
                .apply { eraseColor(artwork) }).build())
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
            override fun onPlay() = playback(true)
            override fun onSkipToNext() { skips.add(1) }
            override fun onSkipToPrevious() { skips.add(-1) }
            override fun onSeekTo(pos: Long) {
                sought = pos
                playback(true, pos)
            }
        }, Handler(Looper.getMainLooper()))
        session.setSessionActivity(android.app.PendingIntent.getActivity(targetContext, 7,
            android.content.Intent(targetContext, QuickActivity::class.java), android.app.PendingIntent.FLAG_IMMUTABLE))
        memory("start")
        track("Ранковий тест • Довга назва для перевірки", artwork)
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
        intervals("opening_1x", draws)
        events.add("Cold opening at system speed: ${draws.size} intermediate draws")
        check(android.animation.ValueAnimator.areAnimatorsEnabled())
        checkSteadyCollapse()
        // Exercise intermediate frames on the warmed renderer independently of cold-start cost.
        // Stretch only the running test animator, never the device's global settings.
        runOnMainSync { checkNotNull(player()).expand(false) }
        expect("warm-compact", false)
        draws.clear()
        runOnMainSync {
            val p = checkNotNull(player())
            p.viewTreeObserver.addOnDrawListener(frames)
            p.expand(true)
            val animator = checkNotNull(p.motion.animator)
            animator.duration *= 5L
        }
        expect("warm-expanded", true)
        runOnMainSync { checkNotNull(player()).viewTreeObserver.removeOnDrawListener(frames) }
        File(report, "warm-5x-draws-ns.txt").writeText(draws.joinToString("\n"))
        intervals("warm_5x", draws)
        events.add("Warm opening at 5x duration: ${draws.size} intermediate draws")
        session.setPlaybackState(PlaybackState.Builder()
            .setState(PlaybackState.STATE_BUFFERING, 0L, 0f).build())
        SystemClock.sleep(350)
        runOnMainSync { check(player()?.open == true) { "Brief buffering dismissed the panel" } }
        track("Наступний трек", 0xff2761da.toInt())
        playback(true)
        expect("album-changed", true)
        memory("album_changed")
        tap(pause = true)
        expect("03-paused", true)
        tap()
        expect("03-paused-compact", false)
        playback(true)
        expect("04-resumed", false)
        // Pin both events to a single UI turn instead of racing a slow emulator clock.
        runOnMainSync {
            val p = checkNotNull(player())
            val service = p.context as IslandService
            val show = IslandService::class.java.getDeclaredMethod("show",
                android.media.session.MediaController::class.java).apply { isAccessible = true }
            show.invoke(service, null as Any?)
            val params = p.layoutParams as android.view.WindowManager.LayoutParams
            check(params.flags and android.view.WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE != 0)
            show.invoke(service, session.controller)
        }
        expect("resume-interrupted", false)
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
        expect("09-still-paused", false)
        Music.pauseLinger = 1L
        playback(true)
        expect("09-played", false)
        playback(false)
        expect("09-pause-expired", null)
        Music.pauseLinger = 300_000L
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
        memory("detached")
        check(draws.size >= 2) { "Fewer than two intermediate draws in the slowed probe" }
        exerciseIdle()
        exerciseActivities()
    }

    private fun touchAt(x: Float, y: Float) {
        val loc = IntArray(2)
        var px = 0f
        var py = 0f
        runOnMainSync {
            val v = checkNotNull(activityPanel() ?: player())
            v.getLocationOnScreen(loc)
            px = loc[0] + v.width * x
            py = loc[1] + y * v.resources.displayMetrics.density
        }
        touch(px, py)
    }

    private fun touchPad(command: String): Boolean {
        var spot: android.graphics.RectF? = null
        val loc = IntArray(2)
        runOnMainSync {
            val panel = checkNotNull(activityPanel())
            panel.getLocationOnScreen(loc)
            val hits = ActivityPanel::class.java.getDeclaredField("hits").apply { isAccessible = true }.get(panel) as List<*>
            val density = panel.resources.displayMetrics.density
            spot = hits.map { it as Pair<*, *> }.firstOrNull { it.second == command }?.let { hit ->
                android.graphics.RectF(hit.first as android.graphics.RectF).apply {
                    set(left * density, top * density + panel.topBar, right * density, bottom * density + panel.topBar)
                }
            }
        }
        spot?.let { touch(loc[0] + it.centerX(), loc[1] + it.centerY()) }
        return spot != null
    }

    private fun exercisePad() {
        val cameras = targetContext.getSystemService(android.hardware.camera2.CameraManager::class.java)
        val lit = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
        val callback = object : android.hardware.camera2.CameraManager.TorchCallback() {
            override fun onTorchModeChanged(cameraId: String, enabled: Boolean) { lit[cameraId] = enabled }
        }
        cameras.registerTorchCallback(callback, android.os.Handler(android.os.Looper.getMainLooper()))
        try {
            if (touchPad("torch")) {
                await("torch on") { lit.values.any { it } }
                expect("12-idle-torch", true, "quick")
                touchPad("torch")
                await("torch off") { lit.values.none { it } }
            } else events.add("No flash on this device")
        } finally { cameras.unregisterTorchCallback(callback) }
        fun trained(vararg dates: String) = runOnMainSync {
            Workout.save(targetContext, dates.foldIndexed(GymBook.read("# Перший\nСтанок А\n40х12\n# Другий\nСтанок Б\n20х12")) { day, book, date ->
                book.change(day, 0) { it.copy(sessions = it.sessions + GymSession(listOf(GymSet(40.0, 12)), date, 1)) }
            })
        }
        try {
            trained("2026-01-02")
            check(touchPad("workout")) { "No workout button" }
            screen("12-idle-workout", "Станок Б")
            shell("input keyevent HOME")
            expect("12-idle-after-workout", false, "quick")
            // The list left open must follow the capsule to another day.
            trained("2026-01-02", "2026-01-04")
            touchAt(.5f, 20f)
            expect("12-idle-next-day", true, "quick")
            touchPad("workout")
            screen("12-idle-other-day", "Станок А")
            shell("input keyevent HOME")
            expect("12-idle-after-other-day", false, "quick")
        } finally { runOnMainSync { Workout.save(targetContext, GymBook()) } }
    }

    private fun exerciseIdle() {
        fun skipped(what: String, expected: Int) =
            check(skips.poll(5, java.util.concurrent.TimeUnit.SECONDS) == expected) { "$what did not skip" }
        expect("12-idle", false, "quick")
        touchAt(.5f, 20f)
        expect("12-idle-open", true, "quick")
        exercisePad()
        touchAt(.5f, 20f)
        expect("12-idle-open-again", true, "quick")
        touchAt(.5f, 20f)
        expect("12-idle-closed", false, "quick")
        val x = targetContext.resources.displayMetrics.widthPixels / 2
        runOnMainSync { checkNotNull(activityPanel()).action("shade") }
        expect("12-idle-shade", null, shade = true)
        shell("cmd statusbar collapse")
        expect("12-idle-restored", false, "quick")
        // Android itself drops some synthetic flings, with or without the capsule.
        var hidden = false
        for (attempt in 1..3) {
            shell("input swipe $x 60 $x 900 100")
            SystemClock.sleep(2500)
            runOnMainSync { hidden = activityPanel() == null }
            events.add("Shade fling $attempt opened=$hidden")
            if (hidden) break
        }
        check(hidden) { "Swiping down from the camera never opened the shade" }
        expect("12-idle-shade-swipe", null, shade = true)
        shell("cmd statusbar collapse")
        expect("12-idle-restored-swipe", false, "quick")
        session.isActive = true
        expect("12-music", false)
        swipe(true)
        checkSolid("to-quick")
        expect("12-swipe-to-quick", false, "quick")
        swipe(false)
        checkSolid("to-music")
        expect("12-swipe-back", false)
        swipe(true)
        expect("12-quick-again", false, "quick")
        expect("12-music-returns", false)
        check(skips.isEmpty()) { "A compact swipe changed the track" }
        tap()
        expect("12-music-open", true)
        swipe(true)
        skipped("Swipe left", 1)
        swipe(false)
        skipped("Swipe right", -1)
        var row = 0f
        runOnMainSync { row = checkNotNull(player()).run { topBar / resources.displayMetrics.density + 135f } }
        touchAt(.79f, row)
        skipped("Next button", 1)
        touchAt(.21f, row)
        skipped("Previous button", -1)
        val line = IntArray(4)
        runOnMainSync {
            val p = checkNotNull(player())
            p.getLocationOnScreen(line)
            line[2] = p.width
            line[3] = line[1] + ((row + 72f) * p.resources.displayMetrics.density).toInt()
        }
        shell("input swipe ${line[0] + line[2] * 3 / 10} ${line[3]} ${line[0] + line[2] / 2} ${line[3]} 400")
        await("seek") { sought >= 0 }
        check(sought in 84_000L..96_000L) { "Sought to $sought" }
        check(skips.isEmpty()) { "The slider changed the track" }
        expect("12-seek", true)
        // A double tap must never pause the music.
        tap()
        tap()
        SystemClock.sleep(600)
        check(session.controller.playbackState?.state == PlaybackState.STATE_PLAYING) { "Double tap paused" }
        if (player()?.open != true) tap()
        expect("12-still-open", true)
        // An event must not replace the open player.
        runOnMainSync { checkNotNull(SessionAccess.posted)(Message("x", 1L, LiveItem("message", "Чат", "Текст"), null)) }
        expect("12-event-ignored", true)
        touchAt(.13f, row - 135f + 53f)
        screen("12-opened-from-cover", "Швидкі дії")
        shell("input keyevent KEYCODE_BACK")
        expect("12-after-cover", false)
        playback(false)
        expect("12-paused", false)
        val top = targetContext.resources.displayMetrics.widthPixels / 2
        shell("input swipe $top 125 $top 5 80")
        expect("12-paused-dismissed", false, "quick")
        playback(true)
        expect("12-played-again", false)
        session.isActive = false
        expect("12-idle-again", false, "quick")
    }

    private fun exerciseActivities() {
        val ctx = targetContext
        fun item(kind: String) = Clocks.items(ctx).single { it.kind == kind }
        try {
            Clocks.startTimer(ctx, 180)
            expect("13-timer", null, "timer")
            check(item("timer").running)
            Clocks.startWatch(ctx)
            playback(true)
            session.isActive = true
            expect("14-three-activities", null, "timer")
            check(item("watch").running)
            shell("cmd statusbar expand-notifications")
            expect("15-activities-shade", null, shade = true)
            shell("cmd statusbar collapse")
            expect("16-timer-restored", null, "timer")
            swipeLeft()
            expect("17-swipe-watch", null, "watch")
            swipeLeft()
            expect("18-swipe-music", false)
            session.isActive = false
            Clocks.action(ctx, "timer", "reset")
            expect("19-watch", null, "watch")
            tapClock(toggle = false)
            expect("19-watch-expanded", true, "watch")
            tapClock(toggle = true)
            expect("19-watch-paused", true, "watch")
            val frozen = item("watch")
            check(!frozen.running)
            // The stopwatch label uses whole seconds. Cross a tick while paused.
            SystemClock.sleep(1100)
            check(item("watch") == frozen)
            tapClock(toggle = true)
            expect("19-watch-resumed", true, "watch")
            check(item("watch").running)
            Clocks.startTimer(ctx, 2)
            val deadline = SystemClock.elapsedRealtime() + 7000
            while (!item("timer").finished && SystemClock.elapsedRealtime() < deadline) {
                SystemClock.sleep(100)
            }
            check(item("timer").finished && !item("timer").running)
            expect("20-timer-finished", null, "timer")
        } finally {
            Clocks.action(ctx, "timer", "reset")
            Clocks.action(ctx, "watch", "reset")
        }
        expect("21-activities-cleared", null)
        if (shell("getprop ro.kernel.qemu") == "1") {
            try {
                shell("cmd battery unplug -f")
                Clocks.startTimer(ctx, 1)
                await("timer end") { item("timer").finished }
                expect("22-finished-unplugged", null, "timer")
                shell("cmd battery set -f ac 1")
                expect("23-power-over-finished-timer", null, "power")
                expect("23-timer-returns", null, "timer")
            } finally {
                shell("cmd battery reset -f")
                Clocks.action(ctx, "timer", "reset")
            }
            expect("24-power-expired", null)
        }
        exerciseSources()
        exerciseGym()
    }

    private fun exerciseGym() {
        val ctx = targetContext
        fun press(fraction: Float, down: Float) {
            SystemClock.sleep(800) // A quicker second tap is ignored on purpose.
            var x = 0f
            var y = 0f
            runOnMainSync {
                val panel = checkNotNull(activityPanel())
                val loc = IntArray(2)
                panel.getLocationOnScreen(loc)
                x = loc[0] + panel.width * fraction
                y = loc[1] + panel.topBar + down * panel.resources.displayMetrics.density
            }
            touch(x, y)
        }
        fun sets() = Workout.book(ctx).exercises[0].sessions.last().sets
        fun open(activity: Class<*>) = ctx.startActivity(android.content.Intent(ctx, activity)
            .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
        try {
            runOnMainSync {
                Workout.save(ctx, GymBook.read("# День\nСтанок А\n40х12 // 45х12 // 50х10\nСтанок Б\n20х12 // 20х12\n# Інший\nСтанок В\n10х12"))
                Workout.start(ctx, 0)
            }
            expect("30-gym", false, "gym")
            tapClock(toggle = false)
            expect("30-gym-open", true, "gym")
            touchPad("typew")
            screen("30-gym-type", "підхід 1")
            fun type(old: String, text: String) = check(automation.rootInActiveWindow.findAccessibilityNodeInfosByText(old).first { it.isEditable }.performAction(
                android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                    putCharSequence(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
                })) { "$text was not typed" }
            type("45", "42,5")
            press("Застосувати")
            await("weight typed") { Workout.card(ctx)?.current == GymSet(42.5, 12) }
            expect("30-gym-typed", true, "gym")
            touchPad("typer")
            screen("30-gym-type-again", "підхід 1")
            check(automation.rootInActiveWindow.findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_INPUT)?.text?.toString() == "12") { "The tapped number has no focus" }
            shell("input keyevent BACK") // The first one may only hide the keyboard.
            SystemClock.sleep(500)
            if (activityPanel()?.open != true) shell("input keyevent BACK")
            expect("30-gym-type-back", true, "gym")
            touchPad("typew")
            screen("30-gym-type-once-more", "підхід 1")
            type("42.5", "45")
            press("Застосувати")
            expect("30-gym-typed-again", true, "gym")
            press(.68f, 195f) // One repetition less.
            press(.5f, 264f)
            await("gym set saved") { sets().size == 1 && sets()[0] == GymSet(45.0, 11) && Clocks.timerLeft(ctx) != null }
            expect("30-gym-rest", true, "gym")
            press(.6f, 264f)
            await("gym rest skipped") { Clocks.timerLeft(ctx) == null }
            press(.5f, 264f)
            await("gym second set") { sets().size == 2 }
            press(.15f, 67f)
            await("gym correction") { Workout.card(ctx)?.editing == true }
            press(.25f, 264f)
            expect("30-gym-delete-asks", true, "gym")
            check(sets().size == 2 && Workout.card(ctx)?.dropping == true) { "One tap has deleted a set" }
            press(.85f, 67f)
            await("gym correction left") { Workout.card(ctx)?.editing == false }
            press(.15f, 67f)
            expect("30-gym-correct", true, "gym")
            press(.75f, 264f)
            await("gym back to the rest") { Workout.card(ctx)?.editing == false && sets().size == 2 }
            press(.6f, 264f)
            await("gym second rest skipped") { Clocks.timerLeft(ctx) == null }
            press(.5f, 264f)
            await("gym exercise finished") { sets().size == 3 }
            expect("30-gym-next-time", true, "gym")
            press(.75f, 163f)
            await("gym keeps the weight") { Workout.book(ctx).exercises[0].sessions.last().harder == false }
            press(.2f, 264f)
            await("gym extra set") { Workout.card(ctx)?.extra == true }
            press(.6f, 264f)
            await("gym extra rest skipped") { Clocks.timerLeft(ctx) == null }
            expect("30-gym-extra", true, "gym")
            press(.2f, 264f)
            await("gym extra set declined") { Workout.card(ctx)?.next != null }
            press(.6f, 264f)
            await("gym next exercise") { Workout.index(ctx) == 1 }
            press(.5f, 264f)
            await("gym rest for the banner") { Workout.resting(ctx) }
            press(.5f, 20f)
            screen("31-gym-list", "Станок Б · ")
            screen("31-gym-list-was", "Було 40х12 · 45х12 · 50х10")
            fun listed() = automation.rootInActiveWindow?.findAccessibilityNodeInfosByText("Прогрес")?.isNotEmpty() == true
            fun spot(text: String) = android.graphics.Rect().also {
                automation.rootInActiveWindow.findAccessibilityNodeInfosByText(text).first().getBoundsInScreen(it)
            }
            spot("Станок А").let { touch(it.exactCenterX(), it.exactCenterY()) }
            await("gym picked and closed") { Workout.index(ctx) == 0 && automation.rootInActiveWindow != null && !listed() }
            check(automation.rootInActiveWindow.packageName != ctx.packageName) { "Did not return to the previous application" }
            open(GymActivity::class.java)
            screen("31-gym-again", "Станок Б · ".take(8))
            press("Лайт")
            screen("31-gym-light", GymText.LIGHT)
            check(Workout.light(ctx)) { "The light day is off" }
            press("Лайт")
            await("light day off") { !Workout.light(ctx) }
            screen("31-gym-normal", "Лайт")
            fun menu() = check(automation.rootInActiveWindow.findAccessibilityNodeInfosByText("Налаштувати: Станок Б").first()
                .performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)) { "No exercise menu" }
            menu()
            screen("31-gym-menu", "Скільки підходів")
            menu()
            SystemClock.sleep(600)
            check(automation.rootInActiveWindow.findAccessibilityNodeInfosByText("Інший").first()
                .performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_LONG_CLICK)) { "The day has no long press" }
            screen("31-gym-rename", "Назва дня")
            check(automation.rootInActiveWindow.findAccessibilityNodeInfosByText("Інший").first { it.isEditable }.performAction(
                android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                    putCharSequence(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "Верх")
                })) { "The name was not typed" }
            press("Зберегти")
            await("day renamed") { Workout.book(ctx).days[1].name == "Верх" }
            press("● День")
            screen("31-gym-renamed", "Станок Б")
            val from = spot("Станок Б")
            val to = spot("Станок А")
            // draganddrop holds exactly the long-press timeout, which a slow emulator turns into a scroll.
            shell("input motionevent DOWN ${from.centerX()} ${from.centerY()}")
            SystemClock.sleep(1200)
            for (i in 1..5) shell("input motionevent MOVE ${from.centerX()} ${from.centerY() + (to.centerY() - from.centerY()) * i / 5}")
            shell("input motionevent UP ${to.centerX()} ${to.centerY()}")
            await("gym order") { Workout.book(ctx).exercises[0].name == "Станок Б" && Workout.index(ctx) == 1 }
            screen("31-gym-dragged", "Станок Б")
            shell("input swipe 800 1500 250 1500 200")
            screen("31-gym-other-day", "Станок В")
            check(Workout.day(ctx) == 0) { "Looking at another day moved the workout" }
            press("Прогрес")
            screen("31-gym-unfinished", "Поточне тренування")
            press("Налаштування")
            repeat(2) { shell("input swipe 540 1500 540 500 200") }
            screen("31-gym-copy", "Вибрати місце")
            press("Вибрати місце")
            fun save() = automation.rootInActiveWindow?.findAccessibilityNodeInfosByText("Save")
                ?.firstOrNull { it.text?.toString().equals("Save", true) && it.isClickable && it.isEnabled }
            await("file picker") { save() != null }
            SystemClock.sleep(500)
            capture("31-gym-picker")
            save()!!.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
            await("copy written") { ctx.prefs.getLong("copyAt", 0L) > 0 && !Backup.failed(ctx) }
            screen("31-gym-copied", "Остання копія")
            runOnMainSync { Workout.finish(ctx) }
            press("Прогрес")
            screen("31-gym-progress", "краще, ніж минулого разу")
            spot("Станок А, 55").let { touch(it.exactCenterX(), it.exactCenterY()) }
            screen("31-gym-chart", "Важче на 5 кг")
            open(GymHistoryActivity::class.java)
            screen("31-gym-history", "підходів 4")
            press("45 × 11")
            screen("31-gym-fix", "Видалити підхід")
            check(automation.rootInActiveWindow.findAccessibilityNodeInfosByText("11").first { it.isEditable }.performAction(
                android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                    putCharSequence(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "9")
                })) { "Repetitions were not typed" }
            press("Зберегти")
            await("set fixed") { Workout.book(ctx).exercises.first { it.name == "Станок А" }.sessions.last().sets[0] == GymSet(45.0, 9) }
            screen("31-gym-fixed", "45 × 9")
            press("Позначити «Лайт»")
            screen("31-gym-past-light", "✓ Лайт")
            check(Workout.book(ctx).visits()[0].done.all { it.second.light }) { "The past workout is not light" }
            press("✓ Лайт")
            press("Видалити тренування")
            screen("31-gym-delete", "Скасувати")
            press("Видалити")
            await("gym visit deleted") { Workout.book(ctx).visits().isEmpty() && Workout.book(ctx).exercises.size == 3 }
            runOnMainSync {
                Workout.save(ctx, GymBook.read("# День\nСтанок А\n40х12"))
                Workout.start(ctx, 0)
            }
            // The real system must allow it without any permission.
            val ringer = ctx.getSystemService(android.media.AudioManager::class.java)
            check(ringer.ringerMode == android.media.AudioManager.RINGER_MODE_VIBRATE) { "The workout is loud: ${ringer.ringerMode}" }
            shell("input keyevent HOME")
            expect("31-gym-last", false, "gym")
            tapClock(toggle = false)
            expect("31-gym-last-open", true, "gym")
            press(.5f, 264f)
            await("last set saved") { sets().last().weight == 45.0 }
            SystemClock.sleep(800)
            // The second tap of a double tap must not skip the result.
            runOnMainSync { checkNotNull(activityPanel()).run { action("following"); action("progress") } }
            expect("31-gym-result", true, "result")
            check(!Workout.active(ctx)) { "The workout goes on" }
            await("ringer restored") { ringer.ringerMode == android.media.AudioManager.RINGER_MODE_NORMAL }
            touchPad("progress")
            screen("31-gym-result-progress", "1 вправа краще")
            open(GymTextActivity::class.java)
            screen("32-gym-text", "Усі записи")
            shell("input keyevent HOME")
        } finally {
            runOnMainSync {
                ctx.prefs.edit().remove("copyUri").remove("copyAt").remove("copyHash").remove("copyFailed").commit()
                Workout.finish(ctx)
                Workout.save(ctx, GymBook())
            }
        }
        expect("33-gym-finished", null)
    }

    private fun await(what: String, ready: () -> Boolean) {
        step = what
        val deadline = SystemClock.elapsedRealtime() + 10_000
        while (!ready()) {
            check(SystemClock.elapsedRealtime() < deadline) { "Timed out: $what" }
            SystemClock.sleep(10)
        }
    }

    private fun screen(name: String, title: String) {
        await(name) { automation.rootInActiveWindow?.findAccessibilityNodeInfosByText(title)?.isNotEmpty() == true }
        SystemClock.sleep(500)
        capture(name)
    }

    private fun press(label: String) = check(automation.rootInActiveWindow
        .findAccessibilityNodeInfosByText(label).first { it.text?.toString() == label }
        .performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)) { "No button $label" }

    private fun holdPanel() {
        var x = 0f
        var y = 0f
        runOnMainSync {
            val panel = checkNotNull(activityPanel())
            val loc = IntArray(2)
            panel.getLocationOnScreen(loc)
            x = loc[0] + panel.width / 2f - 48f * panel.resources.displayMetrics.density
            y = loc[1] + panel.topBar / 2f
        }
        shell("input swipe $x $y $x $y 900")
    }

    private fun exerciseSources() {
        val ctx = targetContext
        val answers = java.util.concurrent.LinkedBlockingQueue<String>()
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: android.content.Context, intent: android.content.Intent) {
                answers.add(android.app.RemoteInput.getResultsFromIntent(intent)?.getCharSequence("answer").toString())
            }
        }
        val action = "${ctx.packageName}.REPLY_TEST"
        ctx.registerReceiver(receiver, android.content.IntentFilter(action), android.content.Context.RECEIVER_NOT_EXPORTED)
        try {
            val target = android.app.PendingIntent.getBroadcast(ctx, 9,
                android.content.Intent(action).setPackage(ctx.packageName), android.app.PendingIntent.FLAG_MUTABLE)
            val reply = android.app.Notification.Action.Builder(null, "Reply", target)
                .addRemoteInput(android.app.RemoteInput.Builder("answer").build()).build()
            fun message(key: String, text: String) = Message(key, 1L,
                LiveItem("message", "Тестовий чат", text, short = "Telegram", action = "Відповісти"), reply,
                android.app.PendingIntent.getActivity(ctx, 8, android.content.Intent(ctx, MainActivity::class.java)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK), android.app.PendingIntent.FLAG_IMMUTABLE))
            runOnMainSync { checkNotNull(SessionAccess.posted)(message("chat", "Відкрий мене")) }
            expect("24-chat", null, "message")
            tapClock(toggle = false)
            expect("24-chat-open", true, "message")
            touchAt(.4f, 110f)
            screen("24-chat-opened", "Моя капсула")
            for ((title, inside) in listOf("Розетки Shelly" to "Працюють у домашній", "Таймер і секундомір" to "Хвилини")) {
                check(automation.rootInActiveWindow.findAccessibilityNodeInfosByText(inside).isEmpty()) { "$title starts open" }
                check(automation.rootInActiveWindow.findAccessibilityNodeInfosByText(title).first()
                    .performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)) { "Cannot open $title" }
                screen("24-main-${inside.length}", inside)
            }
            shell("input keyevent HOME")
            expect("24-chat-left", null)
            runOnMainSync { checkNotNull(SessionAccess.posted)(message("a", "Привіт! Це довге тестове повідомлення, яке має поміститися у два рядки картки й завершитися крапками")) }
            expect("25-message", null, "message")
            tapClock(toggle = false)
            expect("26-message-open", true, "message")
            runOnMainSync { checkNotNull(SessionAccess.posted)(message("b", "Інший чат")) }
            SystemClock.sleep(5500)
            runOnMainSync { check(activityPanel()?.contentDescription?.contains("Привіт") == true) { "Open chat was replaced" } }
            tapClock(toggle = true)
            screen("27-reply", "Надіслати")
            // A message from another chat must not take over the reply that is being typed.
            runOnMainSync { checkNotNull(SessionAccess.posted)(message("b", "Інший чат")) }
            expect("27-reply-undisturbed", null)
            val input = checkNotNull(automation.rootInActiveWindow.findFocus(
                android.view.accessibility.AccessibilityNodeInfo.FOCUS_INPUT))
            input.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                putCharSequence(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "Так")
            })
            check(answers.isEmpty())
            press("Надіслати")
            check(answers.poll(5, java.util.concurrent.TimeUnit.SECONDS) == "Так") { "Reply was not delivered" }
            expect("28-replied", null)
        } finally { ctx.unregisterReceiver(receiver) }

        // A cached schedule for a reserved domain. It is fresh, so nothing is requested.
        val now = System.currentTimeMillis()
        val kyiv = java.time.ZoneId.of("Europe/Kyiv")
        val soon = java.time.Instant.ofEpochMilli(now + 30 * 60_000L).atZone(kyiv)
        val slot = soon.hour * 2 + soon.minute / 30 + 1
        val day = soon.toLocalDate().atStartOfDay(kyiv).toInstant()
        try {
            ctx.prefs.edit().putString("gridSource", "https://example.invalid").putString("gridQueue", "1.1")
                .putString("gridCache", org.json.JSONObject().put("for", "https://example.invalid 1.1").put("at", now)
                    .put("queue", 1).put("days", """[{"from":"$day","series":[{"time_series_id":$slot,"outage_queue_id":1,"type":"OFF"}]}]""")
                    .toString()).commit()
            expect("29-outage", null, "grid")
            tapClock(toggle = false)
            expect("30-outage-open", true, "grid")
            tapClock(toggle = false)
            expect("30-outage-closed", false, "grid")
            holdPanel()
            screen("31-quick", "Швидкі дії")
            shell("input keyevent KEYCODE_BACK")
            tapClock(toggle = false)
            expect("32-outage-reopened", true, "grid")
            tapClock(toggle = true)
            expect("33-outage-dismissed", null)
        } finally {
            ctx.prefs.edit().remove("gridSource").remove("gridQueue").remove("gridCache").commit()
        }

        shell("pm grant ${ctx.packageName} android.permission.POST_NOTIFICATIONS")
        val notifications = ctx.getSystemService(android.app.NotificationManager::class.java)
        try {
            ctx.prefs.edit().putBoolean("signal", true).commit()
            Clocks.startTimer(ctx, 3)
            shell("input keyevent KEYCODE_SLEEP")
            await("alarm while asleep") { notifications.activeNotifications.isNotEmpty() }
            check(!ctx.getSystemService(PowerManager::class.java).isInteractive) { "Screen was on" }
            Clocks.action(ctx, "timer", "reset")
            await("alarm cleared") { notifications.activeNotifications.isEmpty() }
        } finally {
            Clocks.action(ctx, "timer", "reset")
            ctx.prefs.edit().remove("signal").commit()
            shell("input keyevent KEYCODE_WAKEUP")
            shell("wm dismiss-keyguard")
        }
    }
}
