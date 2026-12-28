package dev.pixel.capsule

import kotlin.math.abs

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
