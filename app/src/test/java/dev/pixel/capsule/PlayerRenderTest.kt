package dev.pixel.capsule

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import kotlin.math.abs

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], manifest = Config.NONE, qualifiers = "w412dp-h915dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlayerRenderTest {
    private fun spring(motion: Unfold, name: String) =
        Unfold::class.java.getDeclaredField(name).apply { isAccessible = true }.get(motion) as Spring

    // Switching cards must keep one solid silhouette around the camera.
    @Test fun cardsFlowIntoEachOther() {
        val context = RuntimeEnvironment.getApplication()
        val panel = ActivityPanel(context, {}, {}, {})
        val main = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        val path = File("build/reports/player").apply { mkdirs() }
        val timer = LiveItem("timer", "Таймер", "01:30", true)
        val message = LiveItem("message", "Друг", "Кава?", short = "Telegram", action = "Відповісти")
        val quick = Activities.quick(Pad())
        fun field(name: String) = ActivityPanel::class.java.getDeclaredField(name).apply { isAccessible = true }.get(panel)
        fun at(ms: Long) {
            for (animator in listOf((field("motion") as Unfold).animator, field("swap") as android.animation.ValueAnimator?))
                animator?.let { it.setCurrentFraction((ms.toFloat() / it.duration).coerceAtMost(.99f)) }
        }
        fun width(name: String): Int {
            val image = Bitmap.createBitmap(400, 96, Bitmap.Config.ARGB_8888)
            panel.draw(Canvas(image))
            File(path, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
            val solid = (0 until 400).count { Color.alpha(image.getPixel(it, 48)) == 255 }
            image.recycle()
            return solid
        }
        panel.topBar = 96
        panel.layout(0, 0, 400, 96)
        panel.bind(timer, 1)
        val normal = width("flow-timer")
        check(normal > 240)
        panel.bind(message, 2)
        var last = normal
        for (i in 0..8) {
            at(i * 25L)
            val now = width("flow-message-$i")
            check(now >= last - 4) { "Silhouette broke at $i: $last -> $now" }
            last = now
        }
        check(last > normal + 40 && panel.compactWidth == 200)
        main.idleFor(1, java.util.concurrent.TimeUnit.SECONDS)
        panel.bind(quick, 1)
        at(80)
        check(width("flow-idle") in 1 until last)
        main.idleFor(1, java.util.concurrent.TimeUnit.SECONDS)
        check(width("flow-hidden") == 0 && !panel.animating && panel.compactWidth == 96)
        panel.clear()
    }

    @Test fun idlePadPressesWhatItShows() {
        val done = mutableListOf<String>()
        val panel = ActivityPanel(RuntimeEnvironment.getApplication(), {}, {}, { done.add(it) })
        val main = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        val image = Bitmap.createBitmap(776, 448, Bitmap.Config.ARGB_8888)
        fun tap(x: Float, y: Float) = listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP).forEach {
            val e = android.view.MotionEvent.obtain(0, 0, it, x, y, 0)
            try { panel.onTouchEvent(e) } finally { e.recycle() }
        }
        fun show(pad: Pad) {
            panel.bind(Activities.quick(pad), 1)
            image.eraseColor(Color.TRANSPARENT)
            panel.draw(Canvas(image))
        }
        panel.topBar = 96
        panel.layout(0, 0, 776, 448)
        show(Pad())
        tap(388f, 40f)
        main.idleFor(1, java.util.concurrent.TimeUnit.SECONDS)
        check(done == listOf("open") && panel.open)
        show(Pad("Далі: Спина", true, true, "Дуже довга назва розетки", false))
        File("build/reports/player/pad.png").apply { parentFile!!.mkdirs() }.outputStream()
            .use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val olive = 0xffd6e5a8.toInt()
        val row = 96 + 2*88
        check(image.getPixel(110, row) == olive && image.getPixel(480, row) != olive)
        for (x in listOf(110f, 300f, 480f, 670f)) tap(x, 96 + 2*108f)
        tap(388f, 96 + 2*36f)
        check(done.drop(1) == listOf("torch", "music", "plug", "all", "workout")) { done }
        // Without a plug, music and flash the remaining button takes the row.
        show(Pad())
        tap(110f, 96 + 2*108f)
        check(done.last() == "all")
        panel.clear()
        image.recycle()
    }

    @Test fun heldStepCountsUntilReleased() {
        val done = mutableListOf<String>()
        val activity = org.robolectric.Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        val panel = ActivityPanel(activity, {}, {}, { done.add(it) })
        activity.setContentView(panel) // A detached view never runs its delayed actions.
        val main = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        main.idle()
        fun wait(ms: Long) = main.idleFor(ms, java.util.concurrent.TimeUnit.MILLISECONDS)
        fun touch(action: Int, x: Float, y: Float) {
            val e = android.view.MotionEvent.obtain(0, 0, action, x, y, 0)
            try { panel.onTouchEvent(e) } finally { e.recycle() }
        }
        val sets = List(2) { GymSet(40.0, 12) }
        panel.topBar = 96
        panel.layout(0, 0, 776, 708)
        panel.bind(LiveItem("gym", "Станок", "40×12", gym = GymCard("Станок", sets, 0, 0, Load.KG, sets[0], null, null,
            90, null, false, false, false, true, false, false)), 1)
        touch(android.view.MotionEvent.ACTION_DOWN, 388f, 40f)
        touch(android.view.MotionEvent.ACTION_UP, 388f, 40f)
        wait(1000)
        panel.draw(Canvas(Bitmap.createBitmap(776, 708, Bitmap.Config.ARGB_8888)))
        val (x, y) = 290f to 96 + 2*195f
        touch(android.view.MotionEvent.ACTION_DOWN, x, y)
        touch(android.view.MotionEvent.ACTION_UP, x, y)
        check(done == listOf("w+")) { done }
        touch(android.view.MotionEvent.ACTION_DOWN, x, y)
        wait(android.view.ViewConfiguration.getLongPressTimeout() + 300L)
        val held = done.size
        check(held in 3..5 && done.all { it == "w+" }) { done }
        touch(android.view.MotionEvent.ACTION_UP, x, y)
        wait(1000)
        check(done.size == held && panel.open) { "Counting went on after the release" }
        panel.clear()
    }

    @Test fun workoutStatesFlowInPlace() {
        val panel = ActivityPanel(RuntimeEnvironment.getApplication(), {}, {}, {})
        val main = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        fun field(name: String) = ActivityPanel::class.java.getDeclaredField(name).apply { isAccessible = true }.get(panel)
        fun swap() = field("swap") as android.animation.ValueAnimator?
        val image = Bitmap.createBitmap(776, 708, Bitmap.Config.ARGB_8888)
        val path = File("build/reports/player").apply { mkdirs() }
        fun draw(name: String) {
            image.eraseColor(0)
            panel.draw(Canvas(image))
            File(path, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        @Suppress("UNCHECKED_CAST")
        fun buttons() = (field("hits") as List<Pair<android.graphics.RectF, String>>).map { it.second }
        val sets = listOf(GymSet(40.0, 12), GymSet(45.0, 10), GymSet(50.0, 8))
        val work = GymCard("Станок", sets, 0, 0, Load.KG, sets[0], null, null, 90, null, false, false, false, true, false, false)
        val rest = work.copy(done = 1, cursor = 1, current = sets[1], rest = 90)
        fun show(card: GymCard) = panel.bind(LiveItem("gym", card.name, "", gym = card), 1)
        panel.topBar = 96
        panel.layout(0, 0, 776, 708)
        show(work)
        panel.expand(true)
        (field("motion") as Unfold).animator!!.setCurrentFraction(.25f)
        draw("gym-opens")
        main.idleFor(1, java.util.concurrent.TimeUnit.SECONDS)
        show(work.copy(current = GymSet(42.5, 12)))
        check(swap() == null) { "A new number must not animate" }
        show(rest)
        for (ms in listOf(40, 90, 140)) {
            checkNotNull(swap()) { "The rest has jumped in" }.setCurrentFraction(ms / 240f)
            draw("gym-rest-$ms")
            check("skip" in buttons() && "ok" !in buttons()) { "Buttons of the old state still work: ${buttons()}" }
        }
        val running = swap()
        show(rest.copy(rest = 89))
        check(swap() === running) { "A second of the clock restarted the change" }
        show(rest.copy(name = "Інша", rest = null))
        checkNotNull(swap()).setCurrentFraction(.1f)
        draw("gym-leaves")
        check(buttons().isEmpty()) { "Buttons of the last exercise still work: ${buttons()}" }
        checkNotNull(swap()).setCurrentFraction(.4f)
        draw("gym-next")
        main.idleFor(1, java.util.concurrent.TimeUnit.SECONDS)
        check(!panel.animating)
        draw("gym-still")
        panel.clear()
        image.recycle()
    }

    @Test fun gestureAndTeardownSmoke() {
        val context = RuntimeEnvironment.getApplication()
        val session = MediaSession(context, "GestureFixture")
        var resizes = 0
        val player = Player(context) { resizes++ }
        val main = org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper())
        fun advance(ms: Long) = main.idleFor(ms, java.util.concurrent.TimeUnit.MILLISECONDS)
        fun touch(action: Int, y: Float) {
            val now = android.os.SystemClock.uptimeMillis()
            val e = android.view.MotionEvent.obtain(now, now, action, 120f, y, 0)
            try { check(player.onTouchEvent(e)) } finally { e.recycle() }
        }
        try {
            player.topBar = 96
            player.layout(0, 0, 296, 96)
            player.bind(session.controller)
            touch(android.view.MotionEvent.ACTION_DOWN, 42f)
            touch(android.view.MotionEvent.ACTION_UP, 42f)
            advance(1000)
            check(player.open && player.needsLargeWindow && resizes > 0)
            player.layout(0, 0, 776, 448)
            touch(android.view.MotionEvent.ACTION_DOWN, 180f)
            touch(android.view.MotionEvent.ACTION_UP, 40f)
            advance(1000)
            check(!player.open && !player.needsLargeWindow && !player.animating)
            player.expand(true)
            advance(60)
            player.expand(false)
            advance(1000)
            check(!player.needsLargeWindow && !player.animating)
            // Rebind before a delayed single tap could fire on a different track.
            touch(android.view.MotionEvent.ACTION_DOWN, 42f)
            touch(android.view.MotionEvent.ACTION_UP, 42f)
            player.clear()
            player.bind(session.controller)
            advance(1000)
            check(!player.open && !player.needsLargeWindow && !player.animating)
        } finally {
            player.clear()
            session.release()
        }
    }

    @Test fun albumTransitionAndInterruption() {
        val context = RuntimeEnvironment.getApplication()
        val session = MediaSession(context, "AlbumFixture")
        val controller = session.controller
        val fixture = org.robolectric.shadow.api.Shadow.extract<org.robolectric.shadows.ShadowMediaController>(controller)
        fixture.setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING,
            42000L, 1f).setActions(PlaybackState.ACTION_PAUSE).build())
        val player = Player(context) {}
        val image = Bitmap.createBitmap(776, 448, Bitmap.Config.ARGB_8888)
        val field = Player::class.java.getDeclaredField("coverAnimator").apply { isAccessible = true }
        fun fade() = field.get(player) as? android.animation.ValueAnimator
        fun track(color: Int?) {
            val data = MediaMetadata.Builder()
            if (color != null) data.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART,
                Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(color) })
            fixture.setMetadata(data.build())
            player.bind(controller)
        }
        fun render(): Pair<Int, Int> {
            image.eraseColor(Color.TRANSPARENT)
            player.draw(Canvas(image))
            return image.getPixel(102, 202) to image.getPixel(388, 394)
        }
        try {
            player.topBar = 96
            player.layout(0, 0, 776, 448)
            spring(player.motion, "width").snap(1f)
            spring(player.motion, "height").snap(1f)
            track(Color.RED)
            val red = render()
            check(red.first == Color.RED && Color.red(red.second) > Color.blue(red.second))
            track(Color.BLUE)
            val first = checkNotNull(fade())
            check(first.duration == 220L && render() == red)
            first.setCurrentFraction(.5f)
            val mixed = render()
            check(Color.red(mixed.first) in 120..135 && Color.blue(mixed.first) in 120..135)
            check(mixed.second != red.second)
            track(Color.BLUE) // Another parcel of identical artwork must not restart the fade.
            check(fade() === first && render() == mixed)
            track(Color.GREEN)
            val resumed = render()
            // The interrupted blend passes through an extra 8-bit bitmap before drawing.
            // Allow one rounding step per channel, but never a jump to an endpoint.
            check(resumed.second == mixed.second && listOf(0, 8, 16, 24).all {
                abs(((resumed.first ushr it) and 255) - ((mixed.first ushr it) and 255)) <= 1
            }) { "Interrupted frame changed: $mixed -> $resumed" }
            checkNotNull(fade()).end()
            val green = render()
            check(green.first == Color.GREEN && Color.green(green.second) > Color.red(green.second))
            track(null)
            checkNotNull(fade()).end()
            val olive = 0xffd6e5a8.toInt()
            check(render() == (olive to olive))
            track(Color.RED)
            checkNotNull(fade()).setCurrentFraction(.5f)
            player.clear()
            check(fade() == null && render().first == Color.TRANSPARENT)
        } finally {
            player.clear()
            session.release()
            image.recycle()
        }
    }

    @Test fun sliderSeeksInsideTheTrack() {
        val session = MediaSession(RuntimeEnvironment.getApplication(), "SeekFixture")
        val fixture = org.robolectric.shadow.api.Shadow.extract<org.robolectric.shadows.ShadowMediaController>(session.controller)
        val player = Player(RuntimeEnvironment.getApplication()) {}
        fun field(name: String) = Player::class.java.getDeclaredField(name).apply { isAccessible = true }.get(player)
        fun touch(action: Int, x: Float) {
            val e = android.view.MotionEvent.obtain(0, 0, action, x, 96 + 2*207f, 0)
            try { player.onTouchEvent(e) } finally { e.recycle() }
        }
        fun bind(actions: Long) {
            fixture.setMetadata(MediaMetadata.Builder().putLong(MediaMetadata.METADATA_KEY_DURATION, 300_000L).build())
            fixture.setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_PAUSED, 0L, 0f, 0L).setActions(actions).build())
            player.bind(session.controller)
        }
        player.topBar = 96
        player.layout(0, 0, 776, 592)
        spring(player.motion, "width").snap(1f)
        spring(player.motion, "height").snap(1f)
        player.motion.expand(true)
        spring(player.motion, "height").snap(1f)
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(1, java.util.concurrent.TimeUnit.SECONDS)
        bind(PlaybackState.ACTION_PLAY)
        touch(android.view.MotionEvent.ACTION_DOWN, 388f)
        check(field("scrubbing") == false) { "Seeking without support" }
        touch(android.view.MotionEvent.ACTION_CANCEL, 388f)
        bind(PlaybackState.ACTION_SEEK_TO)
        touch(android.view.MotionEvent.ACTION_DOWN, 60f)
        touch(android.view.MotionEvent.ACTION_MOVE, 388f)
        check(field("scrubbing") == true && field("scrub") == .5f)
        touch(android.view.MotionEvent.ACTION_CANCEL, 388f)
        check(field("scrubbing") == false && field("scrub") == -1f)
        player.clear()
        session.release()
    }

    @Test fun renderedSequence() {
        val context = RuntimeEnvironment.getApplication()
        val session = MediaSession(context, "RenderFixture")
        val player = Player(context) {}
        val path = File("build/reports/player").apply { mkdirs() }
        val artwork = 0xffad582b.toInt()
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(artwork) }
        try {
            val controller = session.controller
            val fixture = org.robolectric.shadow.api.Shadow.extract<org.robolectric.shadows.ShadowMediaController>(controller)
            fixture.setMetadata(MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, "Ранковий тест • Довга назва для перевірки")
                .putString(MediaMetadata.METADATA_KEY_ARTIST, "Pixel Capsule")
                .putLong(MediaMetadata.METADATA_KEY_DURATION, 180000L)
                .putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, bitmap).build())
            fixture.setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_PLAYING,
                42000L, 1f).setActions(PlaybackState.ACTION_PAUSE).build())
            player.bind(controller)
            val across = spring(player.motion, "width")
            val down = spring(player.motion, "height")
            check(context.resources.displayMetrics.density == 2f)
            player.topBar = 96
            for (width in listOf(592, 776)) {
                player.layout(0, 0, width, 592)
                var previousArea = 0
                var previousY = -1
                var previousDown = 0f
                for (frame in 0..15) {
                    val time = PanelMotion.SETTLE_MS / 1000f * frame / 15f
                    across.snap(0f)
                    down.snap(0f)
                    PanelMotion.aim(across, down, true)
                    across.at(time)
                    down.at(time)
                    val rising = down.value <= 1f && previousDown <= down.value
                    previousDown = down.value
                    val fraction = down.value.coerceAtMost(1f)
                    val image = Bitmap.createBitmap(width, 592, Bitmap.Config.ARGB_8888)
                    player.draw(Canvas(image))
                    File(path, "panel-$width-$frame.png").outputStream().use {
                        check(image.compress(Bitmap.CompressFormat.PNG, 100, it))
                    }
                    val pixels = IntArray(width * 592)
                    image.getPixels(pixels, 0, width, 0, 0, width, 592)
                    image.recycle()
                    var count = 0
                    var ySum = 0
                    var area = 0
                    pixels.forEachIndexed { index, color ->
                        if (Color.alpha(color) > 127) area++
                        if (color == artwork) {
                            count++
                            ySum += index / width
                        }
                    }
                    check(count > 2000) { "Missing art at $width/$frame ($count)" }
                    val y = ySum / count
                    check((!rising || y >= previousY) && abs(y - (48 + 154 * fraction)) <= 2)
                    check(!rising || area >= previousArea) { "Silhouette shrank at $width/$frame" }
                    check(pixels[48 * width + width / 2] == Color.BLACK)
                    val right = width / 2 + (144 + (width / 2 - 144) * player.motion.x).toInt()
                    for (yPixel in 96..235) {
                        for (x in right-12 until right) {
                            val c = pixels[yPixel * width + x]
                            check(Color.red(c) < 16 || Color.alpha(c) < 16) {
                                "Text or waveform touches right edge at $width/$frame"
                            }
                        }
                    }
                    val bottom = (88 + (2*Player.DEPTH + 8) * down.value).toInt()
                    if (bottom > 280) {
                        for (yPixel in bottom-6 until bottom) {
                            for (x in width/2-58..width/2+58) {
                                check(Color.red(pixels[yPixel * width + x]) < 12) {
                                    "Control clipped at bottom at $width/$frame"
                                }
                            }
                        }
                    }
                    if (frame == 15) check(pixels.count { it == Color.WHITE } > 80) { "Missing title" }
                    previousY = y
                    previousArea = area
                }
            }
            player.clear()
            val empty = Bitmap.createBitmap(776, 448, Bitmap.Config.ARGB_8888)
            player.draw(Canvas(empty))
            check(empty.getPixel(388, 48) == Color.TRANSPARENT)
            empty.recycle()
        } finally {
            session.release()
            bitmap.recycle()
        }
    }
}
