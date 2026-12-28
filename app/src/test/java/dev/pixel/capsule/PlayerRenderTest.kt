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
            Player::class.java.getDeclaredField("zoom").apply { isAccessible = true }.setFloat(player, 1f)
            track(Color.RED)
            val red = render()
            check(red.first == Color.RED && Color.red(red.second) > Color.blue(red.second))
            track(Color.BLUE)
            val first = checkNotNull(fade())
            check(first.duration == 150L && render() == red)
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
            val zoom = Player::class.java.getDeclaredField("zoom").apply { isAccessible = true }
            check(context.resources.displayMetrics.density == 2f)
            player.topBar = 96
            for (width in listOf(592, 776)) {
                player.layout(0, 0, width, 448)
                var previousArea = 0
                var previousY = -1
                for (frame in 0..15) {
                    val fraction = PanelMotion.ease(frame / 15f)
                    zoom.setFloat(player, fraction)
                    val image = Bitmap.createBitmap(width, 448, Bitmap.Config.ARGB_8888)
                    player.draw(Canvas(image))
                    File(path, "panel-$width-$frame.png").outputStream().use {
                        check(image.compress(Bitmap.CompressFormat.PNG, 100, it))
                    }
                    val pixels = IntArray(width * 448)
                    image.getPixels(pixels, 0, width, 0, 0, width, 448)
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
                    check(y >= previousY && abs(y - (48 + 154 * fraction)) <= 2)
                    check(area >= previousArea) { "Silhouette shrank at $width/$frame" }
                    check(pixels[48 * width + width / 2] == Color.BLACK)
                    val right = width / 2 + (144 + (width / 2 - 144) * fraction).toInt()
                    for (yPixel in 96..235) {
                        for (x in right-12 until right) {
                            val c = pixels[yPixel * width + x]
                            check(Color.red(c) < 16 || Color.alpha(c) < 16) {
                                "Text or waveform touches right edge at $width/$frame"
                            }
                        }
                    }
                    val bottom = (88 + 358 * fraction).toInt()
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
