package dev.pixel.capsule

import android.content.Context
import java.io.IOException
import java.net.URI
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import org.json.JSONArray
import org.json.JSONObject

data class Outage(val start: Long, val end: Long, val sure: Boolean)

/** Power outage schedule. The source and the queue exist only in the phone's settings. */
object Grid {
    const val WARNING = 30 * 60_000L
    private const val SLOT = 30 * 60_000L
    private const val FRESH = 15 * 60_000L
    private const val RETRY = 5 * 60_000L
    private const val USABLE = 12 * 3600_000L
    private val zone = ZoneId.of("Europe/Kyiv")
    private val hours = DateTimeFormatter.ofPattern("HH:mm").withZone(zone)

    private var attempt = 0L
    private var loading = false
    private val waiting = mutableListOf<(Boolean) -> Unit>()
    private var raw: String? = null
    private var cached: JSONObject? = null
    private var parsed: List<Outage>? = null

    fun origin(text: String): String? {
        val uri = runCatching { URI(text.trim()) }.getOrNull() ?: return null
        if (uri.scheme != "https" || uri.host == null || uri.userInfo != null) return null
        return "https://${uri.rawAuthority}"
    }

    fun queueId(json: String, name: String): Int? {
        val all = JSONArray(json)
        return (0 until all.length()).map(all::getJSONObject)
            .firstOrNull { it.getString("name") == name }?.getInt("id")
    }

    // Slots 1..48 are half-hours of the local day. Other types mean no planned outage.
    fun parse(json: String, queue: Int): List<Outage> {
        val slots = sortedMapOf<Long, Boolean>()
        val days = JSONArray(json)
        for (i in 0 until days.length()) {
            val day = days.getJSONObject(i)
            val date = Instant.parse(day.getString("from")).atZone(zone).toLocalDate()
            val series = day.getJSONArray("series")
            for (j in 0 until series.length()) {
                val entry = series.getJSONObject(j)
                val index = entry.getInt("time_series_id") - 1
                if (entry.getInt("outage_queue_id") != queue || index !in 0..47) continue
                val sure = when (entry.getString("type")) {
                    "OFF", "SURE_OFF" -> true
                    "PROBABLY_OFF" -> false
                    else -> continue
                }
                val start = date.atTime(LocalTime.of(index / 2, index % 2 * 30)).atZone(zone)
                    .toInstant().toEpochMilli()
                slots[start] = sure || slots[start] == true
            }
        }
        val result = mutableListOf<Outage>()
        for ((start, sure) in slots) {
            val last = result.lastOrNull()
            if (last != null && last.end == start && last.sure == sure) {
                result[result.lastIndex] = last.copy(end = start + SLOT)
            } else result.add(Outage(start, start + SLOT, sure))
        }
        return result
    }

    fun relevant(all: List<Outage>, now: Long) =
        all.firstOrNull { now < it.end && it.start - now <= WARNING }

    private fun clock(time: Long): String = hours.format(Instant.ofEpochMilli(time))

    fun item(outage: Outage, now: Long): LiveItem {
        val before = now < outage.start
        val minutes = ((if (before) outage.start else outage.end) - now + 59_999L) / 60_000L
        val left = if (minutes < 60) "$minutes хв" else "${minutes / 60}:%02d".format(minutes % 60)
        val title = when {
            before && outage.sure -> "Відключення о ${clock(outage.start)}"
            before -> "Можливе відключення о ${clock(outage.start)}"
            outage.sure -> "Світло за графіком о ${clock(outage.end)}"
            else -> "Можливо без світла до ${clock(outage.end)}"
        }
        return LiveItem("grid", title, left)
    }

    private fun settings(context: Context): Pair<String, String>? {
        val origin = origin(context.prefs.getString("gridSource", null).orEmpty()) ?: return null
        val queue = context.prefs.getString("gridQueue", null)?.takeIf { it.isNotBlank() } ?: return null
        return origin to queue
    }

    // Rendering asks every second while a timer runs, so the large cache is decoded once.
    private fun cache(context: Context): JSONObject? {
        val text = context.prefs.getString("gridCache", null)
        if (raw != text) {
            raw = text
            cached = text?.let { runCatching { JSONObject(it) }.getOrNull() }
            parsed = cached?.let { runCatching { parse(it.getString("days"), it.getInt("queue")) }.getOrNull() }
        }
        return cached
    }

    fun configured(context: Context) = settings(context) != null

    /** Null means there is no usable schedule. An empty list means no planned outages. */
    fun outages(context: Context, now: Long = System.currentTimeMillis()): List<Outage>? {
        val (origin, queue) = settings(context) ?: return null
        val cache = cache(context) ?: return null
        if (cache.optString("for") != "$origin $queue" || now - cache.optLong("at") !in 0..USABLE) return null
        return parsed
    }

    fun current(context: Context): Pair<Outage, LiveItem>? {
        val now = System.currentTimeMillis()
        val outage = relevant(outages(context, now) ?: return null, now) ?: return null
        return outage to item(outage, now)
    }

    fun today(context: Context): String {
        val now = System.currentTimeMillis()
        val all = outages(context, now) ?: return "Немає даних"
        val rest = all.filter { it.end > now }
        if (rest.isEmpty()) return "Відключень попереду немає"
        val zone = java.time.ZoneId.systemDefault()
        fun day(at: Long) = java.time.Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
        return rest.joinToString("\n") {
            (if (day(it.start) > day(now)) "завтра " else "") + "${clock(it.start)}–${clock(it.end)}" + if (it.sure) "" else " · можливе"
        }
    }

    fun refresh(context: Context, force: Boolean = false, done: (Boolean) -> Unit = {}) {
        val (origin, queue) = settings(context) ?: return done(false)
        val now = System.currentTimeMillis()
        if (loading) {
            if (force) waiting.add(done)
            return
        }
        val at = cache(context)?.takeIf { it.optString("for") == "$origin $queue" }?.optLong("at") ?: 0L
        if (!force && (now - at in 0..FRESH || now - attempt in 0..RETRY)) return
        loading = true
        attempt = now
        Net.run({
            val id = queueId(Net.get("$origin/api/outage-queue/by-type/3"), queue)
                ?: throw IOException("Unknown queue")
            val days = Net.get("$origin/api/v2/schedule/active")
            parse(days, id)
            JSONObject().put("for", "$origin $queue").put("at", now).put("queue", id).put("days", days).toString()
        }) { result ->
            loading = false
            result.onSuccess { context.prefs.edit().putString("gridCache", it).apply() }
            val queued = waiting.toList()
            waiting.clear()
            val finish = { ok: Boolean -> done(ok); queued.forEach { it(ok) } }
            // The source or queue was edited during the request.
            if (settings(context) != origin to queue) refresh(context, true, finish) else finish(result.isSuccess)
        }
    }
}
