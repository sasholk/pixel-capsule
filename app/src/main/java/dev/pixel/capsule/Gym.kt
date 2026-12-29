package dev.pixel.capsule

import kotlin.math.abs

enum class Load(val label: String, val unit: String) {
    KG("Вага", "кг"), HELP("Противага", "кг противаги"), LAPS("Кола", "кіл")
}

/** [note] keeps what follows the numbers, such as "+3" or "х10". */
data class GymSet(val weight: Double, val reps: Int, val note: String = "")

/** [place] is the order within that workout, 0 when unknown. [harder] overrides the rule for the next time. */
data class GymSession(val sets: List<GymSet>, val date: String = "", val place: Int = 0, val harder: Boolean? = null)

data class Exercise(val name: String, val load: Load = Load.KG, val min: Int = 0, val rest: Int = 90,
                    val sessions: List<GymSession> = emptyList()) {
    fun on(date: String) = sessions.lastOrNull { it.date == date }

    /** A tired body lifts less, so the first exercise of a workout is compared with other first ones. */
    fun basis(date: String, first: Boolean): GymSession? {
        val past = sessions.filter { it.date.isEmpty() || it.date != date }
        return past.lastOrNull { (it.place == 1) == first } ?: past.lastOrNull()
    }

    fun harder(session: GymSession, common: Int) = session.harder
        ?: (load == Load.LAPS || session.sets.isNotEmpty() && session.sets.last().reps >= if (min > 0) min else common)

    /** The nearest weight already used on this machine, or a small step where none is close. */
    fun step(weight: Double, up: Boolean): Double {
        val near = sessions.flatMap { it.sets }.map { it.weight }.filter { if (up) it > weight else it < weight }
            .minByOrNull { abs(it - weight) }?.takeIf { abs(it - weight) <= 7.0 }
        if (load == Load.LAPS) return (weight + if (up) 1 else -1).coerceAtLeast(1.0)
        val size = if (weight < 25 && load == Load.KG) 2.5 else 5.0
        return near ?: (weight + if (up) size else -size).coerceAtLeast(0.0)
    }

    /** Every set takes the weight of the following one. Equal sets all move by one step. */
    fun next(session: GymSession, harder: Boolean): List<GymSet> {
        val sets = session.sets.map { it.copy(note = "") }
        if (!harder) return sets
        val up = load != Load.HELP
        val same = sets.all { it.weight == sets[0].weight }
        return sets.mapIndexed { i, set ->
            set.copy(weight = if (same || i == sets.lastIndex) step(set.weight, up) else sets[i + 1].weight)
        }
    }

    fun plan(date: String, first: Boolean, common: Int): List<GymSet> {
        val basis = basis(date, first)?.takeIf { it.sets.isNotEmpty() }
            ?: return List(4) { on(date)?.sets?.lastOrNull()?.copy(note = "") ?: GymSet(if (load == Load.LAPS) 6.0 else 20.0, 12) }
        return next(basis, harder(basis, common))
    }
}

data class GymDay(val name: String, val exercises: List<Exercise> = emptyList())

/** The same readable text is the storage, the backup and the import format. */
data class GymBook(val days: List<GymDay> = emptyList(), val min: Int = 8) {
    val exercises get() = days.flatMap { it.exercises }

    fun change(day: Int, index: Int, edit: (Exercise) -> Exercise) = copy(days = days.mapIndexed { d, it ->
        if (d != day) it else it.copy(exercises = it.exercises.mapIndexed { i, e -> if (i == index) edit(e) else e })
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

    fun write() = buildString {
        append("вага росте від $min\n")
        for (day in days) {
            append("\n# ${day.name}\n")
            for (e in day.exercises) {
                append('\n').append(e.name)
                if (e.load != Load.KG) append(" | ${e.load.label.lowercase()}")
                if (e.rest != 90) append(" | відпочинок ${clock(e.rest)}")
                if (e.min > 0) append(" | від ${e.min}")
                append('\n')
                for (s in e.sessions) {
                    append(show(s.sets))
                    if (s.place > 0) append(" | місце ${s.place}")
                    if (s.date.isNotEmpty()) append(" | ${s.date}")
                    s.harder?.let { append(if (it) " | важче" else " | так само") }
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
        private val date = Regex("""\d{4}-\d{2}-\d{2}""")

        fun number(value: Double) = if (value % 1.0 == 0.0) value.toLong().toString() else value.toString()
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
                else -> result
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
                else -> Load.entries.firstOrNull { it.label.equals(part, true) }?.let { result.copy(load = it) } ?: result
            }
            return result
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
                        day().second.add(exercise(named.groupValues[1]))
                        record(named.groupValues[2])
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
    val editing: Boolean, val before: Boolean, val after: Boolean, val finish: Boolean
)
