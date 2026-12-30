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

// Closed-form damped spring. Retargeting keeps the current position and speed.
class Spring(value: Float) {
    var value = value
        private set
    var target = value
        private set
    private var speed = 0.0
    private var offset = 0.0
    private var push = 0.0
    private var rate = 1.0
    private var damping = 1.0

    fun snap(to: Float) {
        value = to
        target = to
        speed = 0.0
        restart()
    }

    fun aim(to: Float, stiffness: Float, damping: Float) {
        target = to
        rate = sqrt(stiffness.toDouble())
        this.damping = damping.toDouble()
        restart()
    }

    fun restart() {
        offset = (value - target).toDouble()
        push = speed
    }

    fun at(seconds: Float) {
        val decay = exp(-damping * rate * seconds)
        val position: Double
        if (damping >= 1.0) {
            val slope = push + rate * offset
            position = offset + slope * seconds
            speed = (slope - rate * position) * decay
        } else {
            val wave = rate * sqrt(1 - damping * damping)
            val side = (push + damping * rate * offset) / wave
            val c = cos(wave * seconds)
            val s = sin(wave * seconds)
            position = offset * c + side * s
            speed = (wave * (side * c - offset * s) - damping * rate * position) * decay
        }
        value = (target + position * decay).toFloat()
    }
}

object PanelMotion {
    const val SETTLE_MS = 460L
    // Room below the open panel for the spring to overshoot.
    const val ROOM = 1.06f

    fun aim(x: Spring, y: Spring, open: Boolean) {
        if (open) {
            x.aim(1f, 900f, 1f)
            y.aim(1f, 420f, .72f)
        } else {
            x.aim(0f, 700f, 1f)
            y.aim(0f, 700f, 1f)
        }
    }

    fun compactAlpha(x: Float) = 1f - (x / .25f).coerceIn(0f, 1f)
    fun detailsAlpha(y: Float) = ((y - .45f) / .4f).coerceIn(0f, 1f)
    fun controlsAlpha(y: Float) = ((y - .75f) / .25f).coerceIn(0f, 1f)
    /** Rows of a card appear one after another and are complete before the panel settles. */
    fun rowAlpha(y: Float, row: Int) = ((y - .45f - .08f * row) / .3f).coerceIn(0f, 1f)
    // The old content leaves in 90 ms, the new one arrives from 50 ms.
    fun leaving(ms: Float) = 1f - (ms / 90f).coerceIn(0f, 1f)
    fun arriving(ms: Float) = 1f - (1f - ((ms - 50f) / 180f).coerceIn(0f, 1f)).pow(3)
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
    val short: String = value, val action: String? = null, val gym: GymCard? = null,
    val pad: Pad? = null, val result: GymResult? = null
)

/** What a finished workout changed. A line is an exercise, its outcome and whether it is progress. */
data class GymResult(val lines: List<Triple<String, String, Boolean>>)

/** Buttons of the idle card. A null torch or plug means that there is none. */
data class Pad(val day: String = "", val torch: Boolean? = null, val music: Boolean = false,
               val plug: String? = null, val plugOn: Boolean = false)

object Activities {
    fun ordered(clocks: List<LiveItem>, events: List<LiveItem>, music: Boolean,
                grid: LiveItem? = null, gym: LiveItem? = null) = buildList {
        addAll(clocks.filter { it.finished })
        addAll(events)
        if (gym != null) add(gym)
        addAll(clocks.filterNot { it.finished }.sortedBy { it.kind != "timer" })
        if (music) add(LiveItem("music", "YouTube Music", ""))
        if (grid != null && events.none { it.kind == grid.kind }) add(grid)
    }

    // Always the last mode. Alone it is an invisible touch zone around the camera.
    fun quick(pad: Pad) = LiveItem("quick", "Швидкі дії", "Тренування. ${pad.day}", short = "Дії", pad = pad)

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
