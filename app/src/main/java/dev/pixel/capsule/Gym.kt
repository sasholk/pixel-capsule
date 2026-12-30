package dev.pixel.capsule

import kotlin.math.abs

enum class Load(val label: String, val unit: String) {
    KG("Вага", "кг"), HELP("Противага", "кг противаги"), LAPS("Кола", "кіл")
}

/** [note] keeps what follows the numbers, such as "+3" or "х10". */
data class GymSet(val weight: Double, val reps: Int, val note: String = "")

/** [place] is the order within that workout, 0 when unknown. [harder] overrides the rule for the next time.
    A [light] day stays in the history, but plans and comparisons do not see it. */
data class GymSession(val sets: List<GymSet>, val date: String = "", val place: Int = 0, val harder: Boolean? = null,
                      val memo: String = "", val light: Boolean = false)

/** [count] is the number of sets in the plan, 0 repeats the last workouts. */
data class Exercise(val name: String, val load: Load = Load.KG, val min: Int = 0, val rest: Int = 90,
                    val sessions: List<GymSession> = emptyList(), val count: Int = 0) {
    fun on(date: String) = sessions.lastOrNull { it.date == date }

    /** A tired body lifts less, so the first exercise of a workout is compared with other first ones. */
    fun basis(date: String, first: Boolean): GymSession? {
        val past = sessions.filter { it.date.isEmpty() || it.date != date }.let { all -> all.filter { !it.light }.ifEmpty { all } }
        // Older workouts are too light to be a fair comparison.
        return past.takeLast(3).lastOrNull { if (first) it.place == 1 else it.place > 1 } ?: past.lastOrNull()
    }

    /** Without the easiest sets above [count]. */
    private fun fit(sets: List<GymSet>) = if (count == 0 || sets.size <= count) sets else
        sets.indices.sortedByDescending { sets[it].weight * if (load == Load.HELP) -1 else 1 }.take(count).sorted().map { sets[it] }

    /** Sets missed on an unfinished day come from the days before it, so the plan does not shrink. */
    fun whole(session: GymSession): GymSession {
        val at = sessions.indexOfFirst { it === session }
        val recent = sessions.subList(0, maxOf(0, at)).filter { !it.light }.takeLast(2).reversed()
        return session.copy(sets = recent.fold(fit(session.sets)) { sets, it -> sets + fit(it.sets).drop(sets.size) })
    }

    fun harder(session: GymSession, common: Int) = session.harder
        ?: (load == Load.LAPS || session.sets.isNotEmpty() && fit(session.sets).last().reps >= if (min > 0) min else common)

    fun best(session: GymSession) = session.sets.map { it.weight }.let { if (load == Load.HELP) it.min() else it.max() }

    /** The nearest weight already used on this machine, or a small step where none is close. */
    fun step(weight: Double, up: Boolean): Double {
        val near = sessions.filter { !it.light }.flatMap { it.sets }.map { it.weight }.filter { if (up) it > weight else it < weight }
            .minByOrNull { abs(it - weight) }?.takeIf { abs(it - weight) <= 7.0 }
        if (load == Load.LAPS) return (weight + if (up) 1 else -1).coerceAtLeast(1.0)
        val size = if (weight < 25 && load == Load.KG) 2.5 else 5.0
        return near ?: (weight + if (up) size else -size).coerceAtLeast(0.0)
    }

    /** Every set takes the weight of the following one. Equal sets all move by one step. */
    fun next(session: GymSession, harder: Boolean): List<GymSet> {
        val sets = fit(session.sets).map { it.copy(note = "") }
        if (!harder) return fill(sets)
        val up = load != Load.HELP
        val same = sets.all { it.weight == sets[0].weight }
        return fill(sets.mapIndexed { i, set ->
            set.copy(weight = if (same || i == sets.lastIndex) step(set.weight, up) else sets[i + 1].weight)
        })
    }

    private fun fill(sets: List<GymSet>) = if (sets.isEmpty()) sets else sets + List(maxOf(0, count - sets.size)) { sets.last() }

    /** One set less than the last time, without the hardest one. Equal sets get one step easier instead. */
    private fun ease(session: GymSession): List<GymSet> {
        val sets = fill(fit(session.sets).map { it.copy(note = "") })
        if (sets.any { it.weight != sets[0].weight }) {
            val hardest = sets.map { it.weight }.let { if (load == Load.HELP) it.min() else it.max() }
            val at = sets.indexOfLast { it.weight == hardest }
            return sets.filterIndexed { i, _ -> i != at }
        }
        return sets.take(maxOf(1, sets.size - 1)).map { set ->
            set.copy(weight = step(set.weight, load == Load.HELP).takeIf { it > 0 } ?: set.weight)
        }
    }

    fun plan(date: String, first: Boolean, common: Int, light: Boolean = false): List<GymSet> {
        val basis = basis(date, first)?.let(::whole)?.takeIf { it.sets.isNotEmpty() }
            ?: return List(if (count > 0) count else 4) { on(date)?.sets?.lastOrNull()?.copy(note = "") ?: GymSet(if (load == Load.LAPS) 6.0 else 20.0, 12) }
        // With only light days so far there is nothing to grow from or to ease.
        if (basis.light) return next(basis, false)
        return if (light) ease(basis) else next(basis, harder(basis, common))
    }
}

/** Everything done on one date, in the real order. */
data class GymVisit(val date: String, val days: List<String>, val done: List<Pair<Exercise, GymSession>>)

data class GymDay(val name: String, val exercises: List<Exercise> = emptyList())

/** The same readable text is the storage, the backup and the import format. */
data class GymBook(val days: List<GymDay> = emptyList(), val min: Int = 8) {
    val exercises get() = days.flatMap { it.exercises }

    /** The day with exercises after the last one trained, in a circle, or null with no dated records. */
    fun next(): Int? {
        fun last(day: GymDay) = day.exercises.flatMap { it.sessions }.filter { it.sets.isNotEmpty() }.maxOfOrNull { it.date }.orEmpty()
        val latest = days.maxOfOrNull(::last).orEmpty()
        if (latest.isEmpty()) return null
        val from = days.indexOfLast { last(it) == latest }
        return (1..days.size).map { (from + it) % days.size }.first { days[it].exercises.isNotEmpty() }
    }

    fun visits(): List<GymVisit> = days.flatMap { day -> day.exercises.flatMap { e -> e.sessions.map { Triple(day.name, e, it) } } }
        .filter { it.third.date.isNotEmpty() && it.third.sets.isNotEmpty() }.groupBy { it.third.date }.toSortedMap(reverseOrder())
        .map { (date, all) ->
            val sorted = all.sortedBy { it.third.place }
            GymVisit(date, sorted.map { it.first }.distinct(), sorted.map { it.second to it.third })
        }

    fun change(day: Int, index: Int, edit: (Exercise) -> Exercise) = copy(days = days.mapIndexed { d, it ->
        if (d != day) it else it.copy(exercises = it.exercises.mapIndexed { i, e -> if (i == index) edit(e) else e })
    })

    /** Renames a day or, with [index], its exercise. Null when the text format would read [name] differently. */
    fun rename(day: Int, index: Int?, name: String): GymBook? {
        val probe = GymBook(listOf(if (index == null) GymDay(name) else GymDay("-", listOf(Exercise(name)))))
        if (read(probe.write()) != probe || doubt(probe.write()) != null) return null
        return if (index != null) change(day, index) { it.copy(name = name) }
        else copy(days = days.mapIndexed { d, it -> if (d == day) it.copy(name = name) else it })
    }

    fun remove(day: Int, index: Int) = copy(days = days.mapIndexed { d, it ->
        if (d != day) it else it.copy(exercises = it.exercises.filterIndexed { i, _ -> i != index })
    })

    /** Changes or, without [set], removes one recorded set. Null when [session] is no longer in this book. */
    fun fix(session: GymSession, at: Int, set: GymSet?): GymBook? {
        if (at !in session.sets.indices || exercises.none { e -> e.sessions.any { it === session } }) return null
        val sets = session.sets.toMutableList().apply { if (set == null) removeAt(at) else this[at] = set }
        return copy(days = days.map { day ->
            day.copy(exercises = day.exercises.map { e ->
                if (e.sessions.none { it === session }) e
                else e.copy(sessions = e.sessions.mapNotNull { if (it !== session) it else it.copy(sets = sets).takeIf { sets.isNotEmpty() } })
            })
        })
    }

    fun removeVisit(date: String) = copy(days = days.map { day ->
        day.copy(exercises = day.exercises.map { e -> e.copy(sessions = e.sessions.filter { it.date != date }) })
    })

    fun light(date: String, on: Boolean) = copy(days = days.map { day ->
        day.copy(exercises = day.exercises.map { e -> e.copy(sessions = e.sessions.map { if (it.date == date) it.copy(light = on) else it }) })
    })

    fun move(day: Int, from: Int, to: Int): GymBook {
        val list = days.getOrNull(day)?.exercises ?: return this
        if (from !in list.indices || to !in list.indices) return this
        val moved = list.toMutableList().apply { add(to, removeAt(from)) }
        return copy(days = days.mapIndexed { d, it -> if (d == day) it.copy(exercises = moved) else it })
    }

    fun add(day: Int, line: String): GymBook {
        val fresh = read("# -\n" + line.replace("\n", " ").trimStart('#', ' ')).exercises.firstOrNull { it.name != UNNAMED } ?: return this
        if (days.isEmpty()) return copy(days = listOf(GymDay("Тренування", listOf(fresh))))
        return copy(days = days.mapIndexed { d, it -> if (d == day) it.copy(exercises = it.exercises + fresh) else it })
    }

    /** How many records of this book are absent or different in [other]. */
    fun missing(other: GymBook): Int {
        fun records(book: GymBook) = book.exercises.flatMap { e ->
            e.sessions.filter { it.sets.isNotEmpty() }.map { Triple(e.name, it.date, it.sets) }
        }.groupingBy { it }.eachCount()
        val kept = records(other)
        return records(this).entries.sumOf { (record, count) -> (count - (kept[record] ?: 0)).coerceAtLeast(0) }
    }

    fun write() = buildString {
        append("вага росте від $min\n")
        for (day in days) {
            append("\n# ${day.name}\n")
            for (e in day.exercises) {
                append('\n').append(e.name)
                if (e.load != Load.KG) append(" | ${e.load.label.lowercase()}")
                if (e.rest != 90) append(" | відпочинок ${clock(e.rest)}")
                if (e.min > 0) append(" | від ${e.min}")
                if (e.count > 0) append(" | підходів ${e.count}")
                append('\n')
                for (s in e.sessions) {
                    append(show(s.sets))
                    if (s.place > 0) append(" | місце ${s.place}")
                    if (s.date.isNotEmpty()) append(" | ${s.date}")
                    s.harder?.let { append(if (it) " | важче" else " | так само") }
                    if (s.light) append(" | легкий день")
                    if (s.memo.isNotEmpty()) append(" | ${s.memo}")
                    append('\n')
                }
            }
        }
    }

    companion object {
        private const val UNNAMED = "Без назви"
        private const val SET = """\+?(\d+(?:[.,]\d+)?)\s*[хxХX×*]\s*(\d+)"""
        private val set = Regex("$SET(.*)")
        private val inline = Regex("""^(.*?\S)\s+($SET.*)$""")
        private val inside = Regex("""\d\s*[хxХX×*]\s*\d""")
        private val word = Regex("""\d+|\p{L}+|×""")
        private val date = Regex("""\d{4}-\d{2}-\d{2}""")

        fun number(value: Double) = if (value % 1.0 == 0.0) value.toLong().toString() else value.toString()
        /** A weight typed by hand, or null when it makes no sense. */
        fun weight(text: String, load: Load) = text.replace(',', '.').toDoubleOrNull()
            ?.let { Math.round(it * 100) / 100.0 }?.takeIf { it < 1000 && (it > 0 || load != Load.LAPS) }
        fun weights(sets: List<GymSet>) = sets.joinToString(" · ") { number(it.weight) }
        fun clock(seconds: Int) = "${seconds / 60}:${(seconds % 60).toString().padStart(2, '0')}"
        fun show(sets: List<GymSet>) = sets.joinToString(" // ") { "${number(it.weight)}х${it.reps}${it.note}" }

        fun sets(line: String) = line.split("//").mapNotNull { part ->
            set.matchEntire(part.trim())?.let { m ->
                val reps = m.groupValues[2].toIntOrNull() ?: return@mapNotNull null
                GymSet(m.groupValues[1].replace(',', '.').toDouble(), reps, m.groupValues[3].trimEnd())
            }
        }

        private fun session(line: String): GymSession {
            val parts = line.split('|').map { it.trim() }
            var result = GymSession(sets(parts[0]))
            for (part in parts.drop(1)) result = when {
                date.matches(part) -> result.copy(date = part)
                part.startsWith("місце ") -> result.copy(place = part.drop(6).trim().toIntOrNull() ?: 0)
                part == "важче" -> result.copy(harder = true)
                part == "так само" -> result.copy(harder = false)
                part == "легкий день" -> result.copy(light = true)
                part.isEmpty() -> result
                else -> result.copy(memo = listOf(result.memo, part).filter { it.isNotEmpty() }.joinToString(" | "))
            }
            return result
        }

        private fun exercise(line: String): Exercise {
            val parts = line.split('|').map { it.trim() }
            var result = Exercise(parts[0].ifEmpty { UNNAMED })
            for (part in parts.drop(1)) result = when {
                part.startsWith("відпочинок ") -> {
                    val (m, s) = part.drop(11).split(':').map { it.trim().toIntOrNull() ?: 0 }.let { it[0] to (it.getOrNull(1) ?: 0) }
                    result.copy(rest = (m * 60 + s).coerceIn(15, 900))
                }
                part.startsWith("від ") -> result.copy(min = part.drop(4).trim().toIntOrNull()?.coerceIn(0, 99) ?: 0)
                part.startsWith("підходів ") -> result.copy(count = part.drop(9).trim().toIntOrNull()?.coerceIn(0, 20) ?: 0)
                else -> Load.entries.firstOrNull { it.label.equals(part, true) }?.let { result.copy(load = it) } ?: result
            }
            return result
        }

        private fun words(text: String) = word.findAll(text.lowercase())
            .map { if (it.value == "x" || it.value == "×") "х" else it.value }.groupingBy { it }.eachCount()

        /** The first line that would lose something or be understood differently. */
        fun doubt(text: String): String? = text.lines().firstOrNull { line ->
            val book = read("# -\n-\n$line")
            val kept = words(book.write())
            words(line.replace('*', 'х')).any { (word, count) -> (kept[word] ?: 0) < count } ||
                book.exercises.any { e -> e.sessions.any { s -> s.sets.any { inside.containsMatchIn(it.note) } } }
        }

        fun read(text: String): GymBook {
            var min = 8
            val days = mutableListOf<Pair<String, MutableList<Exercise>>>()
            fun day() = days.lastOrNull() ?: ("Тренування" to mutableListOf<Exercise>()).also { days.add(it) }
            fun record(line: String) {
                val list = day().second
                if (list.isEmpty()) list.add(Exercise(UNNAMED))
                list[list.lastIndex] = list.last().let { it.copy(sessions = it.sessions + session(line)) }
            }
            val marked = text.lines().any { it.trimStart().startsWith("#") }
            for (raw in text.lines()) {
                val line = raw.trim()
                val named = inline.matchEntire(line)
                when {
                    line.all { it == '/' } -> {}
                    line.startsWith("вага росте від ") -> min = line.drop(15).trim().toIntOrNull()?.coerceIn(1, 99) ?: min
                    line.startsWith("#") -> days.add(line.drop(1).trim().ifEmpty { "Тренування" } to mutableListOf())
                    set.matches(line.substringBefore("//").substringBefore('|').trim()) -> record(line)
                    // Headings in Keep are written in capitals.
                    !marked && line.count { it.isLetter() } > 2 && line == line.uppercase() && line.none { it.isDigit() } ->
                        days.add(line.lowercase().replaceFirstChar { it.uppercase() } to mutableListOf())
                    named != null -> {
                        val options = line.split('|').drop(1).map { it.trim() }
                        val (own, rest) = options.partition { exercise("-|$it") != Exercise("-") }
                        day().second.add(exercise((listOf(named.groupValues[1]) + own).joinToString("|")))
                        record((listOf(named.groupValues[2].substringBefore('|')) + rest).joinToString("|"))
                    }
                    else -> day().second.add(exercise(line))
                }
            }
            return GymBook(days.map { GymDay(it.first, it.second) }, min)
        }
    }
}

/** Everything the capsule draws for the current exercise. */
data class GymCard(
    val name: String, val sets: List<GymSet>, val done: Int, val cursor: Int, val load: Load,
    val current: GymSet, val was: GymSet?, val rest: Int?, val restOf: Int, val next: List<GymSet>?, val harder: Boolean,
    val editing: Boolean, val before: Boolean, val after: Boolean, val finish: Boolean,
    val extra: Boolean = false, val light: Boolean = false,
    /** The first tap on delete only asks. */
    val dropping: Boolean = false
)
