package dev.pixel.capsule

import android.content.Context
import android.os.SystemClock
import android.util.AtomicFile
import android.widget.Toast
import java.io.File
import java.time.LocalDate

/** The running workout. Records live only in the private file of the application. */
object Workout {
    private const val IDLE_MS = 6 * 3600_000L
    private const val TAP_MS = 700L
    private var cached: GymBook? = null
    private var edited = -1
    private var draft: GymSet? = null
    /** One more set than planned was asked for. */
    private var extra = false
    private var dropping = false
    private var tappedAt = -TAP_MS
    private var restEnd = -TAP_MS

    private fun file(context: Context) = AtomicFile(File(context.filesDir, "gym.txt"))

    fun book(context: Context): GymBook = cached ?: run {
        val source = file(context)
        keep(context, source)
        val book = if (source.baseFile.exists()) GymBook.read(source.readFully().decodeToString()) else GymBook()
        book.also { cached = it }
    }

    /** Before a new version reads the records for the first time, the file is put aside untouched. */
    private fun keep(context: Context, source: AtomicFile) {
        val version = context.packageManager.getPackageInfo(context.packageName, 0).longVersionCode
        if (context.prefs.getLong("gymVersion", 0L) == version) return
        try {
            val copy = File(context.filesDir, "gym-$version.txt")
            if (source.baseFile.exists() && !copy.exists()) {
                // A full disk may cut the file, so only a whole one gets the name.
                val part = File(context.filesDir, "gym.part")
                part.writeBytes(source.readFully())
                if (!part.renameTo(copy)) throw java.io.IOException("Not renamed")
                kept(context).drop(3).forEach { it.delete() }
            }
            context.prefs.edit().putLong("gymVersion", version).apply()
        } catch (_: java.io.IOException) { } // Tried again at the next start.
    }

    /** The newest is first. */
    fun kept(context: Context): List<File> = context.filesDir.listFiles().orEmpty()
        .mapNotNull { f -> Regex("gym-(\\d+)\\.txt").matchEntire(f.name)?.let { it.groupValues[1].toLong() to f } }
        .sortedByDescending { it.first }.map { it.second }

    /** False when the file could not be written. */
    fun save(context: Context, book: GymBook): Boolean {
        var saved = true
        val target = file(context)
        var out: java.io.FileOutputStream? = null
        try {
            out = target.startWrite()
            out.write(book.write().toByteArray())
            target.finishWrite(out)
        } catch (_: java.io.IOException) {
            // The old file is intact and the next save writes everything again.
            target.failWrite(out)
            saved = false
            Toast.makeText(context, "Не вдалося зберегти тренування. Перевір вільне місце.", Toast.LENGTH_LONG).show()
        }
        cached = book
        clearDraft()
        Backup.later(context)
        touch(context)
        return saved
    }

    /** Corrects one recorded set. False when the records have changed meanwhile. */
    fun fix(context: Context, session: GymSession, at: Int, set: GymSet?): Boolean {
        val book = book(context).fix(session, at, set) ?: return false
        // An old workout has nothing to do with the numbers being typed in the capsule now.
        if (session.date != date(context)) adjust(context, book) else save(context, book)
        return true
    }

    /** Saves names and settings without losing the numbers being typed in the capsule. */
    fun adjust(context: Context, book: GymBook) {
        val typing = Triple(edited, draft, extra)
        save(context, book)
        edited = typing.first
        draft = typing.second
        extra = typing.third
        touch(context)
    }

    private fun touch(context: Context) =
        context.prefs.edit().putLong("gym", context.prefs.getLong("gym", 0L) + 1).apply()

    private fun date(context: Context): String? = context.prefs.getString("gymDate", null)
        ?.takeIf { System.currentTimeMillis() - context.prefs.getLong("gymAt", 0L) in 0L..IDLE_MS }

    fun active(context: Context) = date(context) != null && list(context).isNotEmpty()
    fun day(context: Context) = context.prefs.getInt("gymDay", 0).coerceIn(0, book(context).days.lastIndex.coerceAtLeast(0))
    /** The running day, or the one to train next. */
    fun next(context: Context) = if (active(context)) day(context) else book(context).next() ?: day(context)
    fun index(context: Context) = context.prefs.getInt("gymIndex", 0).coerceIn(0, list(context).lastIndex.coerceAtLeast(0))
    private fun list(context: Context) = book(context).days.getOrNull(day(context))?.exercises.orEmpty()

    /** True while the common timer still holds the rest started here, not a timer of the user. */
    fun resting(context: Context) =
        context.prefs.getString("timer", null).let { it != null && it == context.prefs.getString("gymRest", null) }

    private fun startRest(context: Context, seconds: Int) {
        Clocks.startTimer(context, seconds)
        restEnd = SystemClock.elapsedRealtime() + seconds * 1000L
        context.prefs.edit().putString("gymRest", context.prefs.getString("timer", null)).apply()
    }

    private fun stopRest(context: Context) {
        if (resting(context)) Clocks.action(context, "timer", "reset")
        restEnd = -TAP_MS
    }

    fun start(context: Context, day: Int) {
        clearDraft()
        if (!light(context)) context.prefs.edit().remove("gymLight").apply()
        context.prefs.edit().putInt("gymDay", day).putInt("gymIndex", 0)
            .putString("gymDate", LocalDate.now().toString()).putLong("gymAt", System.currentTimeMillis()).apply()
        Hush.on(context)
        touch(context)
    }

    fun finish(context: Context) {
        clearDraft()
        stopRest(context)
        context.prefs.edit().remove("gymDate").remove("gymLight").apply()
        Hush.off(context)
        touch(context)
        Backup.now(context)
    }

    fun select(context: Context, index: Int, day: Int = day(context)) {
        clearDraft()
        context.prefs.edit().putInt("gymDay", day).putInt("gymIndex", index).apply()
        touch(context)
    }

    private fun clearDraft() {
        edited = -1
        draft = null
        extra = false
        dropping = false
    }

    /** The order counts exercises really done today, whatever the list says. */
    private fun place(context: Context, exercise: Exercise, date: String): Int =
        exercise.on(date)?.place ?: book(context).exercises.mapNotNull { it.on(date)?.place }.let { maxOf(it.size, it.maxOrNull() ?: 0) + 1 }

    /** Records without the workout that is still going on, so half of it is not judged. */
    fun finished(context: Context) = date(context)?.let { book(context).removeVisit(it) } ?: book(context)

    /** The outcome of the running workout, asked for just before it is finished. */
    fun result(context: Context) = date(context)?.let { Progress.card(book(context), it) }

    fun today(context: Context, exercise: Exercise) = date(context)?.let { exercise.on(it) }

    /** Before any set the first exercise is the open one, and before the workout it is the top of the list. */
    private fun first(context: Context, exercise: Exercise): Boolean {
        val date = date(context) ?: return exercise.on(LocalDate.now().toString())?.let { it.place == 1 }
            ?: book(context).days.any { it.exercises.firstOrNull() === exercise }
        return place(context, exercise, date) == 1 && (exercise.on(date) != null || list(context).getOrNull(index(context)) === exercise)
    }

    /** The light day belongs to its date, so a forgotten one does not ease the next workout. */
    fun light(context: Context): Boolean {
        val date = date(context)
        // A date without a workout is left by an expired one, and its light day is over too.
        if (date == null && context.prefs.contains("gymDate")) return false
        return context.prefs.getString("gymLight", null) == (date ?: LocalDate.now().toString())
    }

    fun setLight(context: Context, on: Boolean) {
        clearDraft()
        val date = date(context)
        val edit = context.prefs.edit().putString("gymLight", if (on) date ?: LocalDate.now().toString() else null)
        if (date == null) edit.remove("gymDate")
        edit.apply()
        // Switched on by mistake: the exercise that is still going on becomes normal again.
        val exercise = list(context).getOrNull(index(context))
        val session = exercise?.let { today(context, it) }
        if (!on && session?.light == true && session.sets.size < plan(context, exercise).size)
            save(context, book(context).change(day(context), index(context)) { e ->
                e.copy(sessions = e.sessions.map { if (it === session) it.copy(light = false) else it })
            })
        touch(context)
    }

    fun running(context: Context, date: String) = date == date(context)

    /** Marks a workout that is already over. */
    fun setLight(context: Context, date: String, on: Boolean) = adjust(context, book(context).light(date, on))

    private fun light(context: Context, exercise: Exercise) = light(context) || today(context, exercise)?.light == true

    fun plan(context: Context, exercise: Exercise, light: Boolean = light(context, exercise)): List<GymSet> =
        exercise.plan(date(context).orEmpty(), first(context, exercise), book(context).min, light)

    fun basis(context: Context, exercise: Exercise): GymSession? =
        exercise.basis(date(context).orEmpty(), first(context, exercise))

    /** The running exercise stays the same one after the list changes around it. */
    fun move(context: Context, day: Int, from: Int, to: Int) {
        val at = index(context)
        save(context, book(context).move(day, from, to))
        if (day != day(context)) return
        val next = when {
            at == from -> to
            from < at && at <= to -> at - 1
            to <= at && at < from -> at + 1
            else -> at
        }
        if (next != at) select(context, next)
    }

    fun remove(context: Context, day: Int, index: Int) {
        val at = index(context)
        save(context, book(context).remove(day, index))
        if (day == day(context) && index < at) select(context, at - 1)
    }

    /** An imported list may have another order, and the next set must not land in a different exercise. */
    fun replace(context: Context, book: GymBook): Boolean {
        val name = if (active(context)) list(context)[index(context)].name else null
        val saved = save(context, book)
        if (name == null || list(context).getOrNull(index(context))?.name == name) return saved
        book.days.forEachIndexed { day, it ->
            val index = it.exercises.indexOfFirst { e -> e.name == name }
            if (index >= 0) {
                select(context, index, day)
                return saved
            }
        }
        finish(context)
        return saved
    }

    fun setHarder(context: Context, day: Int, index: Int, session: GymSession, harder: Boolean) {
        save(context, book(context).change(day, index) { e ->
            e.copy(sessions = e.sessions.map { if (it === session) it.copy(harder = harder) else it })
        })
    }

    /** The next exercise without all its sets, or null when the workout is complete. */
    private fun following(context: Context): Int? {
        val list = list(context)
        val from = index(context)
        return (1 until list.size).map { (from + it) % list.size }.firstOrNull {
            (today(context, list[it])?.sets?.size ?: 0) < plan(context, list[it]).size
        }
    }

    fun card(context: Context): GymCard? {
        if (!active(context)) return null
        val list = list(context)
        val index = index(context)
        val exercise = list[index]
        val session = today(context, exercise)
        val done = session?.sets.orEmpty()
        val plan = plan(context, exercise)
        val editing = edited in done.indices
        val cursor = if (editing) edited else done.size
        val over = cursor >= plan.size && !extra
        val harder = session != null && exercise.harder(session, book(context).min)
        return GymCard(exercise.name, List(maxOf(plan.size, done.size + if (extra) 1 else 0)) { done.getOrNull(it) ?: plan.getOrNull(it) ?: done.last() },
            done.size, cursor, exercise.load,
            draft ?: if (editing) done[edited] else plan.getOrNull(cursor) ?: done.lastOrNull()?.copy(note = "") ?: plan.last(),
            basis(context, exercise)?.sets?.getOrNull(cursor),
            Clocks.timerLeft(context)?.takeIf { resting(context) }?.let { ((it + 999) / 1000).toInt() }, exercise.rest,
            if (!over || session == null) null else if (session.light) plan(context, exercise, false) else exercise.next(session, harder), harder,
            editing, index > 0, index < list.lastIndex, over && following(context) == null, extra, if (over && session != null) session.light else light(context, exercise), dropping)
    }

    /** The set to do after the rest, for the places that show it as text. */
    fun upcoming(context: Context): String? {
        if (!active(context)) return null
        val index = index(context)
        fun left(at: Int): Pair<Exercise, GymSet>? {
            val e = list(context)[at]
            val done = today(context, e)?.sets.orEmpty()
            val set = plan(context, e).getOrNull(done.size) ?: done.lastOrNull()?.takeIf { extra && at == index } ?: return null
            return e to (draft?.takeIf { at == index && edited < 0 } ?: set)
        }
        val (exercise, set) = left(index) ?: following(context)?.let(::left) ?: return null
        return "${exercise.name} · ${GymBook.number(set.weight)} ${if (exercise.load == Load.LAPS) GymText.laps(set) else exercise.load.unit}" +
            if (exercise.load == Load.LAPS) "" else " × ${set.reps}"
    }

    fun item(context: Context): LiveItem? = card(context)?.let {
        val set = GymBook.number(it.current.weight) + if (it.load == Load.LAPS) " " + GymText.laps(it.current) else "×${it.current.reps}"
        LiveItem("gym", it.name, set, short = it.rest?.let(GymBook::clock) ?: if (it.next != null) "Далі" else set, gym = it)
    }

    /** Takes numbers typed for the set shown in [from], the exercise [at] a day and an index. False when the capsule has moved to another set meanwhile. */
    fun type(context: Context, at: Pair<Int, Int>, from: GymCard, weight: Double, reps: Int): Boolean {
        val card = card(context) ?: return false
        if (at != day(context) to index(context) || card.name != from.name || card.cursor != from.cursor || card.done != from.done || card.editing != from.editing) return false
        draft = card.current.copy(weight = weight, reps = reps)
        dropping = false
        context.prefs.edit().putLong("gymAt", System.currentTimeMillis()).apply()
        Hush.extend(context)
        touch(context)
        return true
    }

    /** The large button changes its meaning in place, so a second quick tap must not trigger the new one. */
    fun tap(context: Context, command: String) {
        if (command in listOf("ok", "back", "drop", "skip", "following", "extra")) {
            val now = SystemClock.elapsedRealtime()
            if (now - tappedAt < TAP_MS || command == "ok" && now - restEnd in 0L..TAP_MS) return
            tappedAt = now
        }
        command(context, command)
    }

    fun command(context: Context, command: String) {
        // The workout has expired: redraw without its card.
        val card = card(context) ?: return touch(context)
        val date = date(context) ?: return
        val day = day(context)
        val index = index(context)
        val exercise = list(context)[index]
        val session = exercise.on(date)
        val set = card.current
        context.prefs.edit().putLong("gymAt", System.currentTimeMillis()).apply()
        Hush.extend(context)
        val sure = dropping
        dropping = false
        fun store(sets: List<GymSet>, light: Boolean = session?.light == true) = save(context, book(context).change(day, index) { e ->
            val kept = e.sessions.filter { it !== session }
            e.copy(sessions = if (sets.isEmpty()) kept else
                kept + (session ?: GymSession(emptyList(), date, place(context, exercise, date))).copy(sets = sets, light = light))
        })
        when {
            command == "w-" || command == "w+" -> draft = set.copy(weight = exercise.step(set.weight, command == "w+"))
            command == "r-" || command == "r+" ->
                draft = set.copy(reps = (set.reps + if (command == "r+") 1 else -1).coerceIn(1, 999))
            command == "ok" && card.editing -> {
                val sets = session!!.sets.toMutableList().also { it[card.cursor] = set }
                clearDraft()
                store(sets)
            }
            command == "ok" && card.next == null -> {
                clearDraft()
                // An extra set after a normal exercise does not make it light.
                store(session?.sets.orEmpty() + set, session?.light == true || card.light && !card.extra)
                startRest(context, exercise.rest)
            }
            command == "drop" && card.editing && !sure -> dropping = true
            command == "drop" && card.editing -> {
                val sets = session!!.sets.filterIndexed { i, _ -> i != card.cursor }
                clearDraft()
                store(sets)
            }
            command == "back" -> clearDraft()
            command.startsWith("edit") -> {
                val target = command.drop(4).toIntOrNull() ?: return
                clearDraft()
                if (target != card.cursor || !card.editing) edited = target
            }
            command == "harder" || command == "same" ->
                return setHarder(context, day, index, session ?: return, command == "harder")
            command == "extra" -> {
                val on = !extra
                clearDraft()
                extra = on
            }
            command == "more" -> startRest(context, (card.rest ?: 0) + 30)
            command == "skip" -> stopRest(context)
            command == "prev" && card.before -> return select(context, index - 1)
            command == "next" && card.after -> return select(context, index + 1)
            command == "following" -> return following(context)?.let { select(context, it) } ?: finish(context)
        }
        touch(context)
    }

    /** For tests: forget the cache as a new process would. */
    internal fun forget() {
        cached = null
        clearDraft()
    }
}
