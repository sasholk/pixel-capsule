package dev.pixel.capsule

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.time.LocalDate

/** The running workout. Records live only in the private file of the application. */
object Workout {
    private const val IDLE_MS = 6 * 3600_000L
    private var cached: GymBook? = null
    private var edited = -1
    private var draft: GymSet? = null
    var revision = 0
        private set

    private fun file(context: Context) = AtomicFile(File(context.filesDir, "gym.txt"))

    fun book(context: Context): GymBook = cached ?: run {
        val source = file(context)
        val book = if (source.baseFile.exists()) GymBook.read(source.readFully().decodeToString()) else GymBook()
        book.also { cached = it }
    }

    fun save(context: Context, book: GymBook) {
        val target = file(context)
        val out = target.startWrite()
        try {
            out.write(book.write().toByteArray())
            target.finishWrite(out)
        } catch (error: java.io.IOException) {
            target.failWrite(out)
            throw error
        }
        cached = book
        revision++
        touch(context)
    }

    private fun touch(context: Context) =
        context.prefs.edit().putLong("gym", context.prefs.getLong("gym", 0L) + 1).apply()

    private fun date(context: Context): String? = context.prefs.getString("gymDate", null)
        ?.takeIf { System.currentTimeMillis() - context.prefs.getLong("gymAt", 0L) in 0L..IDLE_MS }

    fun active(context: Context) = date(context) != null && list(context).isNotEmpty()
    fun day(context: Context) = context.prefs.getInt("gymDay", 0).coerceIn(0, book(context).days.lastIndex.coerceAtLeast(0))
    fun index(context: Context) = context.prefs.getInt("gymIndex", 0).coerceIn(0, list(context).lastIndex.coerceAtLeast(0))
    private fun list(context: Context) = book(context).days.getOrNull(day(context))?.exercises.orEmpty()

    fun showDay(context: Context, day: Int) {
        clearDraft()
        context.prefs.edit().putInt("gymDay", day).putInt("gymIndex", 0).apply()
        touch(context)
    }

    fun start(context: Context, day: Int) {
        clearDraft()
        context.prefs.edit().putInt("gymDay", day).putInt("gymIndex", 0)
            .putString("gymDate", LocalDate.now().toString()).putLong("gymAt", System.currentTimeMillis()).apply()
        touch(context)
    }

    fun finish(context: Context) {
        clearDraft()
        Clocks.action(context, "timer", "reset")
        context.prefs.edit().remove("gymDate").apply()
        touch(context)
    }

    fun select(context: Context, index: Int) {
        clearDraft()
        context.prefs.edit().putInt("gymIndex", index).apply()
        touch(context)
    }

    private fun clearDraft() {
        edited = -1
        draft = null
    }

    /** The order counts exercises really done today, whatever the list says. */
    private fun place(context: Context, exercise: Exercise, date: String): Int =
        exercise.on(date)?.place ?: (book(context).exercises.count { it.on(date) != null } + 1)

    fun today(context: Context, exercise: Exercise) = date(context)?.let { exercise.on(it) }

    fun plan(context: Context, exercise: Exercise): List<GymSet> {
        val date = date(context).orEmpty()
        return exercise.plan(date, date.isNotEmpty() && place(context, exercise, date) == 1, book(context).min)
    }

    fun basis(context: Context, exercise: Exercise): GymSession? {
        val date = date(context).orEmpty()
        return exercise.basis(date, date.isNotEmpty() && place(context, exercise, date) == 1)
    }

    fun setHarder(context: Context, day: Int, index: Int, session: GymSession, harder: Boolean) =
        save(context, book(context).change(day, index) { e ->
            e.copy(sessions = e.sessions.map { if (it === session) it.copy(harder = harder) else it })
        })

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
        val over = cursor >= plan.size
        val harder = session != null && exercise.harder(session, book(context).min)
        return GymCard(exercise.name, List(maxOf(plan.size, done.size)) { done.getOrNull(it) ?: plan[it] },
            done.size, cursor, exercise.load,
            draft ?: if (editing) done[edited] else plan[cursor.coerceAtMost(plan.lastIndex)],
            basis(context, exercise)?.sets?.getOrNull(cursor),
            Clocks.timerLeft(context)?.let { ((it + 999) / 1000).toInt() }, exercise.rest,
            if (over && session != null) exercise.next(session, harder) else null, harder,
            editing, index > 0, index < list.lastIndex, over && following(context) == null)
    }

    fun item(context: Context): LiveItem? = card(context)?.let {
        val set = GymBook.number(it.current.weight) + if (it.load == Load.LAPS) " кіл" else "×${it.current.reps}"
        LiveItem("gym", it.name, set, short = it.rest?.let(GymBook::clock) ?: if (it.next != null) "Далі" else set, gym = it)
    }

    fun command(context: Context, command: String) {
        val card = card(context) ?: return
        val date = date(context) ?: return
        val day = day(context)
        val index = index(context)
        val exercise = list(context)[index]
        val session = exercise.on(date)
        val set = card.current
        context.prefs.edit().putLong("gymAt", System.currentTimeMillis()).apply()
        fun store(sets: List<GymSet>) = save(context, book(context).change(day, index) { e ->
            val kept = e.sessions.filter { it !== session }
            e.copy(sessions = if (sets.isEmpty()) kept else
                kept + (session ?: GymSession(emptyList(), date, place(context, exercise, date))).copy(sets = sets))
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
                store(session?.sets.orEmpty() + set)
                Clocks.startTimer(context, exercise.rest)
            }
            command == "drop" && card.editing -> {
                val sets = session!!.sets.filterIndexed { i, _ -> i != card.cursor }
                clearDraft()
                store(sets)
            }
            command.startsWith("edit") -> {
                val target = command.drop(4).toIntOrNull() ?: return
                clearDraft()
                if (target != card.cursor || !card.editing) edited = target
            }
            command == "harder" || command == "same" ->
                return setHarder(context, day, index, session ?: return, command == "harder")
            command == "more" -> Clocks.startTimer(context, (card.rest ?: 0) + 30)
            command == "skip" -> Clocks.action(context, "timer", "reset")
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
