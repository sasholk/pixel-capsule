package dev.pixel.capsule

import kotlin.math.*

enum class Card(val title: String) {
    MUSIC("Музика"), GYM("Тренування"), MESSAGE("Telegram"), POWER("Заряджання"),
    QUICK("Швидкі дії"), HOME("Shelly"), GRID("Електрика"), CAR("Автомобіль")
}

class State {
    var card = Card.MUSIC
    var expanded = false
    var ocean = false
    var playing = true
    var multi = false
    var idle = false
    var remaining = 90000L
    var running = false
    val switches = BooleanArray(6)

    fun select(next: Card) {
        card = next
        expanded = true
        idle = false
    }

    fun swipe(dx: Float, dy: Float) {
        if (maxOf(abs(dx), abs(dy)) < 36f) return
        if (abs(dx) > abs(dy)) {
            val size = Card.entries.size
            select(Card.entries[(card.ordinal + size + if (dx < 0) 1 else -1) % size])
        } else expanded = dy > 0
    }

    fun tick(elapsed: Long) {
        if (!running) return
        remaining = (remaining - elapsed).coerceAtLeast(0L)
        if (remaining == 0L) {
            running = false
            select(Card.GYM)
        }
    }
}

object LivePolicy {
    const val YTM = "com.google.android.apps.youtube.music"
    fun visible(enabled: Boolean, interactive: Boolean, locked: Boolean, portrait: Boolean,
                hasMusic: Boolean, shadeOpen: Boolean) =
        enabled && interactive && !locked && portrait && hasMusic && !shadeOpen

    fun position(base: Long, updated: Long, now: Long, speed: Float, duration: Long): Long {
        if (base < 0 || duration <= 0) return 0
        val delta = if (updated > 0) (now - updated).coerceAtLeast(0) else 0
        return (base + delta * speed.toDouble()).toLong().coerceIn(0, duration)
    }

    fun <T> choose(candidates: List<T>, packageOf: (T) -> String,
                   playing: (T) -> Boolean): T? =
        candidates.firstOrNull { packageOf(it) == YTM && playing(it) }
}

// Unit-mass step response, normalized at its first stationary point. This keeps the
// panel inside its window and avoids a clipped overshoot or an early flat tail.
object PanelMotion {
    private const val damping = 0.82
    private val decay = damping / sqrt(1 - damping * damping)
    private val peak = 1 + exp(-decay * PI)
    private val fullMs = 1000 * PI / sqrt(480 * (1 - damping * damping))

    fun ease(fraction: Float): Float {
        if (fraction <= 0f) return 0f
        if (fraction >= 1f) return 1f
        val angle = fraction * PI
        return ((1 - exp(-decay * angle) * (cos(angle) + decay * sin(angle))) / peak).toFloat()
    }

    fun durationMs(from: Float, to: Float): Long =
        (fullMs * sqrt(abs(to - from))).roundToLong()

    fun needsLargeWindow(open: Boolean, progress: Float) = open || progress > 0f

    fun detailsAlpha(progress: Float): Int =
        (255 * ((progress - .34f) / .66f).coerceIn(0f, 1f)).roundToInt()
}

// Only a playback transition may linger. Privacy and lifecycle gates always win.
enum class OverlayChange { REMOVE, IGNORE, EXIT, ENTER, RESUME, REFRESH }

fun overlayChange(allowed: Boolean, playing: Boolean, attached: Boolean, exiting: Boolean,
                  animated: Boolean): OverlayChange = when {
    !allowed -> OverlayChange.REMOVE
    playing && !attached -> OverlayChange.ENTER
    playing && exiting -> OverlayChange.RESUME
    playing -> OverlayChange.REFRESH
    !attached || !animated -> OverlayChange.REMOVE
    exiting -> OverlayChange.IGNORE
    else -> OverlayChange.EXIT
}

data class LiveItem(
    val kind: String, val title: String, val value: String,
    val running: Boolean = false, val finished: Boolean = false,
    val short: String = value, val action: String? = null
)

object Activities {
    fun ordered(clocks: List<LiveItem>, events: List<LiveItem>, music: Boolean,
                grid: LiveItem? = null) = buildList {
        addAll(clocks.filter { it.finished })
        addAll(events)
        addAll(clocks.filterNot { it.finished }.sortedBy { it.kind != "timer" })
        if (music) add(LiveItem("music", "YouTube Music", ""))
        if (grid != null && events.none { it.kind == grid.kind }) add(grid)
    }

    // Always the last mode. Alone it is an invisible touch zone around the camera.
    fun quick(timer: Boolean) = if (timer) LiveItem("quick", "Швидкі дії", "Ліхтарик і розетки", short = "Дії")
        else LiveItem("quick", "Швидкі дії", "Таймер 1:30", short = "Дії", action = "Старт")

    // A fresh event wins briefly, even over a finished timer nobody has reset yet.
    fun current(items: List<LiveItem>, events: List<LiveItem>, fresh: Boolean, pinned: String?): LiveItem? =
        events.firstOrNull().takeIf { fresh } ?: items.firstOrNull { it.kind == pinned } ?: items.firstOrNull()

    fun cycle(items: List<LiveItem>, current: String, step: Int = 1): String? {
        if (items.isEmpty()) return null
        return items[(items.indexOfFirst { it.kind == current } + step).mod(items.size)].kind
    }

    fun percent(level: Int, scale: Int): String =
        if (scale <= 0 || level !in 0..scale) "—" else "${(level * 100.0 / scale).roundToInt()}%"
}
